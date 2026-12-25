package ua.freenav.app.location

/**
 * Manual position correction (↑100 / ↓100 buttons). The shown position,
 * the map arrow and the voice prompts are moved by the chosen distance
 * from the last GPS fix, along the route or along the heading.
 */
object ManualShift {
    const val STEP_M = 100.0
    const val MAX_OFFSET_M = 5000.0

    fun clamped(currentM: Double, deltaM: Double): Double =
        (currentM + deltaM).coerceIn(-MAX_OFFSET_M, MAX_OFFSET_M)

    fun apply(gps: GeoPoint, offsetM: Double, bearingDeg: Float): GeoPoint {
        if (offsetM == 0.0) return gps
        val (lat, lon) = PositionFilter.offset(gps.lat, gps.lon, offsetM, bearingDeg)
        return GeoPoint(lat, lon)
    }
}
