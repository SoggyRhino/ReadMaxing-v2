package com.readmaxing.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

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

@Composable
fun ReadMaxingTheme(
    @Suppress("UNUSED_PARAMETER") darkTheme: Boolean = true,
    @Suppress("UNUSED_PARAMETER") dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = ReadMaxingDarkColors,
        content = content,
    )
}
