package ua.freenav.app.location

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** One raw or filtered position sample. */
data class PositionFix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val speedMps: Float,
    val bearingDeg: Float,
    val hasBearing: Boolean,
    val timeMs: Long,
    val provider: String
)

data class FilterResult(
    val accepted: Boolean,
    val reason: String = "",
    val fix: PositionFix? = null,
    val weak: Boolean = false
)

/**
 * Drops suspicious GPS fixes (huge jumps, impossible speed, poor accuracy)
 * and keeps the last good fix for simple dead reckoning.
 */
class PositionFilter(
    private val maxAccuracyM: Float = LOW_ACCURACY_M,
    private val weakAccuracyM: Float = 60f,
    private val maxSpeedMps: Double = 55.0
) {
    private var lastAccepted: PositionFix? = null

    fun process(fix: PositionFix): FilterResult {
        if (!fix.lat.isFinite() || !fix.lon.isFinite() || abs(fix.lat) > 90.0 || abs(fix.lon) > 180.0) {
            return FilterResult(false, "Некоректні координати")
        }
        if (fix.accuracyM > maxAccuracyM) {
            return FilterResult(false, "Низька точність: ±${fix.accuracyM.roundToInt()} м")
        }
        val prev = lastAccepted
        if (prev == null) {
            lastAccepted = fix
            return FilterResult(true, fix = fix, weak = fix.accuracyM > weakAccuracyM)
        }
        val elapsedS = (fix.timeMs - prev.timeMs) / 1000.0
        val dt = elapsedS.coerceAtLeast(0.001)
        val dist = distanceMeters(prev.lat, prev.lon, fix.lat, fix.lon)
        val allowed = max(prev.accuracyM, fix.accuracyM) * 2.5 + 80.0 + maxSpeedMps * dt
        if (dist > allowed) {
            return FilterResult(false, "Стрибок координат: ${dist.roundToInt()} м за ${"%.1f".format(dt)} с")
        }
        // Two fixes with the same (or nearly the same) timestamp would turn any
        // movement into an impossible speed, so speed is checked only for fixes
        // that are at least MIN_SPEED_INTERVAL_S apart.
        if (elapsedS >= MIN_SPEED_INTERVAL_S && dist / elapsedS > maxSpeedMps) {
            return FilterResult(false, "Неможлива швидкість: ${(dist / elapsedS * 3.6).roundToInt()} км/год")
        }
        lastAccepted = fix
        return FilterResult(true, fix = fix, weak = fix.accuracyM > weakAccuracyM)
    }

    /**
     * Predicts where the user is now, using the last good fix, its speed and
     * the compass heading. Speed fades to zero over [horizonS] seconds.
     * Returns null if there is no good fix.
     */
    fun predict(timeMs: Long, headingDeg: Float, horizonS: Double = 3.0): PositionFix? {
        val last = lastAccepted ?: return null
        val dt = ((timeMs - last.timeMs) / 1000.0).coerceIn(0.0, horizonS)
        if (dt <= 0.0) return last
        val speed = last.speedMps.coerceAtLeast(0f)
        val dist = speed * dt * 0.5
        val bearing = if (last.hasBearing && last.speedMps > 1f) last.bearingDeg else headingDeg
        val (lat, lon) = offset(last.lat, last.lon, dist, bearing)
        return last.copy(
            lat = lat,
            lon = lon,
            accuracyM = last.accuracyM + (dt * 10).toFloat(),
            speedMps = (speed * (1.0 - dt / horizonS)).toFloat(),
            bearingDeg = bearing,
            hasBearing = true,
            timeMs = timeMs,
            provider = "dead-reckoning"
        )
    }

    fun reset() {
        lastAccepted = null
    }

    companion object {
        /** A fix worse than this is coarse (cell/Wi-Fi) and does not go through the jump filter. */
        const val LOW_ACCURACY_M = 150f

        /** Minimum time between two fixes for the speed check. */
        private const val MIN_SPEED_INTERVAL_S = 0.2
        private const val EARTH_RADIUS_M = 6_371_000.0

        fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
                sin(dLon / 2) * sin(dLon / 2)
            return 2 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
        }

        /** Moves a point by [distanceM] meters toward [bearingDeg] (clockwise from north). */
        fun offset(lat: Double, lon: Double, distanceM: Double, bearingDeg: Float): Pair<Double, Double> {
            val angular = distanceM / EARTH_RADIUS_M
            val brng = Math.toRadians(bearingDeg.toDouble())
            val lat1 = Math.toRadians(lat)
            val lon1 = Math.toRadians(lon)
            val lat2 = asin(sin(lat1) * cos(angular) + cos(lat1) * sin(angular) * cos(brng))
            val lon2 = lon1 + atan2(sin(brng) * sin(angular) * cos(lat1), cos(angular) - sin(lat1) * sin(lat2))
            return Pair(Math.toDegrees(lat2), normalizeLon(Math.toDegrees(lon2)))
        }

        private fun normalizeLon(lon: Double): Double {
            var l = lon
            while (l > 180.0) l -= 360.0
            while (l < -180.0) l += 360.0
            return l
        }
    }
}
