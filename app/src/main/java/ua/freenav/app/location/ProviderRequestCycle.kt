package ua.freenav.app.location

/**
 * Sends provider requests to the location service and keeps their fix rates in sync.
 *
 * When only the fix rate changes (navigation starts or stops), the requests are
 * replaced in place with the same listener. The satellite callback stays
 * registered: removing and adding GNSS listeners at once can deadlock Android's
 * location service.
 */
internal class ProviderRequestCycle(private val sink: Sink) {

    interface Sink {
        fun registerGnssStatus()
        fun unregisterGnssStatus()
        fun requestUpdates(provider: String, intervalMs: Long)
        fun removeProviderUpdates()
    }

    private var providersKey = ""
    private var intervalsKey = ""

    /**
     * Applies the current settings. Returns true when the provider set changed
     * and all requests were started again; false when requests were only
     * re-sent with new rates or nothing changed.
     */
    fun apply(
        enabled: Boolean,
        fine: Boolean,
        gps: Boolean,
        network: Boolean,
        fused: Boolean,
        passive: Boolean,
        fastUpdates: Boolean
    ): Boolean {
        val key = "$enabled|$gps|$network|$fused|$passive|$fine"
        val intervalKey = "$key|${if (fastUpdates) 1 else 0}"
        if (key != providersKey) {
            stop()
            providersKey = key
            intervalsKey = intervalKey
            if (!enabled) return false
            if (gps) sink.registerGnssStatus()
            requestIntervals(fine, gps, network, fused, passive, fastUpdates)
            return true
        }
        if (enabled) {
            if (intervalKey != intervalsKey) {
                intervalsKey = intervalKey
                requestIntervals(fine, gps, network, fused, passive, fastUpdates)
            }
        } else {
            intervalsKey = intervalKey
        }
        return false
    }

    fun stop() {
        sink.unregisterGnssStatus()
        sink.removeProviderUpdates()
        providersKey = ""
        intervalsKey = ""
    }

    private fun requestIntervals(
        fine: Boolean,
        gps: Boolean,
        network: Boolean,
        fused: Boolean,
        passive: Boolean,
        fastUpdates: Boolean
    ) {
        val fixMs = if (fastUpdates) 1_000L else 3_000L
        val netMs = if (fastUpdates) 3_000L else 10_000L
        when {
            gps && fine -> sink.requestUpdates(PROVIDER_GPS, fixMs)
            fused -> sink.requestUpdates(PROVIDER_FUSED, fixMs)
        }
        if (network) sink.requestUpdates(PROVIDER_NETWORK, netMs)
        if (passive) sink.requestUpdates(PROVIDER_PASSIVE, 5_000L)
    }

    private companion object {
        const val PROVIDER_GPS = "gps"
        const val PROVIDER_FUSED = "fused"
        const val PROVIDER_NETWORK = "network"
        const val PROVIDER_PASSIVE = "passive"
    }
}
