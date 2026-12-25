package ua.freenav.app.location

data class GeoPoint(val lat: Double, val lon: Double)

enum class SignalStatus { NO_PERMISSION, SEARCHING, GOOD, WEAK, REJECTED }

data class NavState(
    val position: GeoPoint? = null,
    val accuracyM: Float = 0f,
    val speedMps: Float = 0f,
    val headingDeg: Float = 0f,
    val hasHeading: Boolean = false,
    val signal: SignalStatus = SignalStatus.SEARCHING,
    val note: String = "",
    val provider: String = "",
    val isPredicted: Boolean = false
) {
    val speedKmh: Int get() = (speedMps * 3.6f).toInt()
}
