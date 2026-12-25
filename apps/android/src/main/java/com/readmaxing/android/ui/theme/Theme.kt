package com.readmaxing.android.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val SageGreen = Color(0xFF81C784)
val SageGreenDark = Color(0xFF1B3A1E)
val ProcessCyan = Color(0xFF4FC3F7)
val PitchBlack = Color(0xFF000000)
val SurfaceElevated = Color(0xFF121214)
val SurfaceElevatedHigh = Color(0xFF1C1C1F)
val SubtleDivider = Color(0xFF1F1F23)

private val ReadMaxingDarkColors = darkColorScheme(
    primary = SageGreen,
    onPrimary = Color(0xFF062109),
    primaryContainer = SageGreenDark,
    onPrimaryContainer = Color(0xFFC8E6C9),
    secondary = Color(0xFFA5D6A7),
    onSecondary = Color(0xFF0A260D),
    secondaryContainer = Color(0xFF1D261E),
    onSecondaryContainer = Color(0xFFD7ECD9),
    tertiary = ProcessCyan,
    onTertiary = Color(0xFF002433),
    tertiaryContainer = Color(0xFF102A36),
    onTertiaryContainer = Color(0xFFB3E5FC),
    background = PitchBlack,
    onBackground = Color(0xFFF5F5F7),
    surface = PitchBlack,
    onSurface = Color(0xFFF5F5F7),
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = Color(0xFF9E9EA7),
    surfaceContainerLowest = PitchBlack,
    surfaceContainerLow = Color(0xFF0B0B0D),
    surfaceContainer = SurfaceElevated,
    surfaceContainerHigh = SurfaceElevatedHigh,
    surfaceContainerHighest = Color(0xFF26262B),
    outline = Color(0xFF3A3A42),
    outlineVariant = SubtleDivider,
    error = Color(0xFFEF9A9A),
    onError = Color(0xFF3B0808),
)

private val ReadMaxingLightColors = lightColorScheme(
    primary = Color(0xFF2E6B35),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC8E6C9),
    onPrimaryContainer = Color(0xFF0A260D),
    secondary = Color(0xFF4F6351),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E8D8),
    onSecondaryContainer = Color(0xFF122115),
    tertiary = Color(0xFF006783),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFBDE9FF),
    onTertiaryContainer = Color(0xFF001F2A),
    background = Color(0xFFFAFBF9),
    onBackground = Color(0xFF191C19),
    surface = Color(0xFFFAFBF9),
    onSurface = Color(0xFF191C19),
    surfaceVariant = Color(0xFFEEF2EE),
    onSurfaceVariant = Color(0xFF535A54),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F6F3),
    surfaceContainer = Color(0xFFECEFEA),
    surfaceContainerHigh = Color(0xFFE6EAE4),
    surfaceContainerHighest = Color(0xFFE0E4DE),
    outline = Color(0xFF747D75),
    outlineVariant = Color(0xFFD2D8D1),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
)

@Composable
fun ReadMaxingTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> ReadMaxingDarkColors
        else -> ReadMaxingLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
