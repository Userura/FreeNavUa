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
import ua.freenav.app.alerts.BackgroundAlerts
import ua.freenav.app.alerts.DistrictIndex
import ua.freenav.app.alerts.RouteAlertState
import ua.freenav.app.alerts.SitrepAlert
import ua.freenav.app.alerts.SitrepParser
import ua.freenav.app.car.CarNavBridge
import ua.freenav.app.car.CarNavState
import ua.freenav.app.data.Backup
import ua.freenav.app.data.PlacesStore
import ua.freenav.app.data.SavedPlace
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

    /** Last map camera (latitude, longitude, zoom): a rotation keeps the same map view. */
    var savedCamera: Triple<Double, Double, Double>? = null

    @Volatile
    private var guide: RouteGuidance? = null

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
    private var routeAlertsJob: Job? = null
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
    private var searchJob: Job? = null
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

    // ---- Saved places, recent searches and the house ahead ----
    private val _savedPlaces = MutableStateFlow(PlacesStore.decodePlaces(prefs.getString(KEY_PLACES, "").orEmpty()))
    val savedPlaces: StateFlow<List<SavedPlace>> = _savedPlaces.asStateFlow()
    private val _history = MutableStateFlow(PlacesStore.decodeHistory(prefs.getString(KEY_HISTORY, "").orEmpty()))
    val history: StateFlow<List<PlaceResult>> = _history.asStateFlow()
    private val _nextAddress = MutableStateFlow("")
    val nextAddress: StateFlow<String> = _nextAddress.asStateFlow()
    private var addressAheadAt: GeoPoint? = null
    private var addressAheadJob: Job? = null
    private var pendingHomePlace: SavedPlace? = null

    // ---- Voice (mute for a while, chosen voice) and ambient light for the theme ----
    private val _voiceMuted = MutableStateFlow(false)
    val voiceMuted: StateFlow<Boolean> = _voiceMuted.asStateFlow()
    private var muteJob: Job? = null
    private val _voiceChoices = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val voiceChoices: StateFlow<List<Pair<String, String>>> = _voiceChoices.asStateFlow()
    private val _voiceName = MutableStateFlow(prefs.getString(KEY_VOICE, "").orEmpty())
    val voiceName: StateFlow<String> = _voiceName.asStateFlow()
    private val _ambientDark = MutableStateFlow(false)
    val ambientDark: StateFlow<Boolean> = _ambientDark.asStateFlow()
    private val _tripLogEnabled = MutableStateFlow(prefs.getBoolean(KEY_TRIP_LOG, false))
    val tripLogEnabled: StateFlow<Boolean> = _tripLogEnabled.asStateFlow()

    // ---- Background alerts (sound notification when the app is closed) ----
    private val _backgroundAlerts = MutableStateFlow(BackgroundAlerts.isEnabled(application))
    val backgroundAlerts: StateFlow<Boolean> = _backgroundAlerts.asStateFlow()

    // ---- Headlight reminder (on after a route is built, while navigating) ----
    private val _headlightReminder = MutableStateFlow(prefs.getBoolean(KEY_HEADLIGHT, false))
    val headlightReminder: StateFlow<Boolean> = _headlightReminder.asStateFlow()
    private var headlightJob: Job? = null

    // ---- Theme choice (light / dark / system) ----
    private val _themeMode = MutableStateFlow(ThemeMode.fromKey(prefs.getString(KEY_THEME, null)))
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()
    private val _trips = MutableStateFlow<List<TripRecord>>(emptyList())
    val trips: StateFlow<List<TripRecord>> = _trips.asStateFlow()
    @Volatile
    private var tracker: TripTracker? = null
    private val tripLock = Any()

    private var started = false
    private var autoRegionChecked = false

    init {
        viewModelScope.launch {
            engine.state.collect { s ->
                val pos = effectivePosition(s)
                _position.value = pos
                val pendingHome = pendingHomePlace
                if (pos != null && pendingHome != null) {
                    pendingHomePlace = null
                    if (!_routeState.value.navigating) openSavedPlace(pendingHome)
                }
                val gps = s.position
                if (gps != null && _routeState.value.navigating) {
                    tracker?.onPosition(gps, System.currentTimeMillis(), s.speedMps * 3.6)
                }
                if (pos != null) {
                    if (!autoRegionChecked) {
                        autoRegionChecked = true
                        // A new user gets the region of the first GPS fix; a saved choice stays.
                        offline.selectRegionForLocation(pos.lat, pos.lon)
                    }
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
            viewModelScope.launch { preloadRouter() }
        }
        viewModelScope.launch {
            offline.refreshLocal()
            offline.checkUpdates()
            // Map the road graph in advance, so the first route builds faster.
            preloadRouter()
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

    /** Re-checks the GPS switch after the user comes back from Settings. */
    fun refreshLocation() {
        if (started) engine.refresh()
    }

    override fun onCleared() {
        engine.stop()
        prompter.release()
        obd.disconnect()
        CarNavBridge.onStartNavigation = null
        CarNavBridge.onStopNavigation = null
        CarNavBridge.onToggleVoice = null
        alertJob?.cancel()
        routeAlertsJob?.cancel()
        headlightJob?.cancel()
        suggestJob?.cancel()
        searchJob?.cancel()
        addressJob?.cancel()
        addressAheadJob?.cancel()
        muteJob?.cancel()
        offline.close()
        super.onCleared()
    }

    // ---- Offline data (maps, roads, search) and app updates ----

    fun mapStyleUri(dark: Boolean = false): String = OfflineData.mapStyleUri(app, dark)

    fun setDataUrl(url: String) = offline.setBaseUrl(url)

    fun checkUpdates() = offline.checkUpdates()

    /** Switches the region whose map, roads and search files are used. */
    fun selectRegion(id: String) = offline.selectRegion(id)
    fun toggleRegion(id: String) = offline.toggleRegion(id)
    fun clearRegions() = offline.clearRegions()
    fun downloadAllSelectedFiles() = offline.downloadAllSelected()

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
        // Typing a new query clears the old list, stops the old search and starts live suggestions.
        searchJob?.cancel()
        _routeState.value = prev.copy(
            query = value,
            searchResults = emptyList(),
            suggestions = emptyList(),
            aiNote = "",
            searching = false,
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
                    ensureSearchEngine().suggest(q, 7, _position.value) {
                        if (!isActive) throw CancellationException("search cancelled")
                        false
                    }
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
                    ensureSearchEngine().addressesInBounds(south, west, north, east, 800)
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
        searchJob?.cancel()
        val query = _routeState.value.query.trim()
        // Coordinates like "50.45, 30.52" work without the offline search files.
        val point = PlacesStore.parseCoordinates(query)
        if (point != null) {
            _routeState.value = _routeState.value.copy(
                searching = false,
                searchResults = listOf(
                    PlaceResult(PlacesStore.coordinateName(point.lat, point.lon), point.lat, point.lon)
                ),
                suggestions = emptyList(),
                aiNote = "ШІ: точка за координатами",
                error = ""
            )
            return
        }
        if (query.length < 2) {
            _routeState.value = _routeState.value.copy(
                searching = false,
                error = "Введіть назву адреси (мінімум 2 літери)"
            )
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
        searchJob = viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    ensureSearchEngine().searchSmart(query, 6, _position.value) {
                        if (!isActive) throw CancellationException("search cancelled")
                        false
                    }
                }
                // The user may have typed a new query while this search was running.
                val cur = _routeState.value
                if (cur.query.trim() != query) return@launch
                _routeState.value = cur.copy(
                    searching = false,
                    searchResults = outcome.results,
                    aiNote = outcome.note,
                    error = if (outcome.results.isEmpty()) {
                        "Адресу не знайдено. Перевірте написання або додайте місто"
                    } else ""
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val cur = _routeState.value
                if (cur.query.trim() != query) return@launch
                _routeState.value = cur.copy(
                    searching = false,
                    error = "Офлайн-пошук недоступний: ${e.message ?: "помилка даних"}"
                )
            }
        }
    }

    fun selectPlace(place: PlaceResult) {
        suggestJob?.cancel()
        searchJob?.cancel()
        rememberPlace(place)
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

    /** Finds and shows places around the user: "аптека біля мене" and similar requests. */
    fun searchNearby(phrase: String) {
        suggestJob?.cancel()
        searchJob?.cancel()
        _routeState.value = _routeState.value.copy(query = phrase)
        search()
    }

    /** Saves the current destination under [label] ("Дім", "Робота" or any other name). */
    fun saveDestinationAsPlace(label: String) {
        val dest = _routeState.value.destination ?: return
        val name = label.trim().ifEmpty { "Місце" }.take(40)
        val list = _savedPlaces.value
        val existing = list.firstOrNull { it.label.equals(name, ignoreCase = true) }
        val next = if (existing != null) {
            list.map { if (it.id == existing.id) it.copy(lat = dest.lat, lon = dest.lon) else it }
        } else {
            list + SavedPlace(System.currentTimeMillis(), name, dest.lat, dest.lon)
        }
        commitPlaces(next.takeLast(MAX_SAVED))
    }

    fun removeSavedPlace(id: Long) = commitPlaces(_savedPlaces.value.filterNot { it.id == id })

    private fun commitPlaces(list: List<SavedPlace>) {
        _savedPlaces.value = list
        prefs.edit().putString(KEY_PLACES, PlacesStore.encodePlaces(list)).apply()
    }

    fun openSavedPlace(place: SavedPlace) = selectPlace(PlaceResult(place.label, place.lat, place.lon))

    fun openHistoryItem(place: PlaceResult) = selectPlace(place)

    fun clearHistory() {
        if (_history.value.isEmpty()) return
        _history.value = emptyList()
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    /** Builds a route to the saved place "Дім" (also used by the home screen widget). */
    fun navigateHome() {
        val home = _savedPlaces.value.firstOrNull { it.label.equals("Дім", ignoreCase = true) } ?: return
        if (engine.state.value.position != null) {
            openSavedPlace(home)
        } else {
            // No GPS fix yet: keep the destination and build the route as soon as the fix arrives.
            pendingHomePlace = home
            _routeState.value = _routeState.value.copy(
                query = home.label,
                destination = GeoPoint(home.lat, home.lon),
                destinationName = home.label,
                searchResults = emptyList(),
                suggestions = emptyList(),
                error = ""
            )
        }
    }

    /** Keeps the last searched places, newest first, without duplicates. */
    private fun rememberPlace(place: PlaceResult) {
        val list = (listOf(place) + _history.value.filterNot {
            it.name.equals(place.name, ignoreCase = true) &&
                abs(it.lat - place.lat) < 1e-6 && abs(it.lon - place.lon) < 1e-6
        }).take(MAX_HISTORY)
        _history.value = list
        prefs.edit().putString(KEY_HISTORY, PlacesStore.encodeHistory(list)).apply()
    }

    fun setDestinationFromMap(lat: Double, lon: Double) {
        suggestJob?.cancel()
        searchJob?.cancel()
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
        // Building a route turns the headlight reminder on.
        setHeadlightReminder(true)
        val truck = _routeState.value.truckMode
        _routeState.value = _routeState.value.copy(
            loading = true,
            error = "",
            options = emptyList(),
            selectedIndex = 0,
            alertsChecked = false,
            alertsNote = ""
        )
        viewModelScope.launch {
            try {
                val r = ensureRouter()
                val options = withContext(Dispatchers.Default) { r.routes(from, dest, truck) }
                if (options.isEmpty()) {
                    _routeState.value = _routeState.value.copy(
                        loading = false,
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
                        fitKey = _routeState.value.fitKey + 1
                    )
                    checkRouteAlerts()
                }
            } catch (e: Exception) {
                _routeState.value = _routeState.value.copy(
                    loading = false,
                    error = "Офлайн-маршрут недоступний: ${e.message ?: "помилка даних"}"
                )
            }
        }
    }

    /** Maps the road graph once in the background. */
    private suspend fun preloadRouter() {
        if (router != null || !OfflineData.hasGraph(app)) return
        try {
            withContext(Dispatchers.IO) {
                synchronized(this@NavViewModel) {
                    if (router == null) router = OfflineRouter(OfflineData.loadGraph(app))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The route request reports data errors to the user.
        }
    }

    private suspend fun ensureRouter(): OfflineRouter {
        router?.let { return it }
        return withContext(Dispatchers.IO) {
            synchronized(this@NavViewModel) {
                router ?: OfflineRouter(OfflineData.loadGraph(app)).also { router = it }
            }
        }
    }

    /**
     * Shows which alert districts each route goes through. The route is not
     * changed: this is information only.
     */
    private fun checkRouteAlerts() {
        routeAlertsJob?.cancel()
        routeAlertsJob = viewModelScope.launch {
            val shown = _routeState.value.options
            if (shown.isEmpty()) return@launch
            val alerts = loadSitrep()
            val now = _routeState.value
            if (now.options.map { it.points } != shown.map { it.points }) return@launch
            if (alerts == null) {
                _routeState.value = now.copy(alertsChecked = true, alertsNote = ALERTS_UNAVAILABLE)
                return@launch
            }
            if (alerts.isEmpty()) {
                _routeState.value = now.copy(alertsChecked = true, alertsNote = NO_ALERTS_IN_UKRAINE)
                return@launch
            }
            val index = ensureDistrictIndex()
            val annotated = withContext(Dispatchers.Default) {
                shown.map { opt ->
                    opt.copy(alertRaions = AlertMatcher.match(index.alongRoute(opt.points), alerts))
                }
            }
            val latest = _routeState.value
            if (latest.options.map { it.points } == shown.map { it.points }) {
                _routeState.value = latest.copy(options = annotated, alertsChecked = true, alertsNote = "")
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

    fun clearRoute() {
        if (_routeState.value.navigating) stopNavigation()
        stopHeadlightReminder()
        searchJob?.cancel()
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
            searching = false,
            navigating = false,
            guidance = GuidanceState(),
            alertsChecked = false,
            alertsNote = ""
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
        engine.setFastUpdates(true)
        _nextAddress.value = ""
        addressAheadAt = null
        tracker = if (_tripLogEnabled.value) TripTracker(System.currentTimeMillis()) else null
        _routeState.value = rs.copy(
            navigating = true,
            guidance = GuidanceState(active = true),
            error = ""
        )
        _position.value?.let { handleGuidance(it) }
        startAlertPolling()
        startHeadlightReminder()
    }

    fun stopNavigation() {
        finishTrip()
        _nextAddress.value = ""
        addressAheadAt = null
        addressAheadJob?.cancel()
        guide = null
        prompter.stop()
        engine.setFastUpdates(false)
        clearManualShift()
        stopAlertPolling()
        stopHeadlightReminder()
        _position.value = effectivePosition(engine.state.value)
        _routeState.value = _routeState.value.copy(
            navigating = false,
            guidance = GuidanceState()
        )
    }

    // ---- Headlight reminder ----

    /** Turns the reminder on or off; the choice is saved on the device. */
    fun setHeadlightReminder(enabled: Boolean) {
        if (_headlightReminder.value != enabled) {
            _headlightReminder.value = enabled
            prefs.edit().putBoolean(KEY_HEADLIGHT, enabled).apply()
        }
        if (enabled) {
            if (_routeState.value.navigating) startHeadlightReminder()
        } else {
            stopHeadlightReminder()
        }
    }

    /** Reminds right at the start and then every 10 minutes while navigating. */
    private fun startHeadlightReminder() {
        headlightJob?.cancel()
        headlightJob = null
        if (!_headlightReminder.value || !_routeState.value.navigating) return
        promptHeadlights()
        headlightJob = viewModelScope.launch {
            while (isActive && _routeState.value.navigating && _headlightReminder.value) {
                delay(HEADLIGHT_REMIND_MS)
                if (!_routeState.value.navigating || !_headlightReminder.value) break
                promptHeadlights()
            }
        }
    }

    private fun stopHeadlightReminder() {
        headlightJob?.cancel()
        headlightJob = null
    }

    private fun promptHeadlights() {
        speak(HEADLIGHT_PROMPT)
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

    /** Silences voice prompts for [minutes] minutes; text prompts stay on screen. */
    fun muteVoiceFor(minutes: Int) {
        muteJob?.cancel()
        _voiceMuted.value = true
        prompter.stop()
        muteJob = viewModelScope.launch {
            delay(minutes * 60_000L)
            _voiceMuted.value = false
            muteJob = null
        }
    }

    fun unmuteVoice() {
        muteJob?.cancel()
        muteJob = null
        _voiceMuted.value = false
    }

    /** Saves the chosen TTS voice on the device; an empty name means the system voice. */
    fun setVoiceName(name: String) {
        if (_voiceName.value == name) return
        _voiceName.value = name
        prefs.edit().putString(KEY_VOICE, name).apply()
        prompter.setPreferredVoice(name.ifBlank { null })
    }

    /** Starts the TTS engine when needed and lists its Ukrainian voices. */
    fun loadVoiceChoices() {
        ensurePrompter()
        if (prompter.isReady()) _voiceChoices.value = prompter.voices()
    }

    fun setAmbientDark(dark: Boolean) {
        if (_ambientDark.value != dark) _ambientDark.value = dark
    }

    private fun speak(text: String) {
        if (_voiceMuted.value) return
        if (_routeState.value.voiceEnabled) prompter.speak(text)
    }

    private fun ensurePrompter() {
        prompter.setPreferredVoice(_voiceName.value.ifBlank { null })
        // start() does nothing when the engine is running; after a failed start it tries again.
        prompter.start { ukrainian ->
            _routeState.value = _routeState.value.copy(voiceUkrainian = ukrainian)
            _voiceChoices.value = prompter.voices()
        }
        if (prompter.isReady()) _voiceChoices.value = prompter.voices()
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
        if (rs.voiceEnabled && update.cue != null) speak(update.cue.text)
        _routeState.value = rs.copy(guidance = update.state)
        if (update.state.arrived) finishTrip() else updateAddressAhead(position)
    }

    /** Shows the house number about 25 m ahead on the route (needs house address data). */
    private fun updateAddressAhead(pos: GeoPoint) {
        if (!OfflineData.hasAddresses(app) || !OfflineData.hasSearch(app)) return
        val prev = addressAheadAt
        if (prev != null && OfflineGraph.haversine(prev.lat, prev.lon, pos.lat, pos.lon) < 20.0) return
        addressAheadAt = pos
        val bearing = guide?.bearingNear(pos) ?: engine.state.value.headingDeg
        val ahead = ManualShift.apply(pos, 25.0, bearing)
        addressAheadJob?.cancel()
        addressAheadJob = viewModelScope.launch {
            val label = withContext(Dispatchers.IO) {
                try {
                    ensureSearchEngine().nearestAddress(ahead.lat, ahead.lon, 45.0)
                } catch (_: Exception) {
                    null
                }
            }
            if (_routeState.value.navigating) _nextAddress.value = label.orEmpty()
        }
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

    fun setBackgroundAlertsEnabled(enabled: Boolean) {
        if (_backgroundAlerts.value == enabled) return
        _backgroundAlerts.value = enabled
        BackgroundAlerts.setEnabled(app, enabled)
    }

    // ---- Backup of settings and trips (the user picks the file location) ----

    fun exportBackup(): String {
        val keys = listOf("theme_mode", "headlight_reminder", "trip_log_enabled", "saved_places", "search_history")
        val settings = LinkedHashMap<String, String>()
        for (k in keys) {
            val v = prefs.getString(k, null)
            if (v != null) settings[k] = v
        }
        settings["voice_name"] = _voiceName.value
        return Backup.encode(settings, _trips.value)
    }

    /** Restores settings and trips from backup text. Returns a message for the user. */
    fun importBackup(text: String): String {
        val data = Backup.decode(text) ?: return "Не вдалося прочитати копію: невідомий формат файлу"
        val e = prefs.edit()
        for ((k, v) in data.settings) e.putString(k, v)
        e.apply()
        _themeMode.value = ThemeMode.fromKey(prefs.getString(KEY_THEME, null))
        _headlightReminder.value = prefs.getBoolean(KEY_HEADLIGHT, false)
        _tripLogEnabled.value = prefs.getBoolean(KEY_TRIP_LOG, false)
        _savedPlaces.value = PlacesStore.decodePlaces(prefs.getString(KEY_PLACES, "").orEmpty())
        _history.value = PlacesStore.decodeHistory(prefs.getString(KEY_HISTORY, "").orEmpty())
        _voiceName.value = prefs.getString(KEY_VOICE, "").orEmpty()
        prompter.setPreferredVoice(_voiceName.value.ifBlank { null })
        _trips.value = data.trips
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                synchronized(tripLock) { TripLog.save(app.filesDir, data.trips) }
            }
        }
        return "Копію відновлено: місць ${_savedPlaces.value.size}, поїздок ${data.trips.size}"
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
        private const val KEY_HEADLIGHT = "headlight_reminder"
        private const val HEADLIGHT_REMIND_MS = 10 * 60_000L
        private const val HEADLIGHT_PROMPT = "Увімкніть фари"
        private const val ALERT_POLL_MS = 60_000L
        private const val ALERT_CACHE_MS = 60_000L
        private const val MAP_ADDRESS_MIN_ZOOM = 15.0
        private const val KEY_PLACES = "saved_places"
        private const val KEY_HISTORY = "search_history"
        private const val MAX_SAVED = 30
        private const val MAX_HISTORY = 12
        private const val KEY_VOICE = "voice_name"
        private const val ALERTS_UNAVAILABLE = "Тривоги недоступні: немає зв'язку з alerts.in.ua."
        private const val NO_ALERTS_IN_UKRAINE = "Тривог в Україні немає."
    }
}
