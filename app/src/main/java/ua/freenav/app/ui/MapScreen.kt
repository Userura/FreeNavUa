package ua.freenav.app.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import ua.freenav.app.BuildConfig
import ua.freenav.app.R
import ua.freenav.app.alerts.AlertLevel
import ua.freenav.app.alerts.BackgroundAlerts
import ua.freenav.app.alerts.RouteAlertItem
import ua.freenav.app.alerts.RouteAlertState
import ua.freenav.app.location.NavState
import ua.freenav.app.location.SignalStatus
import ua.freenav.app.map.MapController
import ua.freenav.app.navigation.RouteGuidance
import ua.freenav.app.navigation.TurnDirection
import ua.freenav.app.obd.ObdDevice
import ua.freenav.app.offline.FileStatus
import ua.freenav.app.offline.OfflineFileUi
import ua.freenav.app.offline.OfflineUiState
import ua.freenav.app.obd.ObdState
import ua.freenav.app.route.RouteAdvisor
import ua.freenav.app.route.RouteUiState
import ua.freenav.app.trip.TripRecord
import ua.freenav.app.ui.theme.BlurBehind
import ua.freenav.app.ui.theme.ThemeMode
import ua.freenav.app.ui.theme.rememberIsDarkTheme
import androidx.compose.foundation.isSystemInDarkTheme
import ua.freenav.app.ui.theme.acrylicBorder
import ua.freenav.app.ui.theme.acrylicDialogColor
import ua.freenav.app.ui.theme.acrylicBottomPanelColor
import ua.freenav.app.ui.theme.acrylicSurfaceColor
import ua.freenav.app.ui.theme.isDarkColors
import ua.freenav.app.ui.theme.glassButtonBorder
import ua.freenav.app.ui.theme.glassSwitchColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

private val UKRAINE_CENTER = LatLng(50.45, 30.52)
// 3D view: buildings get height and the camera is tilted on close zooms.
private const val TILT_3D = 50.0
private const val TILT_MIN_ZOOM = 14.5

