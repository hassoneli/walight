package com.netcompss.walight.web

import com.netcompss.walight.audio.WaVoiceRecorder
import com.netcompss.walight.model.WaCallDirection
import com.netcompss.walight.model.WaCallPhase
import com.netcompss.walight.model.formatAudioDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaBridgeParserTest {

    @Test
    fun parseChats_parsesValidPayload() {
        val json = """
            [
              {"id":"Alice","name":"Alice","lastMessage":"See you at \"5\"!\nDon't be late","time":"12:30","unreadCount":3,"isMuted":false},
              {"id":"Family","name":"Family","lastMessage":"Dinner ready","time":"Yesterday","unreadCount":0,"isMuted":true}
            ]
        """.trimIndent()

        val chats = WaBridgeParser.parseChats(json)
        assertEquals(2, chats.size)

        assertEquals("Alice", chats[0].name)
        assertEquals("See you at \"5\"!\nDon't be late", chats[0].lastMessage)
        assertEquals("12:30", chats[0].time)
        assertEquals(3, chats[0].unreadCount)
        assertFalse(chats[0].isMuted)

        assertEquals("Family", chats[1].name)
        assertEquals(0, chats[1].unreadCount)
        assertTrue(chats[1].isMuted)
    }

    @Test
    fun parseMessages_parsesIncomingAndOutgoing() {
        val json = """
            [
              {"id":"m1","sender":"Bob","text":"Hey there!","time":"10:01","isOutgoing":false},
              {"id":"m2","sender":"You","text":"On my way","time":"10:02","isOutgoing":true}
            ]
        """.trimIndent()

        val messages = WaBridgeParser.parseMessages(json)
        assertEquals(2, messages.size)
        assertFalse(messages[0].isOutgoing)
        assertEquals("Bob", messages[0].sender)
        assertEquals("Hey there!", messages[0].text)
        assertTrue(messages[1].isOutgoing)
        assertEquals("On my way", messages[1].text)
    }

    @Test
    fun escapeJsString_escapesQuotesBackslashesAndNewlines() {
        val raw = "It's a \"test\"\\path\nline2"
        val escaped = WaBridgeParser.escapeJsString(raw)
        assertEquals("It\\'s a \\\"test\\\"\\\\path\\nline2", escaped)
    }

    @Test
    fun parseCallState_parsesActiveAndEndedPayloads() {
        val activeJson = """
            {"seq":7,"state":"ACTIVE","callId":"ABC123","peerJID":"15551234567@s.whatsapp.net","peerName":"Alice","direction":"INCOMING","isMuted":true,"isRemoteMuted":false,"isVideo":false,"error":"","endReason":"","startedAt":1700000000000,"audioPort":18736,"sampleRate":16000,"frameSamples":960}
        """.trimIndent()
        val active = WaBridgeParser.parseCallState(activeJson)
        assertEquals(7L, active.seq)
        assertEquals(WaCallPhase.ACTIVE, active.phase)
        assertEquals("ABC123", active.callId)
        assertEquals("Alice", active.peerName)
        assertEquals(WaCallDirection.INCOMING, active.direction)
        assertTrue(active.isMuted)
        assertFalse(active.isRemoteMuted)
        assertEquals(1700000000000L, active.startedAtMs)
        assertEquals(18736, active.audioPort)
        assertEquals(16000, active.sampleRate)
        assertEquals(960, active.frameSamples)

        val endedJson = """{"seq":8,"state":"ENDED","endReason":"rejected","error":""}"""
        val ended = WaBridgeParser.parseCallState(endedJson)
        assertEquals(WaCallPhase.ENDED, ended.phase)
        assertEquals("rejected", ended.endReason)
    }

    @Test
    fun parseMessages_parsesImageFlagAndExtractsCaption() {
        val json = """
            [
              {"id":"img1","sender":"Alice","text":"[Photo]","time":"11:10","isOutgoing":false,"hasImage":true},
              {"id":"img2","sender":"You","text":"[Photo] Beach sunset","time":"11:12","isOutgoing":true,"hasImage":true},
              {"id":"txt1","sender":"Alice","text":"Nice!","time":"11:13","isOutgoing":false}
            ]
        """.trimIndent()

        val messages = WaBridgeParser.parseMessages(json)
        assertEquals(3, messages.size)

        assertTrue(messages[0].hasImage)
        assertEquals("", messages[0].imageCaption)

        assertTrue(messages[1].hasImage)
        assertEquals("Beach sunset", messages[1].imageCaption)

        assertFalse(messages[2].hasImage)
        assertEquals("Nice!", messages[2].imageCaption)
    }

    @Test
    fun parseMessages_parsesAudioFlagAndDurationAndWaveform() {
        val json = """
            [
              {"id":"aud1","sender":"Bob","text":"[Voice Message]","time":"12:05","isOutgoing":false,"hasAudio":true,"audioSeconds":14},
              {"id":"aud2","sender":"You","text":"","time":"12:06","isOutgoing":true,"hasAudio":true,"audioSeconds":65}
            ]
        """.trimIndent()

        val messages = WaBridgeParser.parseMessages(json)
        assertEquals(2, messages.size)
        assertTrue(messages[0].hasAudio)
        assertEquals(14, messages[0].audioSeconds)
        assertEquals("0:14", formatAudioDuration(messages[0].audioSeconds))

        assertTrue(messages[1].hasAudio)
        assertEquals("[Voice Message]", messages[1].text)
        assertEquals(65, messages[1].audioSeconds)
        assertEquals("1:05", formatAudioDuration(messages[1].audioSeconds))

        val wave = WaVoiceRecorder.buildWaveform(listOf(0, 2000, 8000, 16000, 4000, 1000), 64)
        assertEquals(64, wave.size)
        assertTrue(wave.all { it.toInt() in 0..100 })
    }
}
