package ua.freenav.app.alerts

/** Red = missile / mass-strike danger, yellow = air raid (drone) alert. */
enum class AlertLevel { AIR, MISSILE }

/** One warning from the alerts.in.ua situation report. */
data class SitrepAlert(
    val oblast: String,
    val area: String,
    val level: AlertLevel,
    val wholeOblast: Boolean
)

/** An alert in a district (raion) that the current route passes through. */
data class RouteAlertItem(
    val raion: String,
    val oblast: String,
    val level: AlertLevel
)

data class RouteAlertState(
    val loading: Boolean = false,
    val checked: Boolean = false,
    val error: String = "",
    val alerts: List<RouteAlertItem> = emptyList(),
    val updatedAtMs: Long = 0L
)
