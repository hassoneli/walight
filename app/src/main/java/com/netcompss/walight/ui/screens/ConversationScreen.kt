package com.netcompss.walight.ui.screens

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import android.graphics.Bitmap
import android.speech.RecognizerIntent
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import com.netcompss.walight.model.WaMessage
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaIncomingBubble
import com.netcompss.walight.ui.theme.WaMutedText
import com.netcompss.walight.ui.theme.WaOutgoingBubble
import kotlinx.coroutines.launch

private const val REMOTE_INPUT_KEY = "walight_reply_input"

private val QUICK_REPLIES = listOf(
    "OK 👍",
    "On my way",
    "Call you later",
    "Yes",
    "No",
    "Thanks!"
)

@Composable
fun ConversationScreen(
    chatId: String,
    chatName: String,
    canCall: Boolean,
    messages: List<WaMessage>,
    sendStatusText: String?,
    loadThumbnail: suspend (String, String) -> Bitmap?,
    onViewImage: (WaMessage) -> Unit,
    onCall: () -> Unit,
    onAttachImage: () -> Unit,
    onLoadOlder: () -> Unit,
    onSendReply: (String) -> Unit
) {
    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()

    val remoteInputLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val bundle = RemoteInput.getResultsFromIntent(result.data)
            val text = bundle?.getCharSequence(REMOTE_INPUT_KEY)?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                onSendReply(text)
            }
        }
    }

    val voiceInputLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim()
            if (!spoken.isNullOrEmpty()) {
                onSendReply(spoken)
            }
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    // Scroll to the latest messages when they load or update
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            // Index 0 is header, messages are 1..messages.size
            listState.scrollToItem(messages.size)
        }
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
                    coroutineScope.launch {
                        listState.scrollBy(event.verticalScrollPixels)
                    }
                    true
                }
                .focusRequester(focusRequester)
                .focusable(),
            contentPadding = PaddingValues(top = 26.dp, bottom = 40.dp, start = 10.dp, end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "header") {
                Text(
                    text = chatName,
                    color = WaGreen,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                )
            }

            if (messages.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "No messages loaded yet",
                        color = WaMutedText,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
            } else {
                item(key = "load_older") {
                    CompactChip(
                        onClick = onLoadOlder,
                        label = { Text("Load Older", fontSize = 11.sp) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
                items(messages, key = { it.id }) { msg ->
                    MessageBubble(
                        chatId = chatId,
                        message = msg,
                        loadThumbnail = loadThumbnail,
                        onViewImage = { onViewImage(msg) }
                    )
                }
            }

            if (!sendStatusText.isNullOrBlank()) {
                item(key = "status") {
                    Text(
                        text = sendStatusText,
                        color = WaGreen,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            item(key = "reply_actions") {
                Spacer(modifier = Modifier.height(4.dp))
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(
                                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                                    )
                                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Reply to $chatName")
                                }
                                runCatching { voiceInputLauncher.launch(intent) }
                            },
                            modifier = Modifier.size(44.dp),
                            colors = ButtonDefaults.primaryButtonColors(
                                backgroundColor = WaGreen,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "Voice Reply",
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Button(
                            onClick = {
                                val remoteInputs = listOf(
                                    RemoteInput.Builder(REMOTE_INPUT_KEY)
                                        .setLabel("Reply to $chatName")
                                        .build()
                                )
                                val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
                                RemoteInputIntentHelper.putRemoteInputsExtra(intent, remoteInputs)
                                runCatching { remoteInputLauncher.launch(intent) }
                            },
                            modifier = Modifier.size(44.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Keyboard,
                                contentDescription = "Keyboard Reply",
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onAttachImage,
                            modifier = Modifier.size(44.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = "Attach Photo",
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        if (canCall) {
                            Button(
                                onClick = onCall,
                                modifier = Modifier.size(44.dp),
                                colors = ButtonDefaults.secondaryButtonColors(
                                    contentColor = WaGreen
                                )
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Call,
                                    contentDescription = "Voice Call",
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }

            item(key = "quick_replies_label") {
                Text(
                    text = "Quick Replies",
                    color = WaMutedText,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            items(QUICK_REPLIES, key = { "qr_$it" }) { quickReply ->
                CompactChip(
                    onClick = { onSendReply(quickReply) },
                    label = {
                        Text(
                            text = quickReply,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }
        }
    }
}

@Composable
private fun MessageBubble(
    chatId: String,
    message: WaMessage,
    loadThumbnail: suspend (String, String) -> Bitmap?,
    onViewImage: () -> Unit
) {
    val alignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (message.isOutgoing) WaOutgoingBubble else WaIncomingBubble

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = alignment
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .clip(RoundedCornerShape(12.dp))
                .background(bubbleColor)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            if (!message.isOutgoing && message.sender.isNotBlank()) {
                Text(
                    text = message.sender,
                    color = WaGreen,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (message.hasImage) {
                var thumb by remember(chatId, message.id) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(chatId, message.id) {
                    thumb = loadThumbnail(chatId, message.id)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 3.dp, bottom = 4.dp)
                        .height(108.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable(onClick = onViewImage),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumb
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = message.imageCaption.ifBlank { "View photo" },
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "Tap",
                                color = Color.White,
                                fontSize = 8.sp
                            )
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = "View photo",
                                tint = WaGreen,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = "Tap to view photo",
                                color = Color.White,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
                val caption = message.imageCaption
                if (caption.isNotBlank()) {
                    Text(
                        text = caption,
                        color = Color.White,
                        fontSize = 12.sp,
                        lineHeight = 15.sp
                    )
                }
            } else {
                Text(
                    text = message.text,
                    color = Color.White,
                    fontSize = 12.sp,
                    lineHeight = 15.sp
                )
            }
            if (message.time.isNotBlank()) {
                Text(
                    text = message.time,
                    color = WaMutedText,
                    fontSize = 9.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
