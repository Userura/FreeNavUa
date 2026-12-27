package ua.freenav.app.alerts

import android.content.Context
import ua.freenav.app.location.GeoPoint
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sqrt

/** One district (raion) with its borders and name aliases (raion, hromadas). */
class RaionInfo(
    val name: String,
    val oblast: String,
    val bbox: DoubleArray,
    val rings: List<DoubleArray>,
    val aliases: List<String>
)

/**
 * Districts of Ukraine from assets/alerts/districts.fnuad
 * (built by tools/osm/build_alert_districts.py from OpenStreetMap).
 */
class DistrictIndex(val raions: List<RaionInfo>) {

    /**
     * Finds the district that contains the point. Border points belong to any
     * of the neighbouring districts, which is fine for alert checks.
     */
    fun find(lat: Double, lon: Double): RaionInfo? {
        for (r in raions) {
            val b = r.bbox
            if (lon < b[0] || lon > b[2] || lat < b[1] || lat > b[3]) continue
            if (inside(lon, lat, r.rings)) return r
        }
        return null
    }

    /** Districts crossed by a route, in route order, sampled about every 3 km. */
    fun alongRoute(points: List<GeoPoint>): List<RaionInfo> {
        if (points.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, RaionInfo>()
        fun add(p: GeoPoint) {
            val r = find(p.lat, p.lon) ?: return
            out.putIfAbsent(r.oblast + "|" + r.name, r)
        }
        add(points.first())
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val d = haversine(a.lat, a.lon, b.lat, b.lon)
            val steps = maxOf(1, (d / 3000.0).toInt())
            for (s in 1..steps) {
                val f = s.toDouble() / steps
                add(GeoPoint(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f))
            }
        }
        return out.values.toList()
    }

    companion object {
        private const val MAGIC = "FNUAD01\u0000"

        fun load(context: Context): DistrictIndex =
            context.assets.open("alerts/districts.fnuad").use { load(it) }

        fun load(stream: InputStream): DistrictIndex {
            val bb = ByteBuffer.wrap(stream.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(8)
            bb.get(magic)
            if (String(magic, Charsets.ISO_8859_1) != MAGIC) {
                throw IllegalStateException("Пошкоджений файл районів")
            }
            val count = bb.int
            val out = ArrayList<RaionInfo>(count)
            for (i in 0 until count) {
                val bbox = doubleArrayOf(bb.int * 1e-7, bb.int * 1e-7, bb.int * 1e-7, bb.int * 1e-7)
                val oblast = readUtf(bb)
                val name = readUtf(bb)
                val aliasCount = bb.short.toInt() and 0xFFFF
                val aliases = List(aliasCount) { readUtf(bb) }
                val ringCount = bb.short.toInt() and 0xFFFF
                val rings = List(ringCount) {
                    val pointCount = bb.int
                    val arr = DoubleArray(pointCount * 2)
                    for (p in 0 until pointCount) {
                        arr[p * 2] = bb.int * 1e-7
                        arr[p * 2 + 1] = bb.int * 1e-7
                    }
                    arr
                }
                out.add(RaionInfo(name, oblast, bbox, rings, aliases))
            }
            return DistrictIndex(out)
        }

        private fun readUtf(bb: ByteBuffer): String {
            val len = bb.short.toInt() and 0xFFFF
            val bytes = ByteArray(len)
            bb.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        private fun inside(lon: Double, lat: Double, rings: List<DoubleArray>): Boolean {
            var crossings = 0
            for (ring in rings) {
                val n = ring.size / 2
                if (n < 3) continue
                var j = n - 1
                for (i in 0 until n) {
                    val xi = ring[i * 2]
                    val yi = ring[i * 2 + 1]
                    val xj = ring[j * 2]
                    val yj = ring[j * 2 + 1]
                    if ((yi > lat) != (yj > lat)) {
                        val x = (xj - xi) * (lat - yi) / (yj - yi) + xi
                        if (lon < x) crossings++
                    }
                    j = i
                }
            }
            return crossings % 2 == 1
        }

        private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6371000.0
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lon2 - lon1)
            val a = kotlin.math.sin(dp / 2) * kotlin.math.sin(dp / 2) +
                cos(p1) * cos(p2) * kotlin.math.sin(dl / 2) * kotlin.math.sin(dl / 2)
            return 2 * r * kotlin.math.asin(sqrt(a))
        }
    }
}

/** Matches alerts.in.ua area names with the districts crossed by the route. */
object AlertMatcher {
    private val ENDINGS = listOf(
        "ський", "ська", "ське", "цький", "цька", "цьке", "зький", "зька", "зьке",
        "ого", "ої", "ий", "ій", "а", "я", "е", "у", "ю"
    )
    private val PREFIX_RE = Regex("^(м\\.|смт|с\\.|село|селище|місто)\\s*")
    private val RAION_RE = Regex("\\s+район$")
    private val HROMADA_RE = Regex("\\s+(міська|сільська|селищна)\\s+громада$")
    private val APOSTROPHES = Regex("[’'`]")

    fun stem(raw: String): String {
        var s = APOSTROPHES.replace(raw.lowercase(), "").trim()
        s = PREFIX_RE.replace(s, "")
        s = RAION_RE.replace(s, "")
        s = HROMADA_RE.replace(s, "")
        s = s.trim()
        for (e in ENDINGS) {
            if (s.endsWith(e) && s.length - e.length >= 4) {
                s = s.dropLast(e.length)
                break
            }
        }
        for (suffix in listOf("ськ", "цьк", "зьк")) {
            if (s.endsWith(suffix)) {
                s = s.dropLast(suffix.length)
                break
            }
        }
        return s.trim()
    }

    private fun normalizeRegion(raw: String): String {
        var s = APOSTROPHES.replace(raw.lowercase(), "").trim()
        s = PREFIX_RE.replace(s, "")
        s = s.removeSuffix(" область").trim()
        return s
    }

    private fun matches(areaStem: String, alias: String): Boolean {
        if (areaStem.isEmpty() || alias.isEmpty()) return false
        if (areaStem == alias) return true
        if (alias.length >= 5 && areaStem.startsWith(alias)) return true
        if (areaStem.length >= 5 && alias.startsWith(areaStem)) return true
        return false
    }

    /** Districts with an alert now, with the most severe level of each. */
    fun alertedRaions(raions: List<RaionInfo>, alerts: List<SitrepAlert>): List<Pair<RaionInfo, AlertLevel>> {
        val out = ArrayList<Pair<RaionInfo, AlertLevel>>()
        for (r in raions) {
            val oblast = normalizeRegion(r.oblast)
            var worst: AlertLevel? = null
            for (a in alerts) {
                if (normalizeRegion(a.oblast) != oblast) continue
                if (!a.wholeOblast) {
                    val st = stem(a.area)
                    if (r.aliases.none { matches(st, it) }) continue
                }
                if (worst == null || a.level.ordinal > worst.ordinal) worst = a.level
            }
            if (worst != null) out.add(r to worst)
        }
        return out
    }

    fun match(raions: List<RaionInfo>, alerts: List<SitrepAlert>): List<RouteAlertItem> {
        return alertedRaions(raions, alerts)
            .map { RouteAlertItem(it.first.name.removeSuffix(" район"), it.first.oblast, it.second) }
            .sortedWith(
                compareByDescending<RouteAlertItem> { it.level.ordinal }
                    .thenBy { it.oblast }
                    .thenBy { it.raion }
            )
    }
}
