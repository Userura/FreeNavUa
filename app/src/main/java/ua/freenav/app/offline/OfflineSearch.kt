package ua.freenav.app.offline

import ua.freenav.app.ai.LocalAi
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.route.PlaceResult
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Offline address and place search over settlements and named streets from
 * places.fnuai, places of interest from pois.fnuap (both built by
 * tools/osm/build_offline_data.py) and exact house addresses from
 * addresses.fnuah (built by tools/osm/build_addresses.py).
 *
 * The local assistant [LocalAi] understands natural requests, fixes typos,
 * expands abbreviations and transliterates Latin input. Search scores places,
 * streets, houses and places of interest together and offers suggestions as
 * the user types.
 */
class OfflineSearch(
    private val places: List<Place>,
    private val streets: List<Street>,
    private val pois: List<Poi> = emptyList(),
    private val addresses: AddressIndex? = null
) {

    data class Place(val name: String, val lat: Double, val lon: Double, val rank: Int)
    data class Street(val name: String, val lat: Double, val lon: Double)
    data class Poi(val name: String, val lat: Double, val lon: Double, val category: Int)

    // Normalized names are computed once: a search scans every place, street and POI.
    private val placeNorms: List<String> = places.map { normalize(it.name) }
    private val streetNorms: List<String> = streets.map { normalize(it.name) }
    private val poiNorms: List<String> = pois.map { normalize(it.name) }

    /** Search results plus a short note from the local assistant. */
    data class Outcome(val results: List<PlaceResult>, val note: String = "")

    private data class Scored(
        val score: Double,
        val name: String,
        val lat: Double,
        val lon: Double,
        val kind: Int,
        val category: Int = -1,
        val fuzzy: String = ""
    )

    private data class Match(val score: Double, val fuzzy: String)

    fun search(query: String, limit: Int = 6): List<PlaceResult> = searchSmart(query, limit, null).results

    /**
     * Full search with the local assistant: house addresses first when the query
     * has a house number, then settlements, streets and places of interest.
     * [origin] lets "біля мене" / "поруч" requests sort results by distance.
     */
    fun searchSmart(query: String, limit: Int = 6, origin: GeoPoint? = null): Outcome {
        val analysis = LocalAi.analyze(query)
        val prepared = LocalAi.prepare(analysis.cleaned)
        val q = normalize(prepared)
        if (q.length < 2) return Outcome(emptyList())
        val variants = variantList(prepared)
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        val hits = ArrayList<Scored>(24)

        // 1. Exact house addresses ("Київ Хрещатик 22", "Шевченка 10 Львів").
        if (addresses != null) hits.addAll(searchAddresses(q, limit))

        // 2. Places of one category, for requests like "аптека", "поїхати поїсти", "бензин біля мене".
        val category = analysis.category
        val categoryOnly = category != null && LocalAi.removeCategoryWords(prepared).isBlank()
        if (category != null) {
            val rest = LocalAi.removeCategoryWords(prepared)
            val restNorm = normalize(rest)
            var placeHint: Place? = null
            var restVariants: List<String> = emptyList()
            if (restNorm.isNotEmpty()) {
                placeHint = places.indices.filter { i ->
                    val n = placeNorms[i]
                    n == restNorm || (restNorm.length >= 3 && n.startsWith(restNorm))
                }.map { places[it] }.minByOrNull { it.name.length }
                if (placeHint == null) restVariants = variantList(rest)
            }
            for (i in pois.indices) {
                val p = pois[i]
                if (p.category != category) continue
                val normName = poiNorms[i]
                var score: Double
                var fuzzy = ""
                if (placeHint != null) {
                    val d = OfflineGraph.haversine(placeHint.lat, placeHint.lon, p.lat, p.lon)
                    if (d > 40_000.0) continue
                    score = 500.0 - d / 1000.0
                } else if (restNorm.isNotEmpty()) {
                    val m = matchName(normName, restVariants, true)
                    if (m.score <= 0) continue
                    score = m.score + 60.0
                    fuzzy = if (m.fuzzy.isNotEmpty()) p.name else ""
                } else {
                    score = 500.0
                }
                // A place whose own name matches the request ("Аптека") goes first.
                val nameBonus = if (categoryOnly) matchName(normName, variants, false).score else 0.0
                hits.add(
                    Scored(
                        score + nameBonus + 20.0 - normName.length * 0.3,
                        p.name, p.lat, p.lon, KIND_POI, category, fuzzy
                    )
                )
            }
        }

        // 3-5. Settlements, streets and places by name. The first pass has no typo
        // tolerance: it is fast and finds almost every request. The fuzzy pass runs
        // only when nothing matched, so a search does not scan all places twice.
        val coreVariants = variants.map { AddressIndex.coreStreet(it) }.distinct()
        fun collectNames(allowFuzzy: Boolean) {
            if (categoryOnly) return
            for (i in places.indices) {
                val p = places[i]
                val m = matchName(placeNorms[i], variants, allowFuzzy)
                if (m.score <= 0) continue
                val bonus = when (p.rank) {
                    0 -> 70.0
                    1 -> 45.0
                    2 -> 20.0
                    else -> 5.0
                }
                hits.add(
                    Scored(
                        m.score + bonus - placeNorms[i].length * 0.3,
                        p.name, p.lat, p.lon, KIND_PLACE,
                        fuzzy = if (m.fuzzy.isNotEmpty()) p.name else ""
                    )
                )
            }
            for (i in streets.indices) {
                val st = streets[i]
                val m = matchStreet(streetNorms[i], variants, coreVariants, allowFuzzy)
                if (m.score <= 0) continue
                hits.add(
                    Scored(
                        m.score - 15.0 - streetNorms[i].length * 0.3,
                        st.name, st.lat, st.lon, KIND_STREET,
                        fuzzy = if (m.fuzzy.isNotEmpty()) st.name else ""
                    )
                )
            }
            if (category == null) {
                for (i in pois.indices) {
                    val p = pois[i]
                    var m = matchName(poiNorms[i], variants, allowFuzzy)
                    // A category word like "аптека" or "АЗС" finds all places of that kind.
                    if (m.score <= 0) {
                        val label = normalize(categoryName(p.category))
                        if (label.isNotEmpty() && (label.startsWith(q) || q.startsWith(label))) m = Match(300.0, "")
                    }
                    if (m.score <= 0) continue
                    hits.add(
                        Scored(
                            m.score + 20.0 - poiNorms[i].length * 0.3,
                            p.name, p.lat, p.lon, KIND_POI, p.category,
                            if (m.fuzzy.isNotEmpty()) p.name else ""
                        )
                    )
                }
            }
        }
        // A strong address or category hit already answers the request.
        if (hits.none { it.score >= 400.0 }) {
            collectNames(false)
            // The non-fuzzy pass returns either nothing or a strong match (score 400+).
            if (hits.none { it.score >= 400.0 }) collectNames(true)
        }

        if (hits.isEmpty()) return Outcome(emptyList())

        val nearOrigin = origin?.takeIf { analysis.nearMe }
        val sorted = if (nearOrigin != null) {
            hits.sortedWith(
                compareBy(
                    { it.kind != KIND_ADDRESS },
                    { OfflineGraph.haversine(nearOrigin.lat, nearOrigin.lon, it.lat, it.lon) }
                )
            )
        } else {
            hits.sortedByDescending { it.score }
        }

        val top = sorted.take(limit)
        val results = top.map { item ->
            val label = when (item.kind) {
                KIND_ADDRESS -> item.name
                KIND_STREET -> {
                    val settlement = nearestSettlement(item.lat, item.lon)?.name
                    if (settlement != null) "${item.name}, $settlement" else item.name
                }
                KIND_POI -> {
                    val settlement = nearestSettlement(item.lat, item.lon)?.name
                    val parts = ArrayList<String>(4)
                    parts.add(item.name)
                    if (settlement != null) parts.add(settlement)
                    categoryName(item.category).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
                    if (analysis.nearMe && origin != null) {
                        parts.add(formatDistance(OfflineGraph.haversine(origin.lat, origin.lon, item.lat, item.lon)))
                    }
                    parts.joinToString(", ")
                }
                else -> item.name
            }
            PlaceResult(label, item.lat, item.lon)
        }

        // A short note when the assistant corrected a typo; otherwise the intent note.
        val fuzzyHit = top.firstOrNull { it.kind != KIND_ADDRESS && it.fuzzy.isNotEmpty() }
        val strongHit = top.any { it.kind != KIND_ADDRESS && it.fuzzy.isEmpty() && it.score >= 400.0 }
        val note = if (fuzzyHit != null && !strongHit && fuzzyHit.fuzzy != prepared) {
            "ШІ виправив запит: «$prepared» → «${fuzzyHit.fuzzy}»"
        } else {
            analysis.note
        }
        return Outcome(results, note)
    }

    /** Autocomplete suggestions: streets/addresses in a typed city or matching names. */
    fun suggest(query: String, limit: Int = 7, origin: GeoPoint? = null): Outcome {
        val analysis = LocalAi.analyze(query)
        val prepared = LocalAi.prepare(analysis.cleaned)
        val q = normalize(prepared)
        if (q.length < 2) return Outcome(emptyList())
        val addr = suggestAddresses(prepared, q, limit)
        if (addr.isNotEmpty()) return Outcome(addr, analysis.note)
        return searchSmart(query, limit, origin)
    }

    /** House numbers of the visible map area for labels on the map. */
    fun addressesInBounds(latMin: Double, lonMin: Double, latMax: Double, lonMax: Double, maxPoints: Int = 350): List<AddressIndex.MapAddress> =
        addresses?.addressesInBounds(latMin, lonMin, latMax, lonMax, maxPoints) ?: emptyList()

    // ---- Address search ----

    private val houseRe = Regex("^\\d+[а-яa-z]?([/\\-]\\d+[а-яa-z]?)?$")
    private val housePrefixRe = Regex("^\\d+[а-яa-z]?([/\\-]\\d*[а-яa-z]?)?$")

    private fun searchAddresses(q: String, limit: Int): List<Scored> {
        val index = addresses ?: return emptyList()
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        if (tokens.size < 2) return emptyList()
        // The house number may stand at the end ("Київ Хрещатик 22") or before the city ("Шевченка 10 Львів").
        val houseIdx = tokens.indexOfLast { houseRe.matches(it) }
        if (houseIdx < 0) return emptyList()
        val houseToken = tokens[houseIdx]
        val body = tokens.filterIndexed { i, _ -> i != houseIdx }
        val settlement = matchSettlement(body)
        val restTokens = body.filterIndexed { i, _ -> settlement == null || i !in settlement.second }
        if (restTokens.isEmpty()) return emptyList()
        val streetQ = restTokens.joinToString(" ")
        val coreQ = coreAddressStreet(streetQ)
        if (coreQ.isEmpty()) return emptyList()
        val variantCores = variantList(streetQ).map { coreAddressStreet(it) }.distinct()
        val streetVariants = (listOf(coreQ) + variantCores).distinct()

        val streetMatches = ArrayList<Pair<Int, Double>>()
        for (i in index.streetCores.indices) {
            val m = matchName(index.streetCores[i], streetVariants, false)
            if (m.score > 0) streetMatches.add(i to m.score)
        }
        // Typo tolerance only when the street name is written with a mistake.
        if (streetMatches.isEmpty()) {
            for (i in index.streetCores.indices) {
                val m = matchName(index.streetCores[i], streetVariants, true)
                if (m.score > 0) streetMatches.add(i to m.score)
            }
        }
        streetMatches.sortByDescending { it.second }

        val sid = settlement?.first
        val out = ArrayList<Scored>(limit)
        for ((st, sc) in streetMatches.take(8)) {
            var groupRank = 0
            for (gi in index.groupsForStreet(st)) {
                val gsid = index.groupSettlementId(gi)
                if (sid != null && gsid != sid) continue
                val remaining = limit - out.size
                if (remaining <= 0) return out
                val houses = index.findHousesInGroup(gi, houseToken, remaining, prefixMode = true)
                for (h in houses) {
                    out.add(
                        Scored(
                            // An exact house address ranks above the city and street names.
                            sc + 150.0 - groupRank * 5.0,
                            addressLabel(index, st, gsid, h.house),
                            h.lat, h.lon, KIND_ADDRESS
                        )
                    )
                }
                groupRank++
                if (out.size >= limit) return out
            }
            if (out.isNotEmpty()) break
        }
        return out
    }

    private fun suggestAddresses(prepared: String, q: String, limit: Int): List<PlaceResult> {
        val index = addresses ?: return emptyList()
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        if (tokens.size < 2) return emptyList()
        val houseIdx = tokens.indexOfLast { housePrefixRe.matches(it) }
        val houseLike = houseIdx >= 0
        val last = if (houseLike) tokens[houseIdx] else ""
        val body = if (houseLike) tokens.filterIndexed { i, _ -> i != houseIdx } else tokens
        val settlement = matchSettlement(body) ?: return emptyList()
        val sid = settlement.first
        val restTokens = body.filterIndexed { i, _ -> i !in settlement.second }
        if (restTokens.isEmpty()) return emptyList()
        val streetQ = restTokens.joinToString(" ")
        val coreQ = coreAddressStreet(streetQ)
        if (coreQ.isEmpty()) return emptyList()
        val streetVariants = variantList(streetQ).map { coreAddressStreet(it) }.distinct().let { (listOf(coreQ) + it).distinct() }

        val scored = ArrayList<Pair<Int, Double>>()
        for (st in index.streetsInSettlement(sid)) {
            val m = matchName(index.streetCores[st], streetVariants)
            if (m.score > 0) scored.add(st to m.score)
        }
        scored.sortByDescending { it.second }
        if (scored.isEmpty()) return emptyList()

        val out = ArrayList<PlaceResult>(limit)
        if (houseLike) {
            for ((st, _) in scored.take(10)) {
                val houses = index.findHouses(st, sid, last, limit - out.size, prefixMode = true)
                for (h in houses) {
                    out.add(PlaceResult(addressLabel(index, st, sid, h.house), h.lat, h.lon))
                    if (out.size >= limit) return out
                }
            }
        } else {
            val settlementName = index.settlements[sid].name
            for ((st, _) in scored.take(limit)) {
                val h = index.firstHouse(st, sid) ?: continue
                val streetName = index.streetNames[st]
                val label = if (streetName.equals(settlementName, ignoreCase = true)) {
                    streetName
                } else {
                    "$streetName, $settlementName"
                }
                out.add(PlaceResult(label, h.lat, h.lon))
            }
        }
        return out
    }

    /** Finds a settlement name inside query tokens (longest match, exact before prefix). */
    private fun matchSettlement(tokens: List<String>): Pair<Int, IntRange>? {
        val index = addresses ?: return null
        var best: Pair<Int, IntRange>? = null
        var bestExact = false
        var bestLen = 0
        val maxLen = minOf(3, tokens.size)
        for (len in 1..maxLen) {
            for (start in 0..(tokens.size - len)) {
                val joined = tokens.subList(start, start + len).joinToString(" ")
                if (joined.length < 3) continue
                val range = start until (start + len)
                val exact = index.settlementId(joined)
                if (exact >= 0) {
                    if (len > bestLen || (len == bestLen && !bestExact)) {
                        best = exact to range
                        bestExact = true
                        bestLen = len
                    }
                    continue
                }
                val pref = index.settlementsWithPrefix(joined, 8)
                if (pref.isNotEmpty() && len >= bestLen && !(len == bestLen && bestExact)) {
                    val pick = pref.minByOrNull { index.settlements[it].norm.length } ?: continue
                    best = pick to range
                    bestExact = false
                    bestLen = len
                }
            }
        }
        return best
    }

    private fun addressLabel(index: AddressIndex, streetId: Int, settlementId: Int, house: String): String {
        val streetName = index.streetNames[streetId]
        val settlementName = index.settlements[settlementId].name
        return if (streetName.equals(settlementName, ignoreCase = true)) {
            "$streetName, $house"
        } else {
            "$streetName, $house, $settlementName"
        }
    }

    private fun coreAddressStreet(norm: String): String {
        val words = norm.split(' ').filter { it.isNotEmpty() && it !in ADDRESS_STREET_TYPES }
        return if (words.isEmpty()) norm else words.joinToString(" ")
    }

    // ---- Matching ----

    private fun variantList(prepared: String): List<String> {
        val n = normalize(prepared)
        return LocalAi.queryVariants(n).distinct()
    }

    private fun matchStreet(
        name: String,
        variants: List<String>,
        coreVariants: List<String>,
        fuzzy: Boolean
    ): Match {
        val coreName = AddressIndex.coreStreet(name)
        val full = matchName(name, variants, fuzzy)
        val core = matchName(coreName, coreVariants, fuzzy)
        return if (core.score > full.score) core else full
    }

    private fun matchName(name: String, variants: List<String>, fuzzy: Boolean = true): Match {
        var best = Match(0.0, "")
        for (q in variants) {
            val m = baseMatch(name, q, fuzzy)
            if (m.score > best.score) best = m
            if (best.score >= 1000.0) break
        }
        return best
    }

    private fun baseMatch(name: String, q: String, fuzzy: Boolean = true): Match {
        if (q.isEmpty()) return Match(0.0, "")
        if (name == q) return Match(1000.0, "")
        if (name.startsWith(q)) return Match(800.0, "")
        val words = name.split(' ').filter { it.isNotEmpty() }
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        if (words.any { it.startsWith(q) && q.length >= 2 }) return Match(650.0, "")
        if (q.length >= 3 && name.contains(q)) return Match(450.0, "")
        if (tokens.size > 1 && tokens.all { t -> words.any { it.startsWith(t) && t.length >= 2 } }) {
            return Match(400.0, "")
        }
        if (!fuzzy) return Match(0.0, "")
        // Typo-tolerant match: one wrong letter for words of 4+ letters, two for 9+.
        var worst = 0
        for (t in tokens) {
            if (t.length < 3) {
                worst = 99
                break
            }
            var d = Int.MAX_VALUE
            for (w in words) {
                if (w.startsWith(t)) {
                    d = 0
                    break
                }
                val limit = if (t.length >= 9) 2 else if (t.length >= 4) 1 else 0
                if (limit > 0 && kotlin.math.abs(w.length - t.length) <= limit) {
                    val e = LocalAi.editDistance(t, w, limit)
                    // editDistance returns max + 1 when the limit is exceeded.
                    if (e <= limit && e < d) d = e
                }
            }
            if (d == Int.MAX_VALUE) {
                worst = 99
                break
            }
            if (d > worst) worst = d
        }
        if (worst in 1..2) return Match(330.0 - worst * 70.0, name)
        return Match(0.0, "")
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

    private fun formatDistance(meters: Double): String {
        if (meters < 1000.0) return "${meters.roundToInt()} м"
        return String.format(Locale.US, "%.1f км", meters / 1000.0).replace('.', ',')
    }

    companion object {
        private const val MAGIC = "FNUAI01\u0000"
        private const val POI_MAGIC = "FNUAP01\u0000"
        private const val KIND_PLACE = 0
        private const val KIND_STREET = 1
        private const val KIND_POI = 2
        private const val KIND_ADDRESS = 3
        private val ADDRESS_STREET_TYPES = setOf(
            "вулиця", "вул", "проспект", "просп", "бульвар", "бул", "провулок", "пров",
            "набережна", "наб", "площа", "пл", "шосе", "дорога", "узвіз", "узвоз",
            "алея", "мікрорайон", "мкрн", "пр", "проїзд", "провул"
        )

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

        fun load(
            stream: InputStream,
            pois: List<Poi> = emptyList(),
            addresses: AddressIndex? = null
        ): OfflineSearch {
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
                return OfflineSearch(places, streets, pois, addresses)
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
                .replace('ґ', 'г')
                .replace(Regex("[\\p{P}\\p{S}]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }
}
