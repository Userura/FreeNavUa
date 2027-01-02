package ua.freenav.app.offline

import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Offline index of exact house addresses (addresses.fnuah), built by
 * tools/osm/build_addresses.py from OpenStreetMap data for all of Ukraine.
 *
 * The file is kept in memory as one compact little-endian buffer:
 *   street table (sorted by normalized name),
 *   settlement table (sorted by normalized name, with coordinates),
 *   groups (street + settlement -> range of records),
 *   fixed 20-byte records (coordinates and house number).
 * Lookups use binary search over sorted tables, so memory stays small.
 */
class AddressIndex private constructor(
    private val buf: ByteBuffer,
    val streetNames: List<String>,
    val streetNorms: List<String>,
    val streetCores: List<String>,
    val settlements: List<Settlement>,
    private val groupStreet: IntArray,
    private val groupSettlement: IntArray,
    private val groupStart: IntArray,
    private val groupCount: IntArray,
    private val groupsBySettlement: Map<Int, IntArray>,
    private val recordsOffset: Int
) {
    data class Settlement(val name: String, val norm: String, val lat: Double, val lon: Double)
    data class House(val lat: Double, val lon: Double, val house: String)
    data class MapAddress(val lat: Double, val lon: Double, val house: String)

    fun houseAt(record: Int): House {
        val off = recordsOffset + record * RECORD_BYTES
        return House(
            buf.getFloat(off).toDouble(),
            buf.getFloat(off + 4).toDouble(),
            houseAtOffset(off + 8)
        )
    }

    private fun houseAtOffset(off: Int): String {
        val bytes = ByteArray(HOUSE_FIELD)
        var n = 0
        for (i in 0 until HOUSE_FIELD) {
            val b = buf.get(off + i)
            if (b.toInt() == 0) break
            bytes[n++] = b
        }
        return String(bytes, 0, n, Charsets.UTF_8)
    }

    /** Index of an exact settlement name, or -1. */
    fun settlementId(norm: String): Int {
        var lo = 0
        var hi = settlements.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = settlements[mid].norm.compareTo(norm)
            if (c < 0) lo = mid + 1 else if (c > 0) hi = mid - 1 else return mid
        }
        return -1
    }

    /**
     * Settlements whose normalized name starts with [norm], sorted by name.
     * A short prefix is limited so the list stays small.
     */
    fun settlementsWithPrefix(norm: String, limit: Int = 20): List<Int> {
        if (norm.isEmpty()) return emptyList()
        var lo = 0
        var hi = settlements.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (settlements[mid].norm < norm) lo = mid + 1 else hi = mid
        }
        val out = ArrayList<Int>()
        var i = lo
        while (i < settlements.size && out.size < limit) {
            if (!settlements[i].norm.startsWith(norm)) break
            out.add(i)
            i++
        }
        return out
    }

    /** Settlements near a point (for viewport queries); [marginDeg] expands the box. */
    fun settlementsInBox(latMin: Double, lonMin: Double, latMax: Double, lonMax: Double, marginDeg: Double = 0.05): List<Int> {
        val out = ArrayList<Int>()
        for (i in settlements.indices) {
            val s = settlements[i]
            if (s.lat < latMin - marginDeg || s.lat > latMax + marginDeg) continue
            if (s.lon < lonMin - marginDeg * 1.3 || s.lon > lonMax + marginDeg * 1.3) continue
            out.add(i)
        }
        return out
    }

    fun groupsForStreet(streetId: Int): IntRange {
        var lo = 0
        var hi = groupStreet.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (groupStreet[mid] < streetId) lo = mid + 1 else hi = mid
        }
        var end = lo
        while (end < groupStreet.size && groupStreet[end] == streetId) end++
        return lo until end
    }

    fun groupsForSettlement(settlementId: Int): IntArray = groupsBySettlement[settlementId] ?: EMPTY

    /** Distinct street ids that have at least one address in the settlement. */
    fun streetsInSettlement(settlementId: Int): IntArray {
        val groups = groupsForSettlement(settlementId)
        val out = IntArray(groups.size)
        for (i in groups.indices) out[i] = groupStreet[groups[i]]
        return out
    }

    fun groupSettlementId(groupIndex: Int): Int = groupSettlement[groupIndex]

    /** First address of a street in a settlement, or null. */
    fun firstHouse(streetId: Int, settlementId: Int): House? {
        for (gi in groupsForStreet(streetId)) {
            if (groupSettlement[gi] != settlementId) continue
            if (groupCount[gi] == 0) continue
            return houseAt(groupStart[gi])
        }
        return null
    }

    /**
     * Addresses of one street (optionally in one settlement) whose house number
     * equals [houseQuery] or, with [prefixMode], starts with it. Exact hits come first.
     */
    fun findHouses(
        streetId: Int,
        settlementId: Int?,
        houseQuery: String,
        limit: Int,
        prefixMode: Boolean
    ): List<House> {
        if (limit <= 0) return emptyList()
        val hq = houseQuery.lowercase(Locale.ROOT).replace(" ", "")
        if (hq.isEmpty()) return emptyList()
        val exact = ArrayList<House>()
        val prefix = ArrayList<House>()
        // One building often has several points (entrances); show each house number once.
        val seen = HashSet<String>()
        for (gi in groupsForStreet(streetId)) {
            if (settlementId != null && groupSettlement[gi] != settlementId) continue
            val start = groupStart[gi]
            val end = start + groupCount[gi]
            for (rec in start until end) {
                val off = recordsOffset + rec * RECORD_BYTES
                val house = houseAtOffset(off + 8)
                val norm = house.lowercase(Locale.ROOT).replace(" ", "")
                if (norm == hq) {
                    if (seen.add(norm)) {
                        exact.add(House(buf.getFloat(off).toDouble(), buf.getFloat(off + 4).toDouble(), house))
                        if (exact.size >= limit) return exact
                    }
                } else if (prefixMode && norm.startsWith(hq) && prefix.size < limit && seen.add(norm)) {
                    prefix.add(House(buf.getFloat(off).toDouble(), buf.getFloat(off + 4).toDouble(), house))
                }
            }
            if (exact.isNotEmpty() && !prefixMode) break
        }
        val out = ArrayList<House>(limit)
        out.addAll(exact)
        for (h in prefix) {
            if (out.size >= limit) break
            out.add(h)
        }
        return out
    }

    /** Matching houses of one (street, settlement) group. */
    fun findHousesInGroup(
        groupIndex: Int,
        houseQuery: String,
        limit: Int,
        prefixMode: Boolean
    ): List<House> {
        if (limit <= 0) return emptyList()
        val hq = houseQuery.lowercase(Locale.ROOT).replace(" ", "")
        if (hq.isEmpty()) return emptyList()
        val exact = ArrayList<House>()
        val prefix = ArrayList<House>()
        val seen = HashSet<String>()
        val start = groupStart[groupIndex]
        val end = start + groupCount[groupIndex]
        for (rec in start until end) {
            val off = recordsOffset + rec * RECORD_BYTES
            val house = houseAtOffset(off + 8)
            val norm = house.lowercase(Locale.ROOT).replace(" ", "")
            if (norm == hq) {
                if (seen.add(norm)) {
                    exact.add(House(buf.getFloat(off).toDouble(), buf.getFloat(off + 4).toDouble(), house))
                    if (exact.size >= limit) return exact
                }
            } else if (prefixMode && norm.startsWith(hq) && prefix.size < limit && seen.add(norm)) {
                prefix.add(House(buf.getFloat(off).toDouble(), buf.getFloat(off + 4).toDouble(), house))
            }
        }
        val out = ArrayList<House>(limit)
        out.addAll(exact)
        for (h in prefix) {
            if (out.size >= limit) break
            out.add(h)
        }
        return out
    }

    /**
     * Nearest house address to a point within [radiusM] meters, or null.
     * Used for the "house ahead" hint during navigation.
     */
    fun nearestAddress(lat: Double, lon: Double, radiusM: Double): String? {
        val dLat = radiusM / 111_320.0
        val dLon = dLat / kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        var best: String? = null
        var bestD = radiusM
        for (sid in settlementsInBox(lat - dLat, lon - dLon, lat + dLat, lon + dLon)) {
            for (gi in groupsForSettlement(sid)) {
                val start = groupStart[gi]
                val end = start + groupCount[gi]
                for (rec in start until end) {
                    val off = recordsOffset + rec * RECORD_BYTES
                    val hLat = buf.getFloat(off).toDouble()
                    val hLon = buf.getFloat(off + 4).toDouble()
                    if (kotlin.math.abs(hLat - lat) > dLat || kotlin.math.abs(hLon - lon) > dLon) continue
                    val dy = (hLat - lat) * 111_320.0
                    val dx = (hLon - lon) * 111_320.0 * kotlin.math.cos(Math.toRadians(lat))
                    val d = kotlin.math.hypot(dx, dy)
                    if (d >= bestD) continue
                    bestD = d
                    val house = houseAtOffset(off + 8)
                    val street = streetNames[groupStreet[gi]]
                    val town = settlements[sid].name
                    best = if (street.equals(town, ignoreCase = true)) {
                        "$town, $house"
                    } else {
                        "$street, $house, $town"
                    }
                }
            }
        }
        return best
    }

    /**
     * House-number points inside a map viewport (for labels on the map).
     * The viewport is split into screen cells and each cell keeps one address,
     * so labels are spread over the whole visible map instead of one street.
     */
    fun addressesInBounds(
        latMin: Double,
        lonMin: Double,
        latMax: Double,
        lonMax: Double,
        maxPoints: Int = 800
    ): List<MapAddress> {
        val out = ArrayList<MapAddress>()
        if (maxPoints <= 0) return out
        val rows = 32
        val cols = 20
        val dLat = (latMax - latMin) / rows
        val dLon = (lonMax - lonMin) / cols
        if (dLat <= 0.0 || dLon <= 0.0) return out
        val used = HashSet<Int>()
        for (sid in settlementsInBox(latMin, lonMin, latMax, lonMax)) {
            for (gi in groupsForSettlement(sid)) {
                val start = groupStart[gi]
                val end = start + groupCount[gi]
                for (rec in start until end) {
                    val off = recordsOffset + rec * RECORD_BYTES
                    val lat = buf.getFloat(off).toDouble()
                    if (lat < latMin || lat > latMax) continue
                    val lon = buf.getFloat(off + 4).toDouble()
                    if (lon < lonMin || lon > lonMax) continue
                    val row = ((lat - latMin) / dLat).toInt().coerceIn(0, rows - 1)
                    val col = ((lon - lonMin) / dLon).toInt().coerceIn(0, cols - 1)
                    if (!used.add(row * cols + col)) continue
                    out.add(MapAddress(lat, lon, houseAtOffset(off + 8)))
                    if (out.size >= maxPoints) return out
                }
            }
        }
        return out
    }

    companion object {
        private const val MAGIC = "FNUAH01\u0000"
        private const val HOUSE_FIELD = 12
        private const val RECORD_BYTES = 20
        private val STREET_TYPES = setOf(
            "вулиця", "вул", "проспект", "просп", "бульвар", "бул", "провулок", "пров",
            "набережна", "наб", "площа", "пл", "шосе", "дорога", "узвіз", "узвоз",
            "алея", "мікрорайон", "мкрн", "пр", "проїзд", "провул"
        )
        private val EMPTY = IntArray(0)

        /** Street name without its type word: "вулиця Хрещатик" -> "хрещатик". */
        fun coreStreet(norm: String): String {
            val words = norm.split(' ').filter { it.isNotEmpty() && it !in STREET_TYPES }
            return if (words.isEmpty()) norm else words.joinToString(" ")
        }

        /**
         * Maps the index file into memory instead of reading it into the heap:
         * the 28 MB file then takes no Java heap, which routing needs.
         */
        fun load(file: java.io.File): AddressIndex {
            val raf = java.io.RandomAccessFile(file, "r")
            try {
                val mapped = raf.channel.map(
                    java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, raf.length()
                )
                return load(mapped.order(ByteOrder.LITTLE_ENDIAN))
            } finally {
                raf.close()
            }
        }

        fun load(stream: InputStream): AddressIndex {
            val bytes = BufferedInputStream(stream).use { it.readBytes() }
            return load(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
        }

        private data class RawRec(val lat: Float, val lon: Float, val house: ByteArray)
        private data class RawSettlement(val lat: Float, val lon: Float, val name: String)
        private data class GroupKey(val streetNorm: String, val settlementNorm: String)

        /**
         * Loads several regional address files as one index. Street and settlement
         * names are merged by normalized name, so groups on a region border join.
         */
        fun loadAll(files: List<java.io.File>): AddressIndex? {
            if (files.isEmpty()) return null
            if (files.size == 1) return load(files[0])
            val streets = HashMap<String, String>()
            val settlements = HashMap<String, RawSettlement>()
            val groups = LinkedHashMap<GroupKey, ArrayList<RawRec>>()
            for (file in files) {
                val bb = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(8)
                bb.get(magic)
                if (String(magic, Charsets.ISO_8859_1) != MAGIC) {
                    throw IllegalStateException("Пошкоджений файл адрес")
                }
                fun readString(): String {
                    val len = bb.short.toInt() and 0xFFFF
                    val b = ByteArray(len)
                    bb.get(b)
                    return String(b, Charsets.UTF_8)
                }
                val streetCount = bb.int
                val localStreets = ArrayList<String>(streetCount)
                for (i in 0 until streetCount) {
                    val name = readString()
                    localStreets.add(name)
                    val norm = OfflineSearch.normalize(name)
                    if (!streets.containsKey(norm)) streets[norm] = name
                }
                val settlementCount = bb.int
                val localSettlements = ArrayList<String>(settlementCount)
                for (i in 0 until settlementCount) {
                    val lat = bb.float
                    val lon = bb.float
                    val name = readString()
                    localSettlements.add(name)
                    val norm = OfflineSearch.normalize(name)
                    if (!settlements.containsKey(norm)) {
                        settlements[norm] = RawSettlement(lat, lon, name)
                    }
                }
                val localGroupCount = bb.int
                val gStreet = IntArray(localGroupCount)
                val gSettlement = IntArray(localGroupCount)
                val gStart = IntArray(localGroupCount)
                val gCount = IntArray(localGroupCount)
                for (i in 0 until localGroupCount) {
                    gStreet[i] = bb.int
                    gSettlement[i] = bb.int
                    gStart[i] = bb.int
                    gCount[i] = bb.int
                }
                bb.int // record count
                val recordsOffset = bb.position()
                for (i in 0 until localGroupCount) {
                    val key = GroupKey(
                        OfflineSearch.normalize(localStreets[gStreet[i]]),
                        OfflineSearch.normalize(localSettlements[gSettlement[i]])
                    )
                    val list = groups.getOrPut(key) { ArrayList(gCount[i]) }
                    val start = gStart[i]
                    val end = start + gCount[i]
                    for (rec in start until end) {
                        val off = recordsOffset + rec * RECORD_BYTES
                        val lat = bb.getFloat(off)
                        val lon = bb.getFloat(off + 4)
                        val house = ByteArray(HOUSE_FIELD)
                        for (b in 0 until HOUSE_FIELD) {
                            val v = bb.get(off + 8 + b).toInt() and 0xFF
                            if (v != 0) house[b] = v.toByte()
                        }
                        list.add(RawRec(lat, lon, house))
                    }
                }
            }
            val streetNorms = streets.keys.sorted()
            val settlementNorms = settlements.keys.sorted()
            val streetId = HashMap<String, Int>(streetNorms.size)
            for (i in streetNorms.indices) streetId[streetNorms[i]] = i
            val settlementId = HashMap<String, Int>(settlementNorms.size)
            for (i in settlementNorms.indices) settlementId[settlementNorms[i]] = i
            val mergedGroups = groups.entries.map { (key, recs) ->
                Triple(streetId[key.streetNorm] ?: 0, settlementId[key.settlementNorm] ?: 0, recs)
            }.sortedWith(compareBy<Triple<Int, Int, ArrayList<RawRec>>> { it.first }.thenByDescending { it.third.size })
            val totalRecords = mergedGroups.sumOf { it.third.size }

            val out = java.io.ByteArrayOutputStream()
            fun putInt(v: Int) {
                out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
                out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF)
            }
            fun putShort(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
            fun putFloat(v: Float) = putInt(java.lang.Float.floatToRawIntBits(v))
            fun putString(s: String) {
                val b = s.toByteArray(Charsets.UTF_8)
                putShort(b.size)
                out.write(b)
            }
            out.write(MAGIC.toByteArray(Charsets.ISO_8859_1))
            putInt(streetNorms.size)
            for (norm in streetNorms) putString(streets[norm]!!)
            putInt(settlementNorms.size)
            for (norm in settlementNorms) {
                val s = settlements[norm]!!
                putFloat(s.lat)
                putFloat(s.lon)
                putString(s.name)
            }
            putInt(mergedGroups.size)
            var start = 0
            for ((si, sei, recs) in mergedGroups) {
                putInt(si); putInt(sei); putInt(start); putInt(recs.size)
                start += recs.size
            }
            putInt(totalRecords)
            for ((_, _, recs) in mergedGroups) {
                for (r in recs) {
                    putFloat(r.lat)
                    putFloat(r.lon)
                    out.write(r.house)
                }
            }
            return load(ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN))
        }

        private fun load(buf: ByteBuffer): AddressIndex {
            val magic = ByteArray(8)
            buf.get(magic)
            if (String(magic, Charsets.ISO_8859_1) != MAGIC) {
                throw IllegalStateException("Пошкоджений файл адрес")
            }
            fun readString(): String {
                val len = buf.short.toInt() and 0xFFFF
                val b = ByteArray(len)
                buf.get(b)
                return String(b, Charsets.UTF_8)
            }
            val streetCount = buf.int
            val streetNames = ArrayList<String>(streetCount)
            val streetNorms = ArrayList<String>(streetCount)
            val streetCores = ArrayList<String>(streetCount)
            for (i in 0 until streetCount) {
                val name = readString()
                streetNames.add(name)
                val norm = OfflineSearch.normalize(name)
                streetNorms.add(norm)
                streetCores.add(coreStreet(norm))
            }
            val settlementCount = buf.int
            val settlements = ArrayList<Settlement>(settlementCount)
            for (i in 0 until settlementCount) {
                val lat = buf.float.toDouble()
                val lon = buf.float.toDouble()
                val name = readString()
                settlements.add(Settlement(name, OfflineSearch.normalize(name), lat, lon))
            }
            val groupCountTotal = buf.int
            val groupStreet = IntArray(groupCountTotal)
            val groupSettlement = IntArray(groupCountTotal)
            val groupStart = IntArray(groupCountTotal)
            val groupCount = IntArray(groupCountTotal)
            val bySettlement = HashMap<Int, ArrayList<Int>>()
            for (i in 0 until groupCountTotal) {
                val st = buf.int
                val se = buf.int
                groupStreet[i] = st
                groupSettlement[i] = se
                groupStart[i] = buf.int
                groupCount[i] = buf.int
                bySettlement.getOrPut(se) { ArrayList(8) }.add(i)
            }
            val bySettlementArrays = HashMap<Int, IntArray>(bySettlement.size)
            for ((k, v) in bySettlement) {
                val arr = IntArray(v.size)
                for (i in v.indices) arr[i] = v[i]
                bySettlementArrays[k] = arr
            }
            buf.int // record count, records follow
            val recordsOffset = buf.position()
            return AddressIndex(
                buf, streetNames, streetNorms, streetCores, settlements,
                groupStreet, groupSettlement, groupStart, groupCount,
                bySettlementArrays, recordsOffset
            )
        }
    }
}
