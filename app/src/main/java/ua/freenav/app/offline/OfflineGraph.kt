package ua.freenav.app.offline

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Road graph loaded from assets/offline/roads.fnuag (built by tools/osm/build_offline_data.py).
 * The file is memory mapped, so it does not take heap memory.
 */
class OfflineGraph private constructor(
    private val buf: ByteBuffer,
    override val nodeCount: Int,
    override val edgeCount: Int,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
    private val cellDeg: Float,
    private val gridX: Int,
    private val gridY: Int,
    private val latOff: Int,
    private val lonOff: Int,
    private val offsetsOff: Int,
    private val toOff: Int,
    private val distOff: Int,
    private val metaOff: Int,
    private val weightOff: Int,
    private val heightOff: Int,
    private val cellOff: Int,
    private val gridNodesOff: Int,
    private val mapped: MappedByteBuffer?
) : RoadGraph {

    override fun lat(i: Int): Double = buf.getInt(latOff + i * 4) * 1e-7
    override fun lon(i: Int): Double = buf.getInt(lonOff + i * 4) * 1e-7

    override fun edgeStart(node: Int): Int = buf.getInt(offsetsOff + node * 4)
    override fun edgeEnd(node: Int): Int = buf.getInt(offsetsOff + (node + 1) * 4)
    override fun edgeTo(e: Int): Int = buf.getInt(toOff + e * 4)
    override fun edgeDist(e: Int): Int = buf.getInt(distOff + e * 4)
    override fun edgeMeta(e: Int): Int = buf.getShort(metaOff + e * 2).toInt() and 0xFFFF
    override fun edgeSpeedKmh(e: Int): Int = (edgeMeta(e) ushr 8) and 0xFF
    fun edgeClass(e: Int): Int = edgeMeta(e) and 7
    fun edgeIsDirt(e: Int): Boolean = (edgeMeta(e) and 8) != 0

    /** Max weight limit in tonnes (rounded up); 0 = no limit in OSM. */
    override fun edgeWeightLimitT(e: Int): Int = buf.get(weightOff + e).toInt() and 0xFF

    /** Max height limit in decimetres; 0 = no limit in OSM. */
    override fun edgeHeightLimitDm(e: Int): Int = buf.get(heightOff + e).toInt() and 0xFF

    /** Nearest graph node to the given point. */
    override fun nearestNode(lat: Double, lon: Double): Int {
        var cx0 = ((lon - minLon) / cellDeg).toInt()
        var cy0 = ((lat - minLat) / cellDeg).toInt()
        cx0 = cx0.coerceIn(0, gridX - 1)
        cy0 = cy0.coerceIn(0, gridY - 1)
        var best = -1
        var bestD = Double.MAX_VALUE
        val maxRing = 8
        for (r in 0..maxRing) {
            val x1 = max(0, cx0 - r)
            val x2 = min(gridX - 1, cx0 + r)
            val y1 = max(0, cy0 - r)
            val y2 = min(gridY - 1, cy0 + r)
            for (cy in y1..y2) {
                val atYEdge = cy == cy0 - r || cy == cy0 + r
                for (cx in x1..x2) {
                    if (!atYEdge && cx != cx0 - r && cx != cx0 + r) continue
                    val cell = cy * gridX + cx
                    val from = buf.getInt(cellOff + cell * 4)
                    val to = buf.getInt(cellOff + (cell + 1) * 4)
                    for (k in from until to) {
                        val n = buf.getInt(gridNodesOff + k * 4)
                        val d = haversine(lat, lon, this.lat(n), this.lon(n))
                        if (d < bestD) {
                            bestD = d
                            best = n
                        }
                    }
                }
            }
            if (best >= 0) {
                val ringMin = max(0.0, (r - 1) * cellDeg * 111_000.0 * 0.6)
                if (bestD <= ringMin || r >= 2) break
            }
        }
        return best
    }

    /** Calls [action] for every node located inside the box (degrees). */
    fun forEachNodeInBox(
        latMin: Double,
        lonMin: Double,
        latMax: Double,
        lonMax: Double,
        action: (Int) -> Unit
    ) {
        var cx1 = ((lonMin - minLon) / cellDeg).toInt().coerceIn(0, gridX - 1)
        var cx2 = ((lonMax - minLon) / cellDeg).toInt().coerceIn(0, gridX - 1)
        var cy1 = ((latMin - minLat) / cellDeg).toInt().coerceIn(0, gridY - 1)
        var cy2 = ((latMax - minLat) / cellDeg).toInt().coerceIn(0, gridY - 1)
        if (cx1 > cx2) { val t = cx1; cx1 = cx2; cx2 = t }
        if (cy1 > cy2) { val t = cy1; cy1 = cy2; cy2 = t }
        for (cy in cy1..cy2) {
            for (cx in cx1..cx2) {
                val cell = cy * gridX + cx
                val from = buf.getInt(cellOff + cell * 4)
                val to = buf.getInt(cellOff + (cell + 1) * 4)
                for (k in from until to) {
                    action(buf.getInt(gridNodesOff + k * 4))
                }
            }
        }
    }

    companion object {
        private const val MAGIC = "FNUAG02\u0000"
        private const val HEADER = 60

        fun load(file: File): OfflineGraph {
            val raf = RandomAccessFile(file, "r")
            try {
                val ch = raf.channel
                val mapped = ch.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                mapped.order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(8)
                mapped.position(0)
                mapped.get(magic)
                if (String(magic, Charsets.ISO_8859_1) != MAGIC) {
                    throw IllegalStateException("Пошкоджений файл графа доріг")
                }
                val nodeCount = mapped.getInt(8)
                val edgeCount = mapped.getInt(12)
                val minLat = mapped.getDouble(16)
                val minLon = mapped.getDouble(24)
                val maxLat = mapped.getDouble(32)
                val maxLon = mapped.getDouble(40)
                val cellDeg = mapped.getFloat(48)
                val gridX = mapped.getInt(52)
                val gridY = mapped.getInt(56)
                val latOff = HEADER
                val lonOff = latOff + nodeCount * 4
                val offsetsOff = lonOff + nodeCount * 4
                val toOff = offsetsOff + (nodeCount + 1) * 4
                val distOff = toOff + edgeCount * 4
                val metaOff = distOff + edgeCount * 4
                val weightOff = metaOff + edgeCount * 2
                val heightOff = weightOff + edgeCount
                val cellOff = heightOff + edgeCount
                val cells = gridX * gridY
                val gridNodesOff = cellOff + (cells + 1) * 4
                return OfflineGraph(
                    mapped, nodeCount, edgeCount, minLat, minLon, maxLat, maxLon, cellDeg, gridX, gridY,
                    latOff, lonOff, offsetsOff, toOff, distOff, metaOff, weightOff, heightOff, cellOff, gridNodesOff, mapped
                )
            } finally {
                raf.close()
            }
        }

        fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dp = p2 - p1
            val dl = Math.toRadians(lon2 - lon1)
            val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
            return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
        }
    }
}
