package ua.freenav.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Elm327Test {

    @Test
    fun parsesSpeedWithAndWithoutSpacesAndHeaders() {
        assertEquals(50, Elm327.parseSpeed("41 0D 32\r\r>"))
        assertEquals(50, Elm327.parseSpeed("410D32\r>"))
        assertEquals(0, Elm327.parseSpeed("7E8 04 41 0D 00\r>"))
        assertNull(Elm327.parseSpeed("NO DATA\r>"))
    }

    @Test
    fun parsesRpmFromTwoBytes() {
        assertEquals(1800, Elm327.parseRpm("41 0C 1C 20\r>")) // (0x1C20 = 7200) / 4
        assertEquals(0, Elm327.parseRpm("410C0000\r>"))
        assertNull(Elm327.parseRpm("41 0C 1C\r>"))
    }

    @Test
    fun parsesCoolantWithOffset() {
        assertEquals(90, Elm327.parseCoolantC("41 05 82\r>")) // 130 - 40
        assertNull(Elm327.parseCoolantC("7F 01 12\r>"))
    }

    @Test
    fun ignoresErrorLinesInsideMixedReplies() {
        assertEquals(50, Elm327.parseSpeed("SEARCHING...\rNO DATA\r41 0D 32\r>"))
    }
}
