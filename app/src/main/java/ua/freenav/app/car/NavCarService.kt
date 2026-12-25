package ua.freenav.app.car

import android.content.Intent
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.TimeZone

/** Entry point for Android Auto. The host binds this service to show the car UI. */
class NavCarService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        // Debug build: allows any car host. A release build must allow-list the
        // Google host (com.google.android.projection.gearhead) with its certificate digest.
        return HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
    }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = NavCarSession()
}

class NavCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen = NavCarScreen(carContext)
}

/** Car screen: navigation template with the next maneuver, travel estimate and map surface. */
class NavCarScreen(carContext: CarContext) : Screen(carContext) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val surfaceCallback = CarMapSurface(carContext)
    private val navigationManager = carContext.getCarService(NavigationManager::class.java)
    private val appManager = carContext.getCarService(AppManager::class.java)

    private var state = CarNavState()
    private var lastNavigating = false
    private var lastTemplateKey = ""
    private var lastDrawKey = ""

    init {
        appManager.setSurfaceCallback(surfaceCallback)
        navigationManager.setNavigationManagerCallback(
            ContextCompat.getMainExecutor(carContext),
            object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    CarNavBridge.onStopNavigation?.invoke()
                }
            }
        )
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
                navigationManager.clearNavigationManagerCallback()
                appManager.setSurfaceCallback(null)
            }
        })
        scope.launch {
            CarNavBridge.state.collect { s ->
                state = s
                surfaceCallback.state = s
                val drawKey = drawKey(s)
                if (drawKey != lastDrawKey) {
                    lastDrawKey = drawKey
                    surfaceCallback.draw()
                }
                if (s.navigating != lastNavigating) {
                    lastNavigating = s.navigating
                    if (s.navigating) {
                        navigationManager.navigationStarted()
                    } else {
                        navigationManager.navigationEnded()
                    }
                }
                val templateKey = templateKey(s)
                if (templateKey != lastTemplateKey) {
                    lastTemplateKey = templateKey
                    invalidate()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val s = state
        val builder = NavigationTemplate.Builder()
            .setActionStrip(buildActions(s))
            .setNavigationInfo(buildInfo(s))
        buildEstimate(s)?.let { builder.setDestinationTravelEstimate(it) }
        return builder.build()
    }

    private fun buildActions(s: CarNavState): ActionStrip {
        val strip = ActionStrip.Builder()
        if (s.navigating) {
            strip.addAction(
                Action.Builder()
                    .setTitle("Завершити")
                    .setOnClickListener { CarNavBridge.onStopNavigation?.invoke() }
                    .build()
            )
        } else if (s.hasRoute) {
            strip.addAction(
                Action.Builder()
                    .setTitle("Почати")
                    .setOnClickListener { CarNavBridge.onStartNavigation?.invoke() }
                    .build()
            )
        }
        strip.addAction(
            Action.Builder()
                .setTitle(if (s.voiceEnabled) "Голос: увімк." else "Голос: вимк.")
                .setOnClickListener { CarNavBridge.onToggleVoice?.invoke() }
                .build()
        )
        return strip.build()
    }

    private fun buildInfo(s: CarNavState): MessageInfo {
        if (s.navigating) {
            val g = s.guidance
            if (g.arrived) {
                return MessageInfo.Builder("Ви прибули")
                    .setText(s.destinationName.ifBlank { "місце призначення" })
                    .build()
            }
            if (g.offRoute) {
                return MessageInfo.Builder("Ви відхилилися від маршруту")
                    .setText("Поверніться на маршрут або побудуйте новий")
                    .build()
            }
            if (g.direction != null) {
                val title = g.title.replaceFirstChar { it.uppercase() }.ifBlank { "Рухайтеся за маршрутом" }
                val distance = if (g.distanceM <= 20.0) "Зараз" else "Через ${formatDistance(g.distanceM)}"
                val text = if (s.destinationName.isNotBlank()) "$distance · ${s.destinationName}" else distance
                return MessageInfo.Builder(title).setText(text).build()
            }
            return MessageInfo.Builder("Рухайтеся за маршрутом")
                .setText(s.destinationName.ifBlank { "Очікування GPS" })
                .build()
        }
        if (s.hasRoute) {
            val title = "Маршрут: ${s.destinationName.ifBlank { "призначення" }}"
            val text = "${formatDuration(s.routeDurationS)}, ${formatDistance(s.routeDistanceM)}" +
                if (s.truckMode) " · вантажівка" else ""
            return MessageInfo.Builder(title).setText(text).build()
        }
        return MessageInfo.Builder("FreeNavUa")
            .setText("Виберіть маршрут у застосунку на телефоні")
            .build()
    }

    private fun buildEstimate(s: CarNavState): TravelEstimate? {
        if (!s.hasRoute) return null
        val remainingM = s.remainingDistanceM()
        val remainingS = s.remainingTimeS()
        val arrival = DateTimeWithZone.create(
            System.currentTimeMillis() + remainingS * 1000L,
            TimeZone.getDefault()
        )
        return TravelEstimate.Builder(Distance.create(remainingM, Distance.UNIT_METERS), arrival)
            .setRemainingTimeSeconds(remainingS)
            .build()
    }

    private fun templateKey(s: CarNavState): String {
        val g = s.guidance
        return listOf(
            s.navigating,
            s.hasRoute,
            s.destinationName,
            s.voiceEnabled,
            s.truckMode,
            g.arrived,
            g.offRoute,
            g.direction,
            g.title,
            (g.distanceM / 10.0).toLong(),
            (s.remainingDistanceM() / 50.0).toLong()
        ).joinToString("|")
    }

    private fun drawKey(s: CarNavState): String {
        val p = s.position
        val lat = if (p == null) "null" else String.format(Locale.US, "%.5f", p.lat)
        val lon = if (p == null) "null" else String.format(Locale.US, "%.5f", p.lon)
        val heading = (s.headingDeg / 10f).toInt()
        return "$lat|$lon|$heading|${s.route.size}|${s.navigating}|${s.destination}|${s.destinationName}|${s.guidance.arrived}"
    }

    private fun formatDistance(m: Double): String =
        if (m < 1000.0) "${m.toInt()} м" else String.format(Locale.US, "%.1f км", m / 1000.0)

    private fun formatDuration(seconds: Double): String {
        val minutes = Math.round(seconds / 60.0).coerceAtLeast(1)
        if (minutes < 60) return "$minutes хв"
        return "${minutes / 60} год ${minutes % 60} хв"
    }
}
