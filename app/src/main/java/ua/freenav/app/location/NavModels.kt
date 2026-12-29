package ua.freenav.app.location

data class GeoPoint(val lat: Double, val lon: Double)

enum class SignalStatus { NO_PERMISSION, LOCATION_OFF, SEARCHING, GOOD, WEAK, REJECTED }

data class NavState(
    val position: GeoPoint? = null,
    val accuracyM: Float = 0f,
    val speedMps: Float = 0f,
    val headingDeg: Float = 0f,
    val hasHeading: Boolean = false,
    val signal: SignalStatus = SignalStatus.SEARCHING,
    /** No fix came for a long time: the UI stops saying "searching" every second. */
    val searchTimedOut: Boolean = false,
    val note: String = "",
    val provider: String = "",
    val isPredicted: Boolean = false,
    /** The system location switch (all providers) is on. */
    val locationEnabled: Boolean = true,
    /** The GPS provider is on; when false, network and sensors are used. */
    val gpsEnabled: Boolean = true
) {
    val speedKmh: Int get() = (speedMps * 3.6f).toInt()
}
