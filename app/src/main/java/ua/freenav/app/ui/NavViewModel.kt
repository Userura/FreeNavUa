package ua.freenav.app.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.freenav.app.alerts.AlertApi
import ua.freenav.app.alerts.AlertMatcher
import ua.freenav.app.alerts.DistrictIndex
import ua.freenav.app.alerts.RouteAlertState
import ua.freenav.app.alerts.SafeRoute
import ua.freenav.app.alerts.SitrepAlert
import ua.freenav.app.alerts.SitrepParser
import ua.freenav.app.car.CarNavBridge
import ua.freenav.app.car.CarNavState
import ua.freenav.app.location.GeoPoint
import ua.freenav.app.location.LocationEngine
import ua.freenav.app.location.ManualShift
import ua.freenav.app.location.NavState
import ua.freenav.app.navigation.GuidanceState
import ua.freenav.app.navigation.Hazard
import ua.freenav.app.navigation.RouteGuidance
import ua.freenav.app.navigation.VoicePrompter
import ua.freenav.app.obd.ObdClient
import ua.freenav.app.obd.ObdDevice
import ua.freenav.app.obd.ObdState
import ua.freenav.app.offline.AddressIndex
import ua.freenav.app.offline.OfflineData
import ua.freenav.app.offline.OfflineGraph
import ua.freenav.app.offline.OfflineHazards
import ua.freenav.app.offline.OfflineManager
import ua.freenav.app.offline.OfflineRouter
import ua.freenav.app.offline.OfflineUiState
import ua.freenav.app.offline.OfflineSearch
import ua.freenav.app.route.PlaceResult
import ua.freenav.app.route.RouteOption
import ua.freenav.app.route.RouteUiState
import ua.freenav.app.trip.TripLog
import ua.freenav.app.trip.TripRecord
import ua.freenav.app.trip.TripTracker
import ua.freenav.app.ui.theme.ThemeMode
import kotlin.math.abs
import kotlin.math.cos

class NavViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application
    private val engine = LocationEngine(application)
    private val prompter = VoicePrompter(application)
    private val obd = ObdClient()

    val obdState: StateFlow<ObdState> = obd.state

    private val offline = OfflineManager(application)
    val mapsState: StateFlow<OfflineUiState> = offline.state

    @Volatile
    private var guide: RouteGuidance? = null
    private var prompterStarted = false

    @Volatile
    private var allHazards: List<Hazard>? = null
    private var hazardsLoading = false
    private var hazardCenter: GeoPoint? = null

    private val _hazards = MutableStateFlow<List<Hazard>>(emptyList())
    val hazards: StateFlow<List<Hazard>> = _hazards.asStateFlow()

    // ---- Air alerts on the route (alerts.in.ua, needs internet) ----
    private val _routeAlerts = MutableStateFlow(RouteAlertState())
    val routeAlerts: StateFlow<RouteAlertState> = _routeAlerts.asStateFlow()
    private var alertJob: Job? = null
    @Volatile
    private var districtIndex: DistrictIndex? = null
    @Volatile
    private var cachedAlerts: List<SitrepAlert>? = null
    @Volatile
    private var cachedAlertsAtMs = 0L

    /** Position shown on the map and used for guidance (GPS plus manual shift). */
    private val _position = MutableStateFlow<GeoPoint?>(null)
    val position: StateFlow<GeoPoint?> = _position.asStateFlow()
    private var manualOffsetM = 0.0

    @Volatile
    private var searchEngine: OfflineSearch? = null
    private var suggestJob: Job? = null
    private var addressJob: Job? = null

    /** House numbers of the visible map area (labels on the map at high zoom). */
    private val _mapAddresses = MutableStateFlow<List<AddressIndex.MapAddress>>(emptyList())
    val mapAddresses: StateFlow<List<AddressIndex.MapAddress>> = _mapAddresses.asStateFlow()
    @Volatile
    private var router: OfflineRouter? = null

    val state: StateFlow<NavState> = engine.state

    private val _routeState = MutableStateFlow(RouteUiState())
    val routeState: StateFlow<RouteUiState> = _routeState.asStateFlow()

    // ---- Local trip log (opt-in, stored only on this device) ----
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _tripLogEnabled = MutableStateFlow(prefs.getBoolean(KEY_TRIP_LOG, false))
    val tripLogEnabled: StateFlow<Boolean> = _tripLogEnabled.asStateFlow()

    // ---- Theme choice (light / dark / system) ----
    private val _themeMode = MutableStateFlow(ThemeMode.fromKey(prefs.getString(KEY_THEME, null)))
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()
    private val _trips = MutableStateFlow<List<TripRecord>>(emptyList())
    val trips: StateFlow<List<TripRecord>> = _trips.asStateFlow()
    @Volatile
    private var tracker: TripTracker? = null
    private val tripLock = Any()

    private var started = false

    init {
        viewModelScope.launch {
            engine.state.collect { s ->
                val pos = effectivePosition(s)
                _position.value = pos
                val gps = s.position
                if (gps != null && _routeState.value.navigating) {
                    tracker?.onPosition(gps, System.currentTimeMillis(), s.speedMps * 3.6)
                }
                if (pos != null) {
                    if (_routeState.value.navigating) handleGuidance(pos)
                    updateNearbyHazards(pos)
                }
            }
        }
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { TripLog.load(app.filesDir) }
            // Keep a trip that finished before the file was read.
            if (_trips.value.isEmpty()) _trips.value = loaded
        }
        // Cached route/search data must be reloaded after offline files change.
        offline.onFilesChanged = {
            searchEngine = null
            router = null
        }
        viewModelScope.launch {
            offline.refreshLocal()
            offline.checkUpdates()
        }
        // Commands from the car screen (Android Auto).
        CarNavBridge.onStartNavigation = { startNavigation() }
        CarNavBridge.onStopNavigation = { stopNavigation() }
        CarNavBridge.onToggleVoice = { toggleVoice() }
        // State snapshot for the car screen.
        viewModelScope.launch {
            combine(_routeState, _position, engine.state) { rs, pos, nav ->
                CarNavState(
                    position = pos,
                    headingDeg = nav.headingDeg,
                    speedKmh = nav.speedKmh,
                    route = rs.selected?.points ?: emptyList(),
                    destination = rs.destination,
                    destinationName = rs.destinationName,
                    navigating = rs.navigating,
                    guidance = rs.guidance,
                    truckMode = rs.truckMode,
                    routeDistanceM = rs.selected?.distanceM ?: 0.0,
                    routeDurationS = rs.selected?.durationS ?: 0.0,
                    voiceEnabled = rs.voiceEnabled
                )
            }.collect { CarNavBridge.update(it) }
        }
    }

    fun hasPermission(): Boolean = engine.hasLocationPermission()

    fun start() {
        if (started) return
        if (!hasPermission()) return
        started = true
        engine.start()
    }

    fun stop() {
        if (!started) return
        started = false
        engine.stop()
    }

    override fun onCleared() {
        engine.stop()
        prompter.release()
        obd.disconnect()
        CarNavBridge.onStartNavigation = null
        CarNavBridge.onStopNavigation = null
        CarNavBridge.onToggleVoice = null
        alertJob?.cancel()
        suggestJob?.cancel()
        addressJob?.cancel()
        offline.close()
        super.onCleared()
    }

    // ---- Offline data (maps, roads, search) and app updates ----

    fun mapStyleUri(): String = OfflineData.mapStyleUri(app)

    fun setDataUrl(url: String) = offline.setBaseUrl(url)

    fun checkUpdates() = offline.checkUpdates()

    fun downloadFile(id: String) = offline.download(id)

    fun cancelDownload(id: String) = offline.cancel(id)

    fun verifyFile(id: String) = offline.verify(id)

    fun deleteFile(id: String) = offline.delete(id)

    fun downloadAppUpdate() = offline.downloadApp()

    fun installAppUpdate() = offline.installApp()

    // ---- Address search (with the local assistant) ----

    fun setQuery(value: String) {
        val prev = _routeState.value
        if (value == prev.query) return
        // Typing a new query clears the old list and starts live suggestions.
        _routeState.value = prev.copy(
            query = value,
            searchResults = emptyList(),
            suggestions = emptyList(),
            aiNote = "",
            error = ""
        )
        scheduleSuggestions(value)
    }

    private fun scheduleSuggestions(value: String) {
        suggestJob?.cancel()
        val q = value.trim()
        if (q.length < 2 || !OfflineData.hasSearch(app)) return
        suggestJob = viewModelScope.launch {
            delay(220)
            try {
                val outcome = withContext(Dispatchers.IO) {
                    ensureSearchEngine().suggest(q, 7, _position.value)
                }
                val cur = _routeState.value
                if (cur.query.trim() == q && !cur.searching && cur.searchResults.isEmpty()) {
                    _routeState.value = cur.copy(suggestions = outcome.results, aiNote = outcome.note)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Suggestions are optional; the main search shows data errors.
            }
        }
    }

    /** Loads the search engine once (places, places of interest and house addresses). */
    private suspend fun ensureSearchEngine(): OfflineSearch {
        searchEngine?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(this@NavViewModel) {
                searchEngine ?: OfflineData.loadSearch(app).also { searchEngine = it }
            }
        }
    }

    /** Shows or hides house numbers on the map for the visible area. */
    fun loadMapAddresses(south: Double, west: Double, north: Double, east: Double, zoom: Double) {
        if (zoom < MAP_ADDRESS_MIN_ZOOM) {
            addressJob?.cancel()
            if (_mapAddresses.value.isNotEmpty()) _mapAddresses.value = emptyList()
            return
        }
        if (!OfflineData.hasAddresses(app) || !OfflineData.hasSearch(app)) return
        addressJob?.cancel()
        addressJob = viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                try {
                    ensureSearchEngine().addressesInBounds(south, west, north, east, 300)
                } catch (_: Exception) {
                    emptyList()
                }
            }
            _mapAddresses.value = list
        }
    }

    /** Shows a search problem, for example a voice input error. */
    fun reportSearchError(message: String) {
        _routeState.value = _routeState.value.copy(searching = false, error = message)
    }

    fun search() {
        suggestJob?.cancel()
        val query = _routeState.value.query.trim()
        if (query.length < 2) {
            _routeState.value = _routeState.value.copy(error = "Введіть назву адреси (мінімум 2 літери)")
            return
        }
        if (!OfflineData.hasSearch(app)) {
            _routeState.value = _routeState.value.copy(
                searching = false,
                searchResults = emptyList(),
                suggestions = emptyList(),
                error = "Офлайн-пошук недоступний: спочатку завантажте карти на екрані «Карти»"
            )
            return
        }
        _routeState.value = _routeState.value.copy(
            searching = true, error = "", searchResults = emptyList(), suggestions = emptyList()
        )
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    ensureSearchEngine().searchSmart(query, 6, _position.value)
                }
                _routeState.value = _routeState.value.copy(
                    searching = false,
                    searchResults = outcome.results,
                    aiNote = outcome.note,
                    error = if (outcome.results.isEmpty()) {
                        "Адресу не знайдено. Перевірте написання або додайте місто"
                    } else ""
                )
            } catch (e: Exception) {
                _routeState.value = _routeState.value.copy(
                    searching = false,
                    error = "Офлайн-пошук недоступний: ${e.message ?: "помилка даних"}"
                )
            }
        }
    }

    fun selectPlace(place: PlaceResult) {
        suggestJob?.cancel()
        val shortName = place.name.substringBefore(",").trim().ifEmpty { place.name }
        _routeState.value = _routeState.value.copy(
            destination = GeoPoint(place.lat, place.lon),
            destinationName = shortName,
            searchResults = emptyList(),
            suggestions = emptyList(),
            aiNote = "",
            query = shortName,
            error = ""
        )
        requestRoutes()
    }

    fun setDestinationFromMap(lat: Double, lon: Double) {
        suggestJob?.cancel()
        _routeState.value = _routeState.value.copy(
            destination = GeoPoint(lat, lon),
            destinationName = "Точка на карті",
            searchResults = emptyList(),
            suggestions = emptyList(),
            aiNote = "",
            error = ""
        )
        requestRoutes()
    }

    // ---- Route variants ----

    private fun requestRoutes() {
        if (_routeState.value.navigating) stopNavigation()
        clearManualShift()
        val dest = _routeState.value.destination ?: return
        val from = engine.state.value.position
        if (from == null) {
            _routeState.value = _routeState.value.copy(
                error = "Спочатку визначте позицію: потрібен GPS або очікування на карті"
            )
            return
        }
        if (!OfflineData.hasGraph(app)) {
            _routeState.value = _routeState.value.copy(
                error = "Офлайн-маршрути недоступні: спочатку завантажте карти на екрані «Карти»"
            )
            return
        }
        val truck = _routeState.value.truckMode
        val safe = _routeState.value.safeMode
        _routeState.value = _routeState.value.copy(
            loading = true,
            error = "",
            options = emptyList(),
            selectedIndex = 0,
            safeNote = "",
            safeAlerts = false
        )
        viewModelScope.launch {
            try {
                val r = router ?: withContext(Dispatchers.IO) {
                    synchronized(this@NavViewModel) {
                        router ?: OfflineRouter(OfflineData.loadGraph(app)).also { router = it }
                    }
                }
                var alerts: List<SitrepAlert>? = null
                var district: DistrictIndex? = null
                var safeNote = ""
                var raw: List<RouteOption> = emptyList()
                if (safe) {
                    alerts = loadSitrep()
                    when {
                        alerts == null -> {
                            safeNote = SAFE_UNAVAILABLE
                            raw = withContext(Dispatchers.Default) { r.routes(from, dest, truck) }
                        }
                        alerts.isEmpty() -> {
                            safeNote = SAFE_NO_ALERTS
                            raw = withContext(Dispatchers.Default) { r.routes(from, dest, truck) }
                        }
                        else -> {
                            val index = ensureDistrictIndex()
                            district = index
                            val sitrep = alerts
                            // First the normal route. A detour is needed only when the
                            // route crosses an alert district other than the start and
                            // destination districts.
                            val normal = withContext(Dispatchers.Default) { r.routes(from, dest, truck) }
                            val skipped = listOfNotNull(
                                index.find(from.lat, from.lon),
                                index.find(dest.lat, dest.lon)
                            )
                            val crossAlert = withContext(Dispatchers.Default) {
                                val alerted = AlertMatcher.alertedRaions(index.raions, sitrep).map { it.first }
                                normal.flatMap { index.alongRoute(it.points) }
                                    .any { raion -> alerted.any { it === raion } && skipped.none { it === raion } }
                            }
                            if (!crossAlert) {
                                safeNote = SAFE_NOT_ON_ROUTE
                                raw = normal
                            } else {
                                val corridor = normal.flatMap { it.points }
                                val alertCost = withContext(Dispatchers.Default) {
                                    SafeRoute.penalties(r.graph, index, sitrep, from, dest, corridor)
                                }
                                val safeRoutes = if (alertCost == null) emptyList()
                                else withContext(Dispatchers.Default) { r.routes(from, dest, truck, alertCost) }
                                if (safeRoutes.isEmpty()) {
                                    // No detour without alert districts: keep the normal route.
                                    safeNote = SAFE_FALLBACK
                                    raw = normal
                                } else {
                                    safeNote = SAFE_APPLIED
                                    raw = safeRoutes
                                }
                            }
                        }
                    }
                } else {
                    raw = withContext(Dispatchers.Default) { r.routes(from, dest, truck) }
                }
                val sitrep = alerts
                val idx = district
                val options = if (safe && sitrep != null) {
                    withContext(Dispatchers.Default) {
                        raw.map { opt ->
                            opt.copy(
                                alertRaions = if (idx == null) emptyList()
                                else AlertMatcher.match(idx.alongRoute(opt.points), sitrep)
                            )
                        }
                    }
                } else raw
                if (options.isEmpty()) {
                    _routeState.value = _routeState.value.copy(
                        loading = false,
                        safeNote = safeNote,
                        error = if (truck) {
                            "Для вантажівки маршрут не знайдено: немає шляху без грунтовок і обмежень по вазі чи висоті"
                        } else {
                            "Офлайн-маршрут не знайдено: немає зв'язку дорогами між точками"
                        }
                    )
                } else {
                    _routeState.value = _routeState.value.copy(
                        loading = false,
                        options = options,
                        selectedIndex = 0,
                        fitKey = _routeState.value.fitKey + 1,
                        safeNote = safeNote,
                        safeAlerts = safe && sitrep != null
                    )
                }
            } catch (e: Exception) {
                _routeState.value = _routeState.value.copy(
                    loading = false,
                    error = "Офлайн-маршрут недоступний: ${e.message ?: "помилка даних"}"
                )
            }
        }
    }

    fun selectRoute(index: Int) {
        val rs = _routeState.value
        if (index !in rs.options.indices) return
        val next = rs.copy(selectedIndex = index, fitKey = rs.fitKey + 1)
        _routeState.value = next
        if (next.navigating) {
            val option = next.selected ?: return
            guide = RouteGuidance(
                option.points,
                next.destinationName.ifBlank { DEFAULT_DESTINATION },
                allHazards ?: emptyList()
            )
            _routeState.value = next.copy(guidance = GuidanceState(active = true))
            _position.value?.let { handleGuidance(it) }
            if (next.navigating) startAlertPolling()
        }
    }

    // ---- Manual position correction (↑100 / ↓100) ----

    /** Moves the shown position, the arrow and the prompts by [deltaM] (usually ±100 m). */
    fun shiftPosition(deltaM: Double) {
        val s = engine.state.value
        if (s.position == null) return
        val next = ManualShift.clamped(manualOffsetM, deltaM)
        if (next == manualOffsetM) return
        manualOffsetM = next
        _routeState.value = _routeState.value.copy(manualOffsetM = next)
        publishShiftedPosition(s)
    }

    fun resetShift() {
        if (manualOffsetM == 0.0) return
        clearManualShift()
        publishShiftedPosition(engine.state.value)
    }

    private fun clearManualShift() {
        if (manualOffsetM == 0.0) return
        manualOffsetM = 0.0
        _routeState.value = _routeState.value.copy(manualOffsetM = 0.0)
    }

    private fun publishShiftedPosition(s: NavState) {
        val effective = effectivePosition(s)
        _position.value = effective
        if (effective != null && _routeState.value.navigating) handleGuidance(effective)
    }

    /** GPS position moved by the manual offset along the route (or the heading). */
    private fun effectivePosition(s: NavState): GeoPoint? {
        val gps = s.position ?: return null
        val offset = manualOffsetM
        if (offset == 0.0) return gps
        val bearing = if (_routeState.value.navigating) {
            guide?.bearingNear(gps) ?: s.headingDeg
        } else {
            s.headingDeg
        }
        return ManualShift.apply(gps, offset, bearing)
    }

    /** Switches truck mode; an existing route is rebuilt with the new profile. */
    fun setTruckMode(enabled: Boolean) {
        if (_routeState.value.truckMode == enabled) return
        _routeState.value = _routeState.value.copy(truckMode = enabled)
        if (_routeState.value.destination != null) requestRoutes()
    }

    /** Switches safe route mode: the route goes around districts with an alert now. */
    fun setSafeMode(enabled: Boolean) {
        if (_routeState.value.safeMode == enabled) return
        _routeState.value = _routeState.value.copy(safeMode = enabled, safeNote = "", safeAlerts = false)
        if (_routeState.value.destination != null) requestRoutes()
    }

    fun clearRoute() {
        if (_routeState.value.navigating) stopNavigation()
        _routeState.value = _routeState.value.copy(
            destination = null,
            destinationName = "",
            options = emptyList(),
            selectedIndex = 0,
            loading = false,
            error = "",
            searchResults = emptyList(),
            suggestions = emptyList(),
            aiNote = "",
            navigating = false,
            guidance = GuidanceState(),
            safeMode = false,
            safeNote = "",
            safeAlerts = false
        )
    }

    // ---- Turn-by-turn guidance and voice prompts ----

    fun startNavigation() {
        val rs = _routeState.value
        val option = rs.selected ?: return
        ensureHazards()
        guide = RouteGuidance(
            option.points,
            rs.destinationName.ifBlank { DEFAULT_DESTINATION },
            allHazards ?: emptyList()
        )
        ensurePrompter()
        tracker = if (_tripLogEnabled.value) TripTracker(System.currentTimeMillis()) else null
        _routeState.value = rs.copy(
            navigating = true,
            guidance = GuidanceState(active = true),
            error = ""
        )
        _position.value?.let { handleGuidance(it) }
        startAlertPolling()
    }

    fun stopNavigation() {
        finishTrip()
        guide = null
        prompter.stop()
        clearManualShift()
        stopAlertPolling()
        _position.value = effectivePosition(engine.state.value)
        _routeState.value = _routeState.value.copy(
            navigating = false,
            guidance = GuidanceState()
        )
    }

    // ---- Air alerts on the route ----

    /** Checks alerts.in.ua at once and then every minute while navigating. */
    private fun startAlertPolling() {
        alertJob?.cancel()
        _routeAlerts.value = RouteAlertState(loading = true)
        alertJob = viewModelScope.launch {
            while (isActive && _routeState.value.navigating) {
                refreshRouteAlerts()
                delay(ALERT_POLL_MS)
            }
        }
    }

    private fun stopAlertPolling() {
        alertJob?.cancel()
        alertJob = null
        _routeAlerts.value = RouteAlertState()
    }

    /** Loads the district borders from the app assets once. */
    private suspend fun ensureDistrictIndex(): DistrictIndex {
        districtIndex?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(this@NavViewModel) {
                districtIndex ?: DistrictIndex.load(app).also { districtIndex = it }
            }
        }
    }

    /** Current alerts from alerts.in.ua, cached for a minute; null when offline. */
    private suspend fun loadSitrep(): List<SitrepAlert>? {
        val cached = cachedAlerts
        if (cached != null && System.currentTimeMillis() - cachedAlertsAtMs < ALERT_CACHE_MS) return cached
        return try {
            val markdown = withContext(Dispatchers.IO) { AlertApi.fetch() }
            val list = SitrepParser.parse(markdown)
            cachedAlerts = list
            cachedAlertsAtMs = System.currentTimeMillis()
            list
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun refreshRouteAlerts() {
        val option = _routeState.value.selected ?: return
        val points = option.points
        try {
            val index = ensureDistrictIndex()
            val markdown = withContext(Dispatchers.IO) { AlertApi.fetch() }
            val sitrep = SitrepParser.parse(markdown)
            cachedAlerts = sitrep
            cachedAlertsAtMs = System.currentTimeMillis()
            val items = withContext(Dispatchers.Default) {
                AlertMatcher.match(index.alongRoute(points), sitrep)
            }
            if (_routeState.value.navigating) {
                _routeAlerts.value = RouteAlertState(
                    loading = false,
                    checked = true,
                    alerts = items,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (_routeState.value.navigating) {
                _routeAlerts.value = _routeAlerts.value.copy(
                    loading = false,
                    checked = true,
                    error = "Тривоги недоступні: немає зв'язку з alerts.in.ua"
                )
            }
        }
    }

    fun toggleVoice() {
        val enabled = !_routeState.value.voiceEnabled
        if (!enabled) prompter.stop()
        _routeState.value = _routeState.value.copy(voiceEnabled = enabled)
    }

    private fun ensurePrompter() {
        if (prompterStarted) return
        prompterStarted = true
        prompter.start { ukrainian ->
            _routeState.value = _routeState.value.copy(voiceUkrainian = ukrainian)
        }
    }

    // ---- Traffic lights and speed cameras ----

    fun ensureHazards() {
        if (allHazards != null || hazardsLoading) return
        hazardsLoading = true
        viewModelScope.launch {
            try {
                allHazards = withContext(Dispatchers.IO) { OfflineHazards.load(app) }
                _position.value?.let { updateNearbyHazards(it, force = true) }
            } catch (_: Exception) {
                allHazards = emptyList()
            }
        }
    }

    /** Keeps a small set of hazards around the user for the map markers. */
    private fun updateNearbyHazards(pos: GeoPoint, force: Boolean = false) {
        val list = allHazards ?: return
        val prev = hazardCenter
        if (!force && prev != null && OfflineGraph.haversine(prev.lat, prev.lon, pos.lat, pos.lon) < 400.0) return
        hazardCenter = pos
        val dLat = NEARBY_HAZARD_M / 111_320.0
        val dLon = dLat / cos(Math.toRadians(pos.lat)).coerceAtLeast(0.1)
        val out = ArrayList<Hazard>(128)
        for (h in list) {
            if (abs(h.lat - pos.lat) <= dLat && abs(h.lon - pos.lon) <= dLon) out.add(h)
        }
        _hazards.value = if (out.size <= MAX_HAZARDS) {
            out
        } else {
            out.sortedBy { OfflineGraph.haversine(pos.lat, pos.lon, it.lat, it.lon) }.take(MAX_HAZARDS)
        }
    }

    private fun handleGuidance(position: GeoPoint) {
        val g = guide ?: return
        val update = g.onPosition(position)
        val rs = _routeState.value
        if (!rs.navigating) return
        if (rs.voiceEnabled && update.cue != null) prompter.speak(update.cue.text)
        _routeState.value = rs.copy(guidance = update.state)
        if (update.state.arrived) finishTrip()
    }

    // ---- OBD-II telemetry (optional Bluetooth adapter) ----

    fun hasBluetooth(): Boolean = obd.hasBluetooth()

    fun obdDevices(): List<ObdDevice> = obd.bondedDevices()

    fun connectObd(address: String) {
        obd.connect(address, viewModelScope)
    }

    fun disconnectObd() {
        obd.disconnect()
    }

    // ---- Local trip log ----

    fun setThemeMode(mode: ThemeMode) {
        if (_themeMode.value == mode) return
        _themeMode.value = mode
        prefs.edit().putString(KEY_THEME, mode.key).apply()
    }

    fun setTripLogEnabled(enabled: Boolean) {
        if (_tripLogEnabled.value == enabled) return
        _tripLogEnabled.value = enabled
        prefs.edit().putBoolean(KEY_TRIP_LOG, enabled).apply()
        if (!enabled) {
            tracker = null
        } else if (_routeState.value.navigating && tracker == null) {
            tracker = TripTracker(System.currentTimeMillis())
        }
    }

    fun clearTrips() {
        if (_trips.value.isEmpty()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                synchronized(tripLock) {
                    _trips.value = emptyList()
                    TripLog.save(app.filesDir, emptyList())
                }
            }
        }
    }

    /** Stops the current tracker and saves the trip when logging is on. */
    private fun finishTrip() {
        val t = tracker ?: return
        tracker = null
        if (!_tripLogEnabled.value) return
        val record = t.finish(System.currentTimeMillis(), _routeState.value.destinationName) ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                synchronized(tripLock) {
                    val list = (listOf(record) + _trips.value).take(TripLog.MAX_TRIPS)
                    TripLog.save(app.filesDir, list)
                    _trips.value = list
                }
            }
        }
    }

    companion object {
        private const val PREFS_NAME = "freenav"
        private const val KEY_TRIP_LOG = "trip_log_enabled"
        private const val KEY_THEME = "theme_mode"
        private const val DEFAULT_DESTINATION = "місце призначення"
        private const val NEARBY_HAZARD_M = 6000.0
        private const val MAX_HAZARDS = 400
        private const val ALERT_POLL_MS = 60_000L
        private const val ALERT_CACHE_MS = 60_000L
        private const val MAP_ADDRESS_MIN_ZOOM = 16.0
        private const val SAFE_APPLIED = "Тривоги враховано: райони з тривогою обходяться, якщо є об'їзд."
        private const val SAFE_NOT_ON_ROUTE = "Тривоги враховано: маршрут не проходить районами з тривогою."
        private const val SAFE_FALLBACK = "Тривоги враховано: безпечний об'їзд неможливий, маршрут проходить районами з тривогою."
        private const val SAFE_NO_ALERTS = "Тривог в Україні немає."
        private const val SAFE_UNAVAILABLE = "Тривоги недоступні: немає зв'язку з alerts.in.ua. Маршрут без об'їзду."
    }
}
