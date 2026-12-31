package ua.freenav.app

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
import ua.freenav.app.ui.MapScreen
import ua.freenav.app.ui.NavViewModel
import ua.freenav.app.ui.theme.FreeNavUaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must run before MapLibre.getInstance() and MapView creation.
        // Vulkan is the default when the device supports it; some emulators do not,
        // and the map crashes there, so use OpenGL for them.
        if (!RenderingEngine.isVulkanSupported(this)) {
            RenderingEngine.setCurrentType(RenderingEngine.Type.OPENGL)
        }
        MapLibre.getInstance(this)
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
