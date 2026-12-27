package ir.wkb.bridge.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val DarkColors = darkColorScheme(
    primary = Color(0xFF818CF8),
    onPrimary = Color(0xFF14163A),
    primaryContainer = Color(0xFF2A2D6B),
    onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFF5EEAD4),
    onSecondary = Color(0xFF0B3B36),
    secondaryContainer = Color(0xFF134E4A),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFFF0ABFC),
    onTertiary = Color(0xFF3B0764),
    background = Color(0xFF0E1020),
    onBackground = Color(0xFFE4E6F5),
    surface = Color(0xFF14172B),
    onSurface = Color(0xFFE4E6F5),
    surfaceVariant = Color(0xFF232742),
    onSurfaceVariant = Color(0xFFB7BCD9),
    outline = Color(0xFF4A4F73),
    surfaceContainer = Color(0xFF1A1E36),
    surfaceContainerHigh = Color(0xFF212643),
    surfaceContainerHighest = Color(0xFF272C4D),
    error = Color(0xFFFF8A8A),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E7FF),
    onPrimaryContainer = Color(0xFF1E1B4B),
    secondary = Color(0xFF0D9488),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Color(0xFF134E4A),
    tertiary = Color(0xFF9333EA),
    onTertiary = Color.White,
    background = Color(0xFFF5F6FC),
    onBackground = Color(0xFF14162B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14162B),
    surfaceVariant = Color(0xFFE9EBF5),
    onSurfaceVariant = Color(0xFF454A68),
    outline = Color(0xFF9AA0BD),
    surfaceContainer = Color(0xFFF0F1F9),
    surfaceContainerHigh = Color(0xFFE9EBF5),
    surfaceContainerHighest = Color(0xFFE3E6F2),
    error = Color(0xFFB3261E),
)

private val WkbTypography = Typography(
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 24.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 19.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.5.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp),
)

@Composable
fun WkbTheme(darkTheme: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = WkbTypography,
        content = content,
    )
}
