package com.netcompss.walight.web

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.netcompss.walight.model.NewMessageEvent
import com.netcompss.walight.model.WaChat
import com.netcompss.walight.model.WaConnectionState
import com.netcompss.walight.model.WaMessage
import com.netcompss.walight.model.WaSendResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/**
 * Application-scoped controller backed by the embedded native whatsmeow engine
 * (no Android System WebView required, works on all Wear OS watches).
 */
class WaWebController(private val appContext: Context) {

    companion object {
        private const val TAG = "WaWebController"
        private const val LOCAL_PORT = 18735
        private const val BASE_URL = "http://127.0.0.1:$LOCAL_PORT"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val newMessageDetector = NewMessageDetector()

    @Volatile
    private var started = false

    @Volatile
    private var isForegroundActive = true

    @Volatile
    private var currentlyVisibleChatId: String? = null

    private var lastQrContent: String = ""

    private val _connectionState = MutableStateFlow(WaConnectionState.INITIALIZING)
    val connectionState: StateFlow<WaConnectionState> = _connectionState.asStateFlow()

    private val _statusDetail = MutableStateFlow("Starting WhatsApp engine…")
    val statusDetail: StateFlow<String> = _statusDetail.asStateFlow()

    private val _qrBitmap = MutableStateFlow<Bitmap?>(null)
    val qrBitmap: StateFlow<Bitmap?> = _qrBitmap.asStateFlow()

    private val _pairingCode = MutableStateFlow<String?>(null)
    val pairingCode: StateFlow<String?> = _pairingCode.asStateFlow()

    private val _chats = MutableStateFlow<List<WaChat>>(emptyList())
    val chats: StateFlow<List<WaChat>> = _chats.asStateFlow()

    private val _archivedCount = MutableStateFlow(0)
    val archivedCount: StateFlow<Int> = _archivedCount.asStateFlow()

    private val _archivedChats = MutableStateFlow<List<WaChat>>(emptyList())
    val archivedChats: StateFlow<List<WaChat>> = _archivedChats.asStateFlow()

    private val _isLoadingArchived = MutableStateFlow(false)
    val isLoadingArchived: StateFlow<Boolean> = _isLoadingArchived.asStateFlow()

    private val _activeChatId = MutableStateFlow<String?>(null)
    val activeChatId: StateFlow<String?> = _activeChatId.asStateFlow()

    private val _messages = MutableStateFlow<List<WaMessage>>(emptyList())
    val messages: StateFlow<List<WaMessage>> = _messages.asStateFlow()

    private val _isMonitoring = MutableStateFlow(false)
    val isMonitoring: StateFlow<Boolean> = _isMonitoring.asStateFlow()

    private val _sendResults = MutableSharedFlow<WaSendResult>(extraBufferCapacity = 16)
    val sendResults: SharedFlow<WaSendResult> = _sendResults.asSharedFlow()

    private val _newMessageEvents = MutableSharedFlow<NewMessageEvent>(extraBufferCapacity = 32)
    val newMessageEvents: SharedFlow<NewMessageEvent> = _newMessageEvents.asSharedFlow()

    fun setMonitoringActive(active: Boolean) {
        _isMonitoring.value = active
    }

    fun setVisibleChatInUi(chatId: String?) {
        currentlyVisibleChatId = chatId
        if (chatId == null) {
            _activeChatId.value = null
        }
    }

    fun ensureStarted() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
        }

