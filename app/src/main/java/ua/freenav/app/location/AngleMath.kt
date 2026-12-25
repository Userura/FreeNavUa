package ua.freenav.app.location

import kotlin.math.abs

/** Helpers for compass angles and shortest rotation paths. */
object AngleMath {

    fun normalize(deg: Float): Float {
        var d = deg % 360f
        if (d < 0f) d += 360f
        return d
    }

    /** Signed difference from [from] to [to] in range (-180, 180]. */
    fun shortestDelta(from: Float, to: Float): Float {
        var d = (to - from) % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** Linear interpolation along the shortest arc. */
    fun lerpAngle(from: Float, to: Float, fraction: Float): Float =
        normalize(from + shortestDelta(from, to) * fraction)

    fun almostEqual(a: Float, b: Float, epsilon: Float = 0.01f): Boolean =
        abs(shortestDelta(a, b)) < epsilon
}
