package ua.freenav.app.alerts

/** Key and text of a background alert notification. No Android dependencies. */
object AlertNotify {
    /** A position older than this is too stale to tell the district reliably. */
    const val MAX_FIX_AGE_MS = 15 * 60_000L

    /** True when the position fix is recent enough to use. */
    fun isFresh(ageMs: Long): Boolean = ageMs <= MAX_FIX_AGE_MS

    /** Identifies the alert state, so the same alert is not announced again and again. */
    fun key(item: RouteAlertItem?): String =
        item?.let { "${it.oblast}|${it.raion}|${it.level.name}" } ?: ""

    /** True when the alert is new or its level changed. */
    fun shouldNotify(item: RouteAlertItem?, lastKey: String): Boolean =
        item != null && key(item) != lastKey

    fun title(level: AlertLevel): String = when (level) {
        AlertLevel.MISSILE -> "Ракетна небезпека"
        AlertLevel.AIR -> "Повітряна тривога"
    }

    fun text(item: RouteAlertItem): String = "Ваш район: ${item.raion}, ${item.oblast}."
}
