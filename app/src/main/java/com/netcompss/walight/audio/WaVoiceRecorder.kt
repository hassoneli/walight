package com.netcompss.walight.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class RecordedVoiceNote(
    val file: File,
    val mimeType: String,
    val durationSeconds: Int,
    val waveform: ByteArray
)

/**
 * Records Wear OS voice messages using [AudioRecord] (mono 16-bit PCM) -> Android's built-in
 * `c2.android.opus.encoder` ([MediaCodec] wrapping libopus) -> strict RFC 7845 [OggOpusMuxer].
 *
 * This avoids Android's Stagefright `MediaRecorder.OutputFormat.OGG` muxing quirks and guarantees
 * WhatsApp Android / iOS / Web play every voice note natively as a PTT message.
 */
class WaVoiceRecorder(private val appContext: Context) {

    companion object {
        private const val TAG = "WaVoiceRecorder"
        private const val OPUS_BITRATE = 24_000
        private const val MIME_OGG_OPUS = "audio/ogg; codecs=opus"

        /**
         * Downsamples raw PCM peak amplitude readings (0..32767) into a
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
                val norm = sqrt((bucketMax.toDouble() / peak.toDouble()).coerceIn(0.0, 1.0))
                val scaled = (norm * 95.0 + 5.0).roundToInt().coerceIn(4, 100)
                out[i] = scaled.toByte()
            }
            return out
        }
    }

    private val isRecordingFlag = AtomicBoolean(false)
    private val latestAmplitude = AtomicInteger(0)
    private val amplitudeSamples = mutableListOf<Int>()
    private val samplesLock = Any()

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    private var outputFile: File? = null

    @Volatile
    private var startedAtMs: Long = 0L

    @Volatile
    private var encodedPacketCount: Int = 0

    @Volatile
    private var workerError: Throwable? = null

    @SuppressLint("MissingPermission")
    fun start(): Result<Unit> = runCatching {
        cancel()

        val dir = File(appContext.cacheDir, "voice_recordings").apply { mkdirs() }
        val file = File(dir, "ptt_${UUID.randomUUID().toString().take(8)}.ogg")

        // Prefer 16 kHz mono (exact WhatsApp VoIP rate); fall back to 48 kHz mono if encoder requires it.
        val setup = createAudioPipeline(16_000) ?: createAudioPipeline(48_000)
            ?: throw IllegalStateException("Opus voice encoder unavailable")

        val (sampleRate, audioRecord, encoder) = setup
        outputFile = file
        workerError = null
        encodedPacketCount = 0
        latestAmplitude.set(0)
        synchronized(samplesLock) { amplitudeSamples.clear() }
        isRecordingFlag.set(true)
        startedAtMs = System.currentTimeMillis()

        val thread = Thread({
            runEncodingLoop(file, sampleRate, audioRecord, encoder)
        }, "WaVoiceRecorder")
        workerThread = thread
        thread.start()
    }

    /**
     * Returns latest normalized microphone level (0.08f..1.0f) for UI waveform animation.
     */
    fun pollAmplitude(): Float {
        val amp = latestAmplitude.get().coerceAtLeast(0)
        val norm = sqrt((amp.toFloat() / 16000f).coerceIn(0f, 1f))
        return norm.coerceIn(0.08f, 1f)
    }

    fun elapsedMillis(): Long =
        if (startedAtMs > 0L) (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L) else 0L

    fun stop(): Result<RecordedVoiceNote> = runCatching {
        val thread = workerThread ?: throw IllegalStateException("Not recording")
        val file = outputFile ?: throw IllegalStateException("Missing recording file")
        val elapsedMs = elapsedMillis()

        isRecordingFlag.set(false)
        startedAtMs = 0L
        runCatching { thread.join(3_000L) }
        workerThread = null
        outputFile = null

        val err = workerError
        if (err != null) {
            runCatching { file.delete() }
            throw IllegalStateException(err.message ?: "Recording failed", err)
        }

        if (!file.exists() || file.length() < 256L || encodedPacketCount < 10 || elapsedMs < 400L) {
            runCatching { file.delete() }
            throw IllegalStateException("Recording too short")
        }

        val samplesCopy = synchronized(samplesLock) { amplitudeSamples.toList() }
        val durationSec = ((elapsedMs + 500L) / 1000L).toInt().coerceAtLeast(1)
        RecordedVoiceNote(
            file = file,
            mimeType = MIME_OGG_OPUS,
            durationSeconds = durationSec,
            waveform = buildWaveform(samplesCopy, 64)
        )
    }

    fun cancel() {
        isRecordingFlag.set(false)
        startedAtMs = 0L
        val thread = workerThread
        workerThread = null
        if (thread != null) {
            runCatching { thread.join(1_500L) }
        }
        outputFile?.let { runCatching { it.delete() } }
        outputFile = null
        latestAmplitude.set(0)
        synchronized(samplesLock) { amplitudeSamples.clear() }
    }

    private data class PipelineSetup(
        val sampleRate: Int,
        val audioRecord: AudioRecord,
        val encoder: MediaCodec
    )

    @SuppressLint("MissingPermission")
    private fun createAudioPipeline(sampleRate: Int): PipelineSetup? {
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null

        val frameBytes = (sampleRate / 50) * 2 // 20 ms mono 16-bit PCM
        val recBufSize = maxOf(minBuf * 2, frameBytes * 8)

        var audioRecord: AudioRecord? = null
        var encoder: MediaCodec? = null
        return try {
            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                recBufSize
            )
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                return null
            }

            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRate, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, OPUS_BITRATE)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, frameBytes * 4)
            }
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            audioRecord.startRecording()

            PipelineSetup(sampleRate, audioRecord, encoder)
        } catch (t: Throwable) {
            Log.w(TAG, "Pipeline init failed at ${sampleRate}Hz: ${t.message}")
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            null
        }
    }

    private fun runEncodingLoop(
        file: File,
        sampleRate: Int,
        audioRecord: AudioRecord,
        encoder: MediaCodec
    ) {
        val frameSamples = sampleRate / 50 // 20 ms
        val frameBytes = frameSamples * 2
        val pcmBuf = ByteArray(frameBytes)
        val bufferInfo = MediaCodec.BufferInfo()
        var muxer: OggOpusMuxer? = null
        var fos: BufferedOutputStream? = null

        try {
            fos = BufferedOutputStream(FileOutputStream(file), 16 * 1024)
            var frameIndex = 0L

            fun ensureMuxer(preSkip: Int = OggOpusMuxer.DEFAULT_PRE_SKIP): OggOpusMuxer {
                val existing = muxer
                if (existing != null) return existing
                return OggOpusMuxer(
                    output = fos,
                    inputSampleRate = sampleRate,
                    channels = 1,
                    preSkip = preSkip
                ).also {
                    it.writeHeaders()
                    muxer = it
                }
            }

            fun drainEncoder(waitForEos: Boolean) {
                val timeoutUs = if (waitForEos) 20_000L else 0L
                val deadlineMs = System.currentTimeMillis() + 1_500L
                while (true) {
                    val outIdx = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!waitForEos || System.currentTimeMillis() >= deadlineMs) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val fmt = encoder.outputFormat
                            val csdBuf = fmt.getByteBuffer("csd-0")
                            if (csdBuf != null && muxer == null) {
                                val dup = csdBuf.duplicate()
                                val csdBytes = ByteArray(dup.remaining())
                                dup.get(csdBytes)
                                val parsedSkip = OggOpusMuxer.parsePreSkipFromCsd(csdBytes)
                                    ?: OggOpusMuxer.DEFAULT_PRE_SKIP
                                ensureMuxer(parsedSkip)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = encoder.getOutputBuffer(outIdx)
                            val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0

                            if (outBuf != null && bufferInfo.size > 0) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                val packet = ByteArray(bufferInfo.size)
                                outBuf.get(packet)
                                if (isConfig) {
                                    if (muxer == null) {
                                        val parsedSkip = OggOpusMuxer.parsePreSkipFromCsd(packet)
                                            ?: OggOpusMuxer.DEFAULT_PRE_SKIP
                                        ensureMuxer(parsedSkip)
                                    }
                                } else {
                                    ensureMuxer().writeOpusPacket(packet)
                                    encodedPacketCount++
                                }
                            }
                            encoder.releaseOutputBuffer(outIdx, false)
                            if (isEos) break
                        }
                    }
                }
            }

            while (isRecordingFlag.get()) {
                val read = readFully(audioRecord, pcmBuf, frameBytes)
                if (read <= 0) continue

                // Compute peak amplitude from 16-bit LE PCM samples for live meter & WhatsApp waveform
                var peak = 0
                var i = 0
                while (i + 1 < read) {
                    val lo = pcmBuf[i].toInt() and 0xFF
                    val hi = pcmBuf[i + 1].toInt()
                    val sample = (hi shl 8) or lo
                    val absVal = abs(sample)
                    if (absVal > peak) peak = absVal
                    i += 2
                }
                latestAmplitude.set(peak)
                synchronized(samplesLock) {
                    amplitudeSamples.add(peak)
                }

                val inIdx = encoder.dequeueInputBuffer(20_000L)
                if (inIdx >= 0) {
                    val inBuf = encoder.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        inBuf.put(pcmBuf, 0, read)
                        val ptsUs = frameIndex * 20_000L
                        frameIndex++
                        encoder.queueInputBuffer(inIdx, 0, read, ptsUs, 0)
                    }
                }
                drainEncoder(waitForEos = false)
            }

            // Signal EOS to MediaCodec and flush remaining Opus frames
            val eosIdx = encoder.dequeueInputBuffer(50_000L)
            if (eosIdx >= 0) {
                encoder.queueInputBuffer(
                    eosIdx,
                    0,
                    0,
                    frameIndex * 20_000L,
                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                )
            }
            drainEncoder(waitForEos = true)
            muxer?.finish()
        } catch (t: Throwable) {
            Log.e(TAG, "Encoding loop error", t)
            workerError = t
        } finally {
            runCatching { fos?.close() }
            runCatching { audioRecord.stop() }
            runCatching { audioRecord.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
        }
    }

    private fun readFully(record: AudioRecord, dst: ByteArray, targetBytes: Int): Int {
        var offset = 0
        while (offset < targetBytes && isRecordingFlag.get()) {
            val n = record.read(dst, offset, targetBytes - offset)
            if (n <= 0) break
            offset += n
        }
        return offset
    }
}
