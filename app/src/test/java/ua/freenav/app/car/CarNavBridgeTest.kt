package ua.freenav.app.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.navigation.GuidanceState

class CarNavBridgeTest {

    private val route = listOf(GeoPoint(50.0, 30.0), GeoPoint(50.0, 30.1))

    @Test
    fun noRouteGivesZeroEstimate() {
        val s = CarNavState()
        assertFalse(s.hasRoute)
        assertEquals(0.0, s.remainingDistanceM(), 1e-9)
        assertEquals(0L, s.remainingTimeS())
    }

    @Test
    fun overviewShowsWholeRouteEstimate() {
        val s = CarNavState(route = route, routeDistanceM = 7000.0, routeDurationS = 600.0)
        assertTrue(s.hasRoute)
        assertEquals(7000.0, s.remainingDistanceM(), 1e-9)
        assertEquals(600L, s.remainingTimeS())
    }

    @Test
    fun navigatingScalesEstimateByRemainingDistance() {
        val half = CarNavState(
            route = route,
            navigating = true,
            routeDistanceM = 10000.0,
            routeDurationS = 800.0,
            guidance = GuidanceState(active = true, remainingM = 5000.0)
        )
        assertEquals(5000.0, half.remainingDistanceM(), 1e-9)
        assertEquals(400L, half.remainingTimeS())

        val arrived = half.copy(guidance = GuidanceState(active = true, arrived = true, remainingM = 0.0))
        assertEquals(0.0, arrived.remainingDistanceM(), 1e-9)
        assertEquals(0L, arrived.remainingTimeS())
    }

    @Test
    fun remainingDistanceIsClampedToRoute() {
        val s = CarNavState(
            route = route,
            navigating = true,
            routeDistanceM = 1000.0,
            routeDurationS = 100.0,
            guidance = GuidanceState(active = true, remainingM = 5000.0)
        )
        assertEquals(1000.0, s.remainingDistanceM(), 1e-9)
        assertEquals(100L, s.remainingTimeS())
    }
}
