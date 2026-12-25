package ua.freenav.app.route

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Local route advisor. It compares the variants from the router and explains
 * the trade-off. The final choice always stays with the user.
 */
object RouteAdvisor {

    data class Advice(val title: String, val text: String)

    fun advise(options: List<RouteOption>, selectedIndex: Int): Advice? {
        val selected = options.getOrNull(selectedIndex) ?: return null
        if (options.size == 1) {
            return Advice(
                title = "Знайдено один маршрут",
                text = "Час у дорозі: ${formatDuration(selected.durationS)}, відстань: ${formatDistance(selected.distanceM)}."
            )
        }
        val fastest = options.minByOrNull { it.durationS } ?: selected
        val shortest = options.minByOrNull { it.distanceM } ?: selected
        val label = when (selected) {
            fastest -> "найшвидший"
            shortest -> "найкоротший"
            else -> "варіант ${selectedIndex + 1}"
        }
        val parts = mutableListOf(
            "${label.replaceFirstChar { it.uppercase() }}: ${formatDuration(selected.durationS)}, ${formatDistance(selected.distanceM)}."
        )
        if (fastest !== shortest) {
            val extraKm = (shortest.distanceM - fastest.distanceM) / 1000.0
            val extraMin = (shortest.durationS - fastest.durationS) / 60.0
            if (selected === fastest) {
                parts.add(
                    "Коротший варіант економить ${formatDistance(abs(extraKm * 1000))}" +
                        if (extraMin > 0) ", але додає ${formatDuration(extraMin * 60)}." else "."
                )
            } else if (selected === shortest) {
                parts.add(
                    "Найшвидший варіант довший лише на ${formatDistance(abs(extraKm * 1000))}" +
                        if (extraMin > 0) " і швидший на ${formatDuration(extraMin * 60)}." else "."
                )
            }
        }
        return Advice("Порада ШІ", parts.joinToString(" "))
    }

    fun formatDuration(seconds: Double): String {
        val totalMinutes = (seconds / 60.0).roundToInt().coerceAtLeast(1)
        if (totalMinutes < 60) return "$totalMinutes хв"
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (minutes == 0) "$hours год" else "$hours год $minutes хв"
    }

    fun formatDistance(meters: Double): String {
        if (meters < 1000.0) return "${meters.roundToInt()} м"
        val km = meters / 1000.0
        return String.format(java.util.Locale.US, "%.1f км", km)
    }
}
