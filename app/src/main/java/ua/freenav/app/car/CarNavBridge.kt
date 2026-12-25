package ua.freenav.app.car

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.navigation.GuidanceState

/** Snapshot of the phone app state shown on the car screen. */
data class CarNavState(
    val position: GeoPoint? = null,
    val headingDeg: Float = 0f,
    val speedKmh: Int = 0,
    val route: List<GeoPoint> = emptyList(),
    val destination: GeoPoint? = null,
    val destinationName: String = "",
    val navigating: Boolean = false,
    val guidance: GuidanceState = GuidanceState(),
    val truckMode: Boolean = false,
    val routeDistanceM: Double = 0.0,
    val routeDurationS: Double = 0.0,
    val voiceEnabled: Boolean = true
) {
    val hasRoute: Boolean get() = route.size >= 2
}

/** Distance left to the destination (meters). */
fun CarNavState.remainingDistanceM(): Double {
    if (!hasRoute) return 0.0
    if (!navigating) return routeDistanceM
    if (guidance.arrived) return 0.0
    return guidance.remainingM.coerceIn(0.0, routeDistanceM)
}

/** Time left to the destination (seconds), scaled from the route estimate. */
fun CarNavState.remainingTimeS(): Long {
    if (!hasRoute || routeDistanceM <= 0.0) return 0
    val fraction = (remainingDistanceM() / routeDistanceM).coerceIn(0.0, 1.0)
    return (routeDurationS * fraction).toLong().coerceAtLeast(0)
}

/** Shared state and commands between the phone UI and the Android Auto session. */
object CarNavBridge {
    private val _state = MutableStateFlow(CarNavState())
    val state: StateFlow<CarNavState> = _state.asStateFlow()

    @Volatile
    var onStartNavigation: (() -> Unit)? = null

    @Volatile
    var onStopNavigation: (() -> Unit)? = null

    @Volatile
    var onToggleVoice: (() -> Unit)? = null

    fun update(value: CarNavState) {
        _state.value = value
    }
}
