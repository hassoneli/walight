package com.netcompss.walight.ui.screens

import android.app.Activity
import android.app.RemoteInput
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.input.RemoteInputIntentHelper
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import com.netcompss.walight.ui.theme.WaSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CAPTION_INPUT_KEY = "walight_image_caption"

private data class WatchImageItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val isScreenshot: Boolean
)

@Composable
fun ImagePickerScreen(
    chatName: String,
    onSendImage: (Uri, String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf<WatchImageItem?>(null) }
    var caption by remember { mutableStateOf("") }
    var screenshotsOnly by remember { mutableStateOf(false) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var allImages by remember { mutableStateOf<List<WatchImageItem>>(emptyList()) }

    LaunchedEffect(reloadTick) {
        isLoading = true
        allImages = withContext(Dispatchers.IO) { queryWatchImages(context) }
        isLoading = false
    }

    val currentSelected = selected
    if (currentSelected != null) {
        ImagePreviewConfirm(
            image = currentSelected,
            chatName = chatName,
            caption = caption,
            onCaptionChanged = { caption = it },
            onBack = {
                selected = null
                caption = ""
            },
            onConfirmSend = {
                onSendImage(currentSelected.uri, caption)
            }
        )
        return
    }

    val filtered = remember(allImages, screenshotsOnly) {
        if (screenshotsOnly) allImages.filter { it.isScreenshot } else allImages
    }
    val rows = remember(filtered) { filtered.chunked(2) }
    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onRotaryScrollEvent { event ->
                    coroutineScope.launch { listState.scrollBy(event.verticalScrollPixels) }
                    true
                }
                .focusRequester(focusRequester)
                .focusable(),
            contentPadding = PaddingValues(top = 26.dp, bottom = 36.dp, start = 14.dp, end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "title") {
                Text(
                    text = "Attach Photo",
                    color = WaGreen,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }

            item(key = "filter") {
                CompactChip(
                    onClick = { screenshotsOnly = !screenshotsOnly },
                    label = {
                        Text(
                            text = if (screenshotsOnly) "Screenshots ✓" else "All Photos",
                            fontSize = 11.sp
                        )
                    },
                    colors = if (screenshotsOnly) {
                        ChipDefaults.primaryChipColors(backgroundColor = WaGreen, contentColor = Color.Black)
                    } else {
                        ChipDefaults.secondaryChipColors()
                    }
                )
            }

            if (isLoading) {
                item(key = "loading") {
                    Text(
                        text = "Loading images…",
                        color = WaMutedText,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            } else if (rows.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (screenshotsOnly) "No screenshots found" else "No pictures found on watch",
                        color = WaMutedText,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            } else {
                items(rows, key = { row -> row.joinToString("_") { it.id.toString() } }) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ThumbnailTile(
                            image = pair[0],
                            modifier = Modifier.weight(1f),
                            onClick = { selected = pair[0] }
                        )
                        if (pair.size > 1) {
                            ThumbnailTile(
                                image = pair[1],
                                modifier = Modifier.weight(1f),
                                onClick = { selected = pair[1] }
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            item(key = "footer") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    CompactChip(
                        onClick = { reloadTick++ },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh",
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                    CompactChip(
                        onClick = onCancel,
                        label = { Text("Cancel", fontSize = 11.sp) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            }
        }
    }
}

@Composable
private fun ThumbnailTile(
    image: WatchImageItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, key1 = image.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(image.uri, Size(200, 200), null)
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(WaSurface)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = image.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(text = "…", color = WaMutedText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ImagePreviewConfirm(
    image: WatchImageItem,
    chatName: String,
    caption: String,
    onCaptionChanged: (String) -> Unit,
    onBack: () -> Unit,
    onConfirmSend: () -> Unit
) {
    val context = LocalContext.current
    val preview by produceState<Bitmap?>(initialValue = null, key1 = image.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.loadThumbnail(image.uri, Size(400, 400), null)
            }.getOrNull()
        }
    }

    val captionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val bundle = RemoteInput.getResultsFromIntent(result.data)
            val text = bundle?.getCharSequence(CAPTION_INPUT_KEY)?.toString()?.trim().orEmpty()
            onCaptionChanged(text)
        }
    }

    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .padding(top = 24.dp, bottom = 14.dp, start = 18.dp, end = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(WaSurface),
                contentAlignment = Alignment.Center
            ) {
                val bmp = preview
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = image.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(text = "Loading…", color = WaMutedText, fontSize = 11.sp)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            CompactChip(
                onClick = {
                    val inputs = listOf(
                        RemoteInput.Builder(CAPTION_INPUT_KEY)
                            .setLabel("Caption for $chatName")
                            .build()
                    )
                    val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
                    RemoteInputIntentHelper.putRemoteInputsExtra(intent, inputs)
                    runCatching { captionLauncher.launch(intent) }
                },
                label = {
                    Text(
                        text = caption.ifBlank { "Add caption" },
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = ChipDefaults.secondaryChipColors()
            )

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onBack,
                    modifier = Modifier.size(44.dp),
                    colors = ButtonDefaults.secondaryButtonColors()
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Cancel",
                        modifier = Modifier.size(22.dp)
                    )
                }
                Button(
                    onClick = onConfirmSend,
                    modifier = Modifier.size(44.dp),
                    colors = ButtonDefaults.primaryButtonColors(
                        backgroundColor = WaGreen,
                        contentColor = Color.Black
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.Send,
                        contentDescription = "Send Photo",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

private fun queryWatchImages(context: Context, limit: Int = 60): List<WatchImageItem> {
    val result = mutableListOf<WatchImageItem>()
    val projection = arrayOf(
        MediaStore.Images.Media._ID,
        MediaStore.Images.Media.DISPLAY_NAME,
        MediaStore.Images.Media.RELATIVE_PATH
    )
    val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
    runCatching {
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            sortOrder
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val pathCol = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            while (cursor.moveToNext() && result.size < limit) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol).orEmpty()
                val relPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
                val isScreenshot = relPath.contains("screenshot", ignoreCase = true) ||
                    name.contains("screenshot", ignoreCase = true)
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                result.add(WatchImageItem(id, uri, name, isScreenshot))
            }
        }
    }
    return result
}
