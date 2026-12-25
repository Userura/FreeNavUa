package ua.freenav.app.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.location.PositionFilter

class RouteGuidanceTest {

    /** Builds a dense route (a point every ~10 m) from corner coordinates. */
    private fun route(vararg corners: Pair<Double, Double>, stepM: Double = 10.0): List<GeoPoint> {
        val out = ArrayList<GeoPoint>()
        for (i in 0 until corners.size - 1) {
            val a = corners[i]
            val b = corners[i + 1]
            val total = PositionFilter.distanceMeters(a.first, a.second, b.first, b.second)
            val n = (total / stepM).toInt().coerceAtLeast(1)
            val startIndex = if (i == 0) 0 else 1
            for (k in startIndex..n) {
                val f = k.toDouble() / n
                out.add(GeoPoint(a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f))
            }
        }
        return out
    }

    // East along 50.000, then north along 30.020: a left turn.
    private fun leftTurnRoute(): List<GeoPoint> =
        route(50.000 to 30.000, 50.000 to 30.020, 50.020 to 30.020)

    @Test
    fun findsLeftTurnAndDestination() {
        val g = RouteGuidance(leftTurnRoute(), "Хрещатик")
        assertEquals(2, g.maneuvers.size)
        val turn = g.maneuvers[0]
        assertEquals(TurnDirection.LEFT, turn.direction)
        assertTrue("turn at ${turn.distanceFromStartM}", turn.distanceFromStartM in 1400.0..1460.0)
        assertEquals(TurnDirection.DESTINATION, g.maneuvers[1].direction)
        assertTrue("total ${g.totalDistanceM}", g.totalDistanceM in 3500.0..3800.0)
    }

    @Test
    fun detectsRightTurnAndStraightRoute() {
        // East, then south: a right turn.
        val g = RouteGuidance(
            route(50.010 to 30.000, 50.010 to 30.020, 49.995 to 30.020),
            "Дім"
        )
        assertEquals(2, g.maneuvers.size)
        assertEquals(TurnDirection.RIGHT, g.maneuvers[0].direction)

        val straight = RouteGuidance(route(50.000 to 30.000, 50.000 to 30.030), "Дім")
        assertEquals(1, straight.maneuvers.size)
        assertEquals(TurnDirection.DESTINATION, straight.maneuvers[0].direction)
        val res = straight.onPosition(GeoPoint(50.0, 30.01))
        assertEquals(TurnDirection.DESTINATION, res.state.direction)
        assertNull(res.cue)
    }

    @Test
    fun speaksTurnPhasesThenArrival() {
        val pts = leftTurnRoute()
        val g = RouteGuidance(pts, "Хрещатик")
        val cues = ArrayList<VoiceCue>()
        for (p in pts) {
            g.onPosition(p).cue?.let { cues.add(it) }
        }
        val texts = cues.map { it.text }
        assertTrue(texts.toString(), texts.any { it.startsWith("Через 3") && it.contains("поверніть ліворуч") })
        assertTrue(texts.toString(), texts.any { it.startsWith("Через 6") && it.contains("поверніть ліворуч") })
        assertTrue(texts.toString(), texts.any { it == "Поверніть ліворуч." })
        assertTrue(texts.toString(), texts.any { it.contains("ви прибудете до місця призначення") })
        assertTrue(texts.toString(), texts.any { it == "Ви прибули до місця призначення: Хрещатик." })
        assertEquals("duplicate cues", texts.size, texts.toSet().size)
        assertEquals("no off-route cue on the route", 0, cues.count { it.id == "offroute" })

        val last = g.onPosition(pts.last())
        assertTrue(last.state.arrived)
        assertEquals(RouteGuidance.ARRIVED_TITLE, last.state.title)
        assertNull(last.cue)
    }

    @Test
    fun warnsWhenOffRouteOnce() {
        val pts = leftTurnRoute()
        val g = RouteGuidance(pts, "Хрещатик")
        val onRoute = g.onPosition(pts[10]) // about 100 m from the start
        assertNull(onRoute.cue)
        assertTrue(!onRoute.state.offRoute)

        val off = GeoPoint(50.010, 30.000) // over 1 km north of the route
        val first = g.onPosition(off)
        assertNotNull(first.cue)
        assertTrue(first.cue!!.text.contains("відхилилися"))
        assertTrue(first.state.offRoute)
        assertNull(g.onPosition(off).cue)
    }

