package com.netcompss.walight.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.netcompss.walight.model.WaConnectionState
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import com.netcompss.walight.ui.theme.WaSurface

@Composable
fun LinkingScreen(
    connectionState: WaConnectionState,
    statusDetail: String,
    qrBitmap: Bitmap?,
    pairingCode: String?,
    onRequestPhoneLink: (String) -> Unit,
    onReload: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var showPhoneInput by remember { mutableStateOf(false) }

    val view = LocalView.current
    val keepScreenOn = connectionState == WaConnectionState.NEED_QR ||
        connectionState == WaConnectionState.PAIRING_CODE
    DisposableEffect(view, keepScreenOn) {
        val previous = view.keepScreenOn
        if (keepScreenOn) {
            view.keepScreenOn = true
        }
        onDispose {
            view.keepScreenOn = previous
        }
    }

    if (showPhoneInput && connectionState != WaConnectionState.PAIRING_CODE) {
        PhoneNumberInputScreen(
            onSubmit = { phone ->
                showPhoneInput = false
                onRequestPhoneLink(phone)
            },
            onCancel = { showPhoneInput = false }
        )
        return
    }

    val listState = rememberScalingLazyListState()

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(top = 26.dp, bottom = 36.dp, start = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                connectionState == WaConnectionState.PAIRING_CODE && !pairingCode.isNullOrBlank() -> {
                    item {
                        Text(
                            text = "Link Code",
                            color = WaGreen,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    item {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(WaSurface)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = pairingCode,
                                color = Color.White,
                                fontSize = 22.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp
                            )
                        }
                    }
                    item {
                        Text(
                            text = "WhatsApp → Linked Devices → Link with phone number",
                            color = WaMutedText,
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                    item {
                        CompactChip(
                            onClick = onReload,
                            label = { Text("Back to QR", fontSize = 12.sp) },
                            colors = ChipDefaults.secondaryChipColors()
                        )
                    }
                }

                connectionState == WaConnectionState.NEED_QR && qrBitmap != null -> {
                    item {
                        Text(
                            text = "Scan with WhatsApp",
                            color = WaGreen,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    item {
                        Box(
                            modifier = Modifier
                                .size(134.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White)
                                .padding(8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "WhatsApp Web QR Code",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    item {
                        CompactChip(
                            onClick = { showPhoneInput = true },
                            label = { Text("Link by Phone #", fontSize = 12.sp) },
                            colors = ChipDefaults.primaryChipColors(
                                backgroundColor = WaGreen,
                                contentColor = Color.Black
                            )
                        )
                    }
                    item {
                        CompactChip(
                            onClick = onOpenSettings,
                            label = { Text("Settings", fontSize = 11.sp) },
                            colors = ChipDefaults.secondaryChipColors()
                        )
                    }
                }

                else -> {
                    item {
                        Spacer(modifier = Modifier.height(10.dp))
                        CircularProgressIndicator(
                            indicatorColor = WaGreen,
                            trackColor = WaSurface,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    item {
                        Text(
                            text = statusDetail,
                            color = Color.White,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CompactChip(
                                onClick = onReload,
                                label = { Text("Retry", fontSize = 11.sp) },
                                colors = ChipDefaults.secondaryChipColors()
                            )
                            CompactChip(
                                onClick = onOpenSettings,
                                label = { Text("Settings", fontSize = 11.sp) },
                                colors = ChipDefaults.secondaryChipColors()
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneNumberInputScreen(
    onSubmit: (String) -> Unit,
    onCancel: () -> Unit
) {
    var phone by remember { mutableStateOf("+") }
    val listState = rememberScalingLazyListState()

    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf("+", "0", "⌫")
    )

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(top = 24.dp, bottom = 36.dp, start = 10.dp, end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = "Phone (with country code)",
                    color = WaMutedText,
                    fontSize = 10.sp
                )
            }
            item {
                Text(
                    text = phone.ifEmpty { "+" },
                    color = WaGreen,
                    fontSize = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            rows.forEach { row ->
                item {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        row.forEach { key ->
                            Button(
                                onClick = {
                                    when (key) {
                                        "⌫" -> if (phone.isNotEmpty()) phone = phone.dropLast(1)
                                        "+" -> if (!phone.startsWith("+")) phone = "+$phone"
                                        else -> if (phone.length < 16) phone += key
                                    }
                                },
                                modifier = Modifier.size(36.dp),
                                colors = ButtonDefaults.secondaryButtonColors()
                            ) {
                                Text(text = key, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
            item {
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactChip(
                        onClick = onCancel,
                        label = { Text("Back", fontSize = 11.sp) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                    CompactChip(
                        onClick = { if (phone.length >= 7) onSubmit(phone) },
                        enabled = phone.length >= 7,
                        label = { Text("Get Code", fontSize = 11.sp) },
                        colors = ChipDefaults.primaryChipColors(
                            backgroundColor = WaGreen,
                            contentColor = Color.Black
                        )
                    )
                }
            }
        }
    }
}
