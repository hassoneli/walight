package com.netcompss.walight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.netcompss.walight.model.WaCallDirection
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.WaCallState
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import com.netcompss.walight.ui.theme.WaSurface
import com.netcompss.walight.ui.theme.WaTealDark
import kotlinx.coroutines.delay
import java.util.Locale

private val CallRed = Color(0xFFE53935)

@Composable
fun CallScreen(
    callState: WaCallState,
    isSpeakerEnabled: Boolean,
    onAnswer: () -> Unit,
    onReject: () -> Unit,
    onHangup: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onDismissEnded: () -> Unit
) {
    var elapsedSec by remember(callState.callId, callState.startedAtMs) { mutableLongStateOf(0L) }

    LaunchedEffect(callState.phase, callState.startedAtMs) {
        if (callState.phase == WaCallPhase.ACTIVE) {
            val start = if (callState.startedAtMs > 0L) callState.startedAtMs else System.currentTimeMillis()
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - start).coerceAtLeast(0L)) / 1000L
                delay(500)
            }
        } else {
            elapsedSec = 0L
        }
    }

    val peerName = callState.peerName.ifBlank { callState.peerJid.ifBlank { "WhatsApp" } }
    val initial = peerName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    val statusText = when (callState.phase) {
        WaCallPhase.CALLING -> "Calling…"
        WaCallPhase.RINGING -> if (callState.direction == WaCallDirection.INCOMING) "Incoming call" else "Ringing…"
        WaCallPhase.CONNECTING -> "Connecting…"
        WaCallPhase.ACTIVE -> {
            val mins = elapsedSec / 60
            val secs = elapsedSec % 60
            val timer = String.format(Locale.US, "%02d:%02d", mins, secs)
            if (callState.isRemoteMuted) "$timer · Muted" else timer
        }
        WaCallPhase.ENDED -> {
            when {
                callState.error.isNotBlank() -> callState.error
                callState.endReason.isNotBlank() -> "Ended (${callState.endReason})"
                else -> "Call ended"
            }
        }
        WaCallPhase.IDLE -> ""
    }

    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .padding(horizontal = 16.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(WaTealDark),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = initial,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = peerName,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(2.dp))

            Text(
                text = statusText,
                color = if (callState.phase == WaCallPhase.ACTIVE) WaGreen else WaMutedText,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            when {
                callState.phase == WaCallPhase.RINGING && callState.direction == WaCallDirection.INCOMING -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onReject,
                            modifier = Modifier.size(52.dp),
                            colors = ButtonDefaults.primaryButtonColors(
                                backgroundColor = CallRed,
                                contentColor = Color.White
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = "Decline",
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        Button(
                            onClick = onAnswer,
                            modifier = Modifier.size(52.dp),
                            colors = ButtonDefaults.primaryButtonColors(
                                backgroundColor = WaGreen,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.Call,
                                contentDescription = "Answer",
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }

                callState.phase == WaCallPhase.ENDED -> {
                    CompactChip(
                        onClick = onDismissEnded,
                        label = { Text("Done", fontSize = 12.sp) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }

                else -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onToggleMute,
                            modifier = Modifier.size(44.dp),
                            colors = ButtonDefaults.primaryButtonColors(
                                backgroundColor = if (callState.isMuted) Color.White else WaSurface,
                                contentColor = if (callState.isMuted) Color.Black else Color.White
                            )
                        ) {
                            Icon(
                                imageVector = if (callState.isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = if (callState.isMuted) "Unmute" else "Mute",
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Button(
                            onClick = onHangup,
                            modifier = Modifier.size(52.dp),
                            colors = ButtonDefaults.primaryButtonColors(
                                backgroundColor = CallRed,
                                contentColor = Color.White
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = "End Call",
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        Button(
                            onClick = onToggleSpeaker,
                            modifier = Modifier.size(44.dp),
                            colors = ButtonDefaults.primaryButtonColors(
                                backgroundColor = if (isSpeakerEnabled) Color.White else WaSurface,
                                contentColor = if (isSpeakerEnabled) Color.Black else Color.White
                            )
                        ) {
                            Icon(
                                imageVector = if (isSpeakerEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeDown,
                                contentDescription = if (isSpeakerEnabled) "Speaker On" else "Speaker Off",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
