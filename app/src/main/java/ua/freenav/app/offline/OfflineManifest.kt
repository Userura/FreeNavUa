package ua.freenav.app.offline

/** One downloadable file of the offline data pack. */
data class DataFile(
    val id: String,
    val name: String,
    val description: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String
)

/** Newer app version offered by the update server. */
data class AppUpdate(
    val versionCode: Int,
    val versionName: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String
)

/**
 * One download region (an oblast, Kyiv, Sevastopol, Crimea, or the whole country).
 * The files are downloaded separately, so the user can keep only the region needed.
 */
data class OfflineRegion(
    val id: String,
    val name: String,
    val latMin: Double,
    val latMax: Double,
    val lonMin: Double,
    val lonMax: Double,
    val files: List<DataFile>
) {
    val centerLat: Double get() = (latMin + latMax) / 2.0
    val centerLon: Double get() = (lonMin + lonMax) / 2.0

    fun boundsContain(lat: Double, lon: Double): Boolean =
        lat in latMin..latMax && lon in lonMin..lonMax
}

/**
 * manifest.json from the data server: the list of offline files, optional regions
 * and an optional app update. Parsed with a small built-in JSON reader so the
 * logic can be tested without Android.
 */
data class OfflineManifest(
    val version: Int,
    val files: List<DataFile>,
    val app: AppUpdate?,
    /** Date of the map data on the server, e.g. "2027-01-01"; empty if unknown. */
    val updated: String = "",
    /** Regional data sets. Empty for old manifests with only global files. */
    val regions: List<OfflineRegion> = emptyList()
) {
    companion object {
        private val SHA_RE = Regex("^[0-9a-f]{64}$")
        private val NAME_RE = Regex("^[A-Za-z0-9._-]+$")

        fun parse(text: String): OfflineManifest {
            val root = MiniJson.parse(text) as? Map<*, *>
                ?: throw IllegalArgumentException("Некоректний список файлів")
            val version = (root["version"] as? Double)?.toInt() ?: 1
            val rawFiles = root["files"] as? List<*>
            val files = rawFiles?.let { parseFiles(it, "У списку немає файлів") }.orEmpty()
            val rawRegions = root["regions"] as? List<*>
            val regions = rawRegions?.map { item ->
                val o = item as? Map<*, *> ?: throw IllegalArgumentException("Некоректний опис регіону")
                val regionFilesRaw = o["files"] as? List<*>
                    ?: throw IllegalArgumentException("У регіоні немає файлів")
                val regionFiles = parseFiles(regionFilesRaw, "У регіоні немає файлів")
                val latMin = requireNumber(o, "latMin")
                val latMax = requireNumber(o, "latMax")
                val lonMin = requireNumber(o, "lonMin")
                val lonMax = requireNumber(o, "lonMax")
                if (latMin >= latMax || lonMin >= lonMax) {
                    throw IllegalArgumentException("Некоректні межі регіону")
                }
                OfflineRegion(
                    id = requireString(o, "id"),
                    name = requireString(o, "name"),
                    latMin = latMin,
                    latMax = latMax,
                    lonMin = lonMin,
                    lonMax = lonMax,
                    files = regionFiles
                )
            }.orEmpty()
            if (files.isEmpty() && regions.isEmpty()) {
                throw IllegalArgumentException("У списку немає файлів")
            }
            if (regions.map { it.id }.distinct().size != regions.size) {
                throw IllegalArgumentException("Повторюються id регіонів")
            }
            val allFileIds = files.map { it.id } + regions.flatMap { r -> r.files.map { it.id } }
            require(allFileIds.distinct().size == allFileIds.size) { "Повторюються id файлів" }
            val allFileNames = files.map { it.fileName } + regions.flatMap { r -> r.files.map { it.fileName } }
            require(allFileNames.distinct().size == allFileNames.size) { "Повторюються назви файлів" }
            val app = (root["app"] as? Map<*, *>)?.let { o ->
                AppUpdate(
                    versionCode = requireSize(o, "versionCode").toInt(),
                    versionName = requireString(o, "versionName"),
                    fileName = requireFileName(o),
                    sizeBytes = requireSize(o, "size"),
                    sha256 = requireSha(o, "sha256")
                )
            }
            val updated = (root["updated"] as? String).orEmpty().trim()
            return OfflineManifest(version, files, app, updated, regions)
        }

        private fun parseFiles(raw: List<*>, emptyMessage: String): List<DataFile> {
            val files = raw.map { item ->
                val o = item as? Map<*, *> ?: throw IllegalArgumentException("Некоректний опис файлу")
                DataFile(
                    id = requireString(o, "id"),
                    name = requireString(o, "name"),
                    description = (o["description"] as? String).orEmpty(),
                    fileName = requireFileName(o),
                    sizeBytes = requireSize(o, "size"),
                    sha256 = requireSha(o, "sha256")
                )
            }
            if (files.isEmpty()) throw IllegalArgumentException(emptyMessage)
            require(files.map { it.id }.distinct().size == files.size) { "Повторюються id файлів" }
            require(files.map { it.fileName }.distinct().size == files.size) { "Повторюються назви файлів" }
            return files
        }

        private fun requireString(o: Map<*, *>, key: String): String =
            (o[key] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw IllegalArgumentException("У списку немає поля «$key»")

        private fun requireNumber(o: Map<*, *>, key: String): Double =
            (o[key] as? Double) ?: throw IllegalArgumentException("Некоректне поле «$key»")

        private fun requireSize(o: Map<*, *>, key: String): Long {
            val v = (o[key] as? Double)?.toLong()
            if (v == null || v <= 0) throw IllegalArgumentException("Некоректне поле «$key»")
            return v
        }

        private fun requireSha(o: Map<*, *>, key: String): String {
            val s = requireString(o, key).lowercase()
            if (!SHA_RE.matches(s)) throw IllegalArgumentException("Некоректна контрольна сума «$key»")
            return s
        }

        private fun requireFileName(o: Map<*, *>): String {
            val name = (o["file"] as? String)?.trim().orEmpty()
            if (!NAME_RE.matches(name) || name.startsWith(".")) {
                throw IllegalArgumentException("Некоректна назва файлу")
            }
            return name
        }
    }
}

/** Minimal JSON reader: objects, arrays, strings, numbers, booleans and null. */
internal object MiniJson {
    fun parse(text: String): Any? {
        val p = Reader(text)
        val value = p.value()
        p.skipSpace()
        if (!p.atEnd()) throw IllegalArgumentException("Зайві символи у JSON")
        return value
    }

    private class Reader(private val s: String) {
        private var i = 0

        fun atEnd(): Boolean = i >= s.length

        fun skipSpace() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            skipSpace()
            if (atEnd()) throw IllegalArgumentException("Несподіваний кінець JSON")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("Некоректний JSON")
            }
        }

        private fun obj(): Map<String, Any?> {
            i++ // {
            val out = LinkedHashMap<String, Any?>()
            skipSpace()
            if (peek() == '}') { i++; return out }
            while (true) {
                skipSpace()
                if (peek() != '"') throw IllegalArgumentException("Некоректний JSON")
                val key = str()
                skipSpace()
                if (peek() != ':') throw IllegalArgumentException("Некоректний JSON")
                i++
                out[key] = value()
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> { i++; return out }
                    else -> throw IllegalArgumentException("Некоректний JSON")
                }
            }
        }

        private fun arr(): List<Any?> {
            i++ // [
            val out = ArrayList<Any?>()
            skipSpace()
            if (peek() == ']') { i++; return out }
            while (true) {
                out.add(value())
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    ']' -> { i++; return out }
                    else -> throw IllegalArgumentException("Некоректний JSON")
                }
            }
        }

        private fun str(): String {
            i++ // opening quote
            val b = StringBuilder()
            while (true) {
                if (atEnd()) throw IllegalArgumentException("Незакритий рядок JSON")
                val c = s[i++]
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> {
                        if (atEnd()) throw IllegalArgumentException("Некоректний JSON")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw IllegalArgumentException("Некоректний JSON")
                                val code = s.substring(i, i + 4).toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Некоректний JSON")
                                b.append(code.toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("Некоректний JSON")
                        }
                    }
                    else -> b.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = i
            if (peek() == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
            return s.substring(start, i).toDoubleOrNull()
                ?: throw IllegalArgumentException("Некоректне число JSON")
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!s.startsWith(word, i)) throw IllegalArgumentException("Некоректний JSON")
            i += word.length
            return result
        }

        private fun peek(): Char? = if (atEnd()) null else s[i]
    }
}
