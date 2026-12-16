package com.netcompss.walight.model

enum class WaConnectionState {
    INITIALIZING,
    LOADING,
    NEED_QR,
    PAIRING_CODE,
    READY,
    ERROR
}

data class WaChat(
    val id: String,
    val name: String,
    val lastMessage: String,
    val time: String,
    val unreadCount: Int = 0,
    val isMuted: Boolean = false
)

data class WaMessage(
    val id: String,
    val sender: String,
    val text: String,
    val time: String,
    val isOutgoing: Boolean
)

data class WaSendResult(
    val requestId: String,
    val success: Boolean,
    val error: String? = null
)

data class NewMessageEvent(
    val chatId: String,
    val chatName: String,
    val messagePreview: String,
    val unreadCount: Int
)
