package com.netcompss.walight.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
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
fun WaLightTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colors = WaLightColors,
        content = content
    )
}
