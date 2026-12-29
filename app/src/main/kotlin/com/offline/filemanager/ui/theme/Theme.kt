package com.offline.filemanager.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.offline.filemanager.R

// Apple-inspired dark palette: pure black background, layered greys,
// white primary text and blue accent. Every Material 3 role is defined
// explicitly so no component falls back to the baseline purple palette.
val Ink = Color(0xFF000000)
val SurfaceDark = Color(0xFF1C1C1E)
val SurfaceRaised = Color(0xFF2C2C2E)
val SurfacePressed = Color(0xFF3A3A3C)
val TextPrimary = Color(0xFFFFFFFF)
val TextSecondary = Color(0xFF8E8E93)
val Hairline = Color(0xFF38383A)
val Accent = Color(0xFF0A84FF)
val AccentContainer = Color(0xFF0B3A66)
val AccentMuted = Color(0xFF9CCBFF)
val Danger = Color(0xFFFF453A)
val DangerContainer = Color(0xFF5C1A17)
val DangerMuted = Color(0xFFFFDAD6)

private val SfPro = FontFamily(
    Font(R.font.sf_pro_text_regular, FontWeight.Normal),
    Font(R.font.sf_pro_text_medium, FontWeight.Medium),
    Font(R.font.sf_pro_text_semibold, FontWeight.SemiBold),
    Font(R.font.sf_pro_text_bold, FontWeight.Bold),
)

private val FileManagerColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = AccentContainer,
    onPrimaryContainer = AccentMuted,
    inversePrimary = Accent,
    secondary = TextSecondary,
    onSecondary = Color.White,
    secondaryContainer = SurfaceRaised,
    onSecondaryContainer = TextPrimary,
    tertiary = Accent,
    onTertiary = Color.White,
    tertiaryContainer = SurfaceRaised,
    onTertiaryContainer = TextPrimary,
    background = Ink,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceRaised,
    onSurfaceVariant = TextSecondary,
    // Neutral tint keeps elevated surfaces (dialogs, sheets, menus) grey
    // instead of blending the blue accent into them.
    surfaceTint = SurfaceRaised,
    inverseSurface = SurfaceRaised,
    inverseOnSurface = TextPrimary,
    surfaceDim = Ink,
    surfaceBright = SurfacePressed,
    surfaceContainer = SurfaceDark,
    surfaceContainerLow = SurfaceDark,
    surfaceContainerLowest = Ink,
    surfaceContainerHigh = SurfaceRaised,
    surfaceContainerHighest = SurfacePressed,
    outline = Hairline,
    outlineVariant = Hairline,
    error = Danger,
    onError = Color.White,
    errorContainer = DangerContainer,
    onErrorContainer = DangerMuted,
    scrim = Color(0xCC000000),
)

private val FileManagerTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 19.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = SfPro,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

private val FileManagerShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun FileManagerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FileManagerColors,
        typography = FileManagerTypography,
        shapes = FileManagerShapes,
        content = content,
    )
}
