package ua.freenav.app.offline

import ua.freenav.app.location.GeoPoint
import ua.freenav.app.route.RouteOption
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Local A* router over [OfflineGraph]. Works without internet.
 * Profiles give different variants: fastest, shortest, avoid dirt roads.
 * Truck routes skip dirt roads and edges with a weight/height limit below
 * the truck limits ([TRUCK_WEIGHT_T], [TRUCK_HEIGHT_DM]).
 */
class OfflineRouter(val graph: OfflineGraph) {

    enum class Profile(val title: String, val dirtPenalty: Double, val useDistance: Boolean, val truck: Boolean = false) {
        FASTEST("найшвидший", 1.0, false),
        SHORTEST("найкоротший", 1.0, true),
        AVOID_DIRT("без грунтовок", 5.0, false),
        TRUCK_FAST("для вантажівки", 1.0, false, truck = true),
        TRUCK_SHORT("для вантажівки, коротший", 1.0, true, truck = true);

        companion object {
            val ALL = listOf(FASTEST, SHORTEST, AVOID_DIRT)
            val TRUCK = listOf(TRUCK_FAST, TRUCK_SHORT)
        }
    }

    private val n = graph.nodeCount
    private val gScore = FloatArray(n)
    private val stamp = IntArray(n)
    private val parent = IntArray(n)
    private var runId = 0

    private var heapNodes = IntArray(4096)
    private var heapKeys = FloatArray(4096)
    private var heapSize = 0

    /**
     * Builds up to three distinct route variants between two points.
     * With [truck] = true it builds truck variants only (no dirt, no low bridges).
     */
    fun routes(from: GeoPoint, to: GeoPoint, truck: Boolean = false): List<RouteOption> {
        val start = graph.nearestNode(from.lat, from.lon)
        val goal = graph.nearestNode(to.lat, to.lon)
        if (start < 0 || goal < 0) return emptyList()
        val result = ArrayList<RouteOption>(3)
        val profiles = if (truck) Profile.TRUCK else Profile.ALL
        for (profile in profiles) {
            val option = route(start, goal, profile, result.size) ?: continue
            val duplicate = result.any { existing -> existing.points == option.points }
            if (!duplicate) result.add(option)
        }
        return result
    }

    private fun route(
        start: Int,
        goal: Int,
        profile: Profile,
        index: Int
    ): RouteOption? {
        if (start == goal) return null
        val goalLat = graph.lat(goal)
        val goalLon = graph.lon(goal)
        // Fast equirectangular heuristic: no trig calls in the hot loop.
        // The 0.99 factor keeps it below the real distance, so A* stays optimal.
        val latScale = 111_320.0 * HEURISTIC_SAFETY
        val lonScale = latScale * cos(Math.toRadians(goalLat))
        val useDistance = profile.useDistance
        val maxSpeedMps = MAX_SPEED_KMH / 3.6
        val dirtPenalty = profile.dirtPenalty.toFloat()
        val truck = profile.truck
        runId++
        heapSize = 0
        stamp[start] = runId
        gScore[start] = 0f
        parent[start] = -1
        push(start, heuristic(start, goalLat, goalLon, latScale, lonScale, useDistance, maxSpeedMps))
        var expanded = 0
        var found = false
        while (heapSize > 0 && expanded < 3_000_000) {
            val u = popNode()
            if (u == goal) {
                found = true
                break
            }
            expanded++
            val gu = gScore[u]
            val first = graph.edgeStart(u)
            val end = graph.edgeEnd(u)
            for (e in first until end) {
                val meta = graph.edgeMeta(e)
                val dirt = (meta and 8) != 0
                if (truck) {
                    if (dirt) continue
                    val weightT = graph.edgeWeightLimitT(e)
                    if (weightT in 1 until TRUCK_WEIGHT_T) continue
                    val heightDm = graph.edgeHeightLimitDm(e)
                    if (heightDm in 1 until TRUCK_HEIGHT_DM) continue
                }
                val d = graph.edgeDist(e).toFloat()
                val speed = ((meta ushr 8) and 0xFF).coerceAtLeast(5) / 3.6f
                val dirtMul = if (dirt) dirtPenalty else 1f
                val w = if (useDistance) d * dirtMul else (d / speed) * dirtMul
                val v = graph.edgeTo(e)
                val ng = gu + w
                if (stamp[v] != runId || ng < gScore[v]) {
                    stamp[v] = runId
                    gScore[v] = ng
                    parent[v] = u
                    push(v, ng + heuristic(v, goalLat, goalLon, latScale, lonScale, useDistance, maxSpeedMps))
                }
            }
        }
        if (!found) return null

        val nodes = ArrayList<Int>(64)
        var cur = goal
        while (cur != -1) {
            nodes.add(cur)
            cur = parent[cur]
        }
        nodes.reverse()
        if (nodes.size < 2) return null

        val points = nodes.map { GeoPoint(graph.lat(it), graph.lon(it)) }
        var distance = 0.0
        var duration = 0.0
        for (i in 0 until nodes.size - 1) {
            val u = nodes[i]
            val v = nodes[i + 1]
            var foundEdge = false
            for (e in graph.edgeStart(u) until graph.edgeEnd(u)) {
                if (graph.edgeTo(e) == v) {
                    val d = graph.edgeDist(e).toDouble()
                    distance += d
                    duration += d / (graph.edgeSpeedKmh(e).coerceAtLeast(5) / 3.6)
                    foundEdge = true
                    break
                }
            }
            if (!foundEdge) {
                distance += OfflineGraph.haversine(points[i].lat, points[i].lon, points[i + 1].lat, points[i + 1].lon)
            }
        }
        return RouteOption(index, distance, duration, points)
    }

