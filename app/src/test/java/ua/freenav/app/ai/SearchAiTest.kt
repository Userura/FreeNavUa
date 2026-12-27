package ua.freenav.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.offline.AddressIndex
import ua.freenav.app.offline.OfflineSearch
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SearchAiTest {

    private data class Addr(val street: Int, val settlement: Int, val house: String, val lat: Double, val lon: Double)

    private fun tempFile(name: String): File = File.createTempFile(name, ".tmp").also { it.deleteOnExit() }

    /** Writes addresses.fnuah with the same binary layout as tools/osm/build_addresses.py. */
    private fun writeAddresses(
        file: File,
        streets: List<String>,
        settlements: List<Pair<String, Pair<Double, Double>>>,
        groups: List<IntArray>,
        records: List<Addr>
    ) {
        val out = ByteArrayOutputStream()
        fun u32(v: Int) { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }
        fun str(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(b.size.toShort()).array())
            out.write(b)
        }
        out.write("FNUAH01\u0000".toByteArray(Charsets.ISO_8859_1))
        u32(streets.size)
        streets.forEach { str(it) }
        u32(settlements.size)
        settlements.forEach { (name, coords) ->
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(coords.first.toFloat()).putFloat(coords.second.toFloat()).array())
            str(name)
        }
        u32(groups.size)
        groups.forEach { g ->
            u32(g[0]); u32(g[1]); u32(g[2]); u32(g[3])
        }
        u32(records.size)
        records.forEach { r ->
            out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putFloat(r.lat.toFloat()).putFloat(r.lon.toFloat()).array())
            val hb = r.house.toByteArray(Charsets.UTF_8)
            val fixed = ByteArray(12)
            System.arraycopy(hb, 0, fixed, 0, minOf(hb.size, 12))
            out.write(fixed)
        }
        file.outputStream().use { it.write(out.toByteArray()) }
    }

    private fun writeSearch(file: File, places: List<Triple<String, Pair<Double, Double>, Int>>) {
        val bb = ByteBuffer.allocate(1 shl 12).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("FNUAI01\u0000".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(places.size)
        for ((name, coords, rank) in places) {
            val nb = name.toByteArray(Charsets.UTF_8)
            bb.putFloat(coords.first.toFloat())
            bb.putFloat(coords.second.toFloat())
            bb.put(rank.toByte())
            bb.putShort(nb.size.toShort())
            bb.put(nb)
        }
        bb.putInt(0)
        file.outputStream().use { it.write(bb.array(), 0, bb.position()) }
    }

    private fun writePois(file: File, pois: List<Triple<String, Pair<Double, Double>, Int>>) {
        val bb = ByteBuffer.allocate(1 shl 12).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("FNUAP01\u0000".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(pois.size)
        for ((name, coords, cat) in pois) {
            val nb = name.toByteArray(Charsets.UTF_8)
            bb.putFloat(coords.first.toFloat())
            bb.putFloat(coords.second.toFloat())
            bb.put(cat.toByte())
            bb.putShort(nb.size.toShort())
            bb.put(nb)
        }
        file.outputStream().use { it.write(bb.array(), 0, bb.position()) }
    }

    private fun searchWithAddresses(): OfflineSearch {
        val sf = tempFile("ai-search")
        writeSearch(
            sf,
            listOf(
                Triple("Київ", 50.45 to 30.52, 0),
                Triple("Львів", 49.84 to 24.03, 0)
            )
        )
        val pf = tempFile("ai-pois")
        writePois(pf, listOf(Triple("Аптека Добрі ліки", 50.4510 to 30.5230, 1)))
        val af = tempFile("ai-addresses")
        writeAddresses(
            af,
            streets = listOf("вулиця Хрещатик", "вулиця Шевченка"),
            settlements = listOf("Київ" to (50.45 to 30.52), "Львів" to (49.84 to 24.03)),
            groups = listOf(
                intArrayOf(0, 0, 0, 2),
                intArrayOf(1, 1, 2, 1)
            ),
            records = listOf(
                Addr(0, 0, "22", 50.4471, 30.5222),
                Addr(0, 0, "22а", 50.4475, 30.5225),
                Addr(1, 1, "10", 49.8419, 24.0315)
            )
        )
        val addresses = af.inputStream().use { AddressIndex.load(it) }
        val pois = pf.inputStream().use { OfflineSearch.loadPois(it) }
        return sf.inputStream().use { OfflineSearch.load(it, pois, addresses) }
    }

    @Test
    fun assistantUnderstandsRequests() {
        val near = LocalAi.analyze("Знайди аптеку поруч")
        assertEquals(LocalAi.Intent.NEARBY, near.intent)
        assertEquals(1, near.category)
        assertTrue(near.nearMe)
        assertTrue(near.note.contains("аптека"))

        val nav = LocalAi.analyze("як доїхати до Львова")
        assertEquals(LocalAi.Intent.NAVIGATE, nav.intent)
        assertTrue(nav.cleaned.contains("львова"))

        val plain = LocalAi.analyze("Шевченка 10")
        assertEquals(LocalAi.Intent.SEARCH, plain.intent)
        assertEquals("шевченка 10", plain.cleaned)
    }

    @Test
    fun assistantTransliteratesAndFixesTypos() {
        assertEquals("київ", LocalAi.prepare("Kyiv"))
        assertEquals("хрещатик", LocalAi.prepare("Khreshchatyk"))
        assertEquals("Київ", LocalAi.prepare("Київ"))
        assertEquals(0, LocalAi.editDistance("хрещатик", "хрещатик"))
        assertEquals(1, LocalAi.editDistance("хрешатик", "хрещатик"))
        assertTrue(LocalAi.queryVariants("Києва").contains("Київ"))
    }

    @Test
    fun exactHouseAddressesAreFound() {
        val search = searchWithAddresses()
        val kyiv = search.searchSmart("Київ Хрещатик 22", 6)
        assertTrue(kyiv.results.isNotEmpty())
        assertEquals("вулиця Хрещатик, 22, Київ", kyiv.results[0].name)

        val lviv = search.searchSmart("Шевченка 10 Львів", 6)
        assertTrue(lviv.results.isNotEmpty())
        assertEquals("вулиця Шевченка, 10, Львів", lviv.results[0].name)
    }

    @Test
    fun suggestionsShowStreetsAndHouseNumbers() {
        val search = searchWithAddresses()
        val street = search.suggest("Київ Хрещатик", 7)
        assertTrue(street.results.any { it.name.contains("вулиця Хрещатик") })

        val houses = search.suggest("Київ Хрещатик 2", 7)
        val names = houses.results.map { it.name }
        assertTrue(names.any { it.contains(", 22,") })
        assertTrue(names.any { it.contains(", 22а,") })
    }

    @Test
    fun nearbyCategoryUsesPosition() {
        val search = searchWithAddresses()
        val found = search.searchSmart("знайди аптеку поруч", 6, GeoPoint(50.45, 30.52))
        assertTrue(found.results.isNotEmpty())
        assertTrue(found.results[0].name.contains("Аптека Добрі ліки"))
        assertTrue(found.note.contains("поруч"))

        // A pure category request puts a place named like the request first.
        val byCategory = search.searchSmart("аптека", 6)
        assertTrue(byCategory.results.isNotEmpty())
        assertTrue(byCategory.results[0].name.startsWith("Аптека"))
    }

    @Test
    fun mapAddressesReturnedForViewport() {
        val search = searchWithAddresses()
        val inside = search.addressesInBounds(50.44, 30.51, 50.45, 30.53, 50)
        assertEquals(2, inside.size)
        assertTrue(inside.any { it.house == "22" })
        assertTrue(search.addressesInBounds(50.50, 30.60, 50.52, 30.62, 50).isEmpty())
    }
}
