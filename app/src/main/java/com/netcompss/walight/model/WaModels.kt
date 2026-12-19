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
    val isOutgoing: Boolean,
    val hasImage: Boolean = false
) {
    val imageCaption: String
        get() {
            if (!hasImage) return text
            val trimmed = text.trim()
            return when {
                trimmed == "[Photo]" -> ""
                trimmed.startsWith("[Photo] ") -> trimmed.removePrefix("[Photo] ").trim()
                else -> trimmed
            }
        }
}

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

enum class WaCallPhase {
    IDLE,
    CALLING,
    RINGING,
    CONNECTING,
    ACTIVE,
    ENDED
}

enum class WaCallDirection {
    NONE,
    OUTGOING,
    INCOMING
}

data class WaCallState(
    val seq: Long = 0L,
    val phase: WaCallPhase = WaCallPhase.IDLE,
    val callId: String = "",
    val peerJid: String = "",
    val peerName: String = "",
    val direction: WaCallDirection = WaCallDirection.NONE,
    val isMuted: Boolean = false,
    val isRemoteMuted: Boolean = false,
    val isVideo: Boolean = false,
    val error: String = "",
    val endReason: String = "",
    val startedAtMs: Long = 0L,
    val audioPort: Int = 18736,
    val sampleRate: Int = 16000,
    val frameSamples: Int = 960
)
