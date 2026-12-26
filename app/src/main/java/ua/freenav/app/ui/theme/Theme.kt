package ua.freenav.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Material 3 Expressive: brighter tonal colors, bolder type and very round shapes.
private val LightColors = lightColorScheme(
    primary = Color(0xFF006B5A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF7FF8DE),
    onPrimaryContainer = Color(0xFF00201A),
    secondary = Color(0xFF45645D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC7E9DF),
    onSecondaryContainer = Color(0xFF01201B),
    tertiary = Color(0xFF8B4E00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDCC1),
    onTertiaryContainer = Color(0xFF2D1600),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4FBF7),
    onBackground = Color(0xFF151D1B),
    surface = Color(0xFFF4FBF7),
    onSurface = Color(0xFF151D1B),
    surfaceVariant = Color(0xFFD4E6E0),
    onSurfaceVariant = Color(0xFF374943),
    outline = Color(0xFF667973),
    outlineVariant = Color(0xFFB9CCC5),
    surfaceDim = Color(0xFFD5DBD8),
    surfaceBright = Color(0xFFF4FBF7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEEF6F2),
    surfaceContainer = Color(0xFFE8F1EC),
    surfaceContainerHigh = Color(0xFFE2ECE7),
    surfaceContainerHighest = Color(0xFFDCE6E1)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5FDCC2),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF005143),
    onPrimaryContainer = Color(0xFF7FF8DE),
    secondary = Color(0xFFABCFC5),
    onSecondary = Color(0xFF16352F),
    secondaryContainer = Color(0xFF2D4C45),
    onSecondaryContainer = Color(0xFFC7E9DF),
    tertiary = Color(0xFFFFB779),
    onTertiary = Color(0xFF4B2800),
    tertiaryContainer = Color(0xFF6B3A00),
    onTertiaryContainer = Color(0xFFFFDCC1),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E1513),
    onBackground = Color(0xFFDDE5E1),
    surface = Color(0xFF0E1513),
    onSurface = Color(0xFFDDE5E1),
    surfaceVariant = Color(0xFF374943),
    onSurfaceVariant = Color(0xFFB9CCC5),
    outline = Color(0xFF839690),
    outlineVariant = Color(0xFF374943),
    surfaceDim = Color(0xFF0E1513),
    surfaceBright = Color(0xFF344A44),
    surfaceContainerLowest = Color(0xFF09100E),
    surfaceContainerLow = Color(0xFF161E1C),
    surfaceContainer = Color(0xFF1A2421),
    surfaceContainerHigh = Color(0xFF242F2C),
    surfaceContainerHighest = Color(0xFF2F3A37)
)

private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(18.dp),
    medium = RoundedCornerShape(26.dp),
    large = RoundedCornerShape(34.dp),
    extraLarge = RoundedCornerShape(44.dp)
)

private val ExpressiveTypography = Typography().let { base ->
    base.copy(
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 30.sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 22.sp),
        bodyLarge = base.bodyLarge.copy(fontSize = 16.sp, lineHeight = 24.sp),
        bodyMedium = base.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, letterSpacing = 0.2.sp),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        labelSmall = base.labelSmall.copy(fontWeight = FontWeight.SemiBold)
    )
}

/** Theme choice in the settings menu. */
enum class ThemeMode(val key: String, val label: String, val description: String) {
    LIGHT("light", "Світла", "Завжди світле оформлення"),
    DARK("dark", "Темна", "Завжди темне оформлення"),
    SYSTEM("system", "Автоматична", "Як на телефоні");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        LIGHT -> false
        DARK -> true
        SYSTEM -> systemDark
    }

    companion object {
        fun fromKey(key: String?): ThemeMode =
            values().firstOrNull { it.key == key } ?: SYSTEM
    }
}

@Composable
fun FreeNavUaTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val darkTheme = themeMode.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colors,
        shapes = ExpressiveShapes,
        typography = ExpressiveTypography,
        content = content
    )
}
