package ua.freenav.app

import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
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
        // Use Vulkan when the device supports it and it works. The Android 11 emulator
        // reports Vulkan support but Vulkan crashes the map at startup, so use OpenGL there.
        val vulkanSupported = packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x400003
        )
        val vulkan = vulkanSupported && !(Build.VERSION.SDK_INT == Build.VERSION_CODES.R && isEmulator())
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

    /** True on an Android emulator (goldfish/ranchu hardware or generic fingerprint). */
    private fun isEmulator(): Boolean {
        val hardware = Build.HARDWARE.lowercase()
        val fingerprint = Build.FINGERPRINT.lowercase()
        return hardware.contains("goldfish") || hardware.contains("ranchu") ||
            fingerprint.startsWith("generic") || fingerprint.contains("emulator")
    }
}
