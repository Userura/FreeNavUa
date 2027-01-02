package ua.freenav.app.ui.theme

import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.delay
import java.util.Calendar

// Option A (light): white panels, orange accent, dark text, soft edges.
private val LightColors = lightColorScheme(
    primary = Color(0xFFF26B1D),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE3D1),
    onPrimaryContainer = Color(0xFF3D1800),
    secondary = Color(0xFF5F6E76),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE3D1),
    onSecondaryContainer = Color(0xFF3D1800),
    tertiary = Color(0xFF1E8CA8),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD5EEF5),
    onTertiaryContainer = Color(0xFF0A3440),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF2F5F4),
    onBackground = Color(0xFF16242E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16242E),
    surfaceVariant = Color(0xFFF1F4F4),
    onSurfaceVariant = Color(0xFF66757D),
    outline = Color(0xFF9AA9AE),
    outlineVariant = Color(0xFFE1E7E8),
    surfaceDim = Color(0xFFE4EAE9),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F9F9),
    surfaceContainer = Color(0xFFF4F7F6),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFEEF2F2)
)

// Option B (dark): graphite surfaces, amber accent, bright text, high contrast.
private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB020),
    onPrimary = Color(0xFF1B2022),
    primaryContainer = Color(0xFF4A3610),
    onPrimaryContainer = Color(0xFFFFE2B0),
    secondary = Color(0xFF9EACAF),
    onSecondary = Color(0xFF13191C),
    secondaryContainer = Color(0xFF2B3437),
    onSecondaryContainer = Color(0xFFDDE6E7),
    tertiary = Color(0xFF49B6D1),
    onTertiary = Color(0xFF08262E),
    tertiaryContainer = Color(0xFF143A45),
    onTertiaryContainer = Color(0xFFC9EEF7),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0000),
    errorContainer = Color(0xFF7A1212),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF13191C),
    onBackground = Color(0xFFF4F7F7),
    surface = Color(0xFF13191C),
    onSurface = Color(0xFFF4F7F7),
    surfaceVariant = Color(0xFF1B2326),
    onSurfaceVariant = Color(0xFF9EACAF),
    outline = Color(0xFF6E7C80),
    outlineVariant = Color(0xFF303B3F),
    surfaceDim = Color(0xFF0B0F11),
    surfaceBright = Color(0xFF2A3336),
    surfaceContainerLowest = Color(0xFF0B0F11),
    surfaceContainerLow = Color(0xFF0F1416),
    surfaceContainer = Color(0xFF171E21),
    surfaceContainerHigh = Color(0xFF13191C),
    surfaceContainerHighest = Color(0xFF1B2326)
)

// Compact shapes: menus and dialogs take less space.
private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val ExpressiveTypography = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 20.sp),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 18.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 14.sp, lineHeight = 20.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
        bodySmall = base.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 0.2.sp),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
        labelSmall = base.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
    )
}

/** True when the current Material colors are dark. */
@Composable
fun isDarkColors(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

/** Top panels over the map: white (or graphite) cards, the map stays almost hidden behind. */
@Composable
fun acrylicSurfaceColor(): Color =
    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDarkColors()) 0.94f else 0.97f)

/** Bottom panels over the map: same card surface. */
@Composable
fun acrylicBottomPanelColor(): Color =
    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDarkColors()) 0.94f else 0.97f)

/** Dialog cards: nearly solid, so the controls under the dialog never show through the text. */
@Composable
fun acrylicDialogColor(): Color =
    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDarkColors()) 0.98f else 0.99f)

/** Thin neutral edge of the cards and panels. */
@Composable
fun acrylicBorder(): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** Border for outlined buttons: soft neutral edge. */
@Composable
fun glassButtonBorder(): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** Switch without a gray outline: the track edge and thumb use the theme color. */
@Composable
fun glassSwitchColors(): SwitchColors = SwitchDefaults.colors(
    uncheckedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
    uncheckedThumbColor = MaterialTheme.colorScheme.primary,
    uncheckedTrackColor = Color.Transparent,
    checkedBorderColor = Color.Transparent
)

/** Blurs the content behind a dialog window on Android 12+ (frosted glass).
 * The screen behind the dialog stays dimmed: the dialog card is translucent,
 * and without the dim its text mixes with the text of the screen under it. */
@Composable
fun BlurBehind(radiusPx: Int = 54) {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = findDialogWindow(view)
        if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { window.setBackgroundBlurRadius(radiusPx) }
        }
        onDispose { }
    }
}

private fun findDialogWindow(view: View): Window? {
    var view: View? = view
    while (view != null) {
        if (view is DialogWindowProvider) return view.window
        view = view.parent as? View
    }
    return null
}

/** Theme choice in the settings menu. */
enum class ThemeMode(val key: String, val label: String, val description: String) {
    LIGHT("light", "Світла", "Завжди світле оформлення"),
    DARK("dark", "Темна", "Завжди темне оформлення"),
    SYSTEM("system", "Автоматична", "Як на телефоні"),
    TIME("time", "За часом", "Темна з 20:00 до 07:00"),
    SENSOR("sensor", "За датчиком світла", "Темна, коли навколо темно");

    fun isDark(systemDark: Boolean, hour: Int = 12, sensorDark: Boolean = false): Boolean = when (this) {
        LIGHT -> false
        DARK -> true
        SYSTEM -> systemDark
        TIME -> hour >= 20 || hour < 7
        SENSOR -> sensorDark
    }

    companion object {
        fun fromKey(key: String?): ThemeMode =
            values().firstOrNull { it.key == key } ?: SYSTEM
    }
}

/** True when the chosen theme is dark. For "За часом" the hour is refreshed every minute. */
@Composable
fun rememberIsDarkTheme(themeMode: ThemeMode, sensorDark: Boolean = false): Boolean {
    val systemDark = isSystemInDarkTheme()
    val hour by produceState(Calendar.getInstance().get(Calendar.HOUR_OF_DAY), themeMode) {
        while (true) {
            value = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            delay(60_000L)
        }
    }
    return themeMode.isDark(systemDark, hour, sensorDark)
}

@Composable
fun FreeNavUaTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    sensorDark: Boolean = false,
    content: @Composable () -> Unit
) {
    val darkTheme = rememberIsDarkTheme(themeMode, sensorDark)
    // Fixed black and dark orange palette: the phone wallpaper colors are not used.
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colors,
        shapes = ExpressiveShapes,
        typography = ExpressiveTypography,
        content = content
    )
}