    /** Estimated cost to the goal: meters for distance profiles, seconds for time profiles. */
    private fun heuristic(
        node: Int,
        goalLat: Double,
        goalLon: Double,
        latScale: Double,
        lonScale: Double,
        useDistance: Boolean,
        maxSpeedMps: Double
    ): Float {
        val dLat = (graph.lat(node) - goalLat) * latScale
        val dLon = (graph.lon(node) - goalLon) * lonScale
        val d = sqrt(dLat * dLat + dLon * dLon)
        return if (useDistance) d.toFloat() else (d / maxSpeedMps).toFloat()
    }

    companion object {
        /** Truck limits: 20 tonnes, 4.0 m. Edges with a lower OSM limit are closed for trucks. */
        const val TRUCK_WEIGHT_T = 20
        const val TRUCK_HEIGHT_DM = 40

        /** Top road speed in the graph data (tools/osm/build_offline_data.py caps it at 130 km/h). */
        private const val MAX_SPEED_KMH = 130.0

        /** Keeps the approximate heuristic below the real distance. */
        private const val HEURISTIC_SAFETY = 0.99
    }

    private fun push(node: Int, key: Float) {
        if (heapSize == heapNodes.size) {
            heapNodes = heapNodes.copyOf(heapSize * 2)
            heapKeys = heapKeys.copyOf(heapSize * 2)
        }
        var i = heapSize++
        while (i > 0) {
            val p = (i - 1) / 2
            if (heapKeys[p] <= key) break
            heapNodes[i] = heapNodes[p]
            heapKeys[i] = heapKeys[p]
            i = p
        }
        heapNodes[i] = node
        heapKeys[i] = key
    }

    private fun popNode(): Int {
        val top = heapNodes[0]
        heapSize--
        if (heapSize > 0) {
            val node = heapNodes[heapSize]
            val key = heapKeys[heapSize]
            var i = 0
            while (true) {
                var c = 2 * i + 1
                if (c >= heapSize) break
                if (c + 1 < heapSize && heapKeys[c + 1] < heapKeys[c]) c++
                if (heapKeys[c] >= key) break
                heapNodes[i] = heapNodes[c]
                heapKeys[i] = heapKeys[c]
                i = c
            }
            heapNodes[i] = node
            heapKeys[i] = key
        }
        return top
    }
}
