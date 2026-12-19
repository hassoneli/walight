package com.netcompss.walight.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.netcompss.walight.audio.RecordedVoiceNote
import com.netcompss.walight.audio.WaVoicePlayer
import com.netcompss.walight.audio.WaVoiceRecorder
import com.netcompss.walight.model.formatAudioDuration
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import kotlinx.coroutines.delay

private const val MAX_RECORD_SECONDS = 120
private const val LIVE_BAR_COUNT = 16

@Composable
fun VoiceRecorderScreen(
    chatName: String,
    onSendVoice: (RecordedVoiceNote) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val recorder = remember { WaVoiceRecorder(context) }
    val previewPlayer = remember { WaVoicePlayer(context) }
    val previewState by previewPlayer.state.collectAsState()

    var isRecording by remember { mutableStateOf(false) }
    var elapsedSec by remember { mutableIntStateOf(0) }
    var recordedNote by remember { mutableStateOf<RecordedVoiceNote?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var recordSessionNonce by remember { mutableIntStateOf(0) }
    var sentAlready by remember { mutableStateOf(false) }
    val liveBars = remember {
        mutableStateListOf<Float>().apply {
            repeat(LIVE_BAR_COUNT) { add(0.12f) }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            previewPlayer.release()
            recorder.cancel()
            if (!sentAlready) {
                recordedNote?.file?.let { runCatching { it.delete() } }
            }
        }
    }

    LaunchedEffect(recordSessionNonce) {
        previewPlayer.stop()
        recordedNote?.file?.let { runCatching { it.delete() } }
        recordedNote = null
        errorMessage = null
        elapsedSec = 0
        for (i in 0 until LIVE_BAR_COUNT) liveBars[i] = 0.12f

        recorder.start()
            .onSuccess {
                isRecording = true
                while (isRecording) {
                    val level = recorder.pollAmplitude()
                    if (liveBars.size >= LIVE_BAR_COUNT) {
                        liveBars.removeAt(0)
                    }
                    liveBars.add(level)

                    val secs = (recorder.elapsedMillis() / 1000L).toInt()
                    elapsedSec = secs
                    if (secs >= MAX_RECORD_SECONDS) {
                        isRecording = false
                        recorder.stop()
                            .onSuccess { note -> recordedNote = note }
                            .onFailure { err -> errorMessage = err.message ?: "Recording failed" }
                        break
                    }
                    delay(80L)
                }
            }
            .onFailure { err ->
                isRecording = false
                errorMessage = err.message ?: "Could not access microphone"
            }
    }

    fun stopToPreview() {
        if (!isRecording) return
        isRecording = false
        recorder.stop()
            .onSuccess { note -> recordedNote = note }
            .onFailure { err -> errorMessage = err.message ?: "Recording too short" }
    }

    fun stopAndSendNow() {
        previewPlayer.stop()
        if (isRecording) {
            isRecording = false
            recorder.stop()
                .onSuccess { note ->
                    sentAlready = true
                    onSendVoice(note)
                }
                .onFailure { err ->
                    errorMessage = err.message ?: "Hold a bit longer to record"
                }
        } else {
            val note = recordedNote
            if (note != null) {
                sentAlready = true
                onSendVoice(note)
            }
        }
    }

    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .padding(top = 26.dp, bottom = 14.dp, start = 16.dp, end = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Header
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = chatName,
                    color = WaGreen,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (isRecording) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFFF5252))
                        )
                        Text(
                            text = "Recording ${formatAudioDuration(elapsedSec)}",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else if (recordedNote != null) {
                        Text(
                            text = "Voice note · ${formatAudioDuration(recordedNote!!.durationSeconds)}",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = "Voice Message",
                            color = WaMutedText,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            // Middle: live waveform / preview / error
            if (errorMessage != null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = errorMessage.orEmpty(),
                        color = Color(0xFFFF8A80),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    )
                    CompactChip(
                        onClick = { recordSessionNonce++ },
                        label = { Text("Try Again", fontSize = 11.sp) },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "Retry",
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            } else if (isRecording) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        liveBars.forEach { level ->
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height((6f + level * 26f).dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(WaGreen)
                            )
                        }
                    }
                    CompactChip(
                        onClick = { stopToPreview() },
                        label = { Text("Stop & Preview", fontSize = 10.sp) },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Stop,
                                contentDescription = "Stop",
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            } else if (recordedNote != null) {
                val note = recordedNote!!
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactChip(
                        onClick = {
                            previewPlayer.toggleLocalFile(
                                key = "preview",
                                file = note.file,
                                fallbackDurationSec = note.durationSeconds
                            )
                        },
                        label = {
                            Text(
                                text = if (previewState.isPlaying) {
                                    formatAudioDuration(previewState.positionMs / 1000)
                                } else {
                                    "Play"
                                },
                                fontSize = 11.sp
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = if (previewState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "Preview",
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                    Button(
                        onClick = { recordSessionNonce++ },
                        modifier = Modifier.size(34.dp),
                        colors = ButtonDefaults.secondaryButtonColors()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Re-record",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(24.dp))
            }

            // Bottom action buttons: Cancel + Send
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        previewPlayer.stop()
                        recorder.cancel()
                        onCancel()
                    },
                    modifier = Modifier.size(44.dp),
                    colors = ButtonDefaults.secondaryButtonColors()
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Cancel",
                        modifier = Modifier.size(20.dp)
                    )
                }

                Button(
                    onClick = { stopAndSendNow() },
                    enabled = isRecording || recordedNote != null,
                    modifier = Modifier.size(44.dp),
                    colors = ButtonDefaults.primaryButtonColors(
                        backgroundColor = WaGreen,
                        contentColor = Color.Black
                    )
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send Voice Message",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
