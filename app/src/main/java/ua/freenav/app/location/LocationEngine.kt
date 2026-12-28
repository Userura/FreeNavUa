package ua.freenav.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Finds the most accurate position from every available source:
 * GPS, the network provider (Wi-Fi and mobile cells), the fused provider,
 * the passive provider (fixes shared by other apps) and the phone sensors
 * (compass for heading, motion prediction when fixes are rejected).
 * It also checks the system location switch and tells the UI when GPS is off.
 */
class LocationEngine(private val context: Context) {

    private val filter = PositionFilter()
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val _state = MutableStateFlow(NavState())
    val state: StateFlow<NavState> = _state

    private var started = false
    private var compassDeg: Float? = null
    private var gpsBearingActive = false
    private var lastCompassEmit = 0L
    private var lastGoodFixAt = 0L
    private var providersKey = ""
    private var satellites = 0
    private val handler = Handler(Looper.getMainLooper())

    /** Keeps the position moving with the compass when GPS fixes stop arriving. */
    private val sensorTick = object : Runnable {
        override fun run() {
            if (!started) return
            predictFromSensors()
            handler.postDelayed(this, 1_000L)
        }
    }

    private val locationListener = LocationListener { onLocation(it) }

    private val rotationListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            onRotation(event)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            satellites = status.satelliteCount
            val cur = _state.value
            if (cur.signal == SignalStatus.SEARCHING && cur.position == null && cur.locationEnabled) {
                _state.value = cur.copy(
                    note = if (satellites > 0) "Супутники: $satellites · шукаю сигнал" else "Пошук супутників…"
                )
            }
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean =
        granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        started = true
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sensor ->
            sensorManager.registerListener(rotationListener, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        handler.removeCallbacks(sensorTick)
        handler.postDelayed(sensorTick, 1_000L)
        applyLocationSettings()
    }

    /** Re-checks the system location switch after the user returns from Settings. */
    fun refresh() {
        if (!started) return
        applyLocationSettings()
    }

    fun stop() {
        if (!started) return
        started = false
        handler.removeCallbacks(sensorTick)
        stopLocationUpdates()
        sensorManager.unregisterListener(rotationListener)
        runCatching { locationManager.unregisterGnssStatusCallback(gnssCallback) }
    }

    private fun hasProvider(name: String): Boolean = locationManager.allProviders.contains(name)

    private fun isProviderOn(name: String): Boolean =
        hasProvider(name) && runCatching { locationManager.isProviderEnabled(name) }.getOrDefault(false)

    /**
     * Checks the master location switch and the GPS provider, then asks every
     * available provider for updates. If GPS is off or slow, the network and
     * passive providers still give a position.
     */
    @SuppressLint("MissingPermission")
    private fun applyLocationSettings() {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = granted(Manifest.permission.ACCESS_COARSE_LOCATION)
        val cur = _state.value
        if (!fine && !coarse) {
            stopLocationUpdates()
            _state.value = cur.copy(
                signal = SignalStatus.NO_PERMISSION,
                note = "Немає дозволу на геолокацію",
                locationEnabled = false,
                gpsEnabled = false
            )
            return
        }
        val enabled = runCatching { locationManager.isLocationEnabled }.getOrDefault(false)
        val gps = enabled && isProviderOn(LocationManager.GPS_PROVIDER)
        val network = enabled && isProviderOn(LocationManager.NETWORK_PROVIDER)
        val fused = enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            isProviderOn(LocationManager.FUSED_PROVIDER)
        val passive = enabled && hasProvider(LocationManager.PASSIVE_PROVIDER)

        val key = "$enabled|$gps|$network|$fused|$passive|$fine"
        if (key != providersKey) {
            stopLocationUpdates()
            providersKey = key
            if (enabled) {
                requestProviders(fine, gps, network, fused, passive)
            }
        }

        if (!enabled) {
            _state.value = cur.copy(
                signal = SignalStatus.LOCATION_OFF,
                note = "Увімкніть геолокацію в налаштуваннях",
                locationEnabled = false,
                gpsEnabled = false
            )
            return
        }
        val searchingNote = when {
            gps && network -> "Пошук GPS і мережі…"
            gps -> "Пошук супутників…"
            network -> "GPS вимкнено · позиція з мережі"
            else -> "Джерела позиції недоступні"
        }
        val restartSearch = cur.signal == SignalStatus.LOCATION_OFF ||
            cur.signal == SignalStatus.NO_PERMISSION || cur.position == null ||
            (gps && !cur.gpsEnabled && lastGoodFixAt == 0L)
        _state.value = cur.copy(
            locationEnabled = true,
            gpsEnabled = gps,
            signal = if (cur.signal == SignalStatus.LOCATION_OFF || cur.signal == SignalStatus.NO_PERMISSION) {
                SignalStatus.SEARCHING
            } else {
                cur.signal
            },
            note = if (restartSearch) searchingNote else cur.note
        )
    }

