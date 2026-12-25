package ua.freenav.app.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Reads GPS/network fixes and the rotation sensor.
 * Suspicious fixes are rejected and the marker stays at the last good position.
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

    private val locationListener = LocationListener { onLocation(it) }

    private val rotationListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            onRotation(event)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun hasLocationPermission(): Boolean =
        granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        if (!fine && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            _state.value = _state.value.copy(signal = SignalStatus.NO_PERMISSION, note = "Немає дозволу на геолокацію")
            return
        }
        started = true
        val providers = buildList {
            if (fine && locationManager.allProviders.contains(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (locationManager.allProviders.contains(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
        }
        providers.forEach { provider ->
            try {
                locationManager.requestLocationUpdates(provider, 1000L, 0f, locationListener, Looper.getMainLooper())
                locationManager.getLastKnownLocation(provider)?.let { last ->
                    if (_state.value.position == null) onLocation(last)
                }
            } catch (_: SecurityException) {
                // Permission was revoked between checks.
            } catch (_: IllegalArgumentException) {
                // Provider does not exist on this device.
            }
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { sensor ->
            sensorManager.registerListener(rotationListener, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        if (providers.isEmpty()) {
            _state.value = _state.value.copy(signal = SignalStatus.SEARCHING, note = "Супутники недоступні")
        }
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            locationManager.removeUpdates(locationListener)
        } catch (_: SecurityException) {
            // Nothing to remove without permission.
        }
        sensorManager.unregisterListener(rotationListener)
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
        val result = filter.process(fix)
        if (!result.accepted) {
            emitRejected(cur, result.reason, speed)
            return
        }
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
}
