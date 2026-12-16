package com.netcompss.walight.web

import com.netcompss.walight.model.NewMessageEvent
import com.netcompss.walight.model.WaChat

/**
 * Tracks chat list snapshots and detects newly arrived unread messages.
 * The first non-empty snapshot establishes a baseline so existing unread chats
 * do not flood notifications on startup.
 */
class NewMessageDetector {

    private var initialized = false
    private val lastSeen = mutableMapOf<String, Pair<Int, String>>()

    @Synchronized
    fun reset() {
        initialized = false
        lastSeen.clear()
    }

    @Synchronized
    fun onChatsUpdated(
        chats: List<WaChat>,
        currentlyViewedChatId: String?
    ): List<NewMessageEvent> {
        if (!initialized) {
            if (chats.isNotEmpty()) {
                chats.forEach { chat ->
                    lastSeen[chat.id] = chat.unreadCount to chat.lastMessage
                }
                initialized = true
            }
            return emptyList()
        }

        val events = mutableListOf<NewMessageEvent>()
        for (chat in chats) {
            val prev = lastSeen[chat.id]
            lastSeen[chat.id] = chat.unreadCount to chat.lastMessage

            if (chat.isMuted || chat.unreadCount <= 0) continue
            if (currentlyViewedChatId != null &&
                (currentlyViewedChatId == chat.id || currentlyViewedChatId == chat.name)
            ) continue

            val isNew = when {
                prev == null -> true
                chat.unreadCount > prev.first -> true
                chat.lastMessage.isNotBlank() && chat.lastMessage != prev.second -> true
                else -> false
            }

            if (isNew) {
                events.add(
                    NewMessageEvent(
                        chatId = chat.id,
                        chatName = chat.name,
                        messagePreview = chat.lastMessage.ifBlank { "New message" },
                        unreadCount = chat.unreadCount
                    )
                )
            }
        }
        return events
    }
}
