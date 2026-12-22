package com.netcompss.walight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Switch
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.ToggleChip
import com.netcompss.walight.model.WaConnectionState
import com.netcompss.walight.model.WaFontSize
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    connectionState: WaConnectionState,
    statusDetail: String,
    isMonitoring: Boolean,
    fontSize: WaFontSize,
    onToggleMonitoring: (Boolean) -> Unit,
    onOpenFontSize: () -> Unit,
    onReload: () -> Unit,
    onResetSession: () -> Unit
) {
    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()
    var confirmReset by remember { mutableStateOf(false) }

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
                    coroutineScope.launch {
                        listState.scrollBy(event.verticalScrollPixels)
                    }
                    true
                }
                .focusRequester(focusRequester)
                .focusable(),
            contentPadding = PaddingValues(top = 28.dp, bottom = 40.dp, start = 10.dp, end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                Text(
                    text = "Settings",
                    color = WaGreen,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            item {
                Text(
                    text = "Status: ${connectionState.name} · $statusDetail",
                    color = WaMutedText,
                    fontSize = 10.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            item {
                ToggleChip(
                    checked = isMonitoring,
                    onCheckedChange = onToggleMonitoring,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Watch in Bg", fontSize = 12.sp) },
                    secondaryLabel = {
                        Text(
                            text = if (isMonitoring) "Notifications on" else "Foreground only",
                            fontSize = 10.sp
                        )
                    },
                    toggleControl = {
                        Switch(checked = isMonitoring)
                    }
                )
            }

            item {
                Chip(
                    onClick = onOpenFontSize,
                    modifier = Modifier.fillMaxWidth(),
                    icon = {
                        Icon(
                            imageVector = Icons.Default.FormatSize,
                            contentDescription = "Font Size",
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    label = { Text("Font Size", fontSize = 12.sp) },
                    secondaryLabel = {
                        Text(
                            text = fontSize.label,
                            fontSize = 10.sp
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }

            item {
                Chip(
                    onClick = onReload,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Reload WA Web", fontSize = 12.sp) },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }

            item {
                Chip(
                    onClick = {
                        if (confirmReset) {
                            confirmReset = false
                            onResetSession()
                        } else {
                            confirmReset = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(
                            text = if (confirmReset) "Tap again to Unlink" else "Unlink Device",
                            fontSize = 12.sp,
                            color = if (confirmReset) Color.Black else Color(0xFFFF8A80)
                        )
                    },
                    colors = if (confirmReset) {
                        ChipDefaults.primaryChipColors(
                            backgroundColor = Color(0xFFCF6679),
                            contentColor = Color.Black
                        )
                    } else {
                        ChipDefaults.secondaryChipColors()
                    }
                )
            }
        }
    }
}
