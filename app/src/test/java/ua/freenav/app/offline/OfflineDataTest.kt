package ua.freenav.app.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import ua.freenav.app.alerts.AlertLevel
import ua.freenav.app.alerts.DistrictIndex
import ua.freenav.app.alerts.RaionInfo
import ua.freenav.app.alerts.SafeRoute
import ua.freenav.app.alerts.SitrepAlert
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.route.RouteOption
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OfflineDataTest {

    private data class TestNode(val lat: Double, val lon: Double)
    private data class TestEdge(
        val from: Int,
        val to: Int,
        val distM: Int,
        val speed: Int,
        val flags: Int,
        val weightT: Int = 0,
        val heightDm: Int = 0
    )

    /** Writes a graph file with the same binary layout as tools/osm/build_offline_data.py. */
    private fun writeGraph(file: File, nodes: List<TestNode>, edges: List<TestEdge>, cellDeg: Float = 0.02f) {
        val n = nodes.size
        val e = edges.size
        val minLat = nodes.minOf { it.lat }
        val maxLat = nodes.maxOf { it.lat }
        val minLon = nodes.minOf { it.lon }
        val maxLon = nodes.maxOf { it.lon }
        val gx = ((maxLon - minLon) / cellDeg).toInt() + 1
        val gy = ((maxLat - minLat) / cellDeg).toInt() + 1
        val cells = gx * gy

        val bb = ByteBuffer.allocate(60 + n * 4 * 2 + (n + 1) * 4 + e * 4 * 2 + e * 2 + e * 2 + (cells + 1) * 4 + n * 4)
        bb.order(ByteOrder.LITTLE_ENDIAN)
        bb.put("FNUAG02\u0000".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(n)
        bb.putInt(e)
        bb.putDouble(minLat); bb.putDouble(minLon); bb.putDouble(maxLat); bb.putDouble(maxLon)
        bb.putFloat(cellDeg); bb.putInt(gx); bb.putInt(gy)
        nodes.forEach { bb.putInt(Math.round(it.lat * 1e7).toInt()) }
        nodes.forEach { bb.putInt(Math.round(it.lon * 1e7).toInt()) }

        val sorted = edges.sortedBy { it.from }
        val offsets = IntArray(n + 1)
        sorted.forEach { offsets[it.from + 1]++ }
        for (i in 0 until n) offsets[i + 1] += offsets[i]
        offsets.forEach { bb.putInt(it) }
        sorted.forEach { bb.putInt(it.to) }
        sorted.forEach { bb.putInt(it.distM) }
        sorted.forEach { bb.putShort(((it.speed shl 8) or it.flags).toShort()) }
        sorted.forEach { bb.put(it.weightT.toByte()) }
        sorted.forEach { bb.put(it.heightDm.toByte()) }

        val cellIdx = IntArray(n) { i ->
            val cx = ((nodes[i].lon - minLon) / cellDeg).toInt().coerceIn(0, gx - 1)
            val cy = ((nodes[i].lat - minLat) / cellDeg).toInt().coerceIn(0, gy - 1)
            cy * gx + cx
        }
        val cellOffsets = IntArray(cells + 1)
        cellIdx.forEach { cellOffsets[it + 1]++ }
        for (c in 0 until cells) cellOffsets[c + 1] += cellOffsets[c]
        val pos = cellOffsets.copyOf(cells)
        val gridNodes = IntArray(n)
        for (i in 0 until n) gridNodes[pos[cellIdx[i]]++] = i
        cellOffsets.forEach { bb.putInt(it) }
        gridNodes.forEach { bb.putInt(it) }

        file.outputStream().use { it.write(bb.array()) }
    }

    private fun writeSearch(file: File, places: List<Triple<String, Pair<Double, Double>, Int>>, streets: List<Pair<String, Pair<Double, Double>>>) {
        val bb = ByteBuffer.allocate(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("FNUAI01\u0000".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(places.size)
        for ((name, coords, rank) in places) {
            val nb = name.toByteArray(Charsets.UTF_8)
            bb.putFloat(coords.first.toFloat())
            bb.putFloat(coords.second.toFloat())
            bb.put(rank.toByte())
            bb.putShort(nb.size.toShort())
            bb.put(nb)
        }
        bb.putInt(streets.size)
        for ((name, coords) in streets) {
            val nb = name.toByteArray(Charsets.UTF_8)
            bb.putFloat(coords.first.toFloat())
            bb.putFloat(coords.second.toFloat())
            bb.putShort(nb.size.toShort())
            bb.put(nb)
        }
        file.outputStream().use { it.write(bb.array(), 0, bb.position()) }
    }

    private fun writePois(file: File, pois: List<Triple<String, Pair<Double, Double>, Int>>) {
        val bb = ByteBuffer.allocate(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("FNUAP01\u0000".toByteArray(Charsets.ISO_8859_1))
        bb.putInt(pois.size)
        for ((name, coords, cat) in pois) {
            val nb = name.toByteArray(Charsets.UTF_8)
            bb.putFloat(coords.first.toFloat())
            bb.putFloat(coords.second.toFloat())
            bb.put(cat.toByte())
            bb.putShort(nb.size.toShort())
            bb.put(nb)
        }
        file.outputStream().use { it.write(bb.array(), 0, bb.position()) }
    }

    private fun tempFile(name: String): File = File.createTempFile(name, ".tmp").also { it.deleteOnExit() }

    // Nodes of a small diamond: A -> B -> D (fast, long) and A -> C -> D (short, slow, dirt).
    private val kWayFast = 0 // flags: motorway class 0
    private val kClassPrimary = 2
    private val kClassResidential = 6
    private val kDirt = 8

    private fun diamondGraph(): File {
        val nodes = listOf(
            TestNode(50.000, 30.000), // 0 A
            TestNode(50.000, 30.100), // 1 B (east)
            TestNode(50.060, 30.050), // 2 C (north)
            TestNode(50.060, 30.100)  // 3 D
        )
        val edges = listOf(
            TestEdge(0, 1, 7000, 100, kClassPrimary), TestEdge(1, 3, 7000, 100, kClassPrimary),
            TestEdge(0, 2, 6700, 30, kClassResidential or kDirt), TestEdge(2, 3, 4500, 30, kClassResidential or kDirt),
            TestEdge(3, 1, 7000, 100, kClassPrimary) // reverse only for the B-D road
        )
        val f = tempFile("graph")
        writeGraph(f, nodes, edges)
        return f
    }

    @Test
    fun loadsGraphAndFindsNearestNode() {
        val g = OfflineGraph.load(diamondGraph())
        assertEquals(4, g.nodeCount)
        assertEquals(5, g.edgeCount)
        assertEquals(0, g.nearestNode(50.002, 30.003))
        assertEquals(3, g.nearestNode(50.058, 30.101))
        assertEquals(100, g.edgeSpeedKmh(0))
        assertEquals(kClassPrimary, g.edgeClass(0))
    }

    @Test
    fun routerGivesFastestAndShortestVariants() {
        val g = OfflineGraph.load(diamondGraph())
        val r = OfflineRouter(g)
        val options = r.routes(GeoPoint(50.000, 30.000), GeoPoint(50.060, 30.100))
        assertEquals(2, options.size)
        val fastest = options[0]
        val shortest = options[1]
        // Fastest goes through B (14 km at 100 km/h), shortest goes through C (11.2 km at 30 km/h).
        assertEquals(14_000.0, fastest.distanceM, 1.0)
        assertEquals(14_000.0 / (100 / 3.6), fastest.durationS, 1.0)
        assertEquals(11_200.0, shortest.distanceM, 1.0)
        assertTrue(shortest.durationS > fastest.durationS)
        assertTrue(fastest.points.any { kotlin.math.abs(it.lat - 50.000) < 1e-6 && kotlin.math.abs(it.lon - 30.100) < 1e-6 })
        assertTrue(shortest.points.any { kotlin.math.abs(it.lat - 50.060) < 1e-6 && kotlin.math.abs(it.lon - 30.050) < 1e-6 })
    }

    @Test
    fun safeRouteGoesAroundAlertDistrict() {
        // The fast road goes through B (50.000, 30.100). B is in an alert
        // district, so the safe route must use C instead.
        val g = OfflineGraph.load(diamondGraph())
        val raion = RaionInfo(
            name = "Тестовий район",
            oblast = "Тестова область",
            bbox = doubleArrayOf(30.05, 49.95, 30.20, 50.05),
            rings = listOf(doubleArrayOf(30.05, 49.95, 30.20, 49.95, 30.20, 50.05, 30.05, 50.05)),
            aliases = listOf("тестовий")
        )
        val index = DistrictIndex(listOf(raion))
        val alerts = listOf(SitrepAlert("Тестова область", "Тестовий", AlertLevel.MISSILE, wholeOblast = false))
        // The start and the destination are outside the alert district here.
        val cost = SafeRoute.penalties(g, index, alerts, GeoPoint(50.060, 30.000), GeoPoint(50.060, 30.100))
        assertNotNull("no cost for an alert district", cost)
        assertEquals(SafeRoute.PENALTY_MISSILE, cost!!.cost(50.000, 30.100), 0.01f) // B
        assertEquals(1f, cost.cost(50.000, 30.000), 0.01f) // A
        assertEquals(1f, cost.cost(50.060, 30.050), 0.01f) // C
        assertEquals(1f, cost.cost(50.060, 30.100), 0.01f) // D
        // No alerts: no cost at all.
        assertNull(SafeRoute.penalties(g, index, emptyList()))

        val router = OfflineRouter(g)
        val from = GeoPoint(50.000, 30.000)
        val to = GeoPoint(50.060, 30.100)
        fun passesB(opt: RouteOption) = opt.points.any {
            kotlin.math.abs(it.lat - 50.000) < 1e-6 && kotlin.math.abs(it.lon - 30.100) < 1e-6
        }
        fun passesC(opt: RouteOption) = opt.points.any {
            kotlin.math.abs(it.lat - 50.060) < 1e-6 && kotlin.math.abs(it.lon - 30.050) < 1e-6
        }
        assertTrue(passesB(router.routes(from, to)[0]))

        val safe = router.routes(from, to, nodeCost = cost)
        assertTrue("no safe route", safe.isNotEmpty())
        // The fastest safe variant goes through C; the dirt-road-avoiding one still
        // prefers the fast paved road through B, because dirt roads cost more.
        assertTrue("safe route must go through C", passesC(safe[0]))
        assertTrue("fastest safe route must not go through B", !passesB(safe[0]))
    }

    @Test
    fun routerRespectsOneWay() {
        val g = OfflineGraph.load(diamondGraph())
        val r = OfflineRouter(g)
        // B has no outgoing edge, so B -> A is impossible.
        val fromB = r.routes(GeoPoint(50.000, 30.100), GeoPoint(50.000, 30.000))
        assertTrue(fromB.isEmpty())
        // D -> B exists (one-way edge 3 -> 1).
        val direct = r.routes(GeoPoint(50.060, 30.100), GeoPoint(50.000, 30.100))
        assertTrue(direct.isNotEmpty())
        assertTrue(direct[0].distanceM <= 7_100.0)
    }

    @Test
    fun truckAvoidsLowBridgeAndDirtRoads() {
        // A-B-D is the fast road but it has a 3.5 m height limit on A-B.
        // A-C-D is clean but longer. A-C is not a dirt road here.
        val nodes = listOf(
            TestNode(50.000, 30.000), // 0 A
            TestNode(50.000, 30.100), // 1 B
            TestNode(50.060, 30.000), // 2 C
            TestNode(50.060, 30.100)  // 3 D
        )
        val edges = listOf(
            TestEdge(0, 1, 7000, 100, kClassPrimary, heightDm = 35), TestEdge(1, 3, 7000, 100, kClassPrimary),
            TestEdge(0, 2, 9000, 100, kClassPrimary), TestEdge(2, 3, 7000, 100, kClassPrimary)
        )
        val f = tempFile("truck-bridge")
        writeGraph(f, nodes, edges)
        val r = OfflineRouter(OfflineGraph.load(f))

        val normal = r.routes(GeoPoint(50.000, 30.000), GeoPoint(50.060, 30.100))
        assertEquals(1, normal.size)
        assertEquals(14_000.0, normal[0].distanceM, 1.0)
        assertTrue(normal[0].points.any { kotlin.math.abs(it.lat - 50.000) < 1e-6 && kotlin.math.abs(it.lon - 30.100) < 1e-6 })

        val truck = r.routes(GeoPoint(50.000, 30.000), GeoPoint(50.060, 30.100), truck = true)
        assertEquals(1, truck.size)
        assertEquals(16_000.0, truck[0].distanceM, 1.0)
        assertTrue(truck[0].points.any { kotlin.math.abs(it.lat - 50.060) < 1e-6 && kotlin.math.abs(it.lon - 30.000) < 1e-6 })
        assertTrue(truck[0].points.none { kotlin.math.abs(it.lat - 50.000) < 1e-6 && kotlin.math.abs(it.lon - 30.100) < 1e-6 })
    }

    @Test
    fun truckAvoidsWeightLimitAndDirtAndReportsNoRoute() {
        // Fast road A-B-D carries a 10 t weight limit; the only other way A-C-D is dirt.
        val nodes = listOf(
            TestNode(50.000, 30.000), // 0 A
            TestNode(50.000, 30.100), // 1 B
            TestNode(50.060, 30.000), // 2 C
            TestNode(50.060, 30.100)  // 3 D
        )
        val edges = listOf(
            TestEdge(0, 1, 7000, 100, kClassPrimary, weightT = 10), TestEdge(1, 3, 7000, 100, kClassPrimary),
            TestEdge(0, 2, 6000, 30, kClassResidential or kDirt), TestEdge(2, 3, 5000, 30, kClassResidential or kDirt)
        )
        val f = tempFile("truck-weight")
        writeGraph(f, nodes, edges)
        val g = OfflineGraph.load(f)
        val r = OfflineRouter(g)
        assertEquals(10, g.edgeWeightLimitT(0))

        // Normal routing still works and even uses the dirty shortcut as the shortest variant.
        assertTrue(r.routes(GeoPoint(50.000, 30.000), GeoPoint(50.060, 30.100)).isNotEmpty())
        // A truck cannot pass: the bridge is too weak and the other road is dirt.
        assertTrue(r.routes(GeoPoint(50.000, 30.000), GeoPoint(50.060, 30.100), truck = true).isEmpty())

        // Now make the bridge strong enough: the truck route uses it and never the dirt road.
        val nodes2 = nodes
        val edges2 = listOf(
            TestEdge(0, 1, 7000, 100, kClassPrimary, weightT = 40), TestEdge(1, 3, 7000, 100, kClassPrimary),
            TestEdge(0, 2, 6000, 30, kClassResidential or kDirt), TestEdge(2, 3, 5000, 30, kClassResidential or kDirt)
        )
        val f2 = tempFile("truck-strong")
        writeGraph(f2, nodes2, edges2)
        val truck = OfflineRouter(OfflineGraph.load(f2)).routes(GeoPoint(50.000, 30.000), GeoPoint(50.060, 30.100), truck = true)
        assertEquals(1, truck.size)
        assertEquals(14_000.0, truck[0].distanceM, 1.0)
    }

    @Test
    fun searchFindsSettlementsAndStreets() {
        val f = tempFile("search")
        writeSearch(
            f,
            places = listOf(
                Triple("Київ", 50.45 to 30.52, 0),
                Triple("Львів", 49.84 to 24.03, 0),
                Triple("Бровари", 50.51 to 30.79, 1)
            ),
            streets = listOf(
                "вулиця Хрещатик" to (50.4471 to 30.5222),
                "вулиця Шевченка" to (49.8419 to 24.0315)
            )
        )
        val search = f.inputStream().use { OfflineSearch.load(it) }
        assertEquals("Київ", search.search("київ")[0].name)
        assertEquals("Київ", search.search("КИЇВ")[0].name)
        val street = search.search("хрещатик")
        assertTrue(street.isNotEmpty())
        assertEquals("вулиця Хрещатик, Київ", street[0].name)
        assertEquals("Львів", search.search("льв")[0].name)
        val lvivStreet = search.search("шевченка")
        assertTrue(lvivStreet.isNotEmpty())
        assertEquals("вулиця Шевченка, Львів", lvivStreet[0].name)
        assertTrue(search.search("а").isEmpty())
        assertTrue(search.search("невідоме").isEmpty())
    }

    @Test
    fun searchFindsPlacesByNameAndCategory() {
        val sf = tempFile("search-poi")
        writeSearch(sf, places = listOf(Triple("Київ", 50.45 to 30.52, 0)), streets = emptyList())
        val pf = tempFile("pois")
        writePois(
            pf,
            listOf(
                Triple("АТБ-Маркет", 50.45 to 30.52, 0),
                Triple("Аптека Добрі ліки", 50.46 to 30.53, 1),
                Triple("АЗС WOG", 50.40 to 30.50, 2)
            )
        )
        val pois = pf.inputStream().use { OfflineSearch.loadPois(it) }
        val search = sf.inputStream().use { OfflineSearch.load(it, pois) }
        val byName = search.search("атб")
        assertTrue(byName.isNotEmpty())
        assertEquals("АТБ-Маркет, Київ, магазин", byName[0].name)
        assertTrue(search.search("аптек").any { it.name.contains("Аптека Добрі ліки") })
        assertTrue(search.search("азс").any { it.name.contains("WOG") })
        assertEquals("Київ", search.search("київ")[0].name)
    }

    @Test
    fun poiFileWithBadMagicIsRejected() {
        val bad = tempFile("bad-pois")
        bad.writeText("not a poi file")
        val failed = try {
            bad.inputStream().use { OfflineSearch.loadPois(it) }
            false
        } catch (_: IllegalStateException) {
            true
        }
        assertTrue("bad POI file must be rejected", failed)
    }

    @Test
    fun normalizationIgnoresCaseApostrophesAndSpaces() {
        assertEquals("київ", OfflineSearch.normalize("  КИЇВ  "))
        assertEquals("вулиця хрещатик", OfflineSearch.normalize("Вулиця  Хрещатик"))
        assertEquals("слобожанський", OfflineSearch.normalize("Слобожанський"))
    }

    // ---- Optional check against the real Ukraine data pack. ----
    // Run with FREENAV_REAL_DATA=/tmp/data/out to enable.

    @Test
    fun realUkraineDataGivesRoutesAndSearchResults() {
        val dir = System.getenv("FREENAV_REAL_DATA")
        assumeTrue("FREENAV_REAL_DATA not set", dir != null)
        val graphFile = File(dir, "roads.fnuag")
        val searchFile = File(dir, "places.fnuai")
        assumeTrue(graphFile.exists() && searchFile.exists())

        val graph = OfflineGraph.load(graphFile)
        assertTrue(graph.nodeCount > 1_000_000)
        val router = OfflineRouter(graph)
        // Kyiv centre -> Boryspil airport area.
        val options = router.routes(GeoPoint(50.4501, 30.5234), GeoPoint(50.3450, 30.9054))
        assertTrue("no route", options.isNotEmpty())
        val r = options[0]
        assertTrue("distance ${r.distanceM}", r.distanceM in 30_000.0..60_000.0)
        assertTrue("duration ${r.durationS}", r.durationS in 1_200.0..5_000.0)
        assertTrue(r.points.size > 10)

        // Truck mode also finds a route for the same trip.
        val truckOptions = router.routes(GeoPoint(50.4501, 30.5234), GeoPoint(50.3450, 30.9054), truck = true)
        assertTrue("no truck route", truckOptions.isNotEmpty())
        assertTrue("truck route too short ${truckOptions[0].distanceM}", truckOptions[0].distanceM > 20_000.0)

        val search = searchFile.inputStream().use { OfflineSearch.load(it) }
        assertTrue(search.search("Хрещатик").any { it.name.contains("Хрещатик") })
        assertEquals("Київ", search.search("Київ")[0].name)
        assertTrue(search.search("Львів").any { it.name.startsWith("Львів") })

        val poisFile = File(dir, "pois.fnuap")
        if (poisFile.exists()) {
            val pois = poisFile.inputStream().use { OfflineSearch.loadPois(it) }
            val withPois = searchFile.inputStream().use { OfflineSearch.load(it, pois) }
            assertEquals("Київ", withPois.search("Київ")[0].name)
            assertTrue("no pharmacies", withPois.search("аптека").isNotEmpty())
            assertTrue("no ATB shops", withPois.search("АТБ").any { it.name.contains("АТБ", ignoreCase = true) })
        }
    }
}
