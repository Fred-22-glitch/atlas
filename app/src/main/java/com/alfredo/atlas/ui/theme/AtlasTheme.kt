package com.alfredo.atlas.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AtlasBg = Color(0xFF070A10)
val AtlasSurface = Color(0xFF101622)
val AtlasSurfaceHigh = Color(0xFF182234)
val AtlasBorder = Color(0xFF25324B)
val AtlasPrimary = Color(0xFF5B9CF6)
val AtlasCyan = Color(0xFF38BDF8)
val AtlasAmber = Color(0xFFF59E0B)
val AtlasSuccess = Color(0xFF34D399)
val AtlasDanger = Color(0xFFF87171)
val AtlasTextPrimary = Color(0xFFF1F5F9)
val AtlasTextSecondary = Color(0xFF94A3B8)

private val AtlasDarkScheme = darkColorScheme(
    primary = AtlasPrimary,
    onPrimary = Color.White,
    secondary = AtlasCyan,
    onSecondary = Color(0xFF06101E),
    tertiary = AtlasAmber,
    background = AtlasBg,
    onBackground = AtlasTextPrimary,
    surface = AtlasSurface,
    onSurface = AtlasTextPrimary,
    surfaceVariant = AtlasSurfaceHigh,
    onSurfaceVariant = AtlasTextSecondary,
    outline = AtlasBorder,
    error = AtlasDanger
)

@Composable
fun AtlasTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AtlasDarkScheme,
        content = content
    )
}
