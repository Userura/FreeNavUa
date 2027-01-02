package ua.freenav.app.offline

/** Common interface for one road graph file and a merged graph of several regions. */
interface RoadGraph {
    val nodeCount: Int
    val edgeCount: Int
    fun lat(i: Int): Double
    fun lon(i: Int): Double
    fun edgeStart(node: Int): Int
    fun edgeEnd(node: Int): Int
    fun edgeTo(e: Int): Int
    fun edgeDist(e: Int): Int
    fun edgeMeta(e: Int): Int
    fun edgeSpeedKmh(e: Int): Int
    fun edgeWeightLimitT(e: Int): Int
    fun edgeHeightLimitDm(e: Int): Int
    fun nearestNode(lat: Double, lon: Double): Int
}
