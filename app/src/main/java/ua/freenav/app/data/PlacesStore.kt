package ua.freenav.app.data

import ua.freenav.app.location.GeoPoint
import ua.freenav.app.route.PlaceResult

/** A place saved by the user: home, work or any other point. */
data class SavedPlace(val id: Long, val label: String, val lat: Double, val lon: Double)

/**
 * Text codecs for saved places, search history and coordinate input.
 * Pure Kotlin: no Android classes, so the logic is unit-testable.
 */
object PlacesStore {
    private val COORD_RE =
        Regex("^\\s*(-?\\d{1,2}(?:[.,]\\d+)?)\\s*[,;\\s]\\s*(-?\\d{1,3}(?:[.,]\\d+)?)\\s*$")

    /** Parses "50.45, 30.52" (also with a space or semicolon) into a point inside valid ranges. */
    fun parseCoordinates(query: String): GeoPoint? {
        val m = COORD_RE.matchEntire(query) ?: return null
        val lat = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }

    /** Short point name for search results, e.g. "Точка 50.45000, 30.52000". */
    fun coordinateName(lat: Double, lon: Double): String =
        "Точка ${"%.5f".format(java.util.Locale.US, lat)}, ${"%.5f".format(java.util.Locale.US, lon)}"

    fun encodePlaces(list: List<SavedPlace>): String =
        list.joinToString("\n") { p ->
            "${p.id}\t${clean(p.label)}\t${p.lat}\t${p.lon}"
        }

    fun decodePlaces(text: String): List<SavedPlace> =
        text.lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 4) return@mapNotNull null
            val id = f[0].toLongOrNull() ?: return@mapNotNull null
            val lat = f[2].toDoubleOrNull() ?: return@mapNotNull null
            val lon = f[3].toDoubleOrNull() ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            SavedPlace(id, f[1], lat, lon)
        }

    fun encodeHistory(list: List<PlaceResult>): String =
        list.joinToString("\n") { p -> "${clean(p.name)}\t${p.lat}\t${p.lon}" }

    fun decodeHistory(text: String): List<PlaceResult> =
        text.lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 3) return@mapNotNull null
            val lat = f[1].toDoubleOrNull() ?: return@mapNotNull null
            val lon = f[2].toDoubleOrNull() ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
            PlaceResult(f[0], lat, lon)
        }

    private fun clean(s: String): String =
        s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()
}
