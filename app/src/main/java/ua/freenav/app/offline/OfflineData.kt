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
    const val POIS_FILE = "pois.fnuap"
    const val ADDRESSES_FILE = "addresses.fnuah"
    private const val ASSET_MAP_SOURCE = "pmtiles://asset://offline/$MAP_FILE"
    private const val ASSET_SPRITE = "asset://offline/sprites/light"
    private const val ASSET_GLYPHS = "asset://offline/fonts/{fontstack}/{range}.pbf"
    private const val SPRITES_DIR = "sprites"
    private const val FONTS_DIR = "fonts"
    private const val STYLE_FILE = "style_map.json"
    private const val STYLE_DARK_FILE = "style_map_dark.json"
    private const val BLANK_STYLE =
        "{\"version\":8,\"sources\":{},\"layers\":[{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"#e2dfda\"}}]}"
    private const val BLANK_DARK_STYLE =
        "{\"version\":8,\"sources\":{},\"layers\":[{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"#1b1d1c\"}}]}"

    private fun file(context: Context, name: String): File = File(File(context.filesDir, DIR), name)

    fun hasGraph(context: Context): Boolean = file(context, GRAPH_FILE).let { it.isFile && it.length() > 0 }

    fun hasSearch(context: Context): Boolean = file(context, SEARCH_FILE).let { it.isFile && it.length() > 0 }

    fun hasPois(context: Context): Boolean = file(context, POIS_FILE).let { it.isFile && it.length() > 0 }

    fun hasAddresses(context: Context): Boolean = file(context, ADDRESSES_FILE).let { it.isFile && it.length() > 0 }

    fun loadGraph(context: Context): OfflineGraph = OfflineGraph.load(file(context, GRAPH_FILE))

    fun loadSearch(context: Context): OfflineSearch {
        val pois = if (hasPois(context)) {
            file(context, POIS_FILE).inputStream().use { OfflineSearch.loadPois(it) }
        } else {
            emptyList()
        }
        val addresses = if (hasAddresses(context)) {
            file(context, ADDRESSES_FILE).inputStream().use { AddressIndex.load(it) }
        } else {
            null
        }
        return file(context, SEARCH_FILE).inputStream().use { OfflineSearch.load(it, pois, addresses) }
    }

    /**
     * Style URI for MapLibre. With the map file present it points the style source
     * to the downloaded pmtiles file; otherwise a blank background style is used.
     */
    fun mapStyleUri(context: Context, dark: Boolean = false): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val mapFile = File(dir, MAP_FILE)
        val target = File(dir, if (dark) STYLE_DARK_FILE else STYLE_FILE)
        val style = if (mapFile.isFile) {
            // MapLibre reads sprites and fonts by random access; APK assets fail there,
            // so copy them to app storage and reference them with file:// URLs.
            val sprites = File(dir, SPRITES_DIR)
            val fonts = File(dir, FONTS_DIR)
            copyAssetDir(context, "$DIR/sprites", sprites)
            copyAssetDir(context, "$DIR/fonts", fonts)
            val styleName = if (dark) "style_dark.json" else "style_light.json"
            context.assets.open("$DIR/$styleName").bufferedReader().use { it.readText() }
                .replace(ASSET_MAP_SOURCE, "pmtiles://file://${mapFile.absolutePath}")
                .replace(ASSET_SPRITE, "file://${File(sprites, "light").absolutePath}")
                .replace(ASSET_GLYPHS, "file://${fonts.absolutePath}/{fontstack}/{range}.pbf")
        } else {
            if (dark) BLANK_DARK_STYLE else BLANK_STYLE
        }
        target.writeText(style)
        return "file://${target.absolutePath}"
    }

    /** Copies an asset directory with its files to app storage, once. */
    private fun copyAssetDir(context: Context, assetPath: String, outDir: File) {
        val marker = File(outDir, ".copied")
        if (marker.isFile) return
        outDir.mkdirs()
        for (name in context.assets.list(assetPath).orEmpty()) {
            val childAsset = "$assetPath/$name"
            if (context.assets.list(childAsset).orEmpty().isNotEmpty()) {
                copyAssetDir(context, childAsset, File(outDir, name))
            } else {
                context.assets.open(childAsset).use { input ->
                    File(outDir, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        marker.writeText("1")
    }
}
