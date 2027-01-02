package ua.freenav.app.offline

import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Routes over several downloaded regions at once.
 *
 * Each regional graph has a buffer around its border and keeps the original OSM
 * coordinates. Nodes with the same coordinates in two regional graphs are joined
 * by zero-length connector edges, so routes cross region borders without any
 * extra data on the server.
 */
class MergedGraph private constructor(
    private val latE7: IntArray,
    private val lonE7: IntArray,
    private val offsets: IntArray,
    private val to: IntArray,
    private val dist: IntArray,
    private val meta: ShortArray,
    private val weight: ByteArray,
    private val height: ByteArray,
    private val children: List<OfflineGraph>,
    private val nodeBase: IntArray
) : RoadGraph {

    override val nodeCount: Int get() = latE7.size
    override val edgeCount: Int get() = to.size

    override fun lat(i: Int): Double = latE7[i] * 1e-7
    override fun lon(i: Int): Double = lonE7[i] * 1e-7

    override fun edgeStart(node: Int): Int = offsets[node]
    override fun edgeEnd(node: Int): Int = offsets[node + 1]
    override fun edgeTo(e: Int): Int = to[e]
    override fun edgeDist(e: Int): Int = dist[e]
    override fun edgeMeta(e: Int): Int = meta[e].toInt() and 0xFFFF
    override fun edgeSpeedKmh(e: Int): Int = (edgeMeta(e) ushr 8) and 0xFF

    override fun edgeWeightLimitT(e: Int): Int = weight[e].toInt() and 0xFF
    override fun edgeHeightLimitDm(e: Int): Int = height[e].toInt() and 0xFF

    override fun nearestNode(lat: Double, lon: Double): Int {
        var best = -1
        var bestD = Double.MAX_VALUE
        for (i in children.indices) {
            val local = children[i].nearestNode(lat, lon)
            if (local < 0) continue
            val g = nodeBase[i] + local
            val d = OfflineGraph.haversine(lat, lon, this.lat(g), this.lon(g))
            if (d < bestD) {
                bestD = d
                best = g
            }
        }
        return best
    }

    companion object {
        private const val CONNECTOR_SPEED = 60
        private const val CONNECTOR_META = (CONNECTOR_SPEED shl 8).toShort()

        /** Loads one graph directly, or merges several graphs with connector edges. */
        fun load(files: List<File>): RoadGraph {
            if (files.size == 1) return OfflineGraph.load(files[0])
            return merge(files.map { OfflineGraph.load(it) })
        }

        fun merge(children: List<OfflineGraph>): MergedGraph {
            require(children.isNotEmpty()) { "Немає графів доріг" }
            val k = children.size
            val nodeBase = IntArray(k + 1)
            for (i in 0 until k) nodeBase[i + 1] = nodeBase[i] + children[i].nodeCount
            val totalNodes = nodeBase[k]

            // Directed connector edges: head[u] -> linked list of other nodes.
            val head = IntArray(totalNodes) { -1 }
            val connTo = ArrayList<Int>()
            val connNext = ArrayList<Int>()
            fun addDirected(from: Int, to: Int) {
                connTo.add(to)
                connNext.add(head[from])
                head[from] = connTo.size - 1
            }
            fun addPair(a: Int, b: Int) {
                addDirected(a, b)
                addDirected(b, a)
            }

            for (i in 0 until k) {
                val a = children[i]
                for (j in i + 1 until k) {
                    val b = children[j]
                    val latMin = max(a.minLat, b.minLat)
                    val latMax = min(a.maxLat, b.maxLat)
                    val lonMin = max(a.minLon, b.minLon)
                    val lonMax = min(a.maxLon, b.maxLon)
                    if (latMax < latMin || lonMax < lonMin) continue
                    val left = HashMap<Long, Int>()
                    a.forEachNodeInBox(latMin, lonMin, latMax, lonMax) { n ->
                        val la = a.lat(n)
                        val lo = a.lon(n)
                        if (la < latMin || la > latMax || lo < lonMin || lo > lonMax) return@forEachNodeInBox
                        val key = coordKey(la, lo)
                        left.putIfAbsent(key, nodeBase[i] + n)
                    }
                    b.forEachNodeInBox(latMin, lonMin, latMax, lonMax) { n ->
                        val la = b.lat(n)
                        val lo = b.lon(n)
                        if (la < latMin || la > latMax || lo < lonMin || lo > lonMax) return@forEachNodeInBox
                        val g = left[coordKey(la, lo)] ?: return@forEachNodeInBox
                        addPair(g, nodeBase[j] + n)
                    }
                }
            }

            val offsets = IntArray(totalNodes + 1)
            for (i in 0 until k) {
                val g = children[i]
                val base = nodeBase[i]
                for (n in 0 until g.nodeCount) {
                    val u = base + n
                    var c = g.edgeEnd(n) - g.edgeStart(n)
                    var ce = head[u]
                    while (ce != -1) {
                        c++
                        ce = connNext[ce]
                    }
                    offsets[u + 1] = offsets[u] + c
                }
            }
            val totalEdges = offsets[totalNodes]
            val latE7 = IntArray(totalNodes)
            val lonE7 = IntArray(totalNodes)
            val to = IntArray(totalEdges)
            val dist = IntArray(totalEdges)
            val meta = ShortArray(totalEdges)
            val weight = ByteArray(totalEdges)
            val height = ByteArray(totalEdges)

            var pos = 0
            for (i in 0 until k) {
                val g = children[i]
                val base = nodeBase[i]
                for (n in 0 until g.nodeCount) {
                    val u = base + n
                    latE7[u] = Math.round(g.lat(n) * 1e7).toInt()
                    lonE7[u] = Math.round(g.lon(n) * 1e7).toInt()
                    for (e in g.edgeStart(n) until g.edgeEnd(n)) {
                        to[pos] = base + g.edgeTo(e)
                        dist[pos] = g.edgeDist(e)
                        meta[pos] = g.edgeMeta(e).toShort()
                        weight[pos] = g.edgeWeightLimitT(e).toByte()
                        height[pos] = g.edgeHeightLimitDm(e).toByte()
                        pos++
                    }
                    var ce = head[u]
                    while (ce != -1) {
                        to[pos] = connTo[ce]
                        dist[pos] = 0
                        meta[pos] = CONNECTOR_META
                        weight[pos] = 0
                        height[pos] = 0
                        pos++
                        ce = connNext[ce]
                    }
                    check(pos == offsets[u + 1]) { "Помилка об'єднання графів доріг" }
                }
            }
            return MergedGraph(latE7, lonE7, offsets, to, dist, meta, weight, height, children, nodeBase)
        }

        private fun coordKey(lat: Double, lon: Double): Long {
            val la = Math.round(lat * 1e7).toLong()
            val lo = Math.round(lon * 1e7).toLong()
            return (la shl 32) or (lo and 0xFFFFFFFFL)
        }
    }
}
