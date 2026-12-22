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
    val hasImage: Boolean = false,
    val hasAudio: Boolean = false,
    val audioSeconds: Int = 0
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

data class WaAudioPlaybackState(
    val activeMessageId: String? = null,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val errorMessageId: String? = null,
    val errorMessage: String? = null
)

fun formatAudioDuration(totalSeconds: Int): String {
    val clamped = totalSeconds.coerceAtLeast(0)
    val mins = clamped / 60
    val secs = clamped % 60
    return "$mins:${secs.toString().padStart(2, '0')}"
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

enum class WaFontSize(
    val storageKey: String,
    val label: String,
    val scale: Float
) {
    SMALL("small", "Small", 0.85f),
    NORMAL("normal", "Normal", 1.0f),
    LARGE("large", "Large", 1.2f),
    EXTRA_LARGE("extra_large", "Extra Large", 1.4f);

    companion object {
        fun fromStorageKey(key: String?): WaFontSize {
            if (key.isNullOrBlank()) return NORMAL
            return entries.firstOrNull { it.storageKey == key } ?: NORMAL
        }
    }
}
