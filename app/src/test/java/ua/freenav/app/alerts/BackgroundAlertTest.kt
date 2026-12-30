package ua.freenav.app.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundAlertTest {

    private val air = RouteAlertItem("Вишгородський", "Київська область", AlertLevel.AIR)
    private val missile = air.copy(level = AlertLevel.MISSILE)

    @Test
    fun notifiesWhenAlertIsNew() {
        assertTrue(AlertNotify.shouldNotify(air, ""))
    }

    @Test
    fun doesNotRepeatTheSameAlert() {
        assertFalse(AlertNotify.shouldNotify(air, AlertNotify.key(air)))
    }

    @Test
    fun notifiesWhenLevelChanges() {
        assertTrue(AlertNotify.shouldNotify(missile, AlertNotify.key(air)))
        assertNotEquals(AlertNotify.key(air), AlertNotify.key(missile))
    }

    @Test
    fun notifiesAgainForAnotherDistrict() {
        val other = air.copy(raion = "Бучанський")
        assertTrue(AlertNotify.shouldNotify(other, AlertNotify.key(air)))
    }

    @Test
    fun noAlertGivesNoNotification() {
        assertFalse(AlertNotify.shouldNotify(null, AlertNotify.key(air)))
        assertEquals("", AlertNotify.key(null))
    }

    @Test
    fun oldPositionIsNotFresh() {
        assertFalse(AlertNotify.isFresh(AlertNotify.MAX_FIX_AGE_MS + 1))
        assertFalse(AlertNotify.isFresh(24 * 60 * 60_000L))
    }

    @Test
    fun freshPositionIsAccepted() {
        assertTrue(AlertNotify.isFresh(0L))
        assertTrue(AlertNotify.isFresh(AlertNotify.MAX_FIX_AGE_MS))
        assertTrue(AlertNotify.isFresh(-500L))
    }

    @Test
    fun titleAndText() {
        assertEquals("Повітряна тривога", AlertNotify.title(AlertLevel.AIR))
        assertEquals("Ракетна небезпека", AlertNotify.title(AlertLevel.MISSILE))
        assertEquals("Ваш район: Вишгородський, Київська область.", AlertNotify.text(air))
    }
}
