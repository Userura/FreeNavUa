package ua.freenav.app.offline

import android.content.Context
import java.io.File

/**
 * Offline data files live in app storage and are downloaded from the data server.
 * Only the style, fonts, sprites and hazards are bundled in the APK.
 *
 * Each region has its own files: <region>.pmtiles, <region>.fnuag, <region>.fnuai,
 * <region>.fnuap and <region>.fnuah. The old all-Ukraine files keep working as the
 * "all" region (and as a fallback for data downloaded by older app versions).
 */
object OfflineData {
    const val DIR = "offline"
    const val MAP_FILE = "ukraine.pmtiles"
    const val GRAPH_FILE = "roads.fnuag"
    const val SEARCH_FILE = "places.fnuai"
    const val POIS_FILE = "pois.fnuap"
    const val ADDRESSES_FILE = "addresses.fnuah"
    const val ALL_REGION = "all"
    const val PREFS = "freenav_offline"
    const val KEY_REGION = "region_id"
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

    /** Region chosen by the user (or by the first GPS fix); empty when not chosen yet. */
    fun activeRegionId(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_REGION, null).orEmpty()

    fun setActiveRegionId(context: Context, id: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_REGION, id).apply()
    }

    /** Returns the regional file when it is on the device, otherwise the old all-Ukraine file. */
    private fun dataFile(context: Context, extension: String, legacyName: String): File? {
        val dir = File(context.filesDir, DIR)
        val region = activeRegionId(context)
        if (region.isNotBlank() && region != ALL_REGION) {
            val regional = File(dir, "$region.$extension")
            if (regional.isFile && regional.length() > 0) return regional
        }
        val legacy = File(dir, legacyName)
        return if (legacy.isFile && legacy.length() > 0) legacy else null
    }

    fun hasGraph(context: Context): Boolean = dataFile(context, "fnuag", GRAPH_FILE) != null

    fun hasSearch(context: Context): Boolean = dataFile(context, "fnuai", SEARCH_FILE) != null

    fun hasPois(context: Context): Boolean = dataFile(context, "fnuap", POIS_FILE) != null

    fun hasAddresses(context: Context): Boolean = dataFile(context, "fnuah", ADDRESSES_FILE) != null

    fun loadGraph(context: Context): OfflineGraph =
        OfflineGraph.load(dataFile(context, "fnuag", GRAPH_FILE) ?: file(context, GRAPH_FILE))

    fun loadSearch(context: Context): OfflineSearch {
        val pois = dataFile(context, "fnuap", POIS_FILE)?.let { f ->
            f.inputStream().use { OfflineSearch.loadPois(it) }
        } ?: emptyList()
        val addresses = dataFile(context, "fnuah", ADDRESSES_FILE)?.let { AddressIndex.load(it) }
        val searchFile = dataFile(context, "fnuai", SEARCH_FILE) ?: file(context, SEARCH_FILE)
        return searchFile.inputStream().use { OfflineSearch.load(it, pois, addresses) }
    }

    /**
     * Style URI for MapLibre. With the map file present it points the style source
     * to the downloaded pmtiles file; otherwise a blank background style is used.
     */
    fun mapStyleUri(context: Context, dark: Boolean = false): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val mapFile = dataFile(context, "pmtiles", MAP_FILE)
        val target = File(dir, if (dark) STYLE_DARK_FILE else STYLE_FILE)
        val style = if (mapFile != null) {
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
