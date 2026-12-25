package ua.freenav.app.offline

import android.content.Context
import java.io.File

/**
 * Offline data files live in app storage and are downloaded from the data server.
 * Only the style, fonts, sprites and hazards are bundled in the APK.
 */
object OfflineData {
    const val DIR = "offline"
    const val MAP_FILE = "ukraine.pmtiles"
    const val GRAPH_FILE = "roads.fnuag"
    const val SEARCH_FILE = "places.fnuai"
    private const val ASSET_MAP_SOURCE = "pmtiles://asset://offline/$MAP_FILE"
    private const val STYLE_FILE = "style_map.json"
    private const val BLANK_STYLE =
        "{\"version\":8,\"sources\":{},\"layers\":[{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"#e2dfda\"}}]}"

    private fun file(context: Context, name: String): File = File(File(context.filesDir, DIR), name)

    fun hasGraph(context: Context): Boolean = file(context, GRAPH_FILE).let { it.isFile && it.length() > 0 }

    fun hasSearch(context: Context): Boolean = file(context, SEARCH_FILE).let { it.isFile && it.length() > 0 }

    fun loadGraph(context: Context): OfflineGraph = OfflineGraph.load(file(context, GRAPH_FILE))

    fun loadSearch(context: Context): OfflineSearch =
        file(context, SEARCH_FILE).inputStream().use { OfflineSearch.load(it) }

    /**
     * Style URI for MapLibre. With the map file present it points the style source
     * to the downloaded pmtiles file; otherwise a blank background style is used.
     */
    fun mapStyleUri(context: Context): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val mapFile = File(dir, MAP_FILE)
        val target = File(dir, STYLE_FILE)
        val style = if (mapFile.isFile) {
            context.assets.open("$DIR/style_light.json").bufferedReader().use { it.readText() }
                .replace(ASSET_MAP_SOURCE, "pmtiles://file://${mapFile.absolutePath}")
        } else {
            BLANK_STYLE
        }
        target.writeText(style)
        return "file://${target.absolutePath}"
    }
}
