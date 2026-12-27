package ua.freenav.app.route

import ua.freenav.app.alerts.RouteAlertItem
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.navigation.GuidanceState

data class RouteOption(
    val index: Int,
    val distanceM: Double,
    val durationS: Double,
    val points: List<GeoPoint>,
    /** Alert districts along this route (only for information). */
    val alertRaions: List<RouteAlertItem> = emptyList()
)

data class PlaceResult(
    val name: String,
    val lat: Double,
    val lon: Double
)

data class RouteUiState(
    val query: String = "",
    val searchResults: List<PlaceResult> = emptyList(),
    /** Live suggestions shown while the user types. */
    val suggestions: List<PlaceResult> = emptyList(),
    /** Short explanation from the local assistant (intent, typo fix). */
    val aiNote: String = "",
    val searching: Boolean = false,
    val destination: GeoPoint? = null,
    val destinationName: String = "",
    val options: List<RouteOption> = emptyList(),
    val selectedIndex: Int = 0,
    val loading: Boolean = false,
    val error: String = "",
    val fitKey: Int = 0,
    val navigating: Boolean = false,
    val guidance: GuidanceState = GuidanceState(),
    val voiceEnabled: Boolean = true,
    val voiceUkrainian: Boolean = true,
    val truckMode: Boolean = false,
    /** True when the alerts along the routes were checked (informational only). */
    val alertsChecked: Boolean = false,
    /** Note about the alert check, for example when alerts are unavailable. */
    val alertsNote: String = "",
    val manualOffsetM: Double = 0.0
) {
    val selected: RouteOption? get() = options.getOrNull(selectedIndex)
}
