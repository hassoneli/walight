package com.netcompss.walight.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import com.netcompss.walight.model.WaAudioPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Single-active MediaPlayer controller for playing WhatsApp voice notes (OGG/Opus, MP4/AAC, MP3)
 * and local voice note previews on Wear OS.
 */
class WaVoicePlayer(context: Context) {

    companion object {
        private const val TAG = "WaVoicePlayer"
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(WaAudioPlaybackState())
    val state: StateFlow<WaAudioPlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var loadJob: Job? = null
    private var progressJob: Job? = null

    fun toggleMessage(
        chatId: String,
        msgId: String,
        fallbackDurationSec: Int,
        fetchAudioFile: suspend (String, String) -> Result<File>
    ) {
        val current = _state.value
        if (current.activeMessageId == msgId && !current.isLoading) {
            val mp = mediaPlayer
            if (mp != null) {
                if (current.isPlaying) {
                    runCatching { mp.pause() }
                    progressJob?.cancel()
                    _state.value = current.copy(
                        isPlaying = false,
                        positionMs = runCatching { mp.currentPosition }.getOrDefault(current.positionMs)
                    )
                } else {
                    requestFocus()
                    runCatching { mp.start() }
                    _state.value = current.copy(isPlaying = true)
                    startProgressLoop(msgId)
                }
                return
            }
        }

        stop()
        _state.value = WaAudioPlaybackState(
            activeMessageId = msgId,
            isLoading = true,
            isPlaying = false,
            positionMs = 0,
            durationMs = fallbackDurationSec * 1000
        )

        loadJob = scope.launch {
            val result = fetchAudioFile(chatId, msgId)
            result.onSuccess { file ->
                startPlayingFile(msgId, file, fallbackDurationSec)
            }.onFailure { err ->
                _state.value = WaAudioPlaybackState(
                    errorMessageId = msgId,
                    errorMessage = err.message ?: "Could not download voice message"
                )
            }
        }
    }

    fun toggleLocalFile(key: String, file: File, fallbackDurationSec: Int) {
        val current = _state.value
        if (current.activeMessageId == key && mediaPlayer != null) {
            val mp = mediaPlayer!!
            if (current.isPlaying) {
                runCatching { mp.pause() }
                progressJob?.cancel()
                _state.value = current.copy(
                    isPlaying = false,
                    positionMs = runCatching { mp.currentPosition }.getOrDefault(current.positionMs)
                )
            } else {
                requestFocus()
                runCatching { mp.start() }
                _state.value = current.copy(isPlaying = true)
                startProgressLoop(key)
            }
            return
        }
        stop()
        startPlayingFile(key, file, fallbackDurationSec)
    }

    private fun startPlayingFile(id: String, file: File, fallbackDurationSec: Int) {
        try {
            requestFocus()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val mp = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    progressJob?.cancel()
                    abandonFocus()
                    val dur = _state.value.durationMs
                    _state.value = WaAudioPlaybackState(
                        activeMessageId = null,
                        isLoading = false,
                        isPlaying = false,
                        positionMs = 0,
                        durationMs = dur
                    )
                    releaseMediaPlayerOnly()
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                    stop()
                    _state.value = WaAudioPlaybackState(
                        errorMessageId = id,
                        errorMessage = "Audio playback error"
                    )
                    true
                }
                prepare()
            }
            val durationMs = mp.duration.takeIf { it > 0 } ?: (fallbackDurationSec * 1000)
            mediaPlayer = mp
            mp.start()
            _state.value = WaAudioPlaybackState(
                activeMessageId = id,
                isLoading = false,
                isPlaying = true,
                positionMs = 0,
                durationMs = durationMs
            )
            startProgressLoop(id)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to play voice note", t)
            stop()
            _state.value = WaAudioPlaybackState(
                errorMessageId = id,
                errorMessage = "Cannot play audio"
            )
        }
    }

    private fun startProgressLoop(id: String) {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer
                val st = _state.value
                if (mp == null || st.activeMessageId != id || !st.isPlaying) break
                val pos = runCatching { mp.currentPosition }.getOrDefault(st.positionMs)
                val dur = runCatching { mp.duration }.getOrDefault(st.durationMs)
                    .takeIf { it > 0 } ?: st.durationMs
                _state.value = st.copy(positionMs = pos, durationMs = dur)
                delay(150L)
            }
        }
    }

    fun stop() {
        loadJob?.cancel()
        loadJob = null
        progressJob?.cancel()
        progressJob = null
        releaseMediaPlayerOnly()
        abandonFocus()
        _state.value = WaAudioPlaybackState()
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private fun releaseMediaPlayerOnly() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }

    private fun requestFocus() {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    val mp = mediaPlayer
                    if (mp != null && _state.value.isPlaying) {
                        runCatching { mp.pause() }
                        progressJob?.cancel()
                        _state.value = _state.value.copy(isPlaying = false)
                    }
                }
            }
            .build()
        focusRequest = req
        runCatching { audioManager.requestAudioFocus(req) }
    }

    private fun abandonFocus() {
        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
    }
}
