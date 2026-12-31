package ua.freenav.app

import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must run before any MapView is created.
        // Use Vulkan when the device supports it; otherwise use OpenGL. Some emulators
        // cannot use Vulkan, and the map crashes there at startup.
        val vulkan = packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x400003)
        MapLibre.getInstance(
            this,
            null,
            WellKnownTileServer.MapLibre,
            if (vulkan) RenderingEngine.Type.VULKAN else RenderingEngine.Type.OPENGL
        )
        enableEdgeToEdge()
        setContent {
            val viewModel: NavViewModel = viewModel()
            val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
            val dark = themeMode.isDark(isSystemInDarkTheme())
            // System bar icons must fit the chosen theme, not only the phone theme.
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                )
            }
            FreeNavUaTheme(themeMode = themeMode) {
                MapScreen(viewModel)
            }
        }
    }
}