@Composable
fun MapScreen(viewModel: NavViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val routeState by viewModel.routeState.collectAsStateWithLifecycle()
    val hazards by viewModel.hazards.collectAsStateWithLifecycle()
    val routeAlerts by viewModel.routeAlerts.collectAsStateWithLifecycle()
    val position by viewModel.position.collectAsStateWithLifecycle()
    val tripLogEnabled by viewModel.tripLogEnabled.collectAsStateWithLifecycle()
    val backgroundAlerts by viewModel.backgroundAlerts.collectAsStateWithLifecycle()
    val headlightReminder by viewModel.headlightReminder.collectAsStateWithLifecycle()
    val trips by viewModel.trips.collectAsStateWithLifecycle()
    val obdState by viewModel.obdState.collectAsStateWithLifecycle()
    val mapsState by viewModel.mapsState.collectAsStateWithLifecycle()
    val mapAddresses by viewModel.mapAddresses.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val savedPlaces by viewModel.savedPlaces.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val nextAddress by viewModel.nextAddress.collectAsStateWithLifecycle()
    val voiceMuted by viewModel.voiceMuted.collectAsStateWithLifecycle()
    val voiceChoices by viewModel.voiceChoices.collectAsStateWithLifecycle()
    val voiceName by viewModel.voiceName.collectAsStateWithLifecycle()
    val ambientDark by viewModel.ambientDark.collectAsStateWithLifecycle()
    val darkTheme = rememberIsDarkTheme(themeMode, ambientDark)
    // Landscape (phone on a car holder): lists and the bottom panel get shorter,
    // so the map keeps its visible area.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Dialogs survive rotation (phone on a car holder): the state is saved.
    var showTrips by rememberSaveable { mutableStateOf(false) }
    var showObd by rememberSaveable { mutableStateOf(false) }
    var showMaps by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showSavePlace by rememberSaveable { mutableStateOf(false) }
    var showLocationDialog by rememberSaveable { mutableStateOf(false) }
    var showBackgroundLocationDialog by rememberSaveable { mutableStateOf(false) }
    var showNotificationDeniedDialog by rememberSaveable { mutableStateOf(false) }
    var locationPromptDismissed by rememberSaveable { mutableStateOf(false) }
    val openLocationSettings: () -> Unit = {
        showLocationDialog = false
        val opened = runCatching {
            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        }.isSuccess
        if (!opened) {
            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    // Voice input for the search field (Ukrainian, on-device when available).
    val voice = remember { VoiceInput(context) }
    DisposableEffect(Unit) { onDispose { voice.stop() } }
    var listening by remember { mutableStateOf(false) }
    val startVoice: () -> Unit = {
        listening = true
        voice.start(
            onText = { text ->
                listening = false
                focusManager.clearFocus()
                viewModel.setQuery(text)
                viewModel.search()
            },
            onError = { message ->
                listening = false
                viewModel.reportSearchError(message)
            }
        )
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVoice()
        else viewModel.reportSearchError("Голосовий ввід недоступний: немає дозволу на мікрофон")
    }
    // True when the user has not allowed Bluetooth: the dialog then explains it
    // instead of showing an empty list of paired devices.
    var btDenied by remember { mutableStateOf(false) }
    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        btDenied = !granted
        showObd = true
    }
    // Background alerts get a fresh position themselves; in the background they need the
    // "Allow all the time" location permission. Without it the user is sent to settings.
    fun enableBackgroundAlerts() {
        viewModel.setBackgroundAlertsEnabled(true)
        if (context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            showBackgroundLocationDialog = true
        }
    }
    // Android 13+: ask for the notification permission first.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) enableBackgroundAlerts() else showNotificationDeniedDialog = true
    }
    val toggleBackgroundAlerts: (Boolean) -> Unit = { on ->
        if (!on) {
            viewModel.setBackgroundAlertsEnabled(false)
        } else if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!BackgroundAlerts.notificationsEnabled(context)) {
            // Notifications are turned off for the app in system settings (all versions).
            showNotificationDeniedDialog = true
        } else {
            enableBackgroundAlerts()
        }
    }
    // Backup: the system file picker lets the user choose where to save or what to open.
    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(viewModel.exportBackup().toByteArray(Charsets.UTF_8))
                } != null
            }.getOrDefault(false)
            Toast.makeText(
                context,
                if (ok) "Копію збережено" else "Не вдалося зберегти файл",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            val message = if (text == null) "Не вдалося прочитати файл" else viewModel.importBackup(text)
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val openObd = {
        btDenied = false
        if (Build.VERSION.SDK_INT >= 31 &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            showObd = true
        }
    }

    val controller = remember { MapController(context) }
    val mapViewHolder = remember { mutableStateOf<MapView?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // Saved across rotation (phone on a car holder): the same map view stays on screen.
    var follow by rememberSaveable { mutableStateOf(true) }
    // True after the user sets the zoom by hand: following keeps that zoom.
    var userZoom by rememberSaveable { mutableStateOf(false) }
    // 3D view is on by default: tilted camera and 3D buildings on close zooms.
    var is3d by rememberSaveable { mutableStateOf(true) }
    var hasPermission by remember { mutableStateOf(viewModel.hasPermission()) }
    // Camera position for a point: keeps the current bearing and tilts in 3D mode.
    fun tiltedPosition(target: LatLng, zoom: Double, bearing: Double): CameraPosition =
        CameraPosition.Builder()
            .target(target)
            .zoom(zoom)
            .tilt(if (is3d && zoom >= TILT_MIN_ZOOM) TILT_3D else 0.0)
            .bearing(bearing)
            .build()
    // Centers the map on the user and turns following back on.
    val centerOnMe: () -> Unit = {
        follow = true
        userZoom = false
        val p = position
        val m = map
        if (p != null && m != null) {
            val zoom = max(m.cameraPosition?.zoom ?: 15.0, 15.0)
            val bearing = m.cameraPosition?.bearing ?: 0.0
            m.animateCamera(
                CameraUpdateFactory.newCameraPosition(tiltedPosition(LatLng(p.lat, p.lon), zoom, bearing)),
                650
            )
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasPermission = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            viewModel.hasPermission()
        if (hasPermission) {
            viewModel.start()
        } else {
            // The system will not show the permission dialog again: open app settings.
            val activity = context as? Activity
            val canAsk = activity != null && (
                activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
                    activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
                )
            if (activity != null && !canAsk) {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        }
    }

    // Load the list of Ukrainian TTS voices when the settings dialog opens.
    LaunchedEffect(showSettings) {
        if (showSettings) viewModel.loadVoiceChoices()
    }

    LaunchedEffect(Unit) {
        viewModel.ensureHazards()
        if (hasPermission) viewModel.start()
        else permissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    // On launch (and when the switch changes) check GPS and offer to turn it on.
    LaunchedEffect(hasPermission, state.locationEnabled, state.gpsEnabled, locationPromptDismissed) {
        if (hasPermission && !locationPromptDismissed &&
            (!state.locationEnabled || !state.gpsEnabled)
        ) {
            showLocationDialog = true
        }
    }

    // Smooth arrow movement: animated position and animated bearing.
    LaunchedEffect(position, state.accuracyM) {
        val p = position ?: return@LaunchedEffect
        controller.moveTo(p.lat, p.lon, state.headingDeg, state.accuracyM)
    }
    LaunchedEffect(state.headingDeg) {
        if (position != null && state.hasHeading) {
            controller.rotateTo(state.headingDeg)
        }
    }

    // Draw route variants on the map.
    LaunchedEffect(routeState.options, routeState.selectedIndex, routeState.destination) {
        controller.setRoutes(routeState.options, routeState.selectedIndex, routeState.destination)
    }

    // Draw traffic lights and speed cameras near the user.
    LaunchedEffect(hazards) {
        controller.setHazards(hazards)
    }

    // Draw house numbers on the map.
    LaunchedEffect(mapAddresses) {
        controller.setAddresses(mapAddresses)
    }

    // Fit the camera to the selected route when a route is built or picked.
    LaunchedEffect(routeState.fitKey) {
        val selected = routeState.selected ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        val points = selected.points.map { LatLng(it.lat, it.lon) }
        if (points.size < 2) return@LaunchedEffect
        follow = false
        userZoom = false
        m.animateCamera(
            CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), 140),
            800
        )
    }

    // During navigation the camera follows the user.
    LaunchedEffect(routeState.navigating) {
        if (routeState.navigating) {
            follow = true
            userZoom = false
        }
    }

    // Camera follows the user when "Слідувати" is on.
    LaunchedEffect(position, follow, is3d) {
        val p = position ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        if (!follow) return@LaunchedEffect
        val current = m.cameraPosition
        val curZoom = current?.zoom ?: 16.0
        val zoom = if (userZoom) curZoom else max(curZoom, 15.0)
        val bearing = current?.bearing ?: 0.0
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(tiltedPosition(LatLng(p.lat, p.lon), zoom, bearing)),
            900
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MapView(ctx).apply {
                    mapViewHolder.value = this
                    onCreate(null)
                    onStart()
                    onResume()
                    getMapAsync { m ->
                        map = m
                        controller.attach(m)
                        m.uiSettings.apply {
                            isLogoEnabled = false
                            isCompassEnabled = false
                            isAttributionEnabled = true
                            setAttributionMargins(12, 12, 12, 12)
                            // 3D view: two-finger tilt and rotation.
                            isTiltGesturesEnabled = true
                            isRotateGesturesEnabled = true
                        }
                        // After a rotation the map comes back to the same place and zoom.
                        val cam = viewModel.savedCamera
                            ?: Triple(UKRAINE_CENTER.latitude, UKRAINE_CENTER.longitude, 6.0)
                        m.cameraPosition = CameraPosition.Builder()
                            .target(LatLng(cam.first, cam.second))
                            .zoom(cam.third)
                            .tilt(if (is3d && cam.third >= TILT_MIN_ZOOM) TILT_3D else 0.0)
                            .build()
                        // Long press on the map sets the destination point.
                        m.addOnMapLongClickListener { latLng ->
                            focusManager.clearFocus()
                            viewModel.setDestinationFromMap(latLng.latitude, latLng.longitude)
                            true
                        }
                        // After each camera move save the view and load house numbers of the visible area.
                        m.addOnCameraIdleListener {
                            val idle = m.cameraPosition
                            val target = idle?.target
                            if (idle != null && target != null) {
                                viewModel.savedCamera = Triple(target.latitude, target.longitude, idle.zoom.toDouble())
                            }
                            val b = m.projection?.visibleRegion?.latLngBounds ?: return@addOnCameraIdleListener
                            viewModel.loadMapAddresses(
                                b.latitudeSouth, b.longitudeWest,
                                b.latitudeNorth, b.longitudeEast,
                                (m.cameraPosition?.zoom ?: 0f).toDouble()
                            )
                        }
                    }
                }
            }
        )

        // Load the map style when the map view is ready, when map data changes
        // and when the app theme switches between light and dark.
        LaunchedEffect(map, mapsState.mapStyleKey, darkTheme) {
            val m = map ?: return@LaunchedEffect
            m.setStyle(Style.Builder().fromUri(viewModel.mapStyleUri(darkTheme))) { style ->
                controller.onStyleLoaded(style)
                val rs = viewModel.routeState.value
                controller.setRoutes(rs.options, rs.selectedIndex, rs.destination)
                controller.setHazards(viewModel.hazards.value)
                controller.setAddresses(viewModel.mapAddresses.value)
            }
        }

        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                val view = mapViewHolder.value ?: return@LifecycleEventObserver
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> view.onPause()
                    Lifecycle.Event.ON_RESUME -> {
                        view.onResume()
                        // The user may have changed the GPS switch or the permission in Settings.
                        hasPermission = viewModel.hasPermission()
                        if (hasPermission) viewModel.start()
                        viewModel.refreshLocation()
                    }
                    Lifecycle.Event.ON_STOP -> {
                        view.onStop()
                        viewModel.stop()
                    }
                    Lifecycle.Event.ON_START -> {
                        view.onStart()
                        viewModel.start()
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                controller.release()
                mapViewHolder.value?.let { view ->
                    view.onPause()
                    view.onStop()
                    view.onDestroy()
                }
                mapViewHolder.value = null
            }
        }

        // Top area: search, search results, status.
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .fillMaxWidth()
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = acrylicSurfaceColor(),
                border = acrylicBorder(),
                contentColor = MaterialTheme.colorScheme.onSurface,
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            focusManager.clearFocus()
                            showSettings = true
                        },
                        modifier = Modifier.size(36.dp).testTag("settings_btn")
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_settings),
                            contentDescription = "Налаштування",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Surface(
                        modifier = Modifier.weight(1f).height(38.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.16f),
                        border = acrylicBorder(),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier.weight(1f),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (routeState.query.isEmpty()) {
                                    Text(
                                        text = "Пошук адреси в Україні",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = routeState.query,
                                    onValueChange = viewModel::setQuery,
                                    modifier = Modifier.fillMaxWidth().testTag("search_field"),
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(
                                        onSearch = {
                                            focusManager.clearFocus()
                                            viewModel.search()
                                        }
                                    )
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                                        PackageManager.PERMISSION_GRANTED
                                    ) {
                                        startVoice()
                                    } else {
                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                modifier = Modifier.size(32.dp).testTag("voice_btn")
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_mic),
                                    contentDescription = "Голосовий ввід",
                                    tint = if (listening) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    Button(
                        onClick = {
                            focusManager.clearFocus()
                            viewModel.search()
                        },
                        enabled = !routeState.searching,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        modifier = Modifier
                            .padding(start = 3.dp)
                            .height(36.dp)
                            .testTag("search_btn")
                    ) {
                        Text(if (routeState.searching) "Шукаю…" else "Знайти")
                    }
                }
            }

            // Nearby categories, saved places and recent searches: one tap under the search bar.
            if (routeState.query.isEmpty() && !routeState.navigating &&
                routeState.searchResults.isEmpty() && routeState.suggestions.isEmpty() &&
                !routeState.loading && routeState.options.isEmpty()
            ) {
                Row(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Аптека", "АЗС", "Лікарня", "Кафе", "Магазин").forEach { label ->
                        MapChip(text = label, modifier = Modifier.testTag("nearby_$label")) {
                            focusManager.clearFocus()
                            viewModel.searchNearby("$label біля мене")
                        }
                    }
                    savedPlaces.forEach { place ->
                        SavedMapChip(
                            label = place.label,
                            modifier = Modifier.testTag("saved_place_${place.id}"),
                            onClick = {
                                focusManager.clearFocus()
                                viewModel.openSavedPlace(place)
                            },
                            onRemove = { viewModel.removeSavedPlace(place.id) }
                        )
                    }
                }
                if (history.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .padding(top = 5.dp)
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        history.forEachIndexed { index, item ->
                            MapChip(
                                text = item.name.substringBefore(",").trim().ifEmpty { item.name },
                                modifier = Modifier.testTag("history_$index")
                            ) {
                                focusManager.clearFocus()
                                viewModel.openHistoryItem(item)
                            }
                        }
                        TextButton(
                            onClick = { viewModel.clearHistory() },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.testTag("clear_history_btn")
                        ) {
                            Text("Очистити", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            // Live suggestions from the local assistant while the user types.
            val showSuggestions = routeState.suggestions.isNotEmpty() &&
                routeState.searchResults.isEmpty() && !routeState.searching
            if (showSuggestions) {
                Surface(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = acrylicSurfaceColor(),
                    border = acrylicBorder(),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp
                ) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = if (landscape) 112.dp else 220.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        routeState.suggestions.forEachIndexed { index, place ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("search_suggestion_$index")
                                    .clickable {
                                        focusManager.clearFocus()
                                        viewModel.selectPlace(place)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = place.name.substringBefore(",").trim().ifEmpty { place.name },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = place.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (routeState.searchResults.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = acrylicSurfaceColor(),
                    border = acrylicBorder(),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp
                ) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = if (landscape) 112.dp else 200.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        routeState.searchResults.forEachIndexed { index, place ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("search_result_$index")
                                    .clickable {
                                        focusManager.clearFocus()
                                        viewModel.selectPlace(place)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = place.name.substringBefore(",").trim().ifEmpty { place.name },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = place.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        focusManager.clearFocus()
                                        viewModel.selectPlace(place)
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.testTag("build_route_$index")
                                ) {
                                    Text("Побудувати маршрут", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            if (routeState.aiNote.isNotBlank() &&
                (routeState.searchResults.isNotEmpty() || showSuggestions)
            ) {
                Text(
                    text = routeState.aiNote,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 4.dp, start = 8.dp)
                        .testTag("ai_note")
                )
            }

            if (routeState.error.isNotBlank()) {
                Surface(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.92f),
                    border = acrylicBorder(),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ) {
                    Text(
                        text = routeState.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            // The status strip shows only when something needs attention.
            if (state.note.isNotBlank() || state.signal != SignalStatus.GOOD) {
                Surface(
                    modifier = Modifier
                        .padding(top = 5.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = acrylicSurfaceColor(),
                    border = acrylicBorder(),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    tonalElevation = 0.dp
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(signalColor(state.signal), CircleShape)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = statusTitle(state),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                        if (state.note.isNotBlank()) {
                            Text(
                                text = state.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 14.dp, top = 1.dp)
                            )
                        }
                    }
                }
            }

            // Under the status card, above the dashboard: the dashboard buttons stay visible.
            if (!mapsState.mapReady) {
                Surface(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.98f),
                    border = acrylicBorder(),
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    tonalElevation = 0.dp
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "Карту України не завантажено",
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Завантажте офлайн-карти один раз. Далі додаток працює без інтернету.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 1.dp)
                        )
                        Button(
                            onClick = { showMaps = true },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .height(36.dp)
                                .fillMaxWidth()
                                .testTag("download_maps_btn")
                        ) {
                            Text("Завантажити карти", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
        }

        // Bottom panel: route variants or the driving dashboard.
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 8.dp, vertical = 5.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = acrylicBottomPanelColor(),
            border = acrylicBorder(),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .then(
                        if (landscape) {
                            // In landscape the panel must leave map space: cap its height and scroll if needed.
                            Modifier
                                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.62f).dp)
                                .verticalScroll(rememberScrollState())
                        } else {
                            Modifier
                        }
                    )
                    .animateContentSize(
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
                    )
                    .padding(8.dp)
            ) {
                if (routeState.navigating) {
                    NavigationPanel(
                        routeState = routeState,
                        routeAlerts = routeAlerts,
                        tripLogEnabled = tripLogEnabled,
                        headlightReminder = headlightReminder,
                        nextAddress = nextAddress,
                        voiceMuted = voiceMuted,
                        onMuteVoice = {
                            if (voiceMuted) viewModel.unmuteVoice() else viewModel.muteVoiceFor(5)
                        },
                        onToggleVoice = viewModel::toggleVoice,
                        onStop = viewModel::stopNavigation,
                        onShift = viewModel::shiftPosition,
                        onResetShift = viewModel::resetShift
                    )
                } else if (routeState.options.isNotEmpty() || routeState.loading) {
                    RoutePanel(
                        routeState = routeState,
                        onSelect = viewModel::selectRoute,
                        onCancel = viewModel::clearRoute,
                        onStart = viewModel::startNavigation,
                        onToggleTruck = viewModel::setTruckMode,
                        onSavePlace = { showSavePlace = true }
                    )
                } else {
                    Dashboard(
                        state = state,
                        hasPermission = hasPermission,
                        follow = follow,
                        position = position,
                        offsetM = routeState.manualOffsetM,
                        tripLogEnabled = tripLogEnabled,
                        tripCount = trips.size,
                        onToggleTripLog = viewModel::setTripLogEnabled,
                        onShowTrips = { showTrips = true },
                        obdState = obdState,
                        onOpenObd = { openObd() },
                        mapsReady = mapsState.mapReady,
                        onOpenMaps = { showMaps = true },
                        onToggleFollow = { follow = !follow },
                        onShift = viewModel::shiftPosition,
                        onResetShift = viewModel::resetShift,
                        onRequestPermission = {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        onOpenLocationSettings = openLocationSettings,
                        onCenter = {
                            follow = true
                            userZoom = false
                            val p = position ?: return@Dashboard
                            val m = map
                            val bearing = m?.cameraPosition?.bearing ?: 0.0
                            m?.animateCamera(
                                CameraUpdateFactory.newCameraPosition(
                                    tiltedPosition(LatLng(p.lat, p.lon), 16.5, bearing)
                                ),
                                700
                            )
                        }
                    )
                }
            }
        }

        // Round map controls: my location, 3D view, zoom in, zoom out.
        // In landscape they sit in a row under the search bar, clear of the bottom panel.
        MapControls(
            modifier = Modifier
                .align(if (landscape) Alignment.TopEnd else Alignment.CenterEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(top = if (landscape) 84.dp else 0.dp, end = 10.dp)
                .zIndex(1f),
            horizontal = landscape,
            follow = follow,
            hasPosition = position != null,
            is3d = is3d,
            onToggle3d = {
                is3d = !is3d
                val m = map ?: return@MapControls
                val cur = m.cameraPosition
                val curZoom = cur?.zoom ?: 0.0
                // Turning 3D on at a country-wide zoom moves closer, where buildings are visible.
                val zoom = if (is3d && curZoom < TILT_MIN_ZOOM + 0.5) 16.0 else curZoom
                val target = cur?.target ?: UKRAINE_CENTER
                val bearing = if (is3d) (cur?.bearing ?: 0.0) else 0.0
                m.animateCamera(
                    CameraUpdateFactory.newCameraPosition(tiltedPosition(target, zoom, bearing)),
                    450
                )
            },
            onZoomIn = {
                val m = map ?: return@MapControls
                userZoom = true
                m.animateCamera(CameraUpdateFactory.zoomIn(), 220)
            },
            onZoomOut = {
                val m = map ?: return@MapControls
                userZoom = true
                m.animateCamera(CameraUpdateFactory.zoomOut(), 220)
            },
            onLocate = centerOnMe
        )

        if (showLocationDialog) {
            AlertDialog(
                onDismissRequest = {
                    showLocationDialog = false
                    locationPromptDismissed = true
                },
                modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                containerColor = acrylicDialogColor(),
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurface,
                title = {
                    Text(
                        text = if (!state.locationEnabled) "Геолокація вимкнена" else "GPS вимкнено",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    Text(
                        text = "Увімкніть геолокацію, щоб додаток знайшов ваше точне місце. " +
                            "Без GPS він використає мобільну мережу, Wi-Fi, Bluetooth і датчики телефону.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = openLocationSettings,
                        modifier = Modifier.testTag("enable_location_dialog_btn")
                    ) { Text("Увімкнути") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showLocationDialog = false
                            locationPromptDismissed = true
                        }
                    ) { Text("Пізніше") }
                }
            )
        }

        if (showNotificationDeniedDialog) {
            AlertDialog(
                onDismissRequest = { showNotificationDeniedDialog = false },
                modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                containerColor = acrylicDialogColor(),
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurface,
                title = { Text("Сповіщення вимкнені", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        text = "Сповіщення для FreeNavUa вимкнені в системі. " +
                            "Без них «Тривоги у фоні» не вмикаються. " +
                            "Увімкніть сповіщення для FreeNavUa або канал «Тривоги» " +
                            "в налаштуваннях додатка в розділі «Сповіщення».",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showNotificationDeniedDialog = false
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        },
                        modifier = Modifier.testTag("notif_settings_btn")
                    ) { Text("Відкрити налаштування") }
                },
                dismissButton = {
                    TextButton(onClick = { showNotificationDeniedDialog = false }) { Text("Закрити") }
                }
            )
        }

        if (showBackgroundLocationDialog) {
            AlertDialog(
                onDismissRequest = { showBackgroundLocationDialog = false },
                modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
                shape = RoundedCornerShape(24.dp),
                containerColor = acrylicDialogColor(),
                titleContentColor = MaterialTheme.colorScheme.onSurface,
                textContentColor = MaterialTheme.colorScheme.onSurface,
                title = { Text("Геолокація «Завжди»", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Text(
                        text = "Щоб перевірка тривог сама визначала позицію із закритим додатком, " +
                            "дозвольте доступ до геолокації «Завжди» в налаштуваннях додатка. " +
                            "Без цього дозволу перевірка візьме лише останню відому позицію.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showBackgroundLocationDialog = false
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            }
                        },
                        modifier = Modifier.testTag("bg_location_settings_btn")
                    ) { Text("Відкрити налаштування") }
                },
                dismissButton = {
                    TextButton(onClick = { showBackgroundLocationDialog = false }) { Text("Пізніше") }
                }
            )
        }

        if (showObd) {
            ObdDialog(
                devices = remember(showObd) { viewModel.obdDevices() },
                hasBluetooth = viewModel.hasBluetooth(),
                btDenied = btDenied,
                state = obdState,
                onConnect = viewModel::connectObd,
                onDisconnect = viewModel::disconnectObd,
                onDismiss = { showObd = false }
            )
        }

        if (showTrips) {
            TripsDialog(
                trips = trips,
                tripLogEnabled = tripLogEnabled,
                onToggleTripLog = viewModel::setTripLogEnabled,
                onClear = viewModel::clearTrips,
                onDismiss = { showTrips = false }
            )
        }

        if (showMaps) {
            MapsDialog(
                state = mapsState,
                onCheck = viewModel::checkUpdates,
                onSetUrl = viewModel::setDataUrl,
                onToggleRegion = viewModel::toggleRegion,
                onClearRegions = viewModel::clearRegions,
                onDownloadAll = viewModel::downloadAllSelectedFiles,
                onDownload = viewModel::downloadFile,
                onCancel = viewModel::cancelDownload,
                onVerify = viewModel::verifyFile,
                onDelete = viewModel::deleteFile,
                onDownloadApp = viewModel::downloadAppUpdate,
                onInstallApp = viewModel::installAppUpdate,
                onDismiss = { showMaps = false }
            )
        }

        if (showSettings) {
            SettingsDialog(
                themeMode = themeMode,
                onThemeMode = viewModel::setThemeMode,
                mapsState = mapsState,
                onOpenMaps = {
                    showSettings = false
                    showMaps = true
                },
                onCheckUpdates = viewModel::checkUpdates,
                onDownloadApp = viewModel::downloadAppUpdate,
                onInstallApp = viewModel::installAppUpdate,
                tripLogEnabled = tripLogEnabled,
                onToggleTripLog = viewModel::setTripLogEnabled,
                backgroundAlerts = backgroundAlerts,
                onToggleBackgroundAlerts = toggleBackgroundAlerts,
                headlightReminder = headlightReminder,
                onToggleHeadlightReminder = viewModel::setHeadlightReminder,
                voiceName = voiceName,
                voiceChoices = voiceChoices,
                onVoiceName = viewModel::setVoiceName,
                onExportBackup = { exportBackupLauncher.launch("freenav-backup.txt") },
                onImportBackup = { importBackupLauncher.launch(arrayOf("text/*")) },
                onOpenAbout = {
                    showSettings = false
                    showAbout = true
                },
                onDismiss = { showSettings = false }
            )
        }

        if (showAbout) {
            AboutDialog(onDismiss = { showAbout = false })
        }

        if (showSavePlace) {
            SavePlaceDialog(
                destinationName = routeState.destinationName,
                onSave = { label ->
                    viewModel.saveDestinationAsPlace(label)
                    showSavePlace = false
                },
                onDismiss = { showSavePlace = false }
            )
        }
    }
}

@Composable
private fun SettingsDialog(
    themeMode: ThemeMode,
    onThemeMode: (ThemeMode) -> Unit,
    mapsState: OfflineUiState,
    onOpenMaps: () -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadApp: () -> Unit,
    onInstallApp: () -> Unit,
    tripLogEnabled: Boolean,
    onToggleTripLog: (Boolean) -> Unit,
    backgroundAlerts: Boolean,
    onToggleBackgroundAlerts: (Boolean) -> Unit,
    headlightReminder: Boolean,
    onToggleHeadlightReminder: (Boolean) -> Unit,
    voiceName: String,
    voiceChoices: List<Pair<String, String>>,
    onVoiceName: (String) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onOpenAbout: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        containerColor = acrylicDialogColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("Налаштування", style = MaterialTheme.typography.titleLarge) },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("close_settings_btn")) {
                Text("Закрити")
            }
        },
        text = {
            BlurBehind()
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Оформлення", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Тема додатка. «Автоматична» повторює тему телефона.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ThemeMode.values().forEach { mode ->
                    val selected = mode == themeMode
                    Surface(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onThemeMode(mode) }
                            .testTag("theme_${mode.key}"),
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f)
                        } else {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                        },
                        contentColor = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    text = mode.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            if (selected) {
                                Text(
                                    text = "✓",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                Text(
                    text = "Голос диктора",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "Український голос системного синтезу мовлення. " +
                        "Якщо голосів немає, використовується системний.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                VoiceChoiceRow("Як на телефоні", voiceName.isBlank(), "voice_default") { onVoiceName("") }
                voiceChoices.forEach { (id, label) ->
                    VoiceChoiceRow(label, voiceName == id, "voice_choice") { onVoiceName(id) }
                }

                Text(
                    text = "Дані",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Офлайн-карти", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = if (mapsState.mapReady) {
                                "Карту України завантажено" +
                                    (if (mapsState.regionName.isNotBlank()) " · ${mapsState.regionName}" else "") +
                                    (if (mapsState.mapUpdated.isNotBlank()) " · від ${formatMapDate(mapsState.mapUpdated)}" else "")
                            } else {
                                "Карту України не завантажено"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onOpenMaps,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("settings_maps_btn")
                    ) {
                        Text("Керувати")
                    }
                }
                Text(
                    text = "Резервна копія",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    text = "Налаштування, збережені місця, історія та журнал поїздок в один файл.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = onExportBackup,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("backup_export_btn")
                    ) { Text("Зберегти копію") }
                    TextButton(
                        onClick = onImportBackup,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("backup_import_btn")
                    ) { Text("Відновити з копії") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Журнал поїздок", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = if (tripLogEnabled) {
                                "Зберігається лише на цьому пристрої"
                            } else {
                                "Вимкнено: поїздки не записуються"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = tripLogEnabled,
                        onCheckedChange = onToggleTripLog,
                        colors = glassSwitchColors()
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Тривоги у фоні", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = if (backgroundAlerts) {
                                "Перевірка кожні 15 хв сама визначає позицію. З дозволом геолокації " +
                                    "«Завжди» це працює із закритим додатком. Інакше бере останню позицію, " +
                                    "не старшу за 15 хв."
                            } else {
                                "Вимкнено: сповіщень не буде"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = backgroundAlerts,
                        onCheckedChange = onToggleBackgroundAlerts,
                        colors = glassSwitchColors(),
                        modifier = Modifier.testTag("background_alerts_switch")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Нагадування про фари", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = if (headlightReminder) {
                                "Увімкнено: нагадує про фари під час навігації"
                            } else {
                                "Вимкнено: нагадувань не буде"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = headlightReminder,
                        onCheckedChange = onToggleHeadlightReminder,
                        colors = glassSwitchColors(),
                        modifier = Modifier.testTag("headlight_reminder_switch")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Мова", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = "Українська",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Check and install a new app version without leaving the app.
                val app = mapsState.appUpdate
                val dl = mapsState.appDownload
                Text(
                    text = "Оновлення додатка",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "Зараз: FreeNavUa ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
                when {
                    dl is FileStatus.Downloading -> {
                        Text(
                            text = "Завантаження: ${progressText(dl.bytes, dl.total)}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                        LinearProgressIndicator(
                            progress = { fraction(dl.bytes, dl.total) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 3.dp)
                                .height(6.dp)
                                .clip(CircleShape)
                        )
                    }
                    dl is FileStatus.Installed && app != null -> {
                        Text(
                            text = "Версія ${app.versionName} готова до встановлення",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                        Button(
                            onClick = onInstallApp,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier
                                .padding(top = 3.dp)
                                .height(34.dp)
                                .testTag("settings_install_btn")
                        ) {
                            Text("Встановити оновлення")
                        }
                    }
                    dl is FileStatus.Failed -> {
                        Text(
                            text = "Помилка: ${dl.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                        TextButton(
                            onClick = onDownloadApp,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.testTag("settings_download_btn")
                        ) {
                            Text("Спробувати ще")
                        }
                    }
                    app != null -> {
                        Text(
                            text = "Доступна версія ${app.versionName} (${formatBytes(app.sizeBytes)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                        Button(
                            onClick = onDownloadApp,
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            modifier = Modifier
                                .padding(top = 3.dp)
                                .height(34.dp)
                                .testTag("settings_download_btn")
                        ) {
                            Text("Завантажити оновлення")
                        }
                    }
                    mapsState.checking -> {
                        Text(
                            text = "Перевіряю оновлення…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                    mapsState.manifest != null -> {
                        Text(
                            text = "У вас остання версія",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 3.dp).testTag("settings_update_status")
                        )
                    }
                    else -> {
                        Text(
                            text = "Натисніть «Перевірити оновлення», щоб знайти нову версію.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                    }
                }
                if (mapsState.error.isNotBlank() && dl !is FileStatus.Failed) {
                    Text(
                        text = mapsState.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
                if (dl !is FileStatus.Downloading) {
                    TextButton(
                        onClick = onCheckUpdates,
                        enabled = !mapsState.checking,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("settings_check_update_btn")
                    ) {
                        Text(if (mapsState.checking) "Перевіряю…" else "Перевірити оновлення")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Про застосунок", style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = "FreeNavUa ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(
                        onClick = onOpenAbout,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.testTag("settings_about_btn")
                    ) {
                        Text("Відкрити")
                    }
                }
            }
        }
    )
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val repoUrl = "https://github.com/Userura/FreeNavUa"
    var copied by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        containerColor = acrylicDialogColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("Про застосунок", style = MaterialTheme.typography.titleLarge) },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("close_about_btn")) {
                Text("Закрити")
            }
        },
        text = {
            BlurBehind()
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "FreeNavUa",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Безкоштовний український офлайн-навігатор.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    text = "Версія",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    text = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("about_version")
                )
                Text(
                    text = "Пакет",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(
                    text = BuildConfig.APPLICATION_ID,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("about_package")
                )
                TextButton(
                    onClick = {
                        val info = "FreeNavUa ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                            BuildConfig.APPLICATION_ID
                        runCatching {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("FreeNavUa", info))
                        }
                        copied = true
                        Toast.makeText(context, "Скопійовано", Toast.LENGTH_SHORT).show()
                    },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("about_copy_btn")
                ) {
                    Text(
                        if (copied) "Скопійовано" else "Копіювати версію й пакет",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Text(
                    text = "Репозиторій",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                TextButton(
                    onClick = {
                        Log.i("FreeNavAbout", "open $repoUrl")
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)))
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                    modifier = Modifier.testTag("about_repo_link")
                ) {
                    Text(repoUrl, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    )
}

@Composable
private fun RoutePanel(
    routeState: RouteUiState,
    onSelect: (Int) -> Unit,
    onCancel: () -> Unit,
    onStart: () -> Unit,
    onToggleTruck: (Boolean) -> Unit,
    onSavePlace: () -> Unit
) {
    var showSteps by rememberSaveable { mutableStateOf(false) }
    if (routeState.loading) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
            Spacer(modifier = Modifier.width(12.dp))
            Text("Будую маршрути…", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    @Composable
    fun optionCard(index: Int, modifier: Modifier) {
        val option = routeState.options[index]
        val selected = index == routeState.selectedIndex
        Surface(
            modifier = modifier
                .clip(RoundedCornerShape(18.dp))
                .clickable { onSelect(index) },
            shape = RoundedCornerShape(18.dp),
            color = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
            },
            contentColor = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Варіант ${index + 1}" + if (selected) " · обрано" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = RouteAdvisor.formatDuration(option.durationS),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = RouteAdvisor.formatDistance(option.distanceM),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (selected) "✓" else "Обрати",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }

    @Composable
    fun optionsBlock() {
        if (landscape) {
            // Landscape is low: the route options sit side by side and keep the panel short.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                routeState.options.forEachIndexed { index, _ ->
                    optionCard(index, Modifier.weight(1f))
                }
            }
        } else {
            routeState.options.forEachIndexed { index, _ ->
                optionCard(index, Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        }
    }

    @Composable
    fun infoBlock() {
        val selectedRoute = routeState.options.getOrNull(routeState.selectedIndex)
        if (selectedRoute != null && routeState.alertsChecked && routeState.alertsNote.isBlank()) {
            val hasAlerts = selectedRoute.alertRaions.isNotEmpty()
            Text(
                text = routeAlertSummary(selectedRoute.alertRaions),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = if (hasAlerts) {
                    if (isDarkColors()) Color(0xFFFF8A80) else Color(0xFFB3261E)
                } else {
                    if (isDarkColors()) Color(0xFF81C784) else Color(0xFF2E7D32)
                },
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (routeState.alertsNote.isNotBlank()) {
            Text(
                text = routeState.alertsNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        RouteAdvisor.advise(routeState.options, routeState.selectedIndex)?.let { advice ->
            Text(
                text = advice.title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 6.dp)
            )
            Text(
                text = advice.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        val maneuvers = remember(selectedRoute) {
            selectedRoute?.let {
                RouteGuidance(it.points, routeState.destinationName.ifBlank { "місце призначення" }).maneuvers
            }.orEmpty()
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = { showSteps = !showSteps },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                modifier = Modifier.testTag("route_steps_btn")
            ) {
                Text(
                    if (showSteps) "Сховати повороти" else "Повороти (${maneuvers.size})",
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onSavePlace,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.testTag("save_place_btn")
            ) {
                Text("Зберегти місце", style = MaterialTheme.typography.labelMedium)
            }
        }
        if (showSteps) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 150.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                maneuvers.forEach { m ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = directionGlyph(m.direction),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = RouteGuidance.action(m.direction).replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = RouteAdvisor.formatDistance(m.distanceFromStartM),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    @Composable
    fun startBlock() {
        Button(
            onClick = onStart,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
            modifier = Modifier
                .padding(top = 5.dp)
                .height(36.dp)
                .fillMaxWidth()
        ) {
            Text("Почати навігацію")
        }
    }

    Column {
        if (landscape) {
            // Landscape is low: the title, the truck switch and cancel share one
            // row, so the start button stays visible without scrolling.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Маршрут до: ${routeState.destinationName}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text("Вантажівка", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.width(4.dp))
                Switch(
                    checked = routeState.truckMode,
                    onCheckedChange = onToggleTruck,
                    colors = glassSwitchColors()
                )
                TextButton(onClick = onCancel) {
                    Text("Скасувати")
                }
            }
            optionsBlock()
            infoBlock()
            startBlock()
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Маршрут до: ${routeState.destinationName}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCancel) {
                    Text("Скасувати")
                }
            }

            Row(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Режим вантажівки", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Без грунтовок, вага до 20 т, висота до 4 м",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = routeState.truckMode,
                    onCheckedChange = onToggleTruck,
                    colors = glassSwitchColors()
                )
            }
            optionsBlock()
            infoBlock()
            startBlock()
            Text(
                text = "Довге натискання на карту — інша точка призначення.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun NavigationPanel(
    routeState: RouteUiState,
    routeAlerts: RouteAlertState,
    tripLogEnabled: Boolean,
    headlightReminder: Boolean,
    nextAddress: String,
    voiceMuted: Boolean,
    onMuteVoice: () -> Unit,
    onToggleVoice: () -> Unit,
    onStop: () -> Unit,
    onShift: (Double) -> Unit,
    onResetShift: () -> Unit
) {
    val guidance = routeState.guidance
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    @Composable
    fun guidanceBlock(modifier: Modifier = Modifier) {
        Column(modifier = modifier) {
            Text(
                text = "Навігація: ${routeState.destinationName}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (guidance.arrived) {
                Text(
                    text = "Ви прибули",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    text = routeState.destinationName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = directionGlyph(guidance.direction),
                        fontSize = 28.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = if (guidance.distanceM <= 20.0) {
                                "Зараз"
                            } else {
                                "Через ${RouteAdvisor.formatDistance(guidance.distanceM)}"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = guidance.title.replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }
            if (nextAddress.isNotBlank() && !guidance.arrived) {
                Text(
                    text = "Будинок попереду: $nextAddress",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp).testTag("next_address_text")
                )
            }
            if (headlightReminder && !guidance.arrived) {
                Text(
                    text = "Увімкніть фари",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag("headlight_reminder_text")
                )
            }
            if (guidance.offRoute) {
                Text(
                    text = "Ви відхилилися від маршруту. Поверніться на маршрут або побудуйте новий.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            if (!routeState.voiceUkrainian) {
                Text(
                    text = "Голос українською недоступний на пристрої. Підказки показуються текстом.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }

    @Composable
    fun controlsBlock(modifier: Modifier = Modifier) {
        Column(modifier = modifier) {
            PositionShiftRow(
                offsetM = routeState.manualOffsetM,
                onShift = onShift,
                onReset = onResetShift
            )
            if (tripLogEnabled && !guidance.arrived) {
                Text(
                    text = "Поїздка записується в журнал на пристрої",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Row(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onToggleVoice,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(34.dp)
                ) {
                    Text(if (routeState.voiceEnabled) "Голос: увімк." else "Голос: вимк.")
                }
                OutlinedButton(
                    onClick = onStop,
                    shape = CircleShape,
                    border = glassButtonBorder(),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(34.dp)
                ) {
                    Text("Завершити")
                }
            }
            TextButton(
                onClick = onMuteVoice,
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                modifier = Modifier.padding(top = 2.dp).testTag("mute_voice_btn")
            ) {
                Text(
                    if (voiceMuted) "Увімкнути голос" else "Без звуку на 5 хв",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }

    if (landscape) {
        // Landscape screen is low: the instructions sit on the left and the
        // controls on the right, so the panel stays short and the map is visible.
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(modifier = Modifier.weight(1.15f)) {
                RouteAlertBanner(routeAlerts)
                guidanceBlock()
            }
            controlsBlock(Modifier.weight(1f))
        }
    } else {
        Column {
            RouteAlertBanner(routeAlerts)
            guidanceBlock()
            controlsBlock()
        }
    }
}

/** Short alert line for a route option (safe route mode). */
private fun routeAlertSummary(items: List<RouteAlertItem>): String {
    if (items.isEmpty()) return "Тривог на маршруті немає"
    val names = items.take(2).joinToString(", ") { it.raion }
    val more = if (items.size > 2) " та ще ${items.size - 2}" else ""
    val level = if (items.any { it.level == AlertLevel.MISSILE }) "ракетна небезпека" else "повітряна тривога"
    return "Тривоги: $names$more · $level"
}

/** Air raid or missile danger in the districts along the route (alerts.in.ua). */
@Composable
private fun RouteAlertBanner(state: RouteAlertState) {
    val top = state.alerts.firstOrNull()
    if (top != null) {
        val missile = top.level == AlertLevel.MISSILE
        val background = if (missile) Color(0xFFB3261E) else Color(0xFFF2A51A)
        val foreground = if (missile) Color.White else Color(0xFF332400)
        val title = if (missile) "Ракетна небезпека" else "Повітряна тривога"
        val names = state.alerts.take(3).joinToString(", ") { it.raion }
        val more = if (state.alerts.size > 3) " та ще ${state.alerts.size - 3}" else ""
        val oblasts = state.alerts.map { it.oblast }.distinct().take(2)
            .joinToString(", ") { it.removeSuffix(" область") }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 5.dp)
                .testTag("route_alert_banner"),
            shape = RoundedCornerShape(12.dp),
            color = background.copy(alpha = 0.94f),
            contentColor = foreground
        ) {
            Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "$names$more · $oblasts",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        return
    }
    when {
        state.loading -> Text(
            text = "Перевіряю тривоги на маршруті…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        state.error.isNotBlank() -> Text(
            text = state.error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        state.checked -> Row(
            modifier = Modifier
                .padding(bottom = 4.dp)
                .testTag("route_alert_banner"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(Color(0xFF2E7D32), CircleShape)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Тривог на маршруті немає",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** ↑100 / ↓100 buttons: move the showed position along the route or heading. */
@Composable
private fun PositionShiftRow(
    offsetM: Double,
    onShift: (Double) -> Unit,
    onReset: () -> Unit
) {
    Spacer(modifier = Modifier.size(6.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = { onShift(100.0) },
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.weight(1f).height(32.dp)
        ) {
            Text("↑ 100 м")
        }
        OutlinedButton(
            onClick = { onShift(-100.0) },
            shape = CircleShape,
            border = glassButtonBorder(),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.weight(1f).height(32.dp)
        ) {
            Text("↓ 100 м")
        }
    }
    if (offsetM != 0.0) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Зміщення позиції: ${formatOffset(offsetM)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onReset) {
                Text("Скинути")
            }
        }
    }
}

private fun formatOffset(offsetM: Double): String {
    val sign = if (offsetM > 0) "+" else "−"
    return "$sign${kotlin.math.abs(offsetM).toInt()} м"
}

private fun directionGlyph(direction: TurnDirection?): String = when (direction) {
    TurnDirection.LEFT -> "↰"
    TurnDirection.RIGHT -> "↱"
    TurnDirection.SLIGHT_LEFT -> "↖"
    TurnDirection.SLIGHT_RIGHT -> "↗"
    TurnDirection.UTURN -> "↩"
    TurnDirection.DESTINATION -> "⚑"
    null -> "•"
}

@Composable
private fun Dashboard(
    state: NavState,
    hasPermission: Boolean,
    follow: Boolean,
    position: ua.freenav.app.location.GeoPoint?,
    offsetM: Double,
    tripLogEnabled: Boolean,
    tripCount: Int,
    onToggleTripLog: (Boolean) -> Unit,
    onShowTrips: () -> Unit,
    obdState: ObdState,
    onOpenObd: () -> Unit,
    mapsReady: Boolean,
    onOpenMaps: () -> Unit,
    onToggleFollow: () -> Unit,
    onShift: (Double) -> Unit,
    onResetShift: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onCenter: () -> Unit
) {
    // Extra controls stay folded so the map has more free space.
    var extrasOpen by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = state.speedKmh.toString(),
                fontSize = 34.sp,
                lineHeight = 36.sp,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = " км/год",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 3.dp)
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = "Курс ${state.headingDeg.toInt()}°",
                style = MaterialTheme.typography.labelLarge
            )
            val accuracyText = when {
                state.position == null -> "Позиція: очікування"
                state.isPredicted -> "Позиція: за датчиками"
                else -> "Точність: ±${state.accuracyM.toInt()} м"
            }
            Text(
                text = accuracyText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    Spacer(modifier = Modifier.size(4.dp))

    if (!hasPermission) {
        Button(
            onClick = onRequestPermission,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
            modifier = Modifier.fillMaxWidth().height(34.dp)
        ) {
            Text("Дати дозвіл на геолокацію")
        }
    } else {
        if (!state.locationEnabled || !state.gpsEnabled) {
            Button(
                onClick = onOpenLocationSettings,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .testTag("enable_location_btn")
            ) {
                Text(if (!state.locationEnabled) "Увімкнути геолокацію" else "Увімкнути GPS")
            }
            Spacer(modifier = Modifier.size(4.dp))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Button(
                onClick = onToggleFollow,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.weight(1f).height(34.dp)
            ) {
                Text(if (follow) "Слідувати: увімк." else "Слідувати")
            }
            OutlinedButton(
                onClick = onCenter,
                shape = CircleShape,
                border = glassButtonBorder(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.weight(1f).height(34.dp)
            ) {
                Text("В центр")
            }
        }
        Spacer(modifier = Modifier.size(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onOpenMaps,
                shape = CircleShape,
                border = acrylicBorder(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(32.dp)
                    .testTag("open_maps_btn")
            ) {
                Text(
                    text = if (mapsReady) "Карти: завантажено · керувати" else "Карти: не завантажено · завантажити",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = { extrasOpen = !extrasOpen },
                shape = CircleShape,
                border = glassButtonBorder(),
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .width(36.dp)
                    .height(32.dp)
                    .testTag("more_btn")
            ) {
                Text(
                    text = if (extrasOpen) "▲" else "▼",
                    fontSize = 10.sp
                )
            }
        }
        if (extrasOpen) {
            PositionShiftRow(
                offsetM = offsetM,
                onShift = onShift,
                onReset = onResetShift
            )
            Row(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Журнал поїздок", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = if (tripLogEnabled) {
                            "Зберігається лише на цьому пристрої"
                        } else {
                            "Вимкнено: поїздки не записуються"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = tripLogEnabled,
                    onCheckedChange = onToggleTripLog,
                    colors = glassSwitchColors()
                )
            }
            TextButton(
                onClick = onShowTrips,
                modifier = Modifier.padding(top = 0.dp)
            ) {
                Text(if (tripCount == 0) "Поїздки: порожньо" else "Поїздки: $tripCount · відкрити")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("OBD-II телеметрія", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = obdSummary(obdState),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(onClick = onOpenObd) {
                    Text(if (obdState.connected) "Дані" else "Підключити")
                }
            }
        }
    }
}

@Composable
private fun MapsDialog(
    state: OfflineUiState,
    onCheck: () -> Unit,
    onSetUrl: (String) -> Unit,
    onToggleRegion: (String) -> Unit,
    onClearRegions: () -> Unit,
    onDownloadAll: () -> Unit,
    onDownload: (String) -> Unit,
    onCancel: (String) -> Unit,
    onVerify: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDownloadApp: () -> Unit,
    onInstallApp: () -> Unit,
    onDismiss: () -> Unit
) {
    var editServer by remember { mutableStateOf(false) }
    var serverText by remember(state.baseUrl) { mutableStateOf(state.baseUrl) }
    var regionsOpen by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        containerColor = acrylicDialogColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("close_maps_btn")) { Text("Закрити") }
        },
        title = { Text("Карти та оновлення", style = MaterialTheme.typography.titleLarge) },
        text = {
            BlurBehind()
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Регіон карти", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Можна вибрати кілька сусідніх регіонів і завантажити їх разом. Маршрути працюють між ними. Інші регіони не займають пам'ять.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { regionsOpen = !regionsOpen }
                        .testTag("region_picker_btn"),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Регіон: ${state.regionName.ifBlank { "не вибрано" }}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = when {
                                    state.selectedRegionIds.isEmpty() -> "Натисніть, щоб вибрати регіон"
                                    state.selectedRegionIds == listOf("all") -> "Показано файли всієї України"
                                    state.selectedRegionIds.size > 1 -> "Обрано регіонів: ${state.selectedRegionIds.size}. Можна додавати сусідні."
                                    else -> "Показано файли цього регіону"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(if (regionsOpen) "▲" else "▼")
                    }
                }
                if (regionsOpen) {
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { regionsOpen = false },
                            modifier = Modifier.testTag("region_done_btn")
                        ) { Text("Готово") }
                        TextButton(
                            onClick = onClearRegions,
                            modifier = Modifier.testTag("region_clear_btn")
                        ) { Text("Очистити вибір") }
                        Text(
                            text = "Можна кілька",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    state.regions.forEach { region ->
                        val selected = state.selectedRegionIds.contains(region.id)
                        Surface(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onToggleRegion(region.id) }
                                .testTag("region_${region.id}"),
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
                            }
                        ) {
                            Text(
                                text = if (selected) region.name + " ✓" else region.name,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "Офлайн-карта, дороги та пошук завантажуються один раз. Потім додаток працює без інтернету.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Button(
                    onClick = onCheck,
                    enabled = !state.checking,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    modifier = Modifier.padding(top = 8.dp).height(38.dp).testTag("check_updates_btn")
                ) {
                    Text(if (state.checking) "Перевіряю…" else "Перевірити оновлення")
                }
                if (state.error.isNotBlank()) {
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                if (state.files.isEmpty() && !state.checking) {
                    Text(
                        text = if (state.regions.isNotEmpty()) {
                            "Оберіть регіон, щоб побачити файли для завантаження."
                        } else {
                            "Натисніть «Перевірити оновлення», щоб отримати список файлів."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                if (state.files.isNotEmpty()) {
                    val needCount = state.files.count {
                        val st = it.status
                        st is FileStatus.Missing || st is FileStatus.Failed || st is FileStatus.UpdateAvailable
                    }
                    val downloadingCount = state.files.count { it.status is FileStatus.Downloading }
                    Button(
                        onClick = onDownloadAll,
                        enabled = needCount > 0,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                        modifier = Modifier.padding(top = 8.dp).height(38.dp).testTag("download_all_btn")
                    ) {
                        Text("Завантажити всі файли")
                    }
                    Text(
                        text = when {
                            downloadingCount > 0 -> "Триває завантаження файлів: $downloadingCount"
                            needCount > 0 -> "Залишилось завантажити файлів: $needCount"
                            else -> "Усі файли завантажено"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                var lastRegion = ""
                state.files.forEach { item ->
                    if (item.regionName.isNotBlank() && item.regionName != lastRegion) {
                        lastRegion = item.regionName
                        Text(
                            text = item.regionName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(top = 10.dp)
                        )
                    }
                    OfflineFileRow(item, onDownload, onCancel, onVerify, onDelete)
                }

                val app = state.appUpdate
                if (app != null || state.appDownload != null) {
                    Text(
                        text = "Оновлення додатка",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 14.dp)
                    )
                    val dl = state.appDownload
                    when {
                        dl is FileStatus.Downloading -> {
                            Text(
                                text = "Завантаження: ${progressText(dl.bytes, dl.total)}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            LinearProgressIndicator(
                                progress = { fraction(dl.bytes, dl.total) },
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                            )
                        }
                        dl is FileStatus.Installed && app != null -> {
                            Text(
                                text = "Версія ${app.versionName} (${formatBytes(app.sizeBytes)}) — файл перевірено",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            Button(
                                onClick = onInstallApp,
                                modifier = Modifier.padding(top = 6.dp)
                            ) {
                                Text("Встановити оновлення")
                            }
                        }
                        dl is FileStatus.Failed -> {
                            Text(
                                text = "Помилка: ${dl.message}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            TextButton(onClick = onDownloadApp) { Text("Спробувати ще") }
                        }
                        app != null -> {
                            Text(
                                text = "Доступна версія ${app.versionName} (${formatBytes(app.sizeBytes)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                            Button(
                                onClick = onDownloadApp,
                                modifier = Modifier.padding(top = 6.dp)
                            ) {
                                Text("Оновити додаток")
                            }
                        }
                    }
                }

                if (editServer) {
                    OutlinedTextField(
                        value = serverText,
                        onValueChange = { serverText = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        label = { Text("Адреса сервера даних") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                            focusedLabelColor = MaterialTheme.colorScheme.primary,
                            unfocusedLabelColor = MaterialTheme.colorScheme.primary,
                            cursorColor = MaterialTheme.colorScheme.primary
                        )
                    )
                    Row {
                        TextButton(onClick = {
                            onSetUrl(serverText)
                            editServer = false
                        }) { Text("Зберегти") }
                        TextButton(onClick = {
                            serverText = state.baseUrl
                            editServer = false
                        }) { Text("Скасувати") }
                    }
                } else {
                    TextButton(
                        onClick = {
                            serverText = state.baseUrl
                            editServer = true
                        },
                        modifier = Modifier.padding(top = 6.dp)
                    ) {
                        Text("Сервер даних: ${state.baseUrl.ifBlank { "не вказано" }} · змінити")
                    }
                }
            }
        }
    )
}

@Composable
private fun OfflineFileRow(
    item: OfflineFileUi,
    onDownload: (String) -> Unit,
    onCancel: (String) -> Unit,
    onVerify: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    val id = item.info.id
    Surface(
        modifier = Modifier.padding(top = 8.dp).fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
        Text(item.info.name, style = MaterialTheme.typography.titleSmall)
        if (item.info.description.isNotBlank()) {
            Text(
                text = item.info.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = "Розмір: ${formatBytes(item.info.sizeBytes)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val status = item.status
        val statusText = when (status) {
            FileStatus.Missing -> "Не завантажено"
            is FileStatus.Downloading -> "Завантаження: ${progressText(status.bytes, status.total)}"
            is FileStatus.Installed -> if (status.verified) "Завантажено · перевірено" else "Завантажено · перевіряю…"
            is FileStatus.UpdateAvailable -> if (status.verified) "Завантажено · є оновлення" else "Завантажено · перевіряю…"
            is FileStatus.Failed -> "Помилка: ${status.message}"
        }
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = when (status) {
                FileStatus.Missing -> MaterialTheme.colorScheme.onSurfaceVariant
                is FileStatus.Downloading -> MaterialTheme.colorScheme.primary
                is FileStatus.Installed -> MaterialTheme.colorScheme.primary
                is FileStatus.UpdateAvailable -> MaterialTheme.colorScheme.tertiary
                is FileStatus.Failed -> MaterialTheme.colorScheme.error
            },
            modifier = Modifier.padding(top = 2.dp).testTag("status_$id")
        )
        if (status is FileStatus.Downloading) {
            LinearProgressIndicator(
                progress = { fraction(status.bytes, status.total) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(8.dp)
                    .clip(CircleShape)
            )
        }
        Row {
            when (status) {
                FileStatus.Missing -> TextButton(
                    onClick = { onDownload(id) },
                    modifier = Modifier.testTag("download_$id")
                ) { Text("Завантажити") }
                is FileStatus.Downloading -> TextButton(
                    onClick = { onCancel(id) },
                    modifier = Modifier.testTag("cancel_$id")
                ) { Text("Скасувати") }
                is FileStatus.Installed -> {
                    TextButton(
                        onClick = { onVerify(id) },
                        modifier = Modifier.testTag("verify_$id")
                    ) { Text("Перевірити") }
                    TextButton(
                        onClick = { onDelete(id) },
                        modifier = Modifier.testTag("delete_$id")
                    ) { Text("Видалити") }
                }
                is FileStatus.UpdateAvailable -> {
                    TextButton(
                        onClick = { onDownload(id) },
                        modifier = Modifier.testTag("download_$id")
                    ) { Text("Оновити") }
                    TextButton(
                        onClick = { onDelete(id) },
                        modifier = Modifier.testTag("delete_$id")
                    ) { Text("Видалити") }
                }
                is FileStatus.Failed -> {
                    TextButton(
                        onClick = { onDownload(id) },
                        modifier = Modifier.testTag("download_$id")
                    ) { Text("Спробувати ще") }
                    TextButton(
                        onClick = { onDelete(id) },
                        modifier = Modifier.testTag("delete_$id")
                    ) { Text("Видалити") }
                }
            }
        }
        }
    }
}

private fun fraction(bytes: Long, total: Long): Float =
    if (total <= 0) 0f else (bytes.toFloat() / total).coerceIn(0f, 1f)

private fun progressText(bytes: Long, total: Long): String =
    "${(fraction(bytes, total) * 100).toInt()}% (${formatBytes(bytes)} з ${formatBytes(total)})"

private fun formatBytes(bytes: Long): String {
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        mb >= 10 -> "${mb.toInt()} МБ"
        mb >= 1 -> "${String.format(Locale.ROOT, "%.1f", mb)} МБ"
        else -> "${(bytes / 1024).coerceAtLeast(1)} КБ"
    }
}

private fun obdSummary(s: ObdState): String = when {
    s.connected -> buildString {
        append(s.deviceName.ifBlank { "адаптер" })
        s.rpm?.let { append(" · $it об/хв") }
        s.speedKmh?.let { append(" · $it км/год") }
        s.coolantC?.let { append(" · $it °C") }
    }
    s.connecting -> "Підключення…"
    s.error.isNotBlank() -> "Помилка: ${s.error}"
    else -> "Не підключено (не обов'язково)"
}

@Composable
private fun ObdDialog(
    devices: List<ObdDevice>,
    hasBluetooth: Boolean,
    btDenied: Boolean,
    state: ObdState,
    onConnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        containerColor = acrylicDialogColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("OBD-II адаптер", style = MaterialTheme.typography.titleLarge) },
        text = {
            BlurBehind()
            Column {
                Text(
                    text = "Спочатку спарте ELM327 у налаштуваннях Bluetooth телефона.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                if (state.connected) {
                    Text(
                        text = "Підключено: ${state.deviceName}",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        text = "Обороти: ${state.rpm ?: "—"} об/хв\n" +
                            "Швидкість: ${state.speedKmh ?: "—"} км/год\n" +
                            "Охолодження: ${state.coolantC ?: "—"} °C",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                } else if (state.connecting) {
                    Text(
                        text = "Підключення…",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                } else if (state.error.isNotBlank()) {
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }
                if (btDenied) {
                    Text(
                        text = "Немає дозволу на Bluetooth. Дайте дозвіл у налаштуваннях телефона або натисніть «Підключити» ще раз.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (!hasBluetooth) {
                    Text(
                        text = "На цьому пристрої немає Bluetooth.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (devices.isEmpty()) {
                    Text(
                        text = "Спарених пристроїв немає.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        devices.forEach { d ->
                            TextButton(
                                onClick = { onConnect(d.address) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("${d.name} (${d.address})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (state.connected) {
                TextButton(onClick = onDisconnect) { Text("Відключити") }
            } else {
                TextButton(onClick = onDismiss) { Text("Закрити") }
            }
        },
        dismissButton = {
            if (state.connected) {
                TextButton(onClick = onDismiss) { Text("Закрити") }
            }
        }
    )
}

@Composable
private fun TripsDialog(
    trips: List<TripRecord>,
    tripLogEnabled: Boolean,
    onToggleTripLog: (Boolean) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        containerColor = acrylicDialogColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("Журнал поїздок", style = MaterialTheme.typography.titleLarge) },
        text = {
            BlurBehind()
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Записувати поїздки",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = tripLogEnabled,
                        onCheckedChange = onToggleTripLog,
                        colors = glassSwitchColors()
                    )
                }
                Text(
                    text = "Дані зберігаються лише в пам'яті телефона. Мережа не використовується.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                if (trips.isEmpty()) {
                    Text(
                        text = "Поїздок ще немає. Почніть навігацію із увімкненим журналом.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        trips.forEach { trip ->
                            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                Text(
                                    text = formatTripDate(trip.startedAtMs),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${RouteAdvisor.formatDistance(trip.distanceM)} · ${formatTripDuration(trip.durationS)} · сер. ${trip.avgSpeedKmh.toInt()} км/год" + if (trip.maxSpeedKmh > 0) " · макс. ${trip.maxSpeedKmh.toInt()} км/год" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (trip.destinationName.isNotBlank()) {
                                    Text(
                                        text = "До: ${trip.destinationName}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрити") }
        },
        dismissButton = {
            TextButton(onClick = onClear, enabled = trips.isNotEmpty()) { Text("Очистити") }
        }
    )
}

private fun formatTripDate(ms: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatTripDuration(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0L)
    val h = total / 3600
    val m = (total % 3600) / 60
    return when {
        h > 0 -> "$h год $m хв"
        m > 0 -> "$m хв"
        else -> "${total} с"
    }
}

private fun signalColor(signal: SignalStatus): Color = when (signal) {
    SignalStatus.GOOD -> Color(0xFF2E9E6B)
    SignalStatus.WEAK -> Color(0xFFE0A100)
    SignalStatus.REJECTED -> Color(0xFFD93025)
    SignalStatus.NO_PERMISSION -> Color(0xFFD93025)
    SignalStatus.LOCATION_OFF -> Color(0xFFD93025)
    SignalStatus.SEARCHING -> Color(0xFF7A8481)
}

private fun sourceLabel(provider: String): String = when {
    provider == "network" -> "Мережа (Wi-Fi, стільники)"
    provider == "passive" -> "Bluetooth / інші"
    provider == "dead-reckoning" -> "Датчики"
    else -> "GPS"
}

private fun statusTitle(state: NavState): String = when (state.signal) {
    SignalStatus.NO_PERMISSION -> "Немає дозволу на геолокацію"
    SignalStatus.LOCATION_OFF -> "Геолокація вимкнена"
    SignalStatus.SEARCHING -> when {
        state.searchTimedOut -> "Позицію не знайдено"
        state.gpsEnabled -> "Пошук супутників…"
        else -> "GPS вимкнено · пошук мережі…"
    }
    SignalStatus.GOOD -> "${sourceLabel(state.provider)}: добрий сигнал · ±${state.accuracyM.toInt()} м"
    SignalStatus.WEAK -> "${sourceLabel(state.provider)}: слабкий сигнал · ±${state.accuracyM.toInt()} м"
    SignalStatus.REJECTED -> "Сигнал відхилено"
}

/**
 * Map controls: three transparent buttons with clear colours on the map:
 * blue — my location, green — zoom in, orange — zoom out.
 */
@Composable
private fun MapChip(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        modifier = modifier.clip(CircleShape).clickable(onClick = onClick),
        shape = CircleShape,
        color = acrylicSurfaceColor(),
        border = acrylicBorder(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun SavedMapChip(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
        border = acrylicBorder(),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        tonalElevation = 0.dp
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 10.dp, end = 4.dp)
        ) {
            Text(
                text = "★ $label",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                modifier = Modifier.clickable(onClick = onClick).padding(vertical = 6.dp)
            )
            Text(
                text = "×",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag("remove_saved_$label")
            )
        }
    }
}

@Composable
private fun SavePlaceDialog(
    destinationName: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val flat = destinationName.trim()
    var label by remember {
        mutableStateOf(if (flat.isEmpty() || flat == "Точка на карті") "" else flat.substringBefore(","))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(acrylicBorder(), RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        containerColor = acrylicDialogColor(),
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurface,
        title = { Text("Зберегти місце", style = MaterialTheme.typography.titleLarge) },
        confirmButton = {
            TextButton(
                onClick = { onSave(label.trim().ifEmpty { "Місце" }) },
                modifier = Modifier.testTag("save_place_confirm_btn")
            ) { Text("Зберегти") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Скасувати") }
        },
        text = {
            Column {
                Text(
                    text = "Назва місця: «Дім», «Робота» або будь-яка інша. " +
                        "Потім місце буде під пошуком на карті.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(40) },
                    singleLine = true,
                    label = { Text("Назва") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("save_place_field")
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 6.dp)
                ) {
                    listOf("Дім", "Робота").forEach { quick ->
                        TextButton(
                            onClick = { label = quick },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) { Text(quick) }
                    }
                }
            }
        }
    )
}

@Composable
private fun VoiceChoiceRow(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .padding(top = 4.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag(tag),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f)
        } else {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Text(
                    text = "✓",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/** "2027-01-01" -> "01.01.2027". */
private fun formatMapDate(iso: String): String {
    val parts = iso.split('-')
    return if (parts.size == 3) "${parts[2]}.${parts[1]}.${parts[0]}" else iso
}

@Composable
private fun MapControls(
    modifier: Modifier = Modifier,
    horizontal: Boolean = false,
    follow: Boolean,
    hasPosition: Boolean,
    is3d: Boolean,
    onToggle3d: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onLocate: () -> Unit
) {
    val locateColor = MaterialTheme.colorScheme.onSurface
    val zoomInColor = MaterialTheme.colorScheme.onSurface
    val zoomOutColor = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun buttons() {
        FluentMapButton(
            icon = R.drawable.ic_my_location,
            label = if (follow) "Слідувати за мною: увімкнено" else "До мого місця",
            tag = "my_location_btn",
            color = locateColor,
            enabled = hasPosition,
            active = follow,
            onClick = onLocate
        )
        FluentMapButton(
            icon = R.drawable.ic_zoom_in,
            text = "3D",
            label = if (is3d) "Вигляд 3D: увімкнено" else "Вигляд 3D",
            tag = "view_3d_btn",
            color = locateColor,
            active = is3d,
            onClick = onToggle3d
        )
        FluentMapButton(
            icon = R.drawable.ic_zoom_in,
            label = "Збільшити масштаб",
            tag = "zoom_in_btn",
            color = zoomInColor,
            onClick = onZoomIn
        )
        FluentMapButton(
            icon = R.drawable.ic_zoom_out,
            label = "Зменшити масштаб",
            tag = "zoom_out_btn",
            color = zoomOutColor,
            onClick = onZoomOut
        )
    }
    if (horizontal) {
        Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) { buttons() }
    } else {
        Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) { buttons() }
    }
}

/** One round map button: card surface, thin edge, highlight when active or pressed. */
@Composable
private fun FluentMapButton(
    icon: Int,
    label: String,
    tag: String,
    color: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
    text: String? = null
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.92f else 1f, label = "fluentPress")
    val tint = when {
        !enabled -> color.copy(alpha = 0.35f)
        active -> MaterialTheme.colorScheme.primary
        else -> color
    }
    val halo = when {
        pressed -> tint.copy(alpha = 0.20f)
        active -> tint.copy(alpha = 0.16f)
        else -> Color.Transparent
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .testTag(tag)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .shadow(4.dp, CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .then(
                    if (halo != Color.Transparent) Modifier.background(halo, CircleShape) else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (text != null) {
                Text(
                    text = text,
                    color = tint,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("${tag}_text")
                )
            } else {
                Icon(
                    painter = painterResource(icon),
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}