        scope.launch {
            try {
                _connectionState.value = WaConnectionState.LOADING
                _statusDetail.value = "Starting WhatsApp engine…"
                val dataDir = File(appContext.filesDir, "wa_session").apply { mkdirs() }
                val rc = WaNativeBridge.start(dataDir.absolutePath, LOCAL_PORT)
                if (rc != 0) {
                    _connectionState.value = WaConnectionState.ERROR
                    _statusDetail.value = "Native engine error ($rc)"
                    started = false
                    return@launch
                }
                delay(400)
                startPollingLoop()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start native whatsmeow bridge", t)
                _connectionState.value = WaConnectionState.ERROR
                _statusDetail.value = "Engine error: ${t.message ?: t.javaClass.simpleName}"
                started = false
            }
        }
    }

    private fun startPollingLoop() {
        scope.launch {
            while (isActive) {
                if (isForegroundActive || _isMonitoring.value) {
                    pollOnce()
                }
                val intervalMs = when {
                    !isForegroundActive && _isMonitoring.value -> 8_000L
                    _connectionState.value == WaConnectionState.READY -> 2_500L
                    else -> 1_200L
                }
                delay(intervalMs)
            }
        }
    }

    private fun pollOnce() {
        val stateJson = httpGet("/state") ?: return
        val map = WaBridgeParser.parseSingleObject(stateJson)
        val rawState = map["state"].orEmpty()
        val detail = map["detail"].orEmpty()
        val qrCode = map["qrCode"].orEmpty()
        val pairing = map["pairingCode"].orEmpty()
        _archivedCount.value = map["archivedCount"]?.toIntOrNull() ?: 0

        val mapped = when (rawState) {
            "READY" -> WaConnectionState.READY
            "NEED_QR" -> WaConnectionState.NEED_QR
            "PAIRING_CODE" -> WaConnectionState.PAIRING_CODE
            "ERROR" -> WaConnectionState.ERROR
            else -> WaConnectionState.LOADING
        }
        _connectionState.value = mapped
        if (detail.isNotBlank()) {
            _statusDetail.value = detail
        }

        if (mapped == WaConnectionState.NEED_QR && qrCode.isNotBlank() && qrCode != lastQrContent) {
            lastQrContent = qrCode
            _qrBitmap.value = QrBitmapGenerator.generate(qrCode, 360)
        } else if (mapped == WaConnectionState.READY) {
            lastQrContent = ""
            _qrBitmap.value = null
            _pairingCode.value = null
        }

        if (mapped == WaConnectionState.PAIRING_CODE && pairing.isNotBlank()) {
            _pairingCode.value = formatPairingCode(pairing)
        }

        if (mapped == WaConnectionState.READY) {
            fetchChats()
            val openId = _activeChatId.value
            if (!openId.isNullOrBlank()) {
                fetchMessages(openId)
            }
        }
    }

    private fun fetchChats() {
        val json = httpGet("/chats") ?: return
        val parsed = WaBridgeParser.parseChats(json)
        _chats.value = parsed
        val newEvents = newMessageDetector.onChatsUpdated(parsed, currentlyVisibleChatId)
        newEvents.forEach { event ->
            _newMessageEvents.tryEmit(event)
        }
    }

    fun loadArchivedChats() {
        scope.launch {
            _isLoadingArchived.value = true
            try {
                val json = httpGet("/chats?archived=true")
                if (json != null) {
                    _archivedChats.value = WaBridgeParser.parseChats(json)
                }
            } finally {
                _isLoadingArchived.value = false
            }
        }
    }

    private fun fetchMessages(chatId: String) {
        val encoded = URLEncoder.encode(chatId, "UTF-8")
        val json = httpGet("/messages?chatId=$encoded") ?: return
        val parsed = WaBridgeParser.parseMessages(json)
        if (_activeChatId.value == chatId) {
            _messages.value = parsed
        }
    }

    fun triggerScan() {
        scope.launch {
            pollOnce()
        }
    }

    fun syncDirectory() {
        scope.launch {
            httpPost("/sync-directory", "{}")
            delay(800)
            pollOnce()
        }
    }

    fun loadOlderMessages(chatId: String) {
        scope.launch {
            val payload = """{"chatId":"${WaBridgeParser.escapeJsString(chatId)}"}"""
            httpPost("/load-older", payload)
            delay(1500)
            fetchMessages(chatId)
        }
    }

    fun pauseIfNotMonitoring() {
        isForegroundActive = false
    }

    fun resumeWebView() {
        isForegroundActive = true
        if (started) {
            triggerScan()
        }
    }

    fun openChat(chatId: String) {
        _activeChatId.value = chatId
        _messages.value = emptyList()
        scope.launch {
            fetchMessages(chatId)
        }
    }

    fun sendMessage(chatId: String, text: String): String {
        val requestId = UUID.randomUUID().toString()
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            _sendResults.tryEmit(WaSendResult(requestId, false, "Empty message"))
            return requestId
        }
        scope.launch {
            val payload = """{"chatId":"${WaBridgeParser.escapeJsString(chatId)}","text":"${WaBridgeParser.escapeJsString(trimmed)}"}"""
            val resp = httpPost("/send", payload)
            val parsed = if (resp != null) WaBridgeParser.parseSingleObject(resp) else emptyMap()
            val ok = parsed["ok"] == "true"
            val error = parsed["error"]?.ifBlank { null }
            _sendResults.tryEmit(WaSendResult(requestId, ok, error ?: if (!ok) "Send failed" else null))
            if (ok) {
                fetchMessages(chatId)
                fetchChats()
            }
        }
        return requestId
    }

    fun requestPhoneLink(phoneNumber: String) {
        val cleaned = phoneNumber.trim()
        if (cleaned.isEmpty()) return
        _statusDetail.value = "Requesting pairing code…"
        scope.launch {
            val payload = """{"phone":"${WaBridgeParser.escapeJsString(cleaned)}"}"""
            val resp = httpPost("/pair-phone", payload)
            val parsed = if (resp != null) WaBridgeParser.parseSingleObject(resp) else emptyMap()
            if (parsed["ok"] == "true") {
                val code = parsed["code"].orEmpty()
                if (code.isNotBlank()) {
                    _pairingCode.value = formatPairingCode(code)
                    _connectionState.value = WaConnectionState.PAIRING_CODE
                }
            } else {
                _statusDetail.value = parsed["error"]?.ifBlank { "Phone pairing failed" } ?: "Phone pairing failed"
            }
        }
    }

    fun reload() {
        scope.launch {
            _connectionState.value = WaConnectionState.LOADING
            _statusDetail.value = "Reconnecting…"
            if (!started) {
                ensureStarted()
            } else {
                httpPost("/reconnect", "{}")
                delay(500)
                pollOnce()
            }
        }
    }

    fun resetSession() {
        scope.launch {
            newMessageDetector.reset()
            _chats.value = emptyList()
            _archivedChats.value = emptyList()
            _archivedCount.value = 0
            _isLoadingArchived.value = false
            _messages.value = emptyList()
            _activeChatId.value = null
            _qrBitmap.value = null
            _pairingCode.value = null
            lastQrContent = ""
            _connectionState.value = WaConnectionState.LOADING
            _statusDetail.value = "Clearing session…"
            httpPost("/logout", "{}")
            delay(800)
            pollOnce()
        }
    }

    private fun formatPairingCode(code: String): String {
        val clean = code.replace("-", "").trim()
        return if (clean.length == 8) {
            "${clean.substring(0, 4)}-${clean.substring(4, 8)}"
        } else {
            code
        }
    }

    private fun httpGet(path: String): String? {
        return try {
            val conn = (URL("$BASE_URL$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3000
                readTimeout = 5000
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.d(TAG, "GET $path failed: ${e.message}")
            null
        }
    }

    private fun httpPost(path: String, jsonBody: String): String? {
        return try {
            val conn = (URL("$BASE_URL$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = 20000
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.d(TAG, "POST $path failed: ${e.message}")
            null
        }
    }
}
