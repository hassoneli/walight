package com.netcompss.walight.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.MaterialTheme

val WaGreen = Color(0xFF25D366)
val WaTealDark = Color(0xFF075E54)
val WaOutgoingBubble = Color(0xFF0B4F3F)
val WaIncomingBubble = Color(0xFF202C33)
val WaSurface = Color(0xFF161D22)
val WaMutedText = Color(0xFF8696A0)

private val WaLightColors = Colors(
    primary = WaGreen,
    primaryVariant = WaTealDark,
    secondary = Color(0xFF34B7F1),
    secondaryVariant = Color(0xFF128C7E),
    background = Color.Black,
    surface = WaSurface,
    error = Color(0xFFCF6679),
    onPrimary = Color.Black,
    onSecondary = Color.Black,
    onBackground = Color.White,
    onSurface = Color.White,
    onSurfaceVariant = WaMutedText,
    onError = Color.Black
)

@Composable
fun WaLightTheme(
    fontScale: Float = 1.0f,
    content: @Composable () -> Unit
) {
    val currentDensity = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(
            density = currentDensity.density,
            fontScale = currentDensity.fontScale * fontScale
        )
    ) {
        MaterialTheme(
            colors = WaLightColors,
            content = content
        )
    }
}
