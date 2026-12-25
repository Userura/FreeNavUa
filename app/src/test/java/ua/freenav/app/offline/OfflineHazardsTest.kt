package ua.freenav.app.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import ua.freenav.app.navigation.HazardType
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OfflineHazardsTest {

    @Test
    fun loadsHazardsFromBinary() {
        val bb = ByteBuffer.allocate(8 + 4 + 12 * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("FNUAO01\u0000".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(2)
        // Traffic light in Kyiv.
        bb.putInt(Math.round(50.45 * 1e7).toInt())
        bb.putInt(Math.round(30.52 * 1e7).toInt())
        bb.put(0)
        bb.put(0)
        bb.putShort(0)
        // Camera near Lviv with a 90 km/h limit.
        bb.putInt(Math.round(49.84 * 1e7).toInt())
        bb.putInt(Math.round(24.03 * 1e7).toInt())
        bb.put(1)
        bb.put(90)
        bb.putShort(0)

        val list = OfflineHazards.load(bb.array().inputStream())
        assertEquals(2, list.size)
        assertEquals(HazardType.TRAFFIC_LIGHT, list[0].type)
        assertEquals(50.45, list[0].lat, 1e-6)
        assertEquals(30.52, list[0].lon, 1e-6)
        assertEquals(0, list[0].speedKmh)
        assertEquals(HazardType.CAMERA, list[1].type)
        assertEquals(90, list[1].speedKmh)
        assertEquals(49.84, list[1].lat, 1e-6)
    }

    @Test
    fun rejectsBrokenFile() {
        var failed = false
        try {
            OfflineHazards.load(ByteArray(16).inputStream())
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("broken file must be rejected", failed)
    }

    @Test
    fun realHazardsPackHasLightsAndCameras() {
        val dir = System.getenv("FREENAV_REAL_DATA")
        assumeTrue("FREENAV_REAL_DATA not set", dir != null)
        val file = File(dir!!, "hazards.fnuao")
        assumeTrue(file.exists())
        val list = file.inputStream().use { OfflineHazards.load(it) }
        val lights = list.count { it.type == HazardType.TRAFFIC_LIGHT }
        val cameras = list.count { it.type == HazardType.CAMERA }
        assertTrue("lights $lights", lights > 5000)
        assertTrue("cameras $cameras", cameras > 300)
        assertTrue("points must be inside Ukraine", list.all { it.lat in 44.0..52.6 && it.lon in 22.0..40.4 })
    }
}
