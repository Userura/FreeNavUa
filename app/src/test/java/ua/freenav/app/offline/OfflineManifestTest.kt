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
