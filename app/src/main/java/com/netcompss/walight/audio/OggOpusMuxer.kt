package com.netcompss.walight.audio

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/**
 * Strict RFC 7845 Ogg/Opus muxer producing WhatsApp PTT-compliant `.ogg` (`audio/ogg; codecs=opus`)
 * files from raw RFC 6716 Opus packets emitted by Android's `c2.android.opus.encoder`.
 */
class OggOpusMuxer(
    private val output: OutputStream,
    private val inputSampleRate: Int = 16000,
    private val channels: Int = 1,
    private val preSkip: Int = DEFAULT_PRE_SKIP,
    private val serialNumber: Int = SecureRandom().nextInt()
) {
    companion object {
        const val DEFAULT_PRE_SKIP = 312 // Standard libopus 6.5 ms @ 48 kHz

        private const val FLAG_BOS: Byte = 0x02
        private const val FLAG_EOS: Byte = 0x04
        private const val MAX_PACKETS_PER_PAGE = 25

        private val CRC_TABLE: IntArray = IntArray(256) { i ->
            var r = i shl 24
            repeat(8) {
                r = if ((r and Int.MIN_VALUE) != 0) {
                    (r shl 1) xor 0x04C11DB7
                } else {
                    r shl 1
                }
            }
            r
        }

        fun oggCrc32(data: ByteArray, offset: Int = 0, length: Int = data.size): Int {
            var crc = 0
            for (i in offset until (offset + length)) {
                val b = data[i].toInt() and 0xFF
                crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor b) and 0xFF]
            }
            return crc
        }

        /**
         * Extracts pre-skip from an OpusHead CSD buffer if Android's MediaCodec provided one.
         */
        fun parsePreSkipFromCsd(csd: ByteArray): Int? {
            if (csd.size < 12) return null
            val magic = String(csd, 0, 8, Charsets.US_ASCII)
            if (magic != "OpusHead") return null
            val lo = csd[10].toInt() and 0xFF
            val hi = csd[11].toInt() and 0xFF
            return lo or (hi shl 8)
        }

        /**
         * Computes the exact number of 48 kHz samples encoded in a single RFC 6716 Opus packet.
         * Ogg/Opus granule positions are ALWAYS in 48 kHz units regardless of input sample rate.
         */
        fun opusPacketSamplesAt48k(packet: ByteArray): Int {
            if (packet.isEmpty()) return 960
            val toc = packet[0].toInt() and 0xFF
            val config = toc ushr 3
            val frameSamples = when {
                config < 12 -> when (config and 0x3) { // SILK-only
                    0 -> 480   // 10 ms
                    1 -> 960   // 20 ms
                    2 -> 1920  // 40 ms
                    else -> 2880 // 60 ms
                }
                config < 16 -> when (config and 0x1) { // Hybrid
                    0 -> 480   // 10 ms
                    else -> 960 // 20 ms
                }
                else -> when (config and 0x3) { // CELT-only
                    0 -> 120   // 2.5 ms
                    1 -> 240   // 5 ms
                    2 -> 480   // 10 ms
                    else -> 960 // 20 ms
                }
            }
            val frameCount = when (toc and 0x3) {
                0 -> 1
                1, 2 -> 2
                else -> if (packet.size >= 2) (packet[1].toInt() and 0x3F).coerceAtLeast(1) else 1
            }
            return frameSamples * frameCount
        }
    }

    private var headersWritten = false
    private var finished = false
    private var pageSequence = 0
    private var granulePosition = 0L
    private val pendingPackets = mutableListOf<ByteArray>()
    private var pendingSamples = 0L
    private var pendingSegments = 0

    private fun segmentCountFor(packetSize: Int): Int = (packetSize / 255) + 1

    fun writeHeaders() {
        if (headersWritten) return
        headersWritten = true

        // Page 0: OpusHead (BOS, granule 0)
        val opusHead = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(Charsets.US_ASCII))
            put(1.toByte()) // Version 1
            put(channels.toByte())
            putShort(preSkip.toShort())
            putInt(inputSampleRate)
            putShort(0) // Output gain = 0 dB
            put(0.toByte()) // Channel mapping family 0 (mono/stereo)
        }.array()
        writePage(listOf(opusHead), granulePos = 0L, headerType = FLAG_BOS)

        // Page 1: OpusTags (granule 0)
        val vendor = "WaLight".toByteArray(Charsets.UTF_8)
        val opusTags = ByteBuffer.allocate(8 + 4 + vendor.size + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusTags".toByteArray(Charsets.US_ASCII))
            putInt(vendor.size)
            put(vendor)
            putInt(0) // 0 user comments
        }.array()
        writePage(listOf(opusTags), granulePos = 0L, headerType = 0)
    }

    fun writeOpusPacket(packet: ByteArray) {
        if (finished || packet.isEmpty()) return
        if (!headersWritten) writeHeaders()

        val copy = packet.copyOf()
        val segs = segmentCountFor(copy.size)
        pendingPackets.add(copy)
        pendingSamples += opusPacketSamplesAt48k(copy).toLong()
        pendingSegments += segs

        // Keep at least 1 packet buffered until finish() so the final audio page cleanly carries EOS
        if (pendingPackets.size > MAX_PACKETS_PER_PAGE || pendingSegments > 240) {
            val last = pendingPackets.removeAt(pendingPackets.lastIndex)
            val lastSamples = opusPacketSamplesAt48k(last).toLong()
            val lastSegs = segmentCountFor(last.size)
            val flushSamples = pendingSamples - lastSamples
            granulePosition += flushSamples
            writePage(pendingPackets.toList(), granulePos = granulePosition, headerType = 0)
            pendingPackets.clear()
            pendingPackets.add(last)
            pendingSamples = lastSamples
            pendingSegments = lastSegs
        }
    }

    fun finish() {
        if (finished) return
        finished = true
        if (!headersWritten) writeHeaders()

        if (pendingPackets.isNotEmpty()) {
            granulePosition += pendingSamples
            writePage(pendingPackets.toList(), granulePos = granulePosition, headerType = FLAG_EOS)
            pendingPackets.clear()
            pendingSamples = 0L
        } else {
            // Empty stream edge case: write a zero-payload EOS page
            writePage(emptyList(), granulePos = granulePosition, headerType = FLAG_EOS)
        }
        output.flush()
    }

    private fun writePage(packets: List<ByteArray>, granulePos: Long, headerType: Byte) {
        val lacing = ByteArrayOutputStream()
        var bodySize = 0
        for (pkt in packets) {
            bodySize += pkt.size
            var remaining = pkt.size
            while (remaining >= 255) {
                lacing.write(255)
                remaining -= 255
            }
            lacing.write(remaining)
        }
        val segmentTable = lacing.toByteArray()
        require(segmentTable.size <= 255) { "Ogg page segment table overflow (${segmentTable.size})" }

        val pageSize = 27 + segmentTable.size + bodySize
        val page = ByteArray(pageSize)
        val bb = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("OggS".toByteArray(Charsets.US_ASCII))
        bb.put(0.toByte()) // stream_structure_version
        bb.put(headerType)
        bb.putLong(granulePos)
        bb.putInt(serialNumber)
        bb.putInt(pageSequence++)
        bb.putInt(0) // CRC placeholder
        bb.put(segmentTable.size.toByte())
        bb.put(segmentTable)
        for (pkt in packets) {
            bb.put(pkt)
        }

        val crc = oggCrc32(page)
        ByteBuffer.wrap(page, 22, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(crc)
        output.write(page)
    }
}
