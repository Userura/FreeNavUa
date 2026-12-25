package ua.freenav.app.navigation

import ua.freenav.app.location.AngleMath
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.location.PositionFilter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

enum class TurnDirection { LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, UTURN, DESTINATION }

data class Maneuver(
    val direction: TurnDirection,
    val point: GeoPoint,
    val distanceFromStartM: Double,
    val pointIndex: Int
)

data class GuidanceState(
    val active: Boolean = false,
    val direction: TurnDirection? = null,
    val distanceM: Double = 0.0,
    val title: String = "",
    val arrived: Boolean = false,
    val offRoute: Boolean = false,
    val remainingM: Double = 0.0
)

data class VoiceCue(val id: String, val text: String)

/**
 * Turn-by-turn guidance for one route. Pure Kotlin: it takes the route
 * polyline and GPS positions, and returns the next maneuver plus the voice
 * prompt to speak. The same prompt is never returned twice.
 */
class RouteGuidance(
    routePoints: List<GeoPoint>,
    private val destinationName: String,
    hazards: List<Hazard> = emptyList()
) {
    data class Update(val state: GuidanceState, val cue: VoiceCue?)

    data class RouteHazard(val type: HazardType, val distanceFromStartM: Double, val speedKmh: Int)

    private val points: List<GeoPoint> = simplify(routePoints, SIMPLIFY_TOLERANCE_M)
    private val cumulative = DoubleArray(points.size)
    val totalDistanceM: Double
    val maneuvers: List<Maneuver>
    val routeHazards: List<RouteHazard>

    private var segmentIdx = 0
    private var progressM = 0.0
    private var nextManeuver = 0
    private var nextHazard = 0
    private var arrived = false
    private var offRoute = false
    private val announced = HashSet<String>()

    init {
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            cumulative[i] = cumulative[i - 1] + PositionFilter.distanceMeters(a.lat, a.lon, b.lat, b.lon)
        }
        totalDistanceM = if (points.isEmpty()) 0.0 else cumulative.last()
        maneuvers = buildManeuvers()
        routeHazards = findHazardsOnRoute(hazards)
    }

    /** Feeds a new position. Returns the updated state and an optional voice cue. */
    fun onPosition(position: GeoPoint): Update {
        if (points.size < 2) {
            val state = GuidanceState(active = true, arrived = true, title = ARRIVED_TITLE)
            return Update(state, null)
        }
        val proj = project(position)
        if (proj.alongM > progressM) progressM = proj.alongM
        if (proj.segment > segmentIdx) segmentIdx = proj.segment

        var cue: VoiceCue? = null
        val farFromRoute = proj.distanceM > OFF_ROUTE_M
        if (farFromRoute) {
            if (!offRoute && progressM > OFF_ROUTE_MIN_PROGRESS_M) {
                offRoute = true
                cue = VoiceCue("offroute", OFF_ROUTE_TEXT)
            }
        } else if (proj.distanceM < OFF_ROUTE_BACK_M) {
            offRoute = false
        }

        if (!arrived && !offRoute) {
            // Skip maneuvers that are already behind us.
            while (nextManeuver < maneuvers.size &&
                maneuvers[nextManeuver].distanceFromStartM - progressM < -PASS_M
            ) {
                nextManeuver++
            }
            val parts = ArrayList<String>(2)
            val ids = ArrayList<String>(2)
            val m = maneuvers.getOrNull(nextManeuver)
            if (m != null) {
                val remaining = m.distanceFromStartM - progressM
                val phase = when {
                    remaining <= NOW_M -> "now"
                    remaining <= NEAR_M -> "near"
                    remaining <= FAR_M -> "far"
                    else -> null
                }
                if (phase != null && announced.add("$nextManeuver:$phase")) {
                    parts.add(phrase(m, phase, remaining.coerceAtLeast(0.0)))
                    ids.add("m$nextManeuver:$phase")
                    if (phase == "now" && m.direction == TurnDirection.DESTINATION) arrived = true
                }
            }

            // Speed cameras and traffic lights that lie on the route.
            while (nextHazard < routeHazards.size &&
                routeHazards[nextHazard].distanceFromStartM - progressM < -HAZARD_PASS_M
            ) {
                nextHazard++
            }
            val hz = routeHazards.getOrNull(nextHazard)
            if (hz != null && !arrived) {
                val remaining = hz.distanceFromStartM - progressM
                val threshold = if (hz.type == HazardType.CAMERA) CAMERA_ANNOUNCE_M else LIGHT_ANNOUNCE_M
                if (remaining <= threshold && announced.add("h$nextHazard")) {
                    parts.add(hazardPhrase(hz, remaining.coerceAtLeast(0.0)))
                    ids.add("h$nextHazard")
                }
            }
            if (parts.isNotEmpty()) cue = VoiceCue(ids.joinToString("+"), parts.joinToString(" "))
        }

        val remainingRouteM = (totalDistanceM - progressM).coerceAtLeast(0.0)
        val state = if (arrived) {
            GuidanceState(
                active = true,
                direction = TurnDirection.DESTINATION,
                distanceM = 0.0,
                title = ARRIVED_TITLE,
                arrived = true,
                offRoute = offRoute,
                remainingM = 0.0
            )
        } else {
            val next = maneuvers.getOrNull(nextManeuver.coerceAtMost(maneuvers.size - 1))
            GuidanceState(
                active = true,
                direction = next?.direction,
                distanceM = next?.let { (it.distanceFromStartM - progressM).coerceAtLeast(0.0) } ?: 0.0,
                title = next?.let { action(it.direction) } ?: "",
                arrived = false,
                offRoute = offRoute,
                remainingM = remainingRouteM
            )
        }
        return Update(state, cue)
    }

    private fun buildManeuvers(): List<Maneuver> {
        if (points.size < 2) return emptyList()
        val result = ArrayList<Maneuver>()
        val bearings = FloatArray(points.size - 1) { i -> bearing(points[i], points[i + 1]) }
        var acc = 0f
        var lastTurnIdx = -100
        for (j in 1 until points.size - 1) {
            val delta = AngleMath.shortestDelta(bearings[j - 1], bearings[j])
            acc = if (acc == 0f || (acc > 0f) == (delta > 0f)) acc + delta else delta
            if (abs(acc) >= TURN_THRESHOLD_DEG && j - lastTurnIdx >= MIN_TURN_SPACING) {
                result.add(Maneuver(directionFor(acc), points[j], cumulative[j], j))
                lastTurnIdx = j
                acc = 0f
            }
        }
        result.add(Maneuver(TurnDirection.DESTINATION, points.last(), cumulative.last(), points.lastIndex))
        return result
    }

    /** Bearing (clockwise from north) of the route at the nearest point to [position]. */
    fun bearingNear(position: GeoPoint): Float? {
        if (points.size < 2) return null
        var bestDist = Double.MAX_VALUE
        var bestSeg = -1
        val start = (segmentIdx - 1).coerceAtLeast(0)
        for (i in start until points.size - 1) {
            val (_, d) = closestOnSegment(position, points[i], points[i + 1])
            if (d < bestDist) {
                bestDist = d
                bestSeg = i
            }
        }
        if (bestSeg < 0) return null
        return bearing(points[bestSeg], points[bestSeg + 1])
    }

    // ---- Hazards on the route ----

    private fun findHazardsOnRoute(hazards: List<Hazard>): List<RouteHazard> {
        if (hazards.isEmpty() || points.size < 2) return emptyList()
        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        for (p in points) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        val found = ArrayList<RouteHazard>()
        for (h in hazards) {
            if (h.lat < minLat - BOX_PAD || h.lat > maxLat + BOX_PAD) continue
            if (h.lon < minLon - BOX_PAD || h.lon > maxLon + BOX_PAD) continue
            val p = GeoPoint(h.lat, h.lon)
            var bestDist = Double.MAX_VALUE
            var bestAlong = 0.0
            for (i in 0 until points.size - 1) {
                val (t, d) = closestOnSegment(p, points[i], points[i + 1])
                if (d < bestDist) {
                    bestDist = d
                    bestAlong = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                }
            }
            if (bestDist <= HAZARD_ON_ROUTE_M) {
                found.add(RouteHazard(h.type, bestAlong, h.speedKmh))
            }
        }
        found.sortBy { it.distanceFromStartM }
        // One prompt per intersection: merge same-type hazards that are close together.
        val merged = ArrayList<RouteHazard>(found.size)
        for (h in found) {
            val last = merged.lastOrNull()
            if (last != null && last.type == h.type && h.distanceFromStartM - last.distanceFromStartM <= HAZARD_MERGE_M) {
                continue
            }
            merged.add(h)
        }
        return merged
    }

    private fun hazardPhrase(hz: RouteHazard, remainingM: Double): String {
        if (hz.type == HazardType.CAMERA) {
            val lead = if (remainingM < 40.0) {
                "Попереду камера."
            } else {
                "Через ${speakDistance(remainingM)} камера."
            }
            return if (hz.speedKmh > 0) {
                "$lead Обмеження швидкості ${hz.speedKmh} кілометрів за годину."
            } else {
                lead
            }
        }
        return if (remainingM < 30.0) {
            "Попереду світлофор."
        } else {
            "Через ${speakDistance(remainingM)} світлофор."
        }
    }

    private fun phrase(m: Maneuver, phase: String, remainingM: Double): String {
        if (m.direction == TurnDirection.DESTINATION) {
            if (phase == "now") {
                val name = destinationName.trim()
                return if (name.isEmpty()) {
                    "Ви прибули до місця призначення."
                } else {
                    "Ви прибули до місця призначення: $name."
                }
            }
            return "Через ${speakDistance(remainingM)} ви прибудете до місця призначення."
        }
        return if (phase == "now") {
            action(m.direction).replaceFirstChar { it.uppercase() } + "."
        } else {
            "Через ${speakDistance(remainingM)} ${action(m.direction)}."
        }
    }

    // ---- Geometry ----

    private class Projection(val segment: Int, val alongM: Double, val distanceM: Double)

    private fun project(p: GeoPoint): Projection {
        var best: Projection? = null
        val start = (segmentIdx - 1).coerceAtLeast(0)
        for (i in start until points.size - 1) {
            val (t, dist) = closestOnSegment(p, points[i], points[i + 1])
            if (best == null || dist < best.distanceM) {
                val along = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
                best = Projection(i, along, dist)
            }
        }
        return best ?: Projection(segmentIdx, progressM, Double.MAX_VALUE)
    }

    /** Returns (t in 0..1, distance in meters) for the closest point on segment AB. */
    private fun closestOnSegment(p: GeoPoint, a: GeoPoint, b: GeoPoint): Pair<Double, Double> {
        val cosLat = cos(Math.toRadians((a.lat + b.lat) / 2.0))
        val bx = (b.lon - a.lon) * cosLat * M_PER_DEG
        val by = (b.lat - a.lat) * M_PER_DEG
        val px = (p.lon - a.lon) * cosLat * M_PER_DEG
        val py = (p.lat - a.lat) * M_PER_DEG
        val len2 = bx * bx + by * by
        val t = if (len2 <= 1e-9) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val dx = px - bx * t
        val dy = py - by * t
        return Pair(t, hypot(dx, dy))
    }

    private fun bearing(a: GeoPoint, b: GeoPoint): Float {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return AngleMath.normalize(Math.toDegrees(atan2(y, x)).toFloat())
    }

    /** Douglas-Peucker: drops points that are within [toleranceM] of the straight line. */
    private fun simplify(input: List<GeoPoint>, toleranceM: Double): List<GeoPoint> {
        if (input.size < 3) return input
        val keep = BooleanArray(input.size)
        keep[0] = true
        keep[input.lastIndex] = true
        val stack = ArrayDeque<Int>()
        stack.addLast(0)
        stack.addLast(input.lastIndex)
        while (stack.isNotEmpty()) {
            val e = stack.removeLast()
            val s = stack.removeLast()
            if (e - s < 2) continue
            var maxDist = 0.0
            var idx = -1
            for (i in s + 1 until e) {
                val (_, d) = closestOnSegment(input[i], input[s], input[e])
                if (d > maxDist) {
                    maxDist = d
                    idx = i
                }
            }
            if (idx >= 0 && maxDist > toleranceM) {
                keep[idx] = true
                stack.addLast(s)
                stack.addLast(idx)
                stack.addLast(idx)
                stack.addLast(e)
            }
        }
        val out = ArrayList<GeoPoint>(input.size)
        for (i in input.indices) if (keep[i]) out.add(input[i])
        return out
    }

    companion object {
        const val ARRIVED_TITLE = "Ви прибули"
        private const val OFF_ROUTE_TEXT =
            "Ви відхилилися від маршруту. Поверніться на маршрут або побудуйте новий."
        private const val SIMPLIFY_TOLERANCE_M = 12.0
        private const val TURN_THRESHOLD_DEG = 30f
        private const val MIN_TURN_SPACING = 2
        private const val FAR_M = 350.0
        private const val NEAR_M = 70.0
        private const val NOW_M = 20.0
        private const val PASS_M = 20.0
        private const val OFF_ROUTE_M = 120.0
        private const val OFF_ROUTE_BACK_M = 60.0
        private const val OFF_ROUTE_MIN_PROGRESS_M = 50.0
        private const val CAMERA_ANNOUNCE_M = 350.0
        private const val LIGHT_ANNOUNCE_M = 120.0
        private const val HAZARD_PASS_M = 15.0
        private const val HAZARD_ON_ROUTE_M = 25.0
        private const val HAZARD_MERGE_M = 40.0
        private const val BOX_PAD = 0.0004
        private const val M_PER_DEG = 111_320.0

        fun directionFor(angle: Float): TurnDirection {
            val a = abs(angle)
            return when {
                a >= 150f -> TurnDirection.UTURN
                angle > 0f -> if (a < 60f) TurnDirection.SLIGHT_RIGHT else TurnDirection.RIGHT
                else -> if (a < 60f) TurnDirection.SLIGHT_LEFT else TurnDirection.LEFT
            }
        }

        /** Imperative Ukrainian phrase for a maneuver, e.g. "поверніть ліворуч". */
        fun action(direction: TurnDirection): String = when (direction) {
            TurnDirection.LEFT -> "поверніть ліворуч"
            TurnDirection.RIGHT -> "поверніть праворуч"
            TurnDirection.SLIGHT_LEFT -> "плавно поверніть ліворуч"
            TurnDirection.SLIGHT_RIGHT -> "плавно поверніть праворуч"
            TurnDirection.UTURN -> "розверніться"
            TurnDirection.DESTINATION -> "ви прибудете до місця призначення"
        }

        /** Distance as spoken Ukrainian text: "340 метрів", "1,2 кілометра". */
        fun speakDistance(meters: Double): String {
            if (meters < 1000.0) {
                val m = (meters / 10.0).roundToInt().coerceAtLeast(1) * 10
                return "$m метрів"
            }
            val tenths = (meters / 100.0).roundToInt()
            if (tenths % 10 == 0) {
                val km = tenths / 10
                val word = when {
                    km % 100 in 11..14 -> "кілометрів"
                    km % 10 == 1 -> "кілометр"
                    km % 10 in 2..4 -> "кілометри"
                    else -> "кілометрів"
                }
                return "$km $word"
            }
            val text = String.format(Locale.US, "%.1f", tenths / 10.0).replace('.', ',')
            return "$text кілометра"
        }
    }
}
