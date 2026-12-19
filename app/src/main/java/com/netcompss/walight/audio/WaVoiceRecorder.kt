package com.netcompss.walight.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RecordedVoiceNote(
    val file: File,
    val mimeType: String,
    val durationSeconds: Int,
    val waveform: ByteArray
)

/**
 * Records Wear OS voice notes natively in WhatsApp's preferred OGG/Opus PTT format
 * (supported natively on Android 10+ / Wear OS 3+), falling back to MPEG-4/AAC if needed.
 */
class WaVoiceRecorder(private val appContext: Context) {

    companion object {
        private const val TAG = "WaVoiceRecorder"

        /**
         * Downsamples raw [MediaRecorder.getMaxAmplitude] readings (0..32767) into a
         * 64-byte WhatsApp PTT waveform (each byte in 0..100).
         */
        fun buildWaveform(samples: List<Int>, targetBars: Int = 64): ByteArray {
            if (targetBars <= 0) return ByteArray(0)
            if (samples.isEmpty()) {
                return ByteArray(targetBars) { 12 }
            }
            val peak = samples.maxOrNull()?.coerceAtLeast(1500) ?: 1500
            val out = ByteArray(targetBars)
            for (i in 0 until targetBars) {
                val startIdx = (i * samples.size) / targetBars
                val endIdx = (((i + 1) * samples.size) / targetBars).coerceAtLeast(startIdx + 1)
                    .coerceAtMost(samples.size)
                var bucketMax = 0
                for (j in startIdx until endIdx) {
                    if (samples[j] > bucketMax) bucketMax = samples[j]
                }
                // Apply square-root compression so quiet speech still produces visible bars
                val norm = sqrt((bucketMax.toDouble() / peak.toDouble()).coerceIn(0.0, 1.0))
                val scaled = (norm * 95.0 + 5.0).roundToInt().coerceIn(4, 100)
                out[i] = scaled.toByte()
            }
            return out
        }
    }

    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var currentMimeType: String = "audio/ogg; codecs=opus"
    private var startedAtMs: Long = 0L
    private val amplitudeSamples = mutableListOf<Int>()

    fun start(): Result<Unit> = runCatching {
        cancel()
        val dir = File(appContext.cacheDir, "voice_recordings").apply { mkdirs() }
        val id = UUID.randomUUID().toString().take(8)

        // Try WhatsApp native OGG/Opus first, then fallback to MP4/AAC
        val oggFile = File(dir, "ptt_$id.ogg")
        if (tryStartRecorder(oggFile, useOggOpus = true)) {
            outputFile = oggFile
            currentMimeType = "audio/ogg; codecs=opus"
        } else {
            oggFile.delete()
            val m4aFile = File(dir, "ptt_$id.m4a")
            if (tryStartRecorder(m4aFile, useOggOpus = false)) {
                outputFile = m4aFile
                currentMimeType = "audio/mp4"
            } else {
                m4aFile.delete()
                throw IllegalStateException("Microphone unavailable")
            }
        }
        amplitudeSamples.clear()
        startedAtMs = System.currentTimeMillis()
    }

    /**
     * Samples the current microphone amplitude (normalized 0f..1f for UI visualization).
     */
    fun pollAmplitude(): Float {
        val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0).coerceAtLeast(0)
        amplitudeSamples.add(amp)
        val norm = sqrt((amp.toFloat() / 16000f).coerceIn(0f, 1f))
        return norm.coerceIn(0.08f, 1f)
    }

    fun elapsedMillis(): Long =
        if (startedAtMs > 0L) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else 0L

    fun stop(): Result<RecordedVoiceNote> = runCatching {
        val activeRecorder = recorder ?: throw IllegalStateException("Not recording")
        val file = outputFile ?: throw IllegalStateException("Missing recording file")
        val elapsedMs = elapsedMillis()
        recorder = null
        startedAtMs = 0L

        try {
            activeRecorder.stop()
        } catch (t: Throwable) {
            runCatching { file.delete() }
            throw IllegalStateException("Recording too short", t)
        } finally {
            runCatching { activeRecorder.release() }
        }

        if (!file.exists() || file.length() < 256L || elapsedMs < 400L) {
            runCatching { file.delete() }
            throw IllegalStateException("Recording too short")
        }

        val durationSec = ((elapsedMs + 500L) / 1000L).toInt().coerceAtLeast(1)
        val waveform = buildWaveform(amplitudeSamples.toList(), 64)
        outputFile = null
        RecordedVoiceNote(
            file = file,
            mimeType = currentMimeType,
            durationSeconds = durationSec,
            waveform = waveform
        )
    }

    fun cancel() {
        val active = recorder
        recorder = null
        startedAtMs = 0L
        amplitudeSamples.clear()
        if (active != null) {
            runCatching { active.stop() }
            runCatching { active.release() }
        }
        outputFile?.let { runCatching { it.delete() } }
        outputFile = null
    }

    private fun tryStartRecorder(targetFile: File, useOggOpus: Boolean): Boolean {
        val mr = createMediaRecorder()
        return try {
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (useOggOpus) {
                mr.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                mr.setAudioChannels(1)
                mr.setAudioSamplingRate(16000)
                mr.setAudioEncodingBitRate(24000)
            } else {
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioChannels(1)
                mr.setAudioSamplingRate(16000)
                mr.setAudioEncodingBitRate(32000)
            }
            mr.setOutputFile(targetFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to start recorder (oggOpus=$useOggOpus): ${t.message}")
            runCatching { mr.release() }
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun createMediaRecorder(): MediaRecorder {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(appContext)
        } else {
            MediaRecorder()
        }
    }
}
