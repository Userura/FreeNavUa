package ua.freenav.app.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionFilterTest {

    private fun fix(
        lat: Double = 50.4501,
        lon: Double = 30.5234,
        accuracy: Float = 8f,
        speed: Float = 10f,
        bearing: Float = 90f,
        timeMs: Long = 0L
    ) = PositionFix(lat, lon, accuracy, speed, bearing, true, timeMs, "gps")

    @Test
    fun acceptsNormalMovement() {
        val filter = PositionFilter()
        assertTrue(filter.process(fix(timeMs = 0)).accepted)
        val next = fix(lon = 30.5235, timeMs = 1000)
        val result = filter.process(next)
        assertTrue(result.accepted)
        assertFalse(result.weak)
    }

    @Test
    fun acceptsTwoFixesWithTheSameTimestamp() {
        val filter = PositionFilter()
        assertTrue(filter.process(fix(timeMs = 1000)).accepted)
        // About 7 m east at the very same millisecond: not an impossible speed.
        val sameTime = filter.process(fix(lon = 30.5235, timeMs = 1000))
        assertTrue(sameTime.accepted)
        assertFalse(sameTime.weak)
    }

    @Test
    fun stillRejectsImpossibleSpeedBetweenFixesTenSecondsApart() {
        val filter = PositionFilter()
        assertTrue(filter.process(fix(timeMs = 1000)).accepted)
        // About 606 m north in 10 s: about 218 km/h, too fast for a car.
        val fast = filter.process(fix(lat = 50.4555, timeMs = 11_000))
        assertFalse(fast.accepted)
        assertTrue(fast.reason, fast.reason.contains("швидкість"))
    }

    @Test
    fun rejectsHugeJump() {
        val filter = PositionFilter()
        filter.process(fix(timeMs = 0))
        val jump = fix(lat = 49.0, lon = 31.0, timeMs = 1000)
        val result = filter.process(jump)
        assertFalse(result.accepted)
        assertTrue(result.reason.contains("Стрибок"))
    }

    @Test
    fun rejectsLowAccuracy() {
        val filter = PositionFilter()
        val result = filter.process(fix(accuracy = 300f))
        assertFalse(result.accepted)
        assertTrue(result.reason.contains("Низька точність"))
    }

    @Test
    fun marksWeakFix() {
        val filter = PositionFilter()
        val result = filter.process(fix(accuracy = 90f))
        assertTrue(result.accepted)
        assertTrue(result.weak)
    }

    @Test
    fun predictsMovementAndDecaysSpeed() {
        val filter = PositionFilter()
        filter.process(fix(speed = 10f, bearing = 0f, timeMs = 0))
        val predicted = filter.predict(2000, 0f)
        assertTrue(predicted != null)
        assertTrue(predicted!!.lat > 50.4501)
        assertEquals(50.4501, predicted.lat, 0.0002)
        assertTrue(predicted.speedMps < 10f)
    }

    @Test
    fun longHorizonMovesFurtherThanDefault() {
        val filter = PositionFilter()
        filter.process(fix(speed = 10f, bearing = 0f, timeMs = 0))
        val short = filter.predict(10_000, 0f)!!
        val long = filter.predict(10_000, 0f, horizonS = 15.0)!!
        assertTrue(long.lat > short.lat)
        assertEquals(0f, short.speedMps, 0.01f)
        assertTrue(long.speedMps > 0f)
    }

    @Test
    fun angleShortestPathAcrossNorth() {
        assertEquals(10f, AngleMath.shortestDelta(355f, 5f), 0.001f)
        assertEquals(-10f, AngleMath.shortestDelta(5f, 355f), 0.001f)
        assertEquals(0f, AngleMath.lerpAngle(350f, 10f, 0.5f), 0.001f)
    }
}