    @SuppressLint("MissingPermission", "InlinedApi")
    private fun requestProviders(
        fine: Boolean,
        gps: Boolean,
        network: Boolean,
        fused: Boolean,
        passive: Boolean
    ) {
        // GPS updates arrive every second; the network is only a fallback and
        // is asked less often to save battery.
        if (gps && fine) requestProvider(LocationManager.GPS_PROVIDER, 1_000L)
        if (network) requestProvider(LocationManager.NETWORK_PROVIDER, if (gps) 3_000L else 1_000L)
        if (fused) requestProvider(LocationManager.FUSED_PROVIDER, 1_000L)
        // Passive fixes come from other apps and connected devices for free.
        if (passive) requestProvider(LocationManager.PASSIVE_PROVIDER, 1_000L)

        if (gps) {
            runCatching {
                locationManager.registerGnssStatusCallback(gnssCallback, Handler(Looper.getMainLooper()))
            }
        }
        // Show the best cached fix at once while the first live fix is coming.
        bestLastKnown()?.let { onLocation(it) }
    }

    @SuppressLint("MissingPermission")
    private fun requestProvider(provider: String, intervalMs: Long) {
        try {
            locationManager.requestLocationUpdates(provider, intervalMs, 0f, locationListener, Looper.getMainLooper())
        } catch (_: SecurityException) {
            // Permission was revoked between checks.
        } catch (_: IllegalArgumentException) {
            // Provider does not exist on this device.
        }
    }

    private fun stopLocationUpdates() {
        runCatching { locationManager.removeUpdates(locationListener) }
        runCatching { locationManager.unregisterGnssStatusCallback(gnssCallback) }
        providersKey = ""
        satellites = 0
    }

