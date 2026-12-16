package com.netcompss.walight.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.netcompss.walight.model.WaChat
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import com.netcompss.walight.ui.theme.WaSurface
import kotlinx.coroutines.launch

private const val ARCHIVED_PAGE_SIZE = 30

@Composable
fun ArchivedChatsScreen(
    chats: List<WaChat>,
    isLoading: Boolean,
    onChatSelected: (WaChat) -> Unit,
    onRefresh: () -> Unit
) {
    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()
    var visibleCount by rememberSaveable { mutableIntStateOf(ARCHIVED_PAGE_SIZE) }

    val displayedChats = remember(chats, visibleCount) {
        chats.take(visibleCount)
    }
    val remainingCount = (chats.size - displayedChats.size).coerceAtLeast(0)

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
            contentPadding = PaddingValues(top = 28.dp, bottom = 40.dp, start = 8.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item(key = "header") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(bottom = 2.dp)
                ) {
                    Text(
                        text = if (chats.isNotEmpty()) "Archived (${chats.size})" else "Archived",
                        color = WaGreen,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        onClick = onRefresh,
                        modifier = Modifier.size(34.dp),
                        colors = ButtonDefaults.secondaryButtonColors()
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh archived",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (isLoading && displayedChats.isEmpty()) {
                item(key = "loading") {
                    CircularProgressIndicator(
                        indicatorColor = WaGreen,
                        trackColor = WaSurface,
                        strokeWidth = 3.dp,
                        modifier = Modifier
                            .padding(top = 12.dp)
                            .size(28.dp)
                    )
                }
            } else if (displayedChats.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "No archived chats",
                        color = WaMutedText,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            } else {
                items(displayedChats, key = { it.id }) { chat ->
                    ChatRowChip(chat = chat, onClick = { onChatSelected(chat) })
                }

                if (remainingCount > 0) {
                    item(key = "load_more") {
                        CompactChip(
                            onClick = { visibleCount += ARCHIVED_PAGE_SIZE },
                            label = {
                                Text(
                                    text = "Load More ($remainingCount more)",
                                    fontSize = 11.sp
                                )
                            },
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
}
