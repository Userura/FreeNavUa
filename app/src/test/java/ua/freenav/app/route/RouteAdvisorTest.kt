package ua.freenav.app.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteAdvisorTest {

    private fun option(index: Int, meters: Double, seconds: Double) =
        RouteOption(index, meters, seconds, emptyList())

    @Test
    fun formatsDurationAndDistance() {
        assertEquals("1 хв", RouteAdvisor.formatDuration(20.0))
        assertEquals("24 хв", RouteAdvisor.formatDuration(24 * 60.0))
        assertEquals("1 год 5 хв", RouteAdvisor.formatDuration(65 * 60.0))
        assertEquals("2 год", RouteAdvisor.formatDuration(120 * 60.0))
        assertEquals("950 м", RouteAdvisor.formatDistance(950.0))
        assertEquals("12.3 км", RouteAdvisor.formatDistance(12_300.0))
    }

    @Test
    fun comparesFastestAndShortest() {
        val options = listOf(option(0, 12_000.0, 20 * 60.0), option(1, 10_000.0, 23 * 60.0))
        val fastest = RouteAdvisor.advise(options, 0)
        assertNotNull(fastest)
        assertTrue(fastest!!.text.contains("Найшвидший"))
        assertTrue(fastest.text.contains("2.0 км"))
        assertTrue(fastest.text.contains("3 хв"))

        val shortest = RouteAdvisor.advise(options, 1)
        assertNotNull(shortest)
        assertTrue(shortest!!.text.contains("Найкоротший"))
        assertTrue(shortest.text.contains("швидший на 3 хв"))
    }

    @Test
    fun singleRouteGivesSimpleText() {
        val advice = RouteAdvisor.advise(listOf(option(0, 5_000.0, 600.0)), 0)
        assertNotNull(advice)
        assertTrue(advice!!.text.contains("10 хв"))
        assertTrue(advice.text.contains("5.0 км"))
    }

    @Test
    fun emptyListGivesNoAdvice() {
        assertEquals(null, RouteAdvisor.advise(emptyList(), 0))
    }
}
