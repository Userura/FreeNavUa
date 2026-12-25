package ua.freenav.app.navigation

enum class HazardType { TRAFFIC_LIGHT, CAMERA }

/** A point on the road that needs attention: a traffic light or a speed camera. */
data class Hazard(
    val lat: Double,
    val lon: Double,
    val type: HazardType,
    val speedKmh: Int = 0
)
