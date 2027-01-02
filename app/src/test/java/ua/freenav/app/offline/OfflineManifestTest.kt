package ua.freenav.app.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OfflineManifestTest {

    private val sha = "a".repeat(64)

    private fun manifestJson(app: Boolean = false): String = buildString {
        append("{\"version\":4,\"files\":[")
        append("{\"id\":\"map\",\"name\":\"Карта України\",\"description\":\"Плитки\",\"file\":\"ukraine.pmtiles\",\"size\":163538809,\"sha256\":\"$sha\"},")
        append("{\"id\":\"roads\",\"name\":\"Дороги\",\"description\":\"Граф\",\"file\":\"roads.fnuag\",\"size\":320177820,\"sha256\":\"$sha\"}")
        append("]")
        if (app) append(",\"app\":{\"versionCode\":15,\"versionName\":\"0.12.0\",\"file\":\"FreeNavUa.apk\",\"size\":20000000,\"sha256\":\"$sha\"}")
        append("}")
    }

    @Test
    fun parsesFilesAndOptionalAppUpdate() {
        val m = OfflineManifest.parse(manifestJson(app = false))
        assertEquals(4, m.version)
        assertEquals(2, m.files.size)
        assertEquals("map", m.files[0].id)
        assertEquals("ukraine.pmtiles", m.files[0].fileName)
        assertEquals(163538809L, m.files[0].sizeBytes)
        assertEquals("Карта України", m.files[0].name)
        assertNull(m.app)

        val withApp = OfflineManifest.parse(manifestJson(app = true))
        assertEquals(15, withApp.app?.versionCode)
        assertEquals("FreeNavUa.apk", withApp.app?.fileName)
        assertEquals("0.12.0", withApp.app?.versionName)
    }

    @Test
    fun acceptsManifestFromJsonEscapeAndSpaces() {
        val text = "  { \"version\" : 1 , \"files\" : [ { \"id\" : \"places\" , \"name\" : \"Пошук \\\"Україна\\\"\" , " +
            "\"file\" : \"places.fnuai\" , \"size\" : 12139498 , \"sha256\" : \"${sha.uppercase()}\" } ] }  "
        val m = OfflineManifest.parse(text)
        assertEquals("Пошук \"Україна\"", m.files[0].name)
        assertEquals("", m.files[0].description)
    }

    @Test
    fun rejectsBadManifests() {
        val bad = listOf(
            "not json",
            "{\"files\":[]}",
            "{\"files\":[{\"id\":\"map\",\"name\":\"x\",\"file\":\"../evil\",\"size\":1,\"sha256\":\"$sha\"}]}",
            "{\"files\":[{\"id\":\"map\",\"name\":\"x\",\"file\":\"a.pmtiles\",\"size\":0,\"sha256\":\"$sha\"}]}",
            "{\"files\":[{\"id\":\"map\",\"name\":\"x\",\"file\":\"a.pmtiles\",\"size\":5,\"sha256\":\"abc\"}]}",
            "{\"files\":[{\"id\":\"map\",\"name\":\"x\",\"file\":\"a.pmtiles\",\"size\":5}]}"
        )
        for (text in bad) {
            try {
                OfflineManifest.parse(text)
                fail("must reject: $text")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun parsesRegionalManifest() {
        val text = "{\"version\":7,\"files\":[{\"id\":\"map\",\"name\":\"Карта України\",\"file\":\"ukraine.pmtiles\",\"size\":10,\"sha256\":\"$sha\"}]," +
            "\"regions\":[{\"id\":\"kyiv\",\"name\":\"місто Київ\",\"latMin\":50.2,\"latMax\":50.6,\"lonMin\":30.2,\"lonMax\":30.8," +
            "\"files\":[{\"id\":\"kyiv.map\",\"name\":\"Карта України\",\"file\":\"kyiv.pmtiles\",\"size\":20,\"sha256\":\"$sha\"}," +
            "{\"id\":\"kyiv.roads\",\"name\":\"Дороги для маршрутів\",\"file\":\"kyiv.fnuag\",\"size\":30,\"sha256\":\"$sha\"}]}]}"
        val m = OfflineManifest.parse(text)
        assertEquals(7, m.version)
        assertEquals(1, m.files.size)
        assertEquals(1, m.regions.size)
        val r = m.regions[0]
        assertEquals("kyiv", r.id)
        assertEquals("місто Київ", r.name)
        assertEquals(2, r.files.size)
        assertEquals("kyiv.pmtiles", r.files[0].fileName)
        assertTrue(r.boundsContain(50.45, 30.52))
        assertTrue(!r.boundsContain(49.84, 24.03))
        assertEquals(50.4, r.centerLat, 1e-9)
        assertEquals(30.5, r.centerLon, 1e-9)
    }

    @Test
    fun rejectsBadRegionManifests() {
        val bad = listOf(
            "{\"regions\":[{\"id\":\"a\",\"name\":\"A\",\"latMin\":50,\"latMax\":49,\"lonMin\":30,\"lonMax\":31," +
                "\"files\":[{\"id\":\"a.map\",\"name\":\"x\",\"file\":\"a.pmtiles\",\"size\":1,\"sha256\":\"$sha\"}]}]}",
            "{\"files\":[{\"id\":\"map\",\"name\":\"x\",\"file\":\"a.pmtiles\",\"size\":1,\"sha256\":\"$sha\"}]," +
                "\"regions\":[{\"id\":\"a\",\"name\":\"A\",\"latMin\":50,\"latMax\":51,\"lonMin\":30,\"lonMax\":31," +
                "\"files\":[{\"id\":\"map\",\"name\":\"x\",\"file\":\"a.pmtiles\",\"size\":1,\"sha256\":\"$sha\"}]}]}"
        )
        for (text in bad) {
            try {
                OfflineManifest.parse(text)
                fail("must reject: $text")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun sha256MatchesKnownValue() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashes.sha256("abc")
        )
        val f = java.io.File.createTempFile("hash", ".tmp")
        try {
            f.writeText("abc")
            assertEquals(Hashes.sha256("abc"), Hashes.sha256(f))
            assertTrue(Hashes.sha256(f).length == 64)
        } finally {
            f.delete()
        }
    }
}
