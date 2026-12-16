package com.netcompss.walight.web

import com.netcompss.walight.model.WaChat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewMessageDetectorTest {

    @Test
    fun firstSnapshot_doesNotEmitNotifications() {
        val detector = NewMessageDetector()
        val initial = listOf(
            WaChat("Alice", "Alice", "Hi", "10:00", unreadCount = 2)
        )
        val events = detector.onChatsUpdated(initial, currentlyViewedChatId = null)
        assertTrue(events.isEmpty())
    }

    @Test
    fun newUnreadMessage_emitsEvent() {
        val detector = NewMessageDetector()
        detector.onChatsUpdated(
            listOf(WaChat("Alice", "Alice", "Hi", "10:00", unreadCount = 0)),
            currentlyViewedChatId = null
        )

        val events = detector.onChatsUpdated(
            listOf(WaChat("Alice", "Alice", "Are you free?", "10:05", unreadCount = 1)),
            currentlyViewedChatId = null
        )

        assertEquals(1, events.size)
        assertEquals("Alice", events[0].chatId)
        assertEquals("Alice", events[0].chatName)
        assertEquals("Are you free?", events[0].messagePreview)
        assertEquals(1, events[0].unreadCount)
    }

    @Test
    fun currentlyViewedChatAndMutedChat_areSuppressed() {
        val detector = NewMessageDetector()
        detector.onChatsUpdated(
            listOf(
                WaChat("Alice", "Alice", "Hi", "10:00", unreadCount = 0),
                WaChat("Group", "Group", "Old", "10:00", unreadCount = 0, isMuted = true)
            ),
            currentlyViewedChatId = null
        )

        val events = detector.onChatsUpdated(
            listOf(
                WaChat("Alice", "Alice", "New while viewing", "10:01", unreadCount = 1),
                WaChat("Group", "Group", "Muted ping", "10:01", unreadCount = 1, isMuted = true)
            ),
            currentlyViewedChatId = "Alice"
        )

        assertTrue(events.isEmpty())
    }
}
