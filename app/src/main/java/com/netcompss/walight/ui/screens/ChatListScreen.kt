package com.netcompss.walight.ui.screens

import android.app.Activity
import android.app.RemoteInput
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.input.RemoteInputIntentHelper
import com.netcompss.walight.model.WaChat
import com.netcompss.walight.ui.theme.WaGreen
import com.netcompss.walight.ui.theme.WaMutedText
import com.netcompss.walight.ui.theme.WaSurface
import kotlinx.coroutines.launch

private const val SEARCH_INPUT_KEY = "walight_search_chats"
private const val PAGE_SIZE = 30

@Composable
fun ChatListScreen(
    chats: List<WaChat>,
    archivedCount: Int,
    isMonitoring: Boolean,
    onChatSelected: (WaChat) -> Unit,
    onOpenArchived: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val listState = rememberScalingLazyListState()
    val focusRequester = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var visibleCount by rememberSaveable { mutableIntStateOf(PAGE_SIZE) }

    val searchLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val bundle = RemoteInput.getResultsFromIntent(result.data)
            val text = bundle?.getCharSequence(SEARCH_INPUT_KEY)?.toString()?.trim().orEmpty()
            searchQuery = text
            visibleCount = PAGE_SIZE
        }
    }

    val filteredChats = remember(chats, searchQuery) {
        if (searchQuery.isBlank()) {
            chats
        } else {
            val q = searchQuery.lowercase()
            chats.filter {
                it.name.lowercase().contains(q) || it.lastMessage.lowercase().contains(q)
            }
        }
    }

    val displayedChats = remember(filteredChats, visibleCount) {
        filteredChats.take(visibleCount)
    }
    val remainingCount = (filteredChats.size - displayedChats.size).coerceAtLeast(0)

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
                        text = if (chats.isNotEmpty()) "WhatsApp (${chats.size})" else "WhatsApp",
                        color = WaGreen,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isMonitoring) {
                        Text(
                            text = "● Watching",
                            color = WaGreen,
                            fontSize = 9.sp
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val remoteInputs = listOf(
                                    RemoteInput.Builder(SEARCH_INPUT_KEY)
                                        .setLabel("Search chats & contacts")
                                        .build()
                                )
                                val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
                                RemoteInputIntentHelper.putRemoteInputsExtra(intent, remoteInputs)
                                runCatching { searchLauncher.launch(intent) }
                            },
                            modifier = Modifier.size(34.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Button(
                            onClick = onRefresh,
                            modifier = Modifier.size(34.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Button(
                            onClick = onOpenSettings,
                            modifier = Modifier.size(34.dp),
                            colors = ButtonDefaults.secondaryButtonColors()
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Settings",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            if (searchQuery.isBlank() && archivedCount > 0) {
                item(key = "archived_folder") {
                    CompactChip(
                        onClick = onOpenArchived,
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Archive,
                                contentDescription = "Archived",
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = "Archived ($archivedCount)",
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            }

            if (searchQuery.isNotBlank()) {
                item(key = "active_filter") {
                    CompactChip(
                        onClick = {
                            searchQuery = ""
                            visibleCount = PAGE_SIZE
                        },
                        label = {
                            Text(
                                text = "× \"$searchQuery\" (${filteredChats.size})",
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = ChipDefaults.primaryChipColors(
                            backgroundColor = WaGreen,
                            contentColor = Color.Black
                        )
                    )
                }
            }

            if (displayedChats.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (searchQuery.isNotBlank()) "No matching chats" else "Loading chats…",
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
                            onClick = { visibleCount += PAGE_SIZE },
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

@Composable
internal fun ChatRowChip(
    chat: WaChat,
    onClick: () -> Unit
) {
    Chip(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ChipDefaults.chipColors(
            backgroundColor = WaSurface,
            contentColor = Color.White,
            secondaryContentColor = WaMutedText
        ),
        label = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = chat.name,
                    fontSize = 13.sp,
                    fontWeight = if (chat.unreadCount > 0) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (chat.time.isNotBlank()) {
                    Text(
                        text = chat.time,
                        fontSize = 10.sp,
                        color = if (chat.unreadCount > 0) WaGreen else WaMutedText,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }
        },
        secondaryLabel = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = chat.lastMessage.ifBlank { "Tap to message" },
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (chat.unreadCount > 0) {
                    Box(
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .clip(CircleShape)
                            .background(WaGreen)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                            color = Color.Black,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    )
}
