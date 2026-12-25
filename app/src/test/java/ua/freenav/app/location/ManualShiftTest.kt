package ua.freenav.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualShiftTest {

    @Test
    fun shiftsForwardAndBackAlongNorth() {
        val gps = GeoPoint(50.0, 30.0)
        val forward = ManualShift.apply(gps, 100.0, 0f)
        assertTrue(forward.lat - gps.lat in 0.00085..0.00095)
        assertEquals(gps.lon, forward.lon, 1e-9)
        val back = ManualShift.apply(gps, -100.0, 0f)
        assertTrue(gps.lat - back.lat in 0.00085..0.00095)
    }

    @Test
    fun shiftsEastAlongBearing90() {
        val gps = GeoPoint(50.0, 30.0)
        val east = ManualShift.apply(gps, 100.0, 90f)
        assertTrue(east.lon - gps.lon > 0.0013)
        assertEquals(gps.lat, east.lat, 1e-6)
    }

    @Test
    fun zeroOffsetKeepsPositionAndClampsSteps() {
        val gps = GeoPoint(50.0, 30.0)
        assertEquals(gps, ManualShift.apply(gps, 0.0, 123f))
        assertEquals(200.0, ManualShift.clamped(100.0, 100.0), 1e-9)
        assertEquals(5000.0, ManualShift.clamped(4900.0, 100.0), 1e-9)
        assertEquals(5000.0, ManualShift.clamped(5000.0, 100.0), 1e-9)
        assertEquals(-5000.0, ManualShift.clamped(-4950.0, -100.0), 1e-9)
    }
}
