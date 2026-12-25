package ua.freenav.app.offline

import ua.freenav.app.route.PlaceResult
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Offline address search over settlements and named streets from
 * assets/offline/places.fnuai (built by tools/osm/build_offline_data.py).
 */
class OfflineSearch(
    private val places: List<Place>,
    private val streets: List<Street>
) {

    data class Place(val name: String, val lat: Double, val lon: Double, val rank: Int)
    data class Street(val name: String, val lat: Double, val lon: Double)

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
            scored.add(Scored(score + bonus - name.length * 0.3, p.name, p.lat, p.lon, false))
        }
        for (s in streets) {
            val name = normalize(s.name)
            val score = baseScore(name, q, tokens)
            if (score <= 0) continue
            scored.add(Scored(score - 15.0 - name.length * 0.3, s.name, s.lat, s.lon, true))
        }
        if (scored.isEmpty()) return emptyList()
        scored.sortByDescending { it.score }
        val top = scored.take(limit)
        return top.map { item ->
            val label = if (item.isStreet) {
                val settlement = nearestSettlement(item.lat, item.lon)?.name
                if (settlement != null) "${item.name}, $settlement" else item.name
            } else {
                item.name
            }
            PlaceResult(label, item.lat, item.lon)
        }
    }

    private data class Scored(
        val score: Double,
        val name: String,
        val lat: Double,
        val lon: Double,
        val isStreet: Boolean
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

        fun load(stream: InputStream): OfflineSearch {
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
                return OfflineSearch(places, streets)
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
