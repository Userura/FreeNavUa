package ua.freenav.app.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.offline.OfflineGraph

class TripLogTest {

    @Test
    fun trackerAccumulatesDistanceAndSpeed() {
        val t = TripTracker(startedAtMs = 1_000_000L)
        val a = GeoPoint(50.0, 30.0)
        val b = GeoPoint(50.001, 30.0) // about 111 m north
        t.onPosition(a, 1_000_000L, 30.0)
        t.onPosition(b, 1_010_000L, 55.0)
        t.onPosition(b, 1_020_000L, 20.0)
        val expected = OfflineGraph.haversine(50.0, 30.0, 50.001, 30.0)
        assertEquals(expected, t.distanceM, 0.5)
        assertEquals(55.0, t.maxSpeedKmh, 1e-9)
        val r = t.finish(1_060_000L, "Київ")
        assertNotNull(r)
        r!!
        assertEquals(60.0, r.durationS, 1e-9)
        assertEquals("Київ", r.destinationName)
        assertEquals(r.distanceM / 60.0 * 3.6, r.avgSpeedKmh, 1e-9)
    }

    @Test
    fun glitchJumpIgnoredAndShortTripDropped() {
        val t = TripTracker(0L)
        t.onPosition(GeoPoint(50.0, 30.0), 0L, 10.0)
        t.onPosition(GeoPoint(50.5, 30.0), 1_000L, 10.0) // ~55 km jump
        assertEquals(0.0, t.distanceM, 1e-9)
        assertNull(t.finish(2_000L, ""))
    }

    @Test
    fun textRoundTripKeepsFieldsAndEscaping() {
        val trips = listOf(
            TripRecord(1_700_000_000_000L, 1_700_003_600_000L, 12_345.0, 87.0, "Львів, вул. Шевченка"),
            TripRecord(1_700_100_000_000L, 1_700_101_800_000L, 900.0, 45.0, "Точка\tна\nкарті 100%")
        )
        val back = TripLog.parse(TripLog.toText(trips))
        assertEquals(2, back.size)
        assertEquals(trips[0], back[0])
        assertEquals(trips[1], back[1])
    }

    @Test
    fun parseRejectsOtherFormat() {
        assertEquals(0, TripLog.parse("garbage\n123").size)
    }
}