    /** The most accurate cached fix that is not too old (GPS can be stale, network fresh). */
    @SuppressLint("MissingPermission")
    private fun bestLastKnown(): Location? {
        val names = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ) + if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) listOf(LocationManager.FUSED_PROVIDER) else emptyList()
        val now = System.currentTimeMillis()
        return names.mapNotNull { name ->
            if (!hasProvider(name)) return@mapNotNull null
            runCatching { locationManager.getLastKnownLocation(name) }.getOrNull()
        }
            .filter { it.latitude.isFinite() && it.longitude.isFinite() }
            .filter { loc ->
                val ageMs = now - loc.time
                loc.time <= 0L || ageMs <= CACHED_MAX_AGE_MS
            }
            .minByOrNull { loc ->
                val accuracy = if (loc.hasAccuracy()) loc.accuracy else 999f
                val ageS = if (loc.time > 0) ((now - loc.time) / 1000L).coerceAtLeast(0L) else 0L
                accuracy + ageS * 8f
            }
    }

    private fun sourceName(provider: String): String = when {
        provider == LocationManager.NETWORK_PROVIDER -> "Мережа (Wi-Fi, стільники)"
        provider == LocationManager.PASSIVE_PROVIDER -> "Bluetooth / інші"
        provider == "dead-reckoning" -> "Датчики"
        provider == LocationManager.GPS_PROVIDER || provider == "fused" -> "GPS"
        else -> provider
    }

    /**
     * When GPS is lost and gives no fixes at all, the last good fix is moved
     * forward by the compass heading and the last speed for a short time.
     */
    private fun predictFromSensors() {
        val cur = _state.value
        if (!cur.locationEnabled || cur.position == null) return
        if (lastGoodFixAt <= 0L) return
        val now = System.currentTimeMillis()
        val silentMs = now - lastGoodFixAt
        if (silentMs < GPS_LOST_MS) return
        if (silentMs > GPS_LOST_MAX_MS) {
            if (cur.isPredicted) {
                _state.value = cur.copy(
                    isPredicted = false,
                    note = "GPS немає · остання відома позиція"
                )
            }
            return
        }
        if (cur.speedMps < 0.8f && !cur.isPredicted) return
        val heading = compassDeg ?: cur.headingDeg
        val predicted = filter.predict(now, heading, horizonS = 15.0) ?: return
        gpsBearingActive = false
        _state.value = cur.copy(
            position = GeoPoint(predicted.lat, predicted.lon),
            accuracyM = predicted.accuracyM,
            speedMps = predicted.speedMps,
            headingDeg = AngleMath.normalize(if (predicted.hasBearing) predicted.bearingDeg else heading),
            hasHeading = true,
            signal = SignalStatus.WEAK,
            note = "GPS немає · рух за датчиками",
            provider = predicted.provider,
            isPredicted = true
        )
    }

    private fun onLocation(location: Location) {
        val accuracy = if (location.hasAccuracy()) location.accuracy else 999f
        val speed = if (location.hasSpeed()) location.speed.coerceAtLeast(0f) else 0f
        val hasBearing = location.hasBearing()
        val cur = _state.value

        if (LocationCompat.isMock(location)) {
            emitRejected(cur, "Підміна GPS: координати з mock-локації", speed)
            return
        }

        val fix = PositionFix(
            lat = location.latitude,
            lon = location.longitude,
            accuracyM = accuracy,
            speedMps = speed,
            bearingDeg = if (hasBearing) location.bearing else 0f,
            hasBearing = hasBearing,
            timeMs = if (location.time > 0) location.time else System.currentTimeMillis(),
            provider = location.provider ?: "unknown"
        )

        // Coarse fixes (Wi-Fi/cell towers, old cached GPS) are used only when no
        // fresh GPS fix is available, so the shown position is the best we have.
        if (accuracy > PositionFilter.LOW_ACCURACY_M) {
            val now = System.currentTimeMillis()
            if (lastGoodFixAt > 0 && now - lastGoodFixAt < GOOD_FRESH_MS) return
            if (!fix.lat.isFinite() || !fix.lon.isFinite() ||
                kotlin.math.abs(fix.lat) > 90.0 || kotlin.math.abs(fix.lon) > 180.0
            ) return
            // Drop the GPS history: the next GPS fix must not be rejected as a jump.
            filter.reset()
            lastGoodFixAt = 0L
            val useBearing = fix.hasBearing && speed > 1.5f
            gpsBearingActive = false
            val heading = if (useBearing) fix.bearingDeg else compassDeg ?: cur.headingDeg
            _state.value = cur.copy(
                position = GeoPoint(fix.lat, fix.lon),
                accuracyM = accuracy,
                speedMps = speed,
                headingDeg = AngleMath.normalize(heading),
                hasHeading = useBearing || compassDeg != null || cur.hasHeading,
                signal = SignalStatus.WEAK,
                note = "${sourceName(fix.provider)}: ±${accuracy.roundToInt()} м" +
                    if (cur.gpsEnabled) " · шукаю GPS" else " · GPS вимкнено",
                provider = fix.provider,
                isPredicted = false
            )
            return
        }

        val result = filter.process(fix)
        if (!result.accepted) {
            emitRejected(cur, result.reason, speed)
            return
        }
        lastGoodFixAt = System.currentTimeMillis()
        val useBearing = fix.hasBearing && speed > 1.5f
        gpsBearingActive = useBearing
        val heading = if (useBearing) fix.bearingDeg else compassDeg ?: cur.headingDeg
        _state.value = cur.copy(
            position = GeoPoint(fix.lat, fix.lon),
            accuracyM = fix.accuracyM,
            speedMps = speed,
            headingDeg = AngleMath.normalize(heading),
            hasHeading = useBearing || compassDeg != null || cur.hasHeading,
            signal = if (result.weak) SignalStatus.WEAK else SignalStatus.GOOD,
            note = if (result.weak) "Слабкий сигнал: ±${accuracy.roundToInt()} м" else "",
            provider = fix.provider,
            isPredicted = false
        )
    }

    private fun emitRejected(cur: NavState, reason: String, speedMps: Float) {
        val heading = compassDeg ?: cur.headingDeg
        val predicted = filter.predict(System.currentTimeMillis(), heading)
        if (predicted != null && cur.position != null) {
            _state.value = cur.copy(
                position = GeoPoint(predicted.lat, predicted.lon),
                accuracyM = predicted.accuracyM,
                speedMps = predicted.speedMps,
                headingDeg = AngleMath.normalize(if (predicted.hasBearing) predicted.bearingDeg else heading),
                hasHeading = true,
                signal = SignalStatus.REJECTED,
                note = "$reason · рух за датчиками",
                provider = predicted.provider,
                isPredicted = true
            )
        } else {
            _state.value = cur.copy(
                signal = SignalStatus.REJECTED,
                note = reason,
                speedMps = speedMps,
                isPredicted = false
            )
        }
    }

    private fun onRotation(event: SensorEvent) {
        val rotationMatrix = FloatArray(9)
        val orientation = FloatArray(3)
        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        SensorManager.getOrientation(rotationMatrix, orientation)
        val azimuth = AngleMath.normalize(Math.toDegrees(orientation[0].toDouble()).toFloat())
        val prev = compassDeg
        compassDeg = if (prev == null) azimuth else AngleMath.lerpAngle(prev, azimuth, 0.22f)

        val cur = _state.value
        if (gpsBearingActive && cur.speedMps > 1.5f) return
        val now = System.currentTimeMillis()
        if (now - lastCompassEmit < 40L) return
        val heading = compassDeg ?: return
        if (cur.position == null) return
        lastCompassEmit = now
        _state.value = cur.copy(headingDeg = heading, hasHeading = true)
    }

    private companion object {
        const val GOOD_FRESH_MS = 10_000L
        const val CACHED_MAX_AGE_MS = 15 * 60_000L
        const val GPS_LOST_MS = 3_000L
        const val GPS_LOST_MAX_MS = 20_000L
    }
}
