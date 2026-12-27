package ua.freenav.app.alerts

import ua.freenav.app.location.GeoPoint
import ua.freenav.app.offline.NodeCost
import ua.freenav.app.offline.OfflineGraph
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Safe route: the router pays a penalty for roads inside districts that are
 * under an alert now, so it goes around them when a reasonable detour exists.
 * The districts of the start and the destination are never penalized, because
 * the trip cannot avoid them.
 */
object SafeRoute {
    const val PENALTY_AIR = 4f
    const val PENALTY_MISSILE = 10f
    /** Only alert districts this close to the normal route are used in the detour search. */
    const val CORRIDOR_KM = 50.0

    /**
     * Builds the road cost for OfflineRouter: 1 = normal road,
     * [PENALTY_AIR] / [PENALTY_MISSILE] = inside a district with an alert.
     * With [corridor] only districts near those route points are taken into account.
     * Returns null when no road node is inside an alert district.
     *
     * The districts are marked on a 1 km grid, so the cost takes only a small
     * array (about 0.2-2 MB) and not a full array per road node.
     */
    fun penalties(
        graph: OfflineGraph,
        index: DistrictIndex,
        alerts: List<SitrepAlert>,
        origin: GeoPoint? = null,
        destination: GeoPoint? = null,
        corridor: List<GeoPoint>? = null
    ): NodeCost? {
        val skip = ArrayList<RaionInfo>()
        for (p in listOfNotNull(origin, destination)) {
            index.find(p.lat, p.lon)?.let { if (skip.none { s -> s === it }) skip.add(it) }
        }
        val path = corridor?.let { sample(it, MAX_CORRIDOR_POINTS) }
        val hit = AlertMatcher.alertedRaions(index.raions, alerts).filter { (r, _) ->
            skip.none { it === r } && (path == null || nearBox(r.bbox, path))
        }
        if (hit.isEmpty()) return null

        var row0 = Int.MAX_VALUE
        var row1 = Int.MIN_VALUE
        var col0 = Int.MAX_VALUE
        var col1 = Int.MIN_VALUE
        for ((raion, _) in hit) {
            val b = raion.bbox
            row0 = minOf(row0, rowOf(b[1]).coerceIn(0, GRID_ROWS - 1))
            row1 = maxOf(row1, rowOf(b[3]).coerceIn(0, GRID_ROWS - 1))
            col0 = minOf(col0, colOf(b[0]).coerceIn(0, GRID_COLS - 1))
            col1 = maxOf(col1, colOf(b[2]).coerceIn(0, GRID_COLS - 1))
        }
        val rows = row1 - row0 + 1
        val cols = col1 - col0 + 1
        val cells = ByteArray(rows * cols)
        var anyCell = false
        for ((raion, level) in hit) {
            val v = (if (level == AlertLevel.MISSILE) 2 else 1).toByte()
            if (rasterize(raion, v, cells, row0, col0, rows, cols)) anyCell = true
        }
        if (!anyCell) return null

        // At least one road node must be reached, otherwise there is nothing to avoid.
        var reached = false
        for ((raion, _) in hit) {
            val b = raion.bbox
            graph.forEachNodeInBox(b[1], b[0], b[3], b[2]) { node ->
                if (reached) return@forEachNodeInBox
                val r = rowOf(graph.lat(node)) - row0
                val c = colOf(graph.lon(node)) - col0
                if (r in 0 until rows && c in 0 until cols && cells[r * cols + c] > 0) reached = true
            }
            if (reached) break
        }
        if (!reached) return null
        return GridCost(cells, row0, col0, rows, cols)
    }

    // Cell grid for the whole country: 0.01 degree, about 1 km.
    private const val GRID_STEP = 0.01
    private const val GRID_LAT0 = 44.0
    private const val GRID_LON0 = 22.0
    private const val GRID_ROWS = 900   // 44.0 .. 53.0
    private const val GRID_COLS = 1900  // 22.0 .. 41.0
    private val COST = floatArrayOf(1f, PENALTY_AIR, PENALTY_MISSILE)

