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

// Black and dark orange design: black surfaces, dark orange accent, bold type, round shapes.
private val LightColors = lightColorScheme(
    primary = Color(0xFFE65100),
    onPrimary = Color(0xFF000000),
    primaryContainer = Color(0xFFFFDBC8),
    onPrimaryContainer = Color(0xFF3D1800),
    secondary = Color(0xFF8A4D24),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDCC4),
    onSecondaryContainer = Color(0xFF2D1600),
    tertiary = Color(0xFF7A3E00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBC9),
    onTertiaryContainer = Color(0xFF2A1200),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFFCFA),
    onBackground = Color(0xFF1F1A17),
    surface = Color(0xFFFFFCFA),
    onSurface = Color(0xFF1F1A17),
    surfaceVariant = Color(0xFFF4E3D9),
    onSurfaceVariant = Color(0xFF4E433C),
    outline = Color(0xFF8A7265),
    outlineVariant = Color(0xFFDCC7BA),
    surfaceDim = Color(0xFFF1E8E2),
    surfaceBright = Color(0xFFFFFCFA),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF8F3),
    surfaceContainer = Color(0xFFFFF2EA),
    surfaceContainerHigh = Color(0xFFFDEBE0),
    surfaceContainerHighest = Color(0xFFF7E4D8)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF57C00),
    onPrimary = Color(0xFF1F1000),
    primaryContainer = Color(0xFF5A2A00),
    onPrimaryContainer = Color(0xFFFFDBC8),
    secondary = Color(0xFFFFB68A),
    onSecondary = Color(0xFF3A1A00),
    secondaryContainer = Color(0xFF5A3418),
    onSecondaryContainer = Color(0xFFFFDCC4),
    tertiary = Color(0xFFFFB77C),
    onTertiary = Color(0xFF3A1A00),
    tertiaryContainer = Color(0xFF5A2F00),
    onTertiaryContainer = Color(0xFFFFDDBB),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0000),
    errorContainer = Color(0xFF7A1212),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF222222),
    onSurfaceVariant = Color(0xFFD6D6D6),
    outline = Color(0xFF9A9A9A),
    outlineVariant = Color(0xFF3A3A3A),
    surfaceDim = Color(0xFF000000),
    surfaceBright = Color(0xFF2A2A2A),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0D0D0D),
    surfaceContainer = Color(0xFF141414),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceContainerHighest = Color(0xFF262626)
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

/** Top panels over the map: see-through black (or cream) glass, so the map shows behind. */
@Composable
fun acrylicSurfaceColor(): Color =
    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDarkColors()) 0.55f else 0.62f)

/** Bottom panels over the map: same see-through glass. */
@Composable
fun acrylicBottomPanelColor(): Color =
    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDarkColors()) 0.55f else 0.62f)

/** Dialog cards: more dense glass, so the controls under the dialog never show through the text. */
@Composable
fun acrylicDialogColor(): Color =
    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDarkColors()) 0.82f else 0.88f)

/** Thin dark orange edge, like the border of Windows 11 acrylic panels. */
@Composable
fun acrylicBorder(): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = if (isDarkColors()) 0.45f else 0.55f))

/** Border for outlined buttons: theme color, never gray. */
@Composable
fun glassButtonBorder(): BorderStroke =
    BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))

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
