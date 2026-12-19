package com.netcompss.walight.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Text
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText

@Composable
fun ImageViewerScreen(
    chatId: String,
    msgId: String,
    sender: String,
    time: String,
    caption: String,
    loadThumbnail: suspend (String, String) -> Bitmap?,
    loadFullImage: suspend (String, String) -> Result<Bitmap>,
    onClose: () -> Unit
) {
    var thumbBitmap by remember(chatId, msgId) { mutableStateOf<Bitmap?>(null) }
    var fullBitmap by remember(chatId, msgId) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(chatId, msgId) { mutableStateOf(true) }
    var errorMessage by remember(chatId, msgId) { mutableStateOf<String?>(null) }
    var reloadNonce by remember(chatId, msgId) { mutableIntStateOf(0) }

    var scale by remember(chatId, msgId) { mutableFloatStateOf(1f) }
    var offset by remember(chatId, msgId) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var showOverlay by remember { mutableStateOf(true) }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    LaunchedEffect(chatId, msgId) {
        thumbBitmap = loadThumbnail(chatId, msgId)
    }

    LaunchedEffect(chatId, msgId, reloadNonce) {
        isLoading = true
        errorMessage = null
        loadFullImage(chatId, msgId)
            .onSuccess { bmp ->
                fullBitmap = bmp
                isLoading = false
            }
            .onFailure { err ->
                errorMessage = err.message ?: "Could not load photo"
                isLoading = false
            }
    }

    fun clampOffset(candidate: Offset, currentScale: Float): Offset {
        if (currentScale <= 1f || containerSize.width <= 0 || containerSize.height <= 0) {
            return Offset.Zero
        }
        val maxX = containerSize.width * (currentScale - 1f) / 2f
        val maxY = containerSize.height * (currentScale - 1f) / 2f
        return Offset(
            x = candidate.x.coerceIn(-maxX, maxX),
            y = candidate.y.coerceIn(-maxY, maxY)
        )
    }

    val displayedBitmap = fullBitmap ?: thumbBitmap

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { containerSize = it }
            .onRotaryScrollEvent { event ->
                val delta = -event.verticalScrollPixels * 0.004f
                val nextScale = (scale + delta).coerceIn(1f, 4f)
                scale = nextScale
                offset = clampOffset(offset, nextScale)
                true
            }
            .focusRequester(focusRequester)
            .focusable()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { showOverlay = !showOverlay },
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                            offset = Offset.Zero
                        }
                    }
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    val nextOffset = if (nextScale > 1f) {
                        clampOffset(offset + pan, nextScale)
                    } else {
                        Offset.Zero
                    }
                    scale = nextScale
                    offset = nextOffset
                }
            },
        contentAlignment = Alignment.Center
    ) {
        if (displayedBitmap != null) {
            Image(
                bitmap = displayedBitmap.asImageBitmap(),
                contentDescription = caption.ifBlank { "Photo" },
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
        }

        if (isLoading) {
            Box(
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        indicatorColor = WaGreen,
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (thumbBitmap != null) "Loading HD…" else "Loading photo…",
                        color = Color.White,
                        fontSize = 10.sp
                    )
                }
            }
        } else if (errorMessage != null && fullBitmap == null) {
            Column(
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.78f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = errorMessage ?: "Failed to load",
                    color = Color(0xFFFF8A80),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center
                )
                CompactChip(
                    onClick = { reloadNonce++ },
                    label = { Text("Retry", fontSize = 11.sp) },
                    icon = {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Retry",
                            modifier = Modifier.size(14.dp)
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }
        }

        if (showOverlay) {
            // Top bar with sender/time + close button
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)
                        )
                    )
                    .padding(top = 12.dp, bottom = 10.dp, start = 24.dp, end = 24.dp)
            ) {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val header = listOf(sender, time).filter { it.isNotBlank() }.joinToString(" · ")
                    if (header.isNotBlank()) {
                        Text(
                            text = header,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                    if (scale > 1.05f) {
                        Text(
                            text = "${(scale * 100).toInt()}%",
                            color = WaGreen,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Bottom overlay with caption + controls
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                        )
                    )
                    .padding(top = 10.dp, bottom = 12.dp, start = 18.dp, end = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (caption.isNotBlank()) {
                    Text(
                        text = caption,
                        color = Color.White,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (scale > 1.05f) {
                        Button(
                            onClick = {
                                scale = 1f
                                offset = Offset.Zero
                            },
                            modifier = Modifier.size(34.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(
                                imageVector = Icons.Default.ZoomOutMap,
                                contentDescription = "Reset Zoom",
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Button(
                        onClick = onClose,
                        modifier = Modifier.size(34.dp),
                        colors = ButtonDefaults.secondaryButtonColors()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                if (caption.isBlank() && scale <= 1.05f) {
                    Text(
                        text = "Double-tap or scroll to zoom",
                        color = WaMutedText,
                        fontSize = 9.sp
                    )
                }
            }
        }
    }
}