    private fun rowOf(lat: Double): Int = ((lat - GRID_LAT0) / GRID_STEP).toInt()
    private fun colOf(lon: Double): Int = ((lon - GRID_LON0) / GRID_STEP).toInt()

    /** Road cost from the alert grid. */
    private class GridCost(
        private val cells: ByteArray,
        private val row0: Int,
        private val col0: Int,
        private val rows: Int,
        private val cols: Int
    ) : NodeCost {
        override fun cost(lat: Double, lon: Double): Float {
            val r = rowOf(lat) - row0
            val c = colOf(lon) - col0
            if (r < 0 || r >= rows || c < 0 || c >= cols) return 1f
            return COST[cells[r * cols + c].toInt() and 0xFF]
        }
    }

    /** Marks grid cells whose centres are inside the district; true when any cell is marked. */
    private fun rasterize(
        raion: RaionInfo,
        v: Byte,
        cells: ByteArray,
        row0: Int,
        col0: Int,
        rows: Int,
        cols: Int
    ): Boolean {
        val b = raion.bbox
        val r1 = rowOf(b[1]).coerceIn(0, GRID_ROWS - 1)
        val r2 = rowOf(b[3]).coerceIn(0, GRID_ROWS - 1)
        val c1 = colOf(b[0]).coerceIn(0, GRID_COLS - 1)
        val c2 = colOf(b[2]).coerceIn(0, GRID_COLS - 1)
        var any = false
        for (row in minOf(r1, r2)..maxOf(r1, r2)) {
            val lat = GRID_LAT0 + (row + 0.5) * GRID_STEP
            // Where the horizontal line at this latitude crosses the district borders.
            val xs = ArrayList<Double>(16)
            for (ring in raion.rings) {
                val n = ring.size / 2
                if (n < 3) continue
                var j = n - 1
                for (i in 0 until n) {
                    val xi = ring[i * 2]
                    val yi = ring[i * 2 + 1]
                    val xj = ring[j * 2]
                    val yj = ring[j * 2 + 1]
                    if ((yi > lat) != (yj > lat)) {
                        xs.add((xj - xi) * (lat - yi) / (yj - yi) + xi)
                    }
                    j = i
                }
            }
            if (xs.isEmpty()) continue
            xs.sort()
            val localRow = row - row0
            if (localRow < 0 || localRow >= rows) continue
            var k = 0
            for (col in minOf(c1, c2)..maxOf(c1, c2)) {
                val lon = GRID_LON0 + (col + 0.5) * GRID_STEP
                while (k < xs.size && xs[k] <= lon) k++
                val localCol = col - col0
                if (((xs.size - k) and 1) == 1 && localCol in 0 until cols) {
                    val at = localRow * cols + localCol
                    if (cells[at] < v) {
                        cells[at] = v
                        any = true
                    }
                }
            }
        }
        return any
    }

    private const val MAX_CORRIDOR_POINTS = 400

    private fun sample(points: List<GeoPoint>, limit: Int): List<GeoPoint> {
        if (points.size <= limit) return points
        val step = (points.size + limit - 1) / limit
        val out = ArrayList<GeoPoint>(limit + 1)
        var i = 0
        while (i < points.size) {
            out.add(points[i])
            i += step
        }
        out.add(points.last())
        return out
    }

    /** True when the box is within [CORRIDOR_KM] of any of the points. */
    private fun nearBox(bbox: DoubleArray, points: List<GeoPoint>): Boolean {
        for (p in points) {
            val dLat = maxOf(bbox[1] - p.lat, 0.0, p.lat - bbox[3])
            val dLon = maxOf(bbox[0] - p.lon, 0.0, p.lon - bbox[2])
            if (dLat == 0.0 && dLon == 0.0) return true
            val kmLat = dLat * 111.32
            val kmLon = dLon * 111.32 * cos(Math.toRadians(p.lat))
            if (sqrt(kmLat * kmLat + kmLon * kmLon) <= CORRIDOR_KM) return true
        }
        return false
    }
}
