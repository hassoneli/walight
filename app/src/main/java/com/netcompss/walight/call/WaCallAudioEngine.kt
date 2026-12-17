package com.netcompss.walight.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-duplex 16 kHz mono s16le PCM bridge between Android AudioRecord/AudioTrack
 * and the embedded Go meowcaller engine listening on 127.0.0.1:<audioPort>.
 */
class WaCallAudioEngine(context: Context) {

    companion object {
        private const val TAG = "WaCallAudioEngine"
        private const val DEFAULT_SAMPLE_RATE = 16000
        private const val DEFAULT_FRAME_SAMPLES = 960
    }

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val running = AtomicBoolean(false)
    @Volatile
    private var muted = false
    @Volatile
    private var speakerEnabled = true

    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var audioTrack: AudioTrack? = null
    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null
    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null
    private var focusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL

    private var workerThread: Thread? = null
    private var micThread: Thread? = null
    private var spkThread: Thread? = null

    fun isRunning(): Boolean = running.get()

    fun setMuted(isMuted: Boolean) {
        muted = isMuted
    }

    fun isSpeakerEnabled(): Boolean = speakerEnabled

    @Suppress("DEPRECATION")
    fun setSpeakerEnabled(enabled: Boolean) {
        speakerEnabled = enabled
        if (!running.get()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (enabled) {
                    val speaker = audioManager.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                    }
                    if (speaker != null) {
                        audioManager.setCommunicationDevice(speaker)
                    }
                } else {
                    val btOrEarpiece = audioManager.availableCommunicationDevices.firstOrNull {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                            it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                    if (btOrEarpiece != null) {
                        audioManager.setCommunicationDevice(btOrEarpiece)
                    } else {
                        audioManager.clearCommunicationDevice()
                    }
                }
            } else {
                audioManager.isSpeakerphoneOn = enabled
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to update speaker routing: ${t.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun start(
        audioPort: Int,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        frameSamples: Int = DEFAULT_FRAME_SAMPLES
    ) {
        if (!running.compareAndSet(false, true)) return

        val rate = if (sampleRate > 0) sampleRate else DEFAULT_SAMPLE_RATE
        val frameBytes = (if (frameSamples > 0) frameSamples else DEFAULT_FRAME_SAMPLES) * 2

        workerThread = Thread({
            try {
                configureAudioSession()
                val sock = connectWithRetry(audioPort) ?: run {
                    Log.e(TAG, "Could not connect to local audio socket on port $audioPort")
                    stop()
                    return@Thread
                }
                socket = sock

                val minRecBuf = AudioRecord.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(frameBytes * 2)
                val recBufSize = maxOf(minRecBuf, frameBytes * 4)

                val record = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    recBufSize
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioRecord failed to initialize")
                    record.release()
                    stop()
                    return@Thread
                }
                audioRecord = record

                attachAudioEffects(record.audioSessionId)

                val minPlayBuf = AudioTrack.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(frameBytes * 2)
                val playBufSize = maxOf(minPlayBuf, frameBytes * 4)

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(playBufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .build()
                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    Log.e(TAG, "AudioTrack failed to initialize")
                    track.release()
                    stop()
                    return@Thread
                }
                audioTrack = track

                record.startRecording()
                track.play()

                val out = sock.getOutputStream()
                val input = DataInputStream(sock.getInputStream())

                micThread = Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                    val buf = ByteArray(frameBytes)
                    val silence = ByteArray(frameBytes)
                    try {
                        while (running.get()) {
                            var offset = 0
                            while (offset < frameBytes && running.get()) {
                                val read = record.read(buf, offset, frameBytes - offset)
                                if (read <= 0) break
                                offset += read
                            }
                            if (!running.get() || offset < frameBytes) break
                            out.write(if (muted) silence else buf, 0, frameBytes)
                        }
                    } catch (e: Exception) {
                        if (running.get()) {
                            Log.d(TAG, "Mic loop ended: ${e.message}")
                        }
                    }
                }, "WaCallMic").apply { start() }

                spkThread = Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                    val buf = ByteArray(frameBytes)
                    try {
                        while (running.get()) {
                            input.readFully(buf, 0, frameBytes)
                            if (!running.get()) break
                            var written = 0
                            while (written < frameBytes && running.get()) {
                                val n = track.write(buf, written, frameBytes - written)
                                if (n <= 0) break
                                written += n
                            }
                        }
                    } catch (e: Exception) {
                        if (running.get()) {
                            Log.d(TAG, "Speaker loop ended: ${e.message}")
                        }
                    }
                }, "WaCallSpk").apply { start() }

                Log.i(TAG, "Audio engine started (port=$audioPort, rate=$rate, frameBytes=$frameBytes)")
            } catch (t: Throwable) {
                Log.e(TAG, "Audio engine start error", t)
                stop()
            }
        }, "WaCallAudioInit").apply { start() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return

        runCatching { socket?.close() }
        socket = null

        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null

        runCatching { audioTrack?.pause() }
        runCatching { audioTrack?.flush() }
        runCatching { audioTrack?.stop() }
        runCatching { audioTrack?.release() }
        audioTrack = null

        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null

        micThread?.interrupt()
        spkThread?.interrupt()
        workerThread?.interrupt()
        micThread = null
        spkThread = null
        workerThread = null

        restoreAudioSession()
        Log.i(TAG, "Audio engine stopped")
    }

    private fun connectWithRetry(port: Int): Socket? {
        repeat(20) {
            if (!running.get()) return null
            try {
                val s = Socket()
                s.tcpNoDelay = true
                s.connect(InetSocketAddress("127.0.0.1", port), 1000)
                return s
            } catch (_: Exception) {
                try {
                    Thread.sleep(100)
                } catch (_: InterruptedException) {
                    return null
                }
            }
        }
        return null
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply { enabled = true }
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            runCatching {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }
        }
    }

    private fun configureAudioSession() {
        previousAudioMode = audioManager.mode
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .build()
        focusRequest = req
        audioManager.requestAudioFocus(req)
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        // Default to speaker on Wear OS unless a Bluetooth headset is actively preferred
        setSpeakerEnabled(speakerEnabled)
    }

    @Suppress("DEPRECATION")
    private fun restoreAudioSession() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = previousAudioMode
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        }
    }
}