    @Test
    fun warnsAboutCameraAndTrafficLightOnRoute() {
        val pts = route(50.000 to 30.000, 50.000 to 30.030)
        val camera = Hazard(50.0, 30.010, HazardType.CAMERA, 50)
        val light = Hazard(50.0, 30.020, HazardType.TRAFFIC_LIGHT)
        val farAway = Hazard(50.010, 30.010, HazardType.CAMERA, 50)
        val g = RouteGuidance(pts, "Дім", listOf(camera, light, farAway))

        assertEquals(2, g.routeHazards.size)
        assertEquals(HazardType.CAMERA, g.routeHazards[0].type)
        assertTrue(g.routeHazards[0].distanceFromStartM in 700.0..730.0)
        assertEquals(HazardType.TRAFFIC_LIGHT, g.routeHazards[1].type)
        assertTrue(g.routeHazards[1].distanceFromStartM in 1420.0..1440.0)

        val cues = ArrayList<String>()
        for (p in pts) g.onPosition(p).cue?.let { cues.add(it.text) }
        val cameraCue = cues.firstOrNull { it.contains("камера") }
        assertNotNull(cues.toString(), cameraCue)
        assertTrue(cameraCue!!, cameraCue.startsWith("Через 3") && cameraCue.contains("50 кілометрів за годину"))
        val lightCue = cues.firstOrNull { it.contains("світлофор") }
        assertNotNull(cues.toString(), lightCue)
        assertTrue(lightCue!!, lightCue.startsWith("Через ") && lightCue.contains("метрів"))
        assertEquals("each hazard announced once", 1, cues.count { it.contains("камера") })
        assertEquals("each hazard announced once", 1, cues.count { it.contains("світлофор") })
    }

    @Test
    fun mergesNearbyLightsOfSameType() {
        val pts = route(50.000 to 30.000, 50.000 to 30.030)
        val a = Hazard(50.0, 30.0100, HazardType.TRAFFIC_LIGHT)
        val b = Hazard(50.0, 30.0103, HazardType.TRAFFIC_LIGHT) // about 20 m from a
        val c = Hazard(50.0, 30.0104, HazardType.CAMERA, 60) // a camera next to the lights
        val g = RouteGuidance(pts, "Дім", listOf(a, b, c))
        assertEquals(2, g.routeHazards.size)
        assertEquals(HazardType.TRAFFIC_LIGHT, g.routeHazards[0].type)
        assertEquals(HazardType.CAMERA, g.routeHazards[1].type)
    }

    @Test
    fun turnAndHazardCuesAreMergedInOneCue() {
        // A traffic light sits right at the corner.
        val pts = leftTurnRoute()
        val light = Hazard(50.0, 30.020, HazardType.TRAFFIC_LIGHT)
        val g = RouteGuidance(pts, "Хрещатик", listOf(light))
        assertEquals(1, g.routeHazards.size)
        val cues = ArrayList<String>()
        // Start feeding positions about 90 m before the corner.
        for (p in pts) {
            if (p.lon >= 30.020 - 0.0013) g.onPosition(p).cue?.let { cues.add(it.text) }
        }
        // The turn prompt and the light prompt are spoken together.
        assertTrue(cues.toString(), cues.any { it.contains("світлофор") && it.contains("ліворуч") })
    }

    @Test
    fun tracksRemainingDistanceAlongRoute() {
        val pts = leftTurnRoute()
        val g = RouteGuidance(pts, "Хрещатик")
        val start = g.onPosition(pts.first())
        assertTrue(start.state.remainingM in (g.totalDistanceM - 30.0)..(g.totalDistanceM + 1.0))
        val mid = g.onPosition(pts[pts.size / 2])
        assertTrue(mid.state.remainingM < start.state.remainingM)
        assertTrue(mid.state.remainingM > 500.0)
        val end = g.onPosition(pts.last())
        assertEquals(0.0, end.state.remainingM, 1e-9)
    }

    @Test
    fun routeBearingNearFollowsRouteDirection() {
        val g = RouteGuidance(leftTurnRoute(), "Хрещатик")
        val east = g.bearingNear(GeoPoint(50.000, 30.010))
        assertNotNull(east)
        assertTrue(east!! in 88f..92f)
        val north = g.bearingNear(GeoPoint(50.010, 30.020))
        assertNotNull(north)
        assertTrue(north!! < 2f || north > 358f)
    }

    @Test
    fun formatsDistancesInUkrainian() {
        assertEquals("340 метрів", RouteGuidance.speakDistance(343.0))
        assertEquals("1 кілометр", RouteGuidance.speakDistance(1000.0))
        assertEquals("2 кілометри", RouteGuidance.speakDistance(2000.0))
        assertEquals("5 кілометрів", RouteGuidance.speakDistance(5000.0))
        assertEquals("11 кілометрів", RouteGuidance.speakDistance(11000.0))
        assertEquals("1,2 кілометра", RouteGuidance.speakDistance(1200.0))
    }
}
