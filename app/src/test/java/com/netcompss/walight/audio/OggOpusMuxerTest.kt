package com.netcompss.walight.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class OggOpusMuxerTest {

    @Test
    fun muxerWritesValidRfc7845HeadersCrcAndEosGranule() {
        val out = ByteArrayOutputStream()
        val muxer = OggOpusMuxer(
            output = out,
            inputSampleRate = 16000,
            channels = 1,
            preSkip = 312,
            serialNumber = 0x12345678
        )

        // 3 synthetic 20 ms SILK wideband mono Opus packets (TOC = 0x48 => config 9, 20ms, mono, 1 frame)
        val pkt = byteArrayOf(0x48, 0x01, 0x02, 0x03, 0x04)
        assertEquals(960, OggOpusMuxer.opusPacketSamplesAt48k(pkt))

        muxer.writeOpusPacket(pkt)
        muxer.writeOpusPacket(pkt)
        muxer.writeOpusPacket(pkt)
        muxer.finish()

        val bytes = out.toByteArray()
        assertTrue(bytes.size > 80)

        // Walk all Ogg pages and verify magic, CRCs, headers, sequence numbers, and BOS/EOS flags
        var pos = 0
        var pageCount = 0
        var lastGranule = -1L
        var lastHeaderType = 0
        while (pos < bytes.size) {
            assertEquals("OggS", String(bytes, pos, 4, Charsets.US_ASCII))
            assertEquals(0, bytes[pos + 4].toInt())
            val headerType = bytes[pos + 5].toInt() and 0xFF
            val granule = ByteBuffer.wrap(bytes, pos + 6, 8).order(ByteOrder.LITTLE_ENDIAN).long
            val serial = ByteBuffer.wrap(bytes, pos + 14, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val seq = ByteBuffer.wrap(bytes, pos + 18, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val storedCrc = ByteBuffer.wrap(bytes, pos + 22, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val segCount = bytes[pos + 26].toInt() and 0xFF

            var bodyLen = 0
            for (s in 0 until segCount) {
                bodyLen += bytes[pos + 27 + s].toInt() and 0xFF
            }
            val pageLen = 27 + segCount + bodyLen

            // Recompute CRC with CRC field zeroed
            val pageCopy = bytes.copyOfRange(pos, pos + pageLen)
            pageCopy[22] = 0
            pageCopy[23] = 0
            pageCopy[24] = 0
            pageCopy[25] = 0
            assertEquals(storedCrc, OggOpusMuxer.oggCrc32(pageCopy))

            assertEquals(0x12345678, serial)
            assertEquals(pageCount, seq)

            val payloadOffset = pos + 27 + segCount
            if (pageCount == 0) {
                assertEquals(0x02, headerType) // BOS
                assertEquals(0L, granule)
                assertEquals("OpusHead", String(bytes, payloadOffset, 8, Charsets.US_ASCII))
                assertEquals(1, bytes[payloadOffset + 8].toInt()) // version
                assertEquals(1, bytes[payloadOffset + 9].toInt()) // mono
                val preSkip = ByteBuffer.wrap(bytes, payloadOffset + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                val rate = ByteBuffer.wrap(bytes, payloadOffset + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
                assertEquals(312, preSkip)
                assertEquals(16000, rate)
            } else if (pageCount == 1) {
                assertEquals(0x00, headerType)
                assertEquals(0L, granule)
                assertEquals("OpusTags", String(bytes, payloadOffset, 8, Charsets.US_ASCII))
            }

            lastGranule = granule
            lastHeaderType = headerType
            pos += pageLen
            pageCount++
        }

        assertEquals(3, pageCount)
        assertEquals(0x04, lastHeaderType) // EOS on final audio page
        assertEquals(960L * 3L, lastGranule)
    }

    @Test
    fun parsePreSkipFromCsd_readsValidOpusHead() {
        val csd = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(Charsets.US_ASCII))
            put(1.toByte())
            put(1.toByte())
            putShort(312)
            putInt(16000)
            putShort(0)
            put(0.toByte())
        }.array()
        assertEquals(312, OggOpusMuxer.parsePreSkipFromCsd(csd))
    }
}
