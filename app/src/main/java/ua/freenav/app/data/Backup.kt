package ua.freenav.app.data

import ua.freenav.app.trip.TripLog
import ua.freenav.app.trip.TripRecord
import java.util.Base64

/** Settings and trips from a backup file. */
data class BackupData(val settings: Map<String, String>, val trips: List<TripRecord>)

/**
 * Backup of the app settings (theme, saved places, history, voice) and the trip log
 * as one small UTF-8 text file. No network: the user chooses where to save the file.
 */
object Backup {
    private const val HEADER = "FNUABACKUP1"
    private val ALLOWED = setOf(
        "theme_mode", "headlight_reminder", "trip_log_enabled", "saved_places", "search_history", "voice_name"
    )

    fun encode(settings: Map<String, String>, trips: List<TripRecord>): String = buildString {
        append(HEADER).append('\n')
        for ((k, v) in settings) {
            if (k !in ALLOWED) continue
            append("S ").append(k).append('=').append(b64(v)).append('\n')
        }
        append("T ").append(b64(TripLog.toText(trips))).append('\n')
    }

    fun decode(text: String): BackupData? {
        val lines = text.lines()
        if (lines.firstOrNull()?.trim() != HEADER) return null
        val settings = LinkedHashMap<String, String>()
        var trips: List<TripRecord> = emptyList()
        for (line in lines.drop(1)) {
            if (line.startsWith("S ")) {
                val body = line.removePrefix("S ")
                val eq = body.indexOf('=')
                if (eq <= 0) continue
                val k = body.substring(0, eq)
                if (k !in ALLOWED) continue
                val v = unb64(body.substring(eq + 1)) ?: continue
                settings[k] = v
            } else if (line.startsWith("T ")) {
                val t = unb64(line.removePrefix("T ")) ?: continue
                trips = TripLog.parse(t)
            }
        }
        return BackupData(settings, trips)
    }

    private fun b64(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun unb64(s: String): String? = try {
        String(Base64.getDecoder().decode(s), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }
}
