package ua.freenav.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.maplibre.android.MapLibre
import ua.freenav.app.ui.MapScreen
import ua.freenav.app.ui.theme.FreeNavUaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must run before any MapView is created.
        MapLibre.getInstance(this)
        enableEdgeToEdge()
        setContent {
            FreeNavUaTheme {
                MapScreen()
            }
        }
    }
}
