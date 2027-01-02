package ua.freenav.app.offline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Offline data files live in app storage and are downloaded from the data server.
 * Only the style, fonts, sprites and hazards are bundled in the APK.
 *
 * Each region has its own files: <region>.pmtiles, <region>.fnuag, <region>.fnuai,
 * <region>.fnuap and <region>.fnuah. Several regions can be selected and downloaded
 * together; their maps, search data and road graphs are combined at load time.
 * The old all-Ukraine files keep working as the "all" region (and as a fallback
 * for data downloaded by older app versions).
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
    const val KEY_REGIONS = "region_ids"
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

    /** Regions chosen by the user (or by the first GPS fix). */
    fun selectedRegionIds(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_REGIONS)) {
            return prefs.getString(KEY_REGIONS, "").orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val old = prefs.getString(KEY_REGION, null)
        return if (old.isNullOrBlank()) emptyList() else listOf(old)
    }

    fun setSelectedRegionIds(context: Context, ids: List<String>) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_REGIONS, ids.joinToString(",")).apply()
    }

    /** Returns the files of the selected regions that are on the device, or the old all-Ukraine file. */
    private fun dataFiles(context: Context, extension: String, legacyName: String): List<File> {
        val dir = File(context.filesDir, DIR)
        val out = ArrayList<File>()
        for (id in selectedRegionIds(context)) {
            if (id == ALL_REGION) continue
            val f = File(dir, "$id.$extension")
            if (f.isFile && f.length() > 0) out.add(f)
        }
        if (out.isNotEmpty()) return out
        val legacy = File(dir, legacyName)
        return if (legacy.isFile && legacy.length() > 0) listOf(legacy) else emptyList()
    }

    fun hasGraph(context: Context): Boolean = dataFiles(context, "fnuag", GRAPH_FILE).isNotEmpty()

    fun hasSearch(context: Context): Boolean = dataFiles(context, "fnuai", SEARCH_FILE).isNotEmpty()

    fun hasPois(context: Context): Boolean = dataFiles(context, "fnuap", POIS_FILE).isNotEmpty()

    fun hasAddresses(context: Context): Boolean = dataFiles(context, "fnuah", ADDRESSES_FILE).isNotEmpty()

    fun loadGraph(context: Context): RoadGraph {
        val files = dataFiles(context, "fnuag", GRAPH_FILE)
        if (files.isEmpty()) return OfflineGraph.load(file(context, GRAPH_FILE))
        return MergedGraph.load(files)
    }

    fun loadSearch(context: Context): OfflineSearch {
        val pois = dataFiles(context, "fnuap", POIS_FILE).flatMap { f ->
            f.inputStream().use { OfflineSearch.loadPois(it) }
        }
        val addresses = AddressIndex.loadAll(dataFiles(context, "fnuah", ADDRESSES_FILE))
        val searchFiles = dataFiles(context, "fnuai", SEARCH_FILE)
        if (searchFiles.isEmpty()) {
            return file(context, SEARCH_FILE).inputStream().use { OfflineSearch.load(it, pois, addresses) }
        }
        val places = ArrayList<OfflineSearch.Place>()
        val streets = ArrayList<OfflineSearch.Street>()
        for (f in searchFiles) {
            val (p, s) = f.inputStream().use { OfflineSearch.read(it) }
            places.addAll(p)
            streets.addAll(s)
        }
        return OfflineSearch(places, streets, pois, addresses)
    }

    /**
     * Style URI for MapLibre. With map files present the style has one vector
     * source per selected region, so several regional maps show together.
     */
    fun mapStyleUri(context: Context, dark: Boolean = false): String {
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        val mapFiles = dataFiles(context, "pmtiles", MAP_FILE)
        val target = File(dir, if (dark) STYLE_DARK_FILE else STYLE_FILE)
        val style = if (mapFiles.isNotEmpty()) {
            // MapLibre reads sprites and fonts by random access; APK assets fail there,
            // so copy them to app storage and reference them with file:// URLs.
            val sprites = File(dir, SPRITES_DIR)
            val fonts = File(dir, FONTS_DIR)
            copyAssetDir(context, "$DIR/sprites", sprites)
            copyAssetDir(context, "$DIR/fonts", fonts)
            val styleName = if (dark) "style_dark.json" else "style_light.json"
            val base = context.assets.open("$DIR/$styleName").bufferedReader().use { it.readText() }
                .replace(ASSET_SPRITE, "file://${File(sprites, "light").absolutePath}")
                .replace(ASSET_GLYPHS, "file://${fonts.absolutePath}/{fontstack}/{range}.pbf")
            if (mapFiles.size == 1) {
                base.replace(ASSET_MAP_SOURCE, "pmtiles://file://${mapFiles[0].absolutePath}")
            } else {
                buildRegionStyle(base, mapFiles)
            }
        } else {
            if (dark) BLANK_DARK_STYLE else BLANK_STYLE
        }
        target.writeText(style)
        return "file://${target.absolutePath}"
    }

    /** Duplicates the Protomaps layers for each regional map source. */
    private fun buildRegionStyle(base: String, mapFiles: List<File>): String {
        val root = JSONObject(base)
        val sources = root.getJSONObject("sources")
        val template = sources.getJSONObject("protomaps")
        sources.remove("protomaps")
        for ((idx, f) in mapFiles.withIndex()) {
            val src = JSONObject(template.toString())
            src.put("url", "pmtiles://file://${f.absolutePath}")
            sources.put("protomaps_$idx", src)
        }
        val layers = root.getJSONArray("layers")
        val outLayers = JSONArray()
        for (i in 0 until layers.length()) {
            val layer = layers.getJSONObject(i)
            if (layer.optString("source") == "protomaps") {
                val baseId = layer.getString("id")
                for (idx in mapFiles.indices) {
                    val copy = JSONObject(layer.toString())
                    copy.put("id", "${baseId}_r$idx")
                    copy.put("source", "protomaps_$idx")
                    outLayers.put(copy)
                }
            } else {
                outLayers.put(layer)
            }
        }
        root.put("layers", outLayers)
        return root.toString()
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
