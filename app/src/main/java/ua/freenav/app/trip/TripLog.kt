package ua.freenav.app.trip

import ua.freenav.app.location.GeoPoint
import ua.freenav.app.offline.OfflineGraph
import java.io.File

/** One finished trip, stored only on this device. */
data class TripRecord(
    val startedAtMs: Long,
    val endedAtMs: Long,
    val distanceM: Double,
    val maxSpeedKmh: Double,
    val destinationName: String = ""
) {
    val durationS: Double get() = (endedAtMs - startedAtMs).coerceAtLeast(0L) / 1000.0

    val avgSpeedKmh: Double
        get() = if (durationS <= 0.0) 0.0 else distanceM / durationS * 3.6
}

/** Accumulates distance, duration and top speed from GPS fixes during navigation. */
class TripTracker(val startedAtMs: Long) {
    var distanceM: Double = 0.0
        private set
    var maxSpeedKmh: Double = 0.0
        private set

    private var last: GeoPoint? = null
    private var lastAtMs = startedAtMs

    fun onPosition(p: GeoPoint, atMs: Long, speedKmh: Double) {
        last?.let { prev ->
            val d = OfflineGraph.haversine(prev.lat, prev.lon, p.lat, p.lon)
            // Big jumps are GPS glitches, not real travel.
            if (d <= MAX_JUMP_M) distanceM += d
        }
        last = p
        if (atMs > lastAtMs) lastAtMs = atMs
        if (speedKmh.isFinite() && speedKmh > maxSpeedKmh) maxSpeedKmh = speedKmh
    }

    /** Returns a record, or null when the trip is too short to keep. */
    fun finish(atMs: Long, destinationName: String): TripRecord? {
        val end = maxOf(atMs, lastAtMs)
        if (distanceM < MIN_DISTANCE_M || end <= startedAtMs) return null
        return TripRecord(
            startedAtMs = startedAtMs,
            endedAtMs = end,
            distanceM = distanceM,
            maxSpeedKmh = maxSpeedKmh,
            destinationName = destinationName
        )
    }

    companion object {
        const val MAX_JUMP_M = 1000.0
        const val MIN_DISTANCE_M = 50.0
    }
}

/** Reads and writes the trip log as a small text file: no network, no database. */
object TripLog {
    const val FILE_NAME = "trip_log.tsv"
    const val MAX_TRIPS = 500
    private const val HEADER = "FNUATRIP1"

    fun load(dir: File): List<TripRecord> = try {
        val file = File(dir, FILE_NAME)
        if (file.exists()) parse(file.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    fun save(dir: File, trips: List<TripRecord>) {
        val file = File(dir, FILE_NAME)
        if (trips.isEmpty()) {
            file.delete()
            return
        }
        val text = toText(trips)
        val tmp = File(dir, FILE_NAME + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.writeText(text)
            tmp.delete()
        }
    }

    fun toText(trips: List<TripRecord>): String = buildString {
        append(HEADER).append('\n')
        for (t in trips) {
            append(t.startedAtMs).append('\t')
            append(t.endedAtMs).append('\t')
            append(t.distanceM.toLong()).append('\t')
            append(t.maxSpeedKmh.toLong()).append('\t')
            append(escape(t.destinationName)).append('\n')
        }
    }

    fun parse(text: String): List<TripRecord> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.firstOrNull()?.trim() != HEADER) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 4) return@mapNotNull null
            val start = f[0].toLongOrNull() ?: return@mapNotNull null
            val end = f[1].toLongOrNull() ?: return@mapNotNull null
            val dist = f[2].toDoubleOrNull() ?: return@mapNotNull null
            val speed = f[3].toDoubleOrNull() ?: return@mapNotNull null
            if (end < start || dist < 0.0 || speed < 0.0) return@mapNotNull null
            TripRecord(start, end, dist, speed, f.getOrNull(4)?.let(::unescape) ?: "")
        }
    }

    private fun escape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '%' -> append("%25")
                '\t' -> append("%09")
                '\n' -> append("%0A")
                '\r' -> append("%0D")
                else -> append(c)
            }
        }
    }

    private fun unescape(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val code = s.substring(i + 1, i + 3)
                val decoded = when (code) {
                    "25" -> '%'
                    "09" -> '\t'
                    "0A" -> '\n'
                    "0D" -> '\r'
                    else -> null
                }
                if (decoded != null) {
                    out.append(decoded)
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }
}
