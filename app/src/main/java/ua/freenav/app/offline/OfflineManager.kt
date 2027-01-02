package ua.freenav.app.offline

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ua.freenav.app.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

sealed interface FileStatus {
    /** File is not on the device. */
    data object Missing : FileStatus

    data class Downloading(val bytes: Long, val total: Long) : FileStatus

    /** File is on the device and matches the installed record. */
    data class Installed(val verified: Boolean) : FileStatus

    /** File is on the device, but the server lists a different version. */
    data class UpdateAvailable(val verified: Boolean) : FileStatus

    data class Failed(val message: String) : FileStatus
}

data class OfflineFileUi(val info: DataFile, val status: FileStatus, val regionName: String = "")

data class OfflineUiState(
    val baseUrl: String = "",
    val manifest: OfflineManifest? = null,
    val files: List<OfflineFileUi> = emptyList(),
    val checking: Boolean = false,
    val error: String = "",
    val appUpdate: AppUpdate? = null,
    val appDownload: FileStatus? = null,
    val mapReady: Boolean = false,
    /** Date of the map data from the manifest, e.g. "2027-01-01"; empty if unknown. */
    val mapUpdated: String = "",
    /** Changes when the map file changes, so the map reloads its style. */
    val mapStyleKey: String = "none",
    /** All regions offered by the manifest, including the whole-country set. */
    val regions: List<OfflineRegion> = emptyList(),
    /** Regions selected for download and routing; can contain several neighbors. */
    val selectedRegionIds: List<String> = emptyList(),
    /** First selected region; empty when the user has not chosen one yet. */
    val regionId: String = "",
    val regionName: String = ""
)

/**
 * Downloads, verifies, updates and deletes the offline data pack and the app APK.
 * Files live in filesDir/offline, the app update APK in filesDir/update;
 * metadata is kept in SharedPreferences.
 */
class OfflineManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(OfflineData.PREFS, Context.MODE_PRIVATE)
    private val dataDir = File(context.filesDir, OfflineData.DIR)
    private val updateDir = File(context.filesDir, UPDATE_DIR)

    private val jobs = ConcurrentHashMap<String, Job>()
    private val verifiedIds = ConcurrentHashMap.newKeySet<String>()
    private var verifyJob: Job? = null

    @Volatile
    private var pendingAutoLocation: Pair<Double, Double>? = null

    private val _state = MutableStateFlow(OfflineUiState(baseUrl = dataUrl()))
    val state: StateFlow<OfflineUiState> = _state.asStateFlow()

    /** Called after an installed file is added, changed or deleted. */
    @Volatile
    var onFilesChanged: (() -> Unit)? = null

    fun close() {
        scope.cancel()
    }

    // ---- Local state ----

    /** Reads the cached manifest and shows the files that are already on the device. */
    fun refreshLocal() {
        scope.launch {
            val cached = readCachedManifest()
            _state.update { s -> updateManifest(s, dataUrl(), cached) }
            verifiedIds.clear()
            verifyAll()
        }
    }

    private fun readCachedManifest(): OfflineManifest? {
        val text = prefs.getString(KEY_MANIFEST, null) ?: return null
        return try {
            OfflineManifest.parse(text)
        } catch (_: Exception) {
            null
        }
    }

    /** Builds the region list: regional sets plus the old whole-country files. */
    private fun buildRegions(manifest: OfflineManifest?): List<OfflineRegion> {
        val list = ArrayList<OfflineRegion>()
        list.addAll(manifest?.regions.orEmpty())
        if (manifest != null && manifest.files.isNotEmpty()) {
            list.add(
                OfflineRegion(
                    id = OfflineData.ALL_REGION,
                    name = "Уся Україна",
                    latMin = 44.0, latMax = 52.6, lonMin = 21.9, lonMax = 40.5,
                    files = manifest.files
                )
            )
        }
        return list
    }

    private fun hasLegacyFiles(): Boolean {
        val names = listOf(
            OfflineData.MAP_FILE, OfflineData.GRAPH_FILE, OfflineData.SEARCH_FILE,
            OfflineData.POIS_FILE, OfflineData.ADDRESSES_FILE
        )
        return names.any { name -> File(dataDir, name).let { it.isFile && it.length() > 0 } }
    }

    private fun pickRegion(regions: List<OfflineRegion>, lat: Double, lon: Double): OfflineRegion? {
        val candidates = regions.filter { it.id != OfflineData.ALL_REGION }
        if (candidates.isEmpty()) return null
        val inside = candidates.filter { it.boundsContain(lat, lon) }
        val pool = if (inside.isNotEmpty()) inside else candidates
        return pool.minByOrNull { r ->
            val dLat = r.centerLat - lat
            val dLon = (r.centerLon - lon) * kotlin.math.cos(Math.toRadians(lat))
            dLat * dLat + dLon * dLon
        }
    }

    /** Saved region list; null means the user has not chosen yet. */
    private fun savedRegionIds(): List<String>? {
        if (prefs.contains(OfflineData.KEY_REGIONS)) {
            return prefs.getString(OfflineData.KEY_REGIONS, "").orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        }
        val old = prefs.getString(OfflineData.KEY_REGION, null) ?: return null
        return if (old.isBlank()) emptyList() else listOf(old)
    }

    private fun saveRegionIds(ids: List<String>) {
        prefs.edit().putString(OfflineData.KEY_REGIONS, ids.joinToString(",")).remove(OfflineData.KEY_REGION).apply()
    }

    private fun displayNames(regions: List<OfflineRegion>): String = when {
        regions.isEmpty() -> ""
        regions.size <= 2 -> regions.joinToString(", ") { it.name }
        else -> regions.take(2).joinToString(", ") { it.name } + " + ще ${regions.size - 2}"
    }

    /** Applies a manifest to the state and keeps running downloads and the app APK state. */
    private fun updateManifest(s: OfflineUiState, base: String, manifest: OfflineManifest?): OfflineUiState {
        val regions = buildRegions(manifest)
        var chosen = savedRegionIds()
        if (chosen == null && hasLegacyFiles() && regions.any { it.id == OfflineData.ALL_REGION }) {
            // Files from an older app version stay visible as the whole-country set.
            chosen = listOf(OfflineData.ALL_REGION)
            saveRegionIds(chosen)
        }
        val pending = pendingAutoLocation
        if (chosen == null && pending != null) {
            val pick = pickRegion(regions, pending.first, pending.second)
            if (pick != null) {
                chosen = listOf(pick.id)
                pendingAutoLocation = null
                saveRegionIds(chosen)
            }
        }
        val activeRegions: List<OfflineRegion> = if (chosen == null) {
            // Before the first GPS fix show a default region, but do not save it:
            // the first fix still selects the real region of the user.
            val def = regions.find { it.id == "kyiv" }
                ?: regions.firstOrNull { it.id != OfflineData.ALL_REGION }
            listOfNotNull(def)
        } else {
            val ids = if (chosen.contains(OfflineData.ALL_REGION)) listOf(OfflineData.ALL_REGION) else chosen
            ids.mapNotNull { id -> regions.find { it.id == id } }
        }
        val files = activeRegions.flatMap { region ->
            region.files.map { info ->
                val prev = s.files.find { it.info.id == info.id }?.status
                val status = if (prev is FileStatus.Downloading && jobs.containsKey(info.id)) prev else localStatus(info)
                OfflineFileUi(info, status, region.name)
            }
        }
        val newerApp = manifest?.app?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
        val appDownload = when {
            newerApp == null -> null
            s.appDownload is FileStatus.Downloading && jobs.containsKey(APP_JOB) -> s.appDownload
            else -> downloadedApp(newerApp)
        }
        return updateMap(
            s.copy(
                baseUrl = base, manifest = manifest, files = files, appUpdate = newerApp,
                appDownload = appDownload, mapUpdated = manifest?.updated.orEmpty(),
                regions = regions, selectedRegionIds = activeRegions.map { it.id },
                regionId = activeRegions.firstOrNull()?.id.orEmpty(),
                regionName = displayNames(activeRegions)
            )
        )
    }

    private fun applyRegions(ids: List<String>) {
        saveRegionIds(ids)
        pendingAutoLocation = null
        val manifest = readCachedManifest() ?: _state.value.manifest
        _state.update { s -> updateManifest(s, dataUrl(), manifest) }
        verifyAll()
        onFilesChanged?.invoke()
    }

    /** Selects a single region (or the whole-country set). */
    fun selectRegion(id: String) {
        if (_state.value.regions.none { it.id == id }) return
        applyRegions(listOf(id))
    }

    /** Adds or removes one region from the selection, so several neighbors can be used together. */
    fun toggleRegion(id: String) {
        if (_state.value.regions.none { it.id == id }) return
        val current = _state.value.selectedRegionIds
        val next = when {
            id == OfflineData.ALL_REGION -> if (current.contains(OfflineData.ALL_REGION)) emptyList() else listOf(OfflineData.ALL_REGION)
            current.contains(OfflineData.ALL_REGION) -> listOf(id)
            current.contains(id) -> current - id
            else -> current + id
        }
        applyRegions(next)
    }

    /** Removes the selection so the user can pick regions from scratch. */
    fun clearRegions() = applyRegions(emptyList())

    /** Selects the region for the first GPS fix; never overrides a saved choice. */
    fun selectRegionForLocation(lat: Double, lon: Double) {
        if (savedRegionIds() != null) return
        val pick = pickRegion(_state.value.regions, lat, lon)
        if (pick == null) {
            pendingAutoLocation = lat to lon
            return
        }
        applyRegions(listOf(pick.id))
    }

    private fun localStatus(info: DataFile): FileStatus {
        val f = File(dataDir, info.fileName)
        if (!f.isFile || f.length() == 0L) return FileStatus.Missing
        val recorded = prefs.getString(KEY_SHA + info.id, null)
            ?: return FileStatus.Installed(info.id in verifiedIds)
        if (recorded == info.sha256) {
            if (f.length() != info.sizeBytes) return FileStatus.Failed("Файл пошкоджено: розмір не збігається")
            return FileStatus.Installed(info.id in verifiedIds)
        }
        return FileStatus.UpdateAvailable(info.id in verifiedIds)
    }

    /** Recomputes SHA-256 of every file on the device and compares it with the manifest. */
    private fun verifyAll() {
        verifyJob?.cancel()
        verifyJob = scope.launch {
            for (item in _state.value.files) {
                ensureActive()
                val info = item.info
                if (jobs.containsKey(info.id) || item.status is FileStatus.Downloading) continue
                if (!File(dataDir, info.fileName).isFile) continue
                val before = item.status
                val status = verifyOne(info)
                val current = _state.value.files.find { it.info.id == info.id }?.info ?: continue
                if (current.sha256 != info.sha256) continue
                setStatus(info.id, status)
                if (status is FileStatus.Failed && before !is FileStatus.Failed) onFilesChanged?.invoke()
            }
        }
    }

    /**
     * Checks one file. A file that matches the manifest is marked verified and its hash is
     * recorded; an intact older version stays "update available"; anything else is corrupt.
     */
    private fun verifyOne(info: DataFile): FileStatus {
        val f = File(dataDir, info.fileName)
        if (!f.isFile || f.length() == 0L) {
            verifiedIds.remove(info.id)
            return FileStatus.Missing
        }
        val recorded = prefs.getString(KEY_SHA + info.id, null)
        val sha = try {
            Hashes.sha256(f)
        } catch (_: Exception) {
            null
        }
        if (sha != null && sha == info.sha256 && f.length() == info.sizeBytes) {
            if (recorded != sha) {
                prefs.edit().putString(KEY_SHA + info.id, sha).putLong(KEY_SIZE + info.id, f.length()).apply()
            }
            verifiedIds.add(info.id)
            return FileStatus.Installed(verified = true)
        }
        if (sha != null && recorded != null && recorded != info.sha256 && sha == recorded) {
            verifiedIds.add(info.id)
            return FileStatus.UpdateAvailable(verified = true)
        }
        verifiedIds.remove(info.id)
        prefs.edit().remove(KEY_SHA + info.id).remove(KEY_SIZE + info.id).apply()
        return FileStatus.Failed("Файл пошкоджено: контрольна сума не збігається")
    }

    /** Checks a single file on the device again. */
    fun verify(id: String) {
        val info = _state.value.files.find { it.info.id == id }?.info ?: return
        if (jobs.containsKey(id)) return
        verifiedIds.remove(id)
        setStatus(id, localStatus(info))
        scope.launch {
            val status = verifyOne(info)
            val current = _state.value.files.find { it.info.id == id }?.info ?: return@launch
            if (current.sha256 != info.sha256) return@launch
            setStatus(id, status)
            if (status is FileStatus.Failed) onFilesChanged?.invoke()
        }
    }

    // ---- Update check ----

    fun setBaseUrl(url: String) {
        val normalized = url.trim().trimEnd('/')
        prefs.edit().putString(KEY_BASE_URL, normalized).apply()
        _state.update { it.copy(baseUrl = normalized, error = "") }
    }

    private fun dataUrl(): String = prefs.getString(KEY_BASE_URL, null) ?: BuildConfig.DATA_URL

    fun checkUpdates() {
        if (_state.value.checking) return
        _state.update { it.copy(checking = true, error = "") }
        scope.launch {
            try {
                val base = dataUrl()
                if (base.isBlank()) throw IOException("не вказано адресу сервера даних")
                val text = httpGetText(joinUrl(base, MANIFEST_NAME))
                val manifest = OfflineManifest.parse(text)
                prefs.edit().putString(KEY_MANIFEST, text).apply()
                _state.update { s ->
                    updateManifest(s, base, manifest).copy(checking = false, error = "")
                }
                verifyAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(checking = false, error = "Не вдалося перевірити оновлення: ${friendlyError(e)}")
                }
            }
        }
    }

    // ---- Downloads ----

    fun download(id: String) {
        val info = _state.value.files.find { it.info.id == id }?.info ?: return
        if (jobs.containsKey(id)) return
        val base = dataUrl()
        if (base.isBlank()) {
            setStatus(id, FileStatus.Failed("не вказано адресу сервера даних"))
            return
        }
        val target = File(dataDir, info.fileName)
        val part = File(dataDir, info.fileName + ".part")
        val resume = if (isResumablePart(id, part, info)) part.length() else 0L
        setStatus(id, FileStatus.Downloading(resume, info.sizeBytes))
        jobs[id] = scope.launch {
            try {
                downloadTo(id, joinUrl(base, info.fileName), target, info.sizeBytes, info.sha256) { written ->
                    setStatus(id, FileStatus.Downloading(written, info.sizeBytes))
                }
                prefs.edit().putString(KEY_SHA + id, info.sha256).putLong(KEY_SIZE + id, target.length()).apply()
                verifiedIds.add(id)
                setStatus(id, FileStatus.Installed(verified = true))
                onFilesChanged?.invoke()
            } catch (e: CancellationException) {
                setStatus(id, if (target.isFile) localStatus(info) else FileStatus.Missing)
                throw e
            } catch (e: Exception) {
                setStatus(id, FileStatus.Failed(friendlyError(e)))
            } finally {
                jobs.remove(id, coroutineContext[Job])
            }
        }
    }

    /** Starts all missing, failed or outdated files of the selected regions at once. */
    fun downloadAllSelected() {
        val items = _state.value.files.filter { item ->
            val st = item.status
            (st is FileStatus.Missing || st is FileStatus.Failed || st is FileStatus.UpdateAvailable) &&
                !jobs.containsKey(item.info.id)
        }
        for (item in items) download(item.info.id)
    }

    fun cancel(id: String) {
        jobs[id]?.cancel()
    }

    fun delete(id: String) {
        val info = _state.value.files.find { it.info.id == id }?.info ?: return
        val job = jobs.remove(id)
        job?.cancel()
        scope.launch {
            job?.join()
            verifiedIds.remove(id)
            File(dataDir, info.fileName).delete()
            File(dataDir, info.fileName + ".part").delete()
            prefs.edit().remove(KEY_SHA + id).remove(KEY_SIZE + id).remove(KEY_PART + id).apply()
            setStatus(id, FileStatus.Missing)
            onFilesChanged?.invoke()
        }
    }

    private fun isResumablePart(id: String, part: File, info: DataFile): Boolean =
        part.isFile && part.length() in 1..info.sizeBytes && prefs.getString(KEY_PART + id, null) == info.sha256

    /**
     * Downloads a file with Range resume into "<target>.part", checks its size and SHA-256,
     * then replaces the target. A failed transfer keeps the partial file for the next try.
     * The part file belongs to one SHA-256, so a partial file of an old version is dropped.
     */
    private suspend fun downloadTo(
        id: String,
        url: String,
        target: File,
        size: Long,
        sha: String,
        onProgress: (Long) -> Unit
    ) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        val partKey = KEY_PART + id
        if (part.isFile && (prefs.getString(partKey, null) != sha || part.length() > size)) part.delete()
        prefs.edit().putString(partKey, sha).apply()
        while (true) {
            var existing = if (part.isFile) part.length() else 0L
            if (existing == size) {
                if (Hashes.sha256(part) == sha) break
                part.delete()
                existing = 0L
            }
            onProgress(existing)
            val conn = connect(url, if (existing > 0) existing else null)
            try {
                val code = conn.responseCode
                if (code == 416 && existing > 0) {
                    // The server has no such range (the file changed or the part is too long): start over.
                    part.delete()
                    continue
                }
                if (code != 200 && code != 206) throw IOException("сервер відповів $code")
                if (code == 206) {
                    val start = conn.getHeaderField("Content-Range").orEmpty()
                        .removePrefix("bytes ").substringBefore('-').toLongOrNull()
                    if (start != existing) {
                        part.delete()
                        continue
                    }
                } else {
                    existing = 0L
                }
                var written = existing
                var lastEmit = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(part, existing > 0).use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                            if (written > size) throw IOException("файл більший за очікуваний")
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastEmit >= 200) {
                                lastEmit = now
                                onProgress(written)
                            }
                        }
                    }
                }
                onProgress(written)
                if (written < size) throw IOException("завантаження перервано, спробуйте ще раз")
                break
            } finally {
                conn.disconnect()
            }
        }
        if (part.length() != size) {
            part.delete()
            throw IOException("розмір файлу не збігається")
        }
        if (!Hashes.sha256(part).equals(sha, ignoreCase = true)) {
            part.delete()
            prefs.edit().remove(partKey).apply()
            throw IOException("файл пошкоджено: контрольна сума не збігається")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw IOException("не вдалося зберегти файл")
        prefs.edit().remove(partKey).apply()
    }

    private fun setStatus(id: String, status: FileStatus) {
        _state.update { s ->
            updateMap(s.copy(files = s.files.map {
                if (it.info.id == id) it.copy(status = status) else it
            }))
        }
    }

    private fun updateMap(s: OfflineUiState): OfflineUiState {
        // All downloaded maps of the selected regions, or the old whole-country map.
        val keys = ArrayList<String>()
        for (item in s.files) {
            val info = item.info
            if (!info.fileName.endsWith(".pmtiles")) continue
            val sha = prefs.getString(KEY_SHA + info.id, null) ?: continue
            val size = prefs.getLong(KEY_SIZE + info.id, -1L)
            val f = File(dataDir, info.fileName)
            if (f.isFile && f.length() == size && f.length() > 0) keys.add(info.id + ":" + sha)
        }
        var ready = keys.isNotEmpty()
        var key = if (ready) keys.joinToString("|") else "none"
        if (!ready) {
            // Older downloaded files still work when the selected region is not downloaded yet.
            val legacyFile = File(dataDir, OfflineData.MAP_FILE)
            val legacySha = prefs.getString(KEY_SHA + MAP_ID, null)
            val legacySize = prefs.getLong(KEY_SIZE + MAP_ID, -1L)
            if (legacySha != null && legacyFile.isFile && legacyFile.length() == legacySize && legacyFile.length() > 0) {
                ready = true
                key = "legacy:" + legacySha
            }
        }
        return s.copy(mapReady = ready, mapStyleKey = key)
    }

    // ---- App update ----

    /** The state of the already downloaded APK: verified if it matches the offered update. */
    private fun downloadedApp(app: AppUpdate?): FileStatus? {
        if (app == null) return null
        val f = File(updateDir, APP_FILE_NAME)
        if (!f.isFile || f.length() != app.sizeBytes) return null
        return if (Hashes.sha256(f) == app.sha256) FileStatus.Installed(verified = true) else null
    }

    fun downloadApp() {
        val app = _state.value.appUpdate ?: return
        if (jobs.containsKey(APP_JOB)) return
        val base = dataUrl()
        if (base.isBlank()) {
            _state.update { it.copy(appDownload = FileStatus.Failed("не вказано адресу сервера даних")) }
            return
        }
        _state.update { it.copy(appDownload = FileStatus.Downloading(0, app.sizeBytes)) }
        jobs[APP_JOB] = scope.launch {
            try {
                downloadTo(APP_JOB, joinUrl(base, app.fileName), File(updateDir, APP_FILE_NAME), app.sizeBytes, app.sha256) { written ->
                    _state.update { it.copy(appDownload = FileStatus.Downloading(written, app.sizeBytes)) }
                }
                _state.update { it.copy(appDownload = FileStatus.Installed(verified = true)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(appDownload = FileStatus.Failed(friendlyError(e))) }
            } finally {
                jobs.remove(APP_JOB, coroutineContext[Job])
            }
        }
    }

    /** Opens the system installer for the downloaded APK. */
    fun installApp() {
        val apk = File(updateDir, APP_FILE_NAME)
        if (!apk.isFile) {
            _state.update { it.copy(appDownload = FileStatus.Failed("файл оновлення не знайдено")) }
            return
        }
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                // The system settings screen lets the user allow installs from this app.
                val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(settings)
                return
            }
            val uri = FileProvider.getUriForFile(context, BuildConfig.APPLICATION_ID + ".fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(intent)
        } catch (e: Exception) {
            _state.update {
                it.copy(appDownload = FileStatus.Failed("не вдалося відкрити встановлення: ${e.message ?: "помилка"}"))
            }
        }
    }

    // ---- Network helpers ----

    private fun joinUrl(base: String, name: String): String = base.trimEnd('/') + "/" + name

    /** Opens a connection and follows redirects manually, so headers like Range are kept. */
    private fun connect(url: String, rangeFrom: Long?): HttpURLConnection {
        var current = URL(url)
        var redirects = 0
        while (true) {
            val conn = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "FreeNavUa/${BuildConfig.VERSION_NAME}")
                if (rangeFrom != null && rangeFrom > 0) setRequestProperty("Range", "bytes=$rangeFrom-")
            }
            val code = conn.responseCode
            if (code !in REDIRECT_CODES) return conn
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank() || ++redirects > MAX_REDIRECTS) throw IOException("сервер відповів $code")
            current = URL(current, location)
        }
    }

    private fun httpGetText(url: String): String {
        val conn = connect(url, null)
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("сервер відповів $code")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val b = StringBuilder()
                val buf = CharArray(8192)
                var total = 0
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_MANIFEST_CHARS) throw IOException("список файлів завеликий")
                    b.append(buf, 0, n)
                }
                b.toString()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun friendlyError(e: Exception): String = when (e) {
        is UnknownHostException -> "немає зв'язку з сервером"
        is SocketTimeoutException -> "сервер не відповідає"
        else -> e.message?.takeIf { it.isNotBlank() } ?: "помилка завантаження"
    }

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MANIFEST = "cached_manifest"
        private const val KEY_SHA = "sha_"
        private const val KEY_SIZE = "size_"
        private const val KEY_PART = "part_"
        const val MANIFEST_NAME = "manifest.json"
        private const val MAP_ID = "map"
        private const val UPDATE_DIR = "update"
        private const val APP_FILE_NAME = "FreeNavUa.apk"
        private const val APP_JOB = "__app__"
        private const val MAX_MANIFEST_CHARS = 200_000
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
