package ua.freenav.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRequestCycleTest {

    /** Records every call that reaches the Android location service. */
    private class FakeSink : ProviderRequestCycle.Sink {
        val events = mutableListOf<String>()

        override fun registerGnssStatus() {
            events += "registerGnss"
        }

        override fun unregisterGnssStatus() {
            events += "unregisterGnss"
        }

        override fun requestUpdates(provider: String, intervalMs: Long) {
            events += "request:$provider:$intervalMs"
        }

        override fun removeProviderUpdates() {
            events += "removeUpdates"
        }

        fun clear() = events.clear()
    }

    private val sink = FakeSink()
    private val cycle = ProviderRequestCycle(sink)

    private fun apply(
        enabled: Boolean = true,
        fine: Boolean = true,
        gps: Boolean = true,
        network: Boolean = true,
        fused: Boolean = false,
        passive: Boolean = true,
        fast: Boolean = false
    ) = cycle.apply(enabled, fine, gps, network, fused, passive, fast)

    @Test
    fun firstStartRegistersGnssCallbackOnceAndRequestsSlowRates() {
        assertTrue(apply(fast = false))

        assertEquals(
            listOf(
                "unregisterGnss",
                "removeUpdates",
                "registerGnss",
                "request:gps:3000",
                "request:network:10000",
                "request:passive:5000"
            ),
            sink.events
        )
    }

    @Test
    fun navigationStartAndStopChangeIntervalsWithoutTouchingGnssCallback() {
        apply(fast = false)
        sink.clear()

        // Navigation starts: faster fixes, same GNSS callback.
        assertFalse(apply(fast = true))
        assertEquals(
            listOf(
                "request:gps:1000",
                "request:network:3000",
                "request:passive:5000"
            ),
            sink.events
        )
        sink.clear()

        // Navigation stops: slow fixes again, still the same GNSS callback.
        assertFalse(apply(fast = false))
        assertEquals(
            listOf(
                "request:gps:3000",
                "request:network:10000",
                "request:passive:5000"
            ),
            sink.events
        )
    }

    @Test
    fun repeatedApplyWithSameSettingsSendsNothing() {
        apply(fast = false)
        sink.clear()

        assertFalse(apply(fast = false))
        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun onlyExplicitStopRemovesGnssCallbackAndProviderUpdates() {
        apply(fast = true)
        apply(fast = false)
        sink.clear()

        cycle.stop()

        assertEquals(listOf("unregisterGnss", "removeUpdates"), sink.events)
    }

    @Test
    fun providerChangeRestartsRequestsAndRegistersGnssAgain() {
        apply(network = true)
        sink.clear()

        assertTrue(apply(network = false))

        assertEquals(
            listOf(
                "unregisterGnss",
                "removeUpdates",
                "registerGnss",
                "request:gps:3000",
                "request:passive:5000"
            ),
            sink.events
        )
    }

    @Test
    fun locationOffStopsUpdatesAndOnRegistersAgain() {
        apply(enabled = true)
        sink.clear()

        assertFalse(apply(enabled = false))
        assertEquals(listOf("unregisterGnss", "removeUpdates"), sink.events)
        sink.clear()

        assertTrue(apply(enabled = true))
        assertEquals("registerGnss", sink.events[2])
        assertTrue(sink.events.contains("request:gps:3000"))
    }

    @Test
    fun fastChangeWhileLocationOffSendsNothing() {
        apply(enabled = false)
        sink.clear()

        assertFalse(apply(enabled = false, fast = true))
        assertTrue(sink.events.isEmpty())
    }

    @Test
    fun applyingFastAgainAfterStopRegistersGnssAgain() {
        apply(fast = true)
        cycle.stop()
        sink.clear()

        assertTrue(apply(fast = true))
        assertEquals(
            listOf(
                "unregisterGnss",
                "removeUpdates",
                "registerGnss",
                "request:gps:1000",
                "request:network:3000",
                "request:passive:5000"
            ),
            sink.events
        )
    }

    @Test
    fun gpsOffUsesFusedProviderWithoutGnssCallback() {
        assertTrue(apply(gps = false, fused = true, fast = true))

        assertEquals(
            listOf(
                "unregisterGnss",
                "removeUpdates",
                "request:fused:1000",
                "request:network:3000",
                "request:passive:5000"
            ),
            sink.events
        )
    }
}
