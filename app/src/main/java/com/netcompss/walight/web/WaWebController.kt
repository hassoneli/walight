package com.netcompss.walight.web

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import android.util.LruCache
import com.netcompss.walight.model.NewMessageEvent
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.WaCallState
import com.netcompss.walight.model.WaChat
import com.netcompss.walight.model.WaConnectionState
import com.netcompss.walight.model.WaMessage
import com.netcompss.walight.model.WaSendResult
import com.netcompss.walight.service.WaCallService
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
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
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
    private val thumbCache = LruCache<String, Bitmap>(64)
    private val fullImageCache = LruCache<String, Bitmap>(8)
    private val audioFileCache = LruCache<String, File>(32)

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

    private val _callState = MutableStateFlow(WaCallState())
    val callState: StateFlow<WaCallState> = _callState.asStateFlow()

    private val _isSpeakerEnabled = MutableStateFlow(true)
    val isSpeakerEnabled: StateFlow<Boolean> = _isSpeakerEnabled.asStateFlow()

    fun setSpeakerState(enabled: Boolean) {
        _isSpeakerEnabled.value = enabled
    }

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
                startCallEventLoop()
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to start native whatsmeow bridge", t)
                _connectionState.value = WaConnectionState.ERROR
                _statusDetail.value = "Engine error: ${t.message ?: t.javaClass.simpleName}"
                started = false
            }
        }
    }

    private fun startCallEventLoop() {
        scope.launch {
            var lastSeq = 0L
            while (isActive) {
                val json = httpGet("/call/events?since=$lastSeq&timeout=25", readTimeoutMs = 35_000)
                if (json != null) {
                    val parsed = WaBridgeParser.parseCallState(json)
                    if (parsed.seq > lastSeq || parsed.phase != _callState.value.phase) {
                        val prevPhase = _callState.value.phase
                        lastSeq = parsed.seq
                        _callState.value = parsed
                        if (parsed.phase in listOf(
                                WaCallPhase.RINGING,
                                WaCallPhase.CALLING,
                                WaCallPhase.CONNECTING,
                                WaCallPhase.ACTIVE
                            ) && prevPhase == WaCallPhase.IDLE
                        ) {
                            WaCallService.sync(appContext)
                        } else if (parsed.phase == WaCallPhase.IDLE || parsed.phase == WaCallPhase.ENDED) {
                            WaCallService.stop(appContext)
                        }
                    }
                } else {
                    delay(1_500L)
                }
            }
        }
    }

    fun startCall(chatId: String, peerName: String) {
        scope.launch {
            val payload = """{"chatId":"${WaBridgeParser.escapeJsString(chatId)}","peerName":"${WaBridgeParser.escapeJsString(peerName)}"}"""
            httpPost("/call/start", payload)
            WaCallService.sync(appContext)
        }
    }

    fun answerCall() {
        scope.launch {
            httpPost("/call/answer", "{}")
            WaCallService.sync(appContext)
        }
    }

    fun rejectCall() {
        scope.launch {
            httpPost("/call/reject", "{}")
        }
    }

    fun hangupCall() {
        scope.launch {
            httpPost("/call/hangup", "{}")
        }
    }

    fun setCallMuted(muted: Boolean) {
        scope.launch {
            httpPost("/call/mute", """{"muted":$muted}""")
        }
    }

    fun toggleSpeaker() {
        val next = !_isSpeakerEnabled.value
        _isSpeakerEnabled.value = next
        WaCallService.setSpeaker(appContext, next)
    }

    fun dismissEndedCall() {
        scope.launch {
            httpPost("/call/dismiss", "{}")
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

    fun sendImage(chatId: String, imageUri: Uri, caption: String = ""): String {
        val requestId = UUID.randomUUID().toString()
        scope.launch {
            try {
                val encoded = encodeImageForUpload(imageUri)
                if (encoded == null) {
                    _sendResults.tryEmit(WaSendResult(requestId, false, "Could not read image"))
                    return@launch
                }
                val (jpegBytes, thumbBytes, width, height) = encoded
                val dataB64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                val thumbB64 = Base64.encodeToString(thumbBytes, Base64.NO_WRAP)
                val cleanCaption = caption.trim()
                val payload = buildString(dataB64.length + thumbB64.length + 256) {
                    append("""{"chatId":"""")
                    append(WaBridgeParser.escapeJsString(chatId))
                    append("""","caption":"""")
                    append(WaBridgeParser.escapeJsString(cleanCaption))
                    append("""","mimeType":"image/jpeg","width":""")
                    append(width)
                    append(""","height":""")
                    append(height)
                    append(""","data":"""")
                    append(dataB64)
                    append("""","thumbnail":"""")
                    append(thumbB64)
                    append(""""}""")
                }
                val resp = httpPost("/send-image", payload, readTimeoutMs = 50_000)
                val parsed = if (resp != null) WaBridgeParser.parseSingleObject(resp) else emptyMap()
                val ok = parsed["ok"] == "true"
                val error = parsed["error"]?.ifBlank { null }
                _sendResults.tryEmit(WaSendResult(requestId, ok, error ?: if (!ok) "Photo send failed" else null))
                if (ok) {
                    fetchMessages(chatId)
                    fetchChats()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "sendImage failed", t)
                _sendResults.tryEmit(WaSendResult(requestId, false, t.message ?: "Photo send failed"))
            }
        }
        return requestId
    }

    private data class EncodedImage(
        val jpeg: ByteArray,
        val thumbnail: ByteArray,
        val width: Int,
        val height: Int
    )

    private fun encodeImageForUpload(uri: Uri): EncodedImage? {
        val resolver = appContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        val maxDim = 1600
        var sampleSize = 1
        while (srcW / sampleSize > maxDim * 2 || srcH / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val scaled = scaleBitmapIfNeeded(decoded, maxDim)
        if (scaled !== decoded) decoded.recycle()

        val jpegOut = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, jpegOut)
        val finalW = scaled.width
        val finalH = scaled.height

        val thumb = scaleBitmapIfNeeded(scaled, 160)
        val thumbOut = ByteArrayOutputStream()
        thumb.compress(Bitmap.CompressFormat.JPEG, 60, thumbOut)
        if (thumb !== scaled) thumb.recycle()
        scaled.recycle()

        return EncodedImage(jpegOut.toByteArray(), thumbOut.toByteArray(), finalW, finalH)
    }

    private fun scaleBitmapIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        val longest = maxOf(w, h)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val newW = (w * ratio).toInt().coerceAtLeast(1)
        val newH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, newW, newH, true)
    }

    suspend fun loadMessageThumbnail(chatId: String, msgId: String): Bitmap? = withContext(Dispatchers.IO) {
        val cacheKey = "$chatId|$msgId"
        thumbCache.get(cacheKey)?.let { return@withContext it }
        fullImageCache.get(cacheKey)?.let { return@withContext it }

        val encChat = URLEncoder.encode(chatId, "UTF-8")
        val encMsg = URLEncoder.encode(msgId, "UTF-8")
        val (code, bytes) = httpGetBytes("/media/thumb?chatId=$encChat&msgId=$encMsg", readTimeoutMs = 8_000)
        if (code !in 200..299 || bytes == null || bytes.isEmpty()) return@withContext null

        val bmp = decodeSampledBitmap(bytes, maxDim = 320) ?: return@withContext null
        thumbCache.put(cacheKey, bmp)
        bmp
    }

    suspend fun loadFullImage(chatId: String, msgId: String): Result<Bitmap> = withContext(Dispatchers.IO) {
        val cacheKey = "$chatId|$msgId"
        fullImageCache.get(cacheKey)?.let { return@withContext Result.success(it) }

        val encChat = URLEncoder.encode(chatId, "UTF-8")
        val encMsg = URLEncoder.encode(msgId, "UTF-8")
        val (code, bytes) = httpGetBytes("/media/image?chatId=$encChat&msgId=$encMsg", readTimeoutMs = 40_000)
        if (code !in 200..299 || bytes == null || bytes.isEmpty()) {
            val errJson = bytes?.toString(Charsets.UTF_8).orEmpty()
            val errMsg = WaBridgeParser.parseSingleObject(errJson)["error"]?.ifBlank { null }
                ?: "Could not download image"
            return@withContext Result.failure(IllegalStateException(errMsg))
        }

        val bmp = decodeSampledBitmap(bytes, maxDim = 1024)
            ?: return@withContext Result.failure(IllegalStateException("Unsupported image format"))
        fullImageCache.put(cacheKey, bmp)
        if (thumbCache.get(cacheKey) == null) {
            thumbCache.put(cacheKey, bmp)
        }
        Result.success(bmp)
    }

    private fun decodeSampledBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while (w / sample > maxDim * 2 || h / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val scaled = scaleBitmapIfNeeded(decoded, maxDim)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    suspend fun fetchAudioFile(chatId: String, msgId: String): Result<File> = withContext(Dispatchers.IO) {
        val cacheKey = "$chatId|$msgId"
        audioFileCache.get(cacheKey)?.takeIf { it.exists() && it.length() > 0L }?.let {
            return@withContext Result.success(it)
        }

        val encChat = URLEncoder.encode(chatId, "UTF-8")
        val encMsg = URLEncoder.encode(msgId, "UTF-8")
        val (code, mimeType, bytes) = httpGetBytesWithMime("/media/audio?chatId=$encChat&msgId=$encMsg", readTimeoutMs = 40_000)
        if (code !in 200..299 || bytes == null || bytes.isEmpty()) {
            val errJson = bytes?.toString(Charsets.UTF_8).orEmpty()
            val errMsg = WaBridgeParser.parseSingleObject(errJson)["error"]?.ifBlank { null }
                ?: "Could not download voice message"
            return@withContext Result.failure(IllegalStateException(errMsg))
        }

        val ext = when {
            mimeType.contains("mp4", ignoreCase = true) || mimeType.contains("m4a", ignoreCase = true) -> ".m4a"
            mimeType.contains("mpeg", ignoreCase = true) || mimeType.contains("mp3", ignoreCase = true) -> ".mp3"
            else -> ".ogg"
        }
        val dir = File(appContext.cacheDir, "wa_audio").apply { mkdirs() }
        val safeName = "aud_${cacheKey.hashCode().toUInt().toString(16)}$ext"
        val outFile = File(dir, safeName)
        outFile.writeBytes(bytes)
        audioFileCache.put(cacheKey, outFile)
        Result.success(outFile)
    }

    fun sendAudio(
        chatId: String,
        audioFile: File,
        mimeType: String,
        durationSeconds: Int,
        waveform: ByteArray
    ): String {
        val requestId = UUID.randomUUID().toString()
        scope.launch {
            try {
                if (!audioFile.exists() || audioFile.length() == 0L) {
                    _sendResults.tryEmit(WaSendResult(requestId, false, "Empty recording"))
                    return@launch
                }
                val bytes = audioFile.readBytes()
                val dataB64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val waveB64 = Base64.encodeToString(waveform, Base64.NO_WRAP)
                val payload = buildString(dataB64.length + waveB64.length + 256) {
                    append("""{"chatId":"""")
                    append(WaBridgeParser.escapeJsString(chatId))
                    append("""","mimeType":"""")
                    append(WaBridgeParser.escapeJsString(mimeType))
                    append("""","seconds":""")
                    append(durationSeconds.coerceAtLeast(1))
                    append(""","ptt":true,"data":"""")
                    append(dataB64)
                    append("""","waveform":"""")
                    append(waveB64)
                    append(""""}""")
                }
                val resp = httpPost("/send-audio", payload, readTimeoutMs = 50_000)
                val parsed = if (resp != null) WaBridgeParser.parseSingleObject(resp) else emptyMap()
                val ok = parsed["ok"] == "true"
                val error = parsed["error"]?.ifBlank { null }
                _sendResults.tryEmit(WaSendResult(requestId, ok, error ?: if (!ok) "Voice send failed" else null))
                if (ok) {
                    fetchMessages(chatId)
                    fetchChats()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "sendAudio failed", t)
                _sendResults.tryEmit(WaSendResult(requestId, false, t.message ?: "Voice send failed"))
            } finally {
                runCatching { audioFile.delete() }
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
            thumbCache.evictAll()
            fullImageCache.evictAll()
            audioFileCache.evictAll()
            runCatching { File(appContext.cacheDir, "wa_audio").deleteRecursively() }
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

    private fun httpGet(path: String, readTimeoutMs: Int = 5000): String? {
        return try {
            val conn = (URL("$BASE_URL$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3000
                readTimeout = readTimeoutMs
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

    private fun httpGetBytes(path: String, readTimeoutMs: Int = 15000): Pair<Int, ByteArray?> {
        val (code, _, bytes) = httpGetBytesWithMime(path, readTimeoutMs)
        return code to bytes
    }

    private fun httpGetBytesWithMime(path: String, readTimeoutMs: Int = 15000): Triple<Int, String, ByteArray?> {
        return try {
            val conn = (URL("$BASE_URL$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = readTimeoutMs
            }
            try {
                val code = conn.responseCode
                val mime = conn.contentType.orEmpty()
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val bytes = stream?.use { it.readBytes() }
                Triple(code, mime, bytes)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.d(TAG, "GET bytes $path failed: ${e.message}")
            Triple(-1, "", null)
        }
    }

    private fun httpPost(path: String, jsonBody: String, readTimeoutMs: Int = 20000): String? {
        return try {
            val conn = (URL("$BASE_URL$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = readTimeoutMs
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
