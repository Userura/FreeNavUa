package ua.freenav.app.offline

import ua.freenav.app.route.PlaceResult
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Offline address and place search over settlements and named streets from
 * places.fnuai and places of interest from pois.fnuap (both built by
 * tools/osm/build_offline_data.py).
 */
class OfflineSearch(
    private val places: List<Place>,
    private val streets: List<Street>,
    private val pois: List<Poi> = emptyList()
) {

    data class Place(val name: String, val lat: Double, val lon: Double, val rank: Int)
    data class Street(val name: String, val lat: Double, val lon: Double)
    data class Poi(val name: String, val lat: Double, val lon: Double, val category: Int)

    fun search(query: String, limit: Int = 6): List<PlaceResult> {
        val q = normalize(query)
        if (q.length < 2) return emptyList()
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        val scored = ArrayList<Scored>(16)

        for (p in places) {
            val name = normalize(p.name)
            val score = baseScore(name, q, tokens)
            if (score <= 0) continue
            val bonus = when (p.rank) {
                0 -> 70.0
                1 -> 45.0
                2 -> 20.0
                else -> 5.0
            }
            scored.add(Scored(score + bonus - name.length * 0.3, p.name, p.lat, p.lon, KIND_PLACE))
        }
        for (s in streets) {
            val name = normalize(s.name)
            val score = baseScore(name, q, tokens)
            if (score <= 0) continue
            scored.add(Scored(score - 15.0 - name.length * 0.3, s.name, s.lat, s.lon, KIND_STREET))
        }
        for (p in pois) {
            val name = normalize(p.name)
            var score = baseScore(name, q, tokens)
            // A category word like "аптека" or "АЗС" finds all places of that kind.
            if (score <= 0) {
                val label = normalize(categoryName(p.category))
                if (label.isNotEmpty() && (label.startsWith(q) || q.startsWith(label))) score = 300.0
            }
            if (score <= 0) continue
            scored.add(Scored(score + 20.0 - name.length * 0.3, p.name, p.lat, p.lon, KIND_POI, p.category))
        }
        if (scored.isEmpty()) return emptyList()
        scored.sortByDescending { it.score }
        val top = scored.take(limit)
        return top.map { item ->
            val label = when (item.kind) {
                KIND_STREET -> {
                    val settlement = nearestSettlement(item.lat, item.lon)?.name
                    if (settlement != null) "${item.name}, $settlement" else item.name
                }
                KIND_POI -> {
                    val settlement = nearestSettlement(item.lat, item.lon)?.name
                    val parts = ArrayList<String>(3)
                    parts.add(item.name)
                    if (settlement != null) parts.add(settlement)
                    categoryName(item.category).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
                    parts.joinToString(", ")
                }
                else -> item.name
            }
            PlaceResult(label, item.lat, item.lon)
        }
    }

    private data class Scored(
        val score: Double,
        val name: String,
        val lat: Double,
        val lon: Double,
        val kind: Int,
        val category: Int = -1
    )

    private fun baseScore(name: String, q: String, tokens: List<String>): Double {
        if (name == q) return 1000.0
        if (name.startsWith(q)) return 800.0
        val words = name.split(' ')
        if (words.any { it.startsWith(q) && it.length >= 2 }) return 650.0
        if (name.contains(q)) return 450.0
        if (tokens.size > 1 && tokens.all { t -> words.any { it.startsWith(t) } }) return 400.0
        return 0.0
    }

    private fun nearestSettlement(lat: Double, lon: Double): Place? {
        var best: Place? = null
        var bestD = Double.MAX_VALUE
        for (p in places) {
            if (p.rank > 2) continue
            val d = OfflineGraph.haversine(lat, lon, p.lat, p.lon)
            if (d < bestD) {
                bestD = d
                best = p
            }
        }
        return if (bestD <= 50_000) best else null
    }

    companion object {
        private const val MAGIC = "FNUAI01\u0000"
        private const val POI_MAGIC = "FNUAP01\u0000"
        private const val KIND_PLACE = 0
        private const val KIND_STREET = 1
        private const val KIND_POI = 2

        /** Category labels in the same order as POI_* indexes in tools/osm/build_offline_data.py. */
        val POI_CATEGORIES = listOf(
            "магазин", "аптека", "АЗС", "лікарня", "кафе", "банк", "пошта", "парковка",
            "готель", "транспорт", "автосервіс", "освіта", "спорт", "культура", "ринок"
        )

        fun categoryName(category: Int): String = POI_CATEGORIES.getOrNull(category).orEmpty()

        /** Loads named places of interest from pois.fnuap. */
        fun loadPois(stream: InputStream): List<Poi> {
            DataInputStream(BufferedInputStream(stream)).use { input ->
                val magic = ByteArray(8)
                input.readFully(magic)
                if (String(magic, Charsets.ISO_8859_1) != POI_MAGIC) {
                    throw IllegalStateException("Пошкоджений файл закладів")
                }
                val count = readIntLE(input)
                val out = ArrayList<Poi>(count)
                for (i in 0 until count) {
                    val lat = readFloatLE(input).toDouble()
                    val lon = readFloatLE(input).toDouble()
                    val category = input.readUnsignedByte()
                    val len = readShortLE(input)
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    out.add(Poi(String(bytes, Charsets.UTF_8), lat, lon, category))
                }
                return out
            }
        }

        fun load(stream: InputStream, pois: List<Poi> = emptyList()): OfflineSearch {
            DataInputStream(BufferedInputStream(stream)).use { input ->
                val magic = ByteArray(8)
                input.readFully(magic)
                if (String(magic, Charsets.ISO_8859_1) != MAGIC) {
                    throw IllegalStateException("Пошкоджений файл пошуку")
                }
                val placeCount = readIntLE(input)
                val places = ArrayList<Place>(placeCount)
                fun readName(len: Int): String {
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    return String(bytes, Charsets.UTF_8)
                }
                for (i in 0 until placeCount) {
                    val lat = readFloatLE(input).toDouble()
                    val lon = readFloatLE(input).toDouble()
                    val rank = input.readUnsignedByte()
                    val len = readShortLE(input)
                    places.add(Place(readName(len), lat, lon, rank))
                }
                val streetCount = readIntLE(input)
                val streets = ArrayList<Street>(streetCount)
                for (i in 0 until streetCount) {
                    val lat = readFloatLE(input).toDouble()
                    val lon = readFloatLE(input).toDouble()
                    val len = readShortLE(input)
                    streets.add(Street(readName(len), lat, lon))
                }
                return OfflineSearch(places, streets, pois)
            }
        }

        private fun readIntLE(input: DataInputStream): Int = Integer.reverseBytes(input.readInt())
        private fun readShortLE(input: DataInputStream): Int {
            val lo = input.readUnsignedByte()
            val hi = input.readUnsignedByte()
            return lo or (hi shl 8)
        }
        private fun readFloatLE(input: DataInputStream): Float = Float.fromBits(readIntLE(input))

        fun normalize(text: String): String {
            return text.lowercase(Locale.ROOT)
                .replace('’', ' ').replace('ʼ', ' ').replace('\'', ' ')
                .replace('`', ' ')
                .replace('ё', 'е')
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }
}
