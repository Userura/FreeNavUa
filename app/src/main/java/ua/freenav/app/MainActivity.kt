package ua.freenav.app

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import org.maplibre.android.MapLibre
import org.maplibre.android.RenderingEngine
import org.maplibre.android.WellKnownTileServer
import ua.freenav.app.ui.MapScreen
import ua.freenav.app.ui.NavViewModel
import ua.freenav.app.ui.theme.FreeNavUaTheme
import ua.freenav.app.ui.theme.rememberIsDarkTheme
import ua.freenav.app.widget.HomeWidgetProvider

class MainActivity : ComponentActivity() {

    private var navViewModel: NavViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must run before any MapView is created.
        // Use Vulkan on real phones when the device supports it. On emulators use
        // OpenGL: the Android 11 emulator crashes with Vulkan, and newer emulators
        // draw the first map frame with Vulkan for minutes.
        val vulkanSupported = packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x400003
        )
        val vulkan = vulkanSupported && !isEmulator()
        MapLibre.getInstance(
            this,
            null,
            WellKnownTileServer.MapLibre,
            if (vulkan) RenderingEngine.Type.VULKAN else RenderingEngine.Type.OPENGL
        )
        enableEdgeToEdge()
        val startHome = intent?.action == HomeWidgetProvider.ACTION_NAV_HOME
        setContent {
            val viewModel: NavViewModel = viewModel()
            navViewModel = viewModel
            val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
            val ambientDark by viewModel.ambientDark.collectAsStateWithLifecycle()
            val dark = rememberIsDarkTheme(themeMode, ambientDark)
            // System bar icons must fit the chosen theme, not only the phone theme.
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                )
            }
            // Light sensor for the "За датчиком світла" theme.
            DisposableEffect(Unit) {
                val sm = getSystemService(SensorManager::class.java)
                val sensor = sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        val v = event.values.firstOrNull() ?: return
                        viewModel.setAmbientDark(v < LIGHT_DARK_LUX)
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                if (sensor != null) runCatching {
                    sm?.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
                }
                onDispose { runCatching { sm?.unregisterListener(listener) } }
            }
            LaunchedEffect(Unit) {
                if (startHome) viewModel.navigateHome()
            }
            FreeNavUaTheme(themeMode = themeMode, sensorDark = ambientDark) {
                MapScreen(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == HomeWidgetProvider.ACTION_NAV_HOME) {
            navViewModel?.navigateHome()
        }
    }

    /** True on an Android emulator (goldfish/ranchu hardware or generic fingerprint). */
    private fun isEmulator(): Boolean {
        val hardware = Build.HARDWARE.lowercase()
        val fingerprint = Build.FINGERPRINT.lowercase()
        return hardware.contains("goldfish") || hardware.contains("ranchu") ||
            fingerprint.startsWith("generic") || fingerprint.contains("emulator")
    }

    private companion object {
        const val LIGHT_DARK_LUX = 10f
    }
}
