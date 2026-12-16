package com.netcompss.walight.web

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
}
