package com.netcompss.walight.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaFontSizeTest {

    @Test
    fun fromStorageKey_roundTripsAllEntries() {
        WaFontSize.entries.forEach { fontSize ->
            assertEquals(fontSize, WaFontSize.fromStorageKey(fontSize.storageKey))
        }
    }

    @Test
    fun fromStorageKey_defaultsToNormalOnInvalidInput() {
        assertEquals(WaFontSize.NORMAL, WaFontSize.fromStorageKey(null))
        assertEquals(WaFontSize.NORMAL, WaFontSize.fromStorageKey(""))
        assertEquals(WaFontSize.NORMAL, WaFontSize.fromStorageKey("   "))
        assertEquals(WaFontSize.NORMAL, WaFontSize.fromStorageKey("unknown_size"))
    }

    @Test
    fun scalesAreStrictlyIncreasingWithNormalAtOne() {
        assertEquals(1.0f, WaFontSize.NORMAL.scale, 0.0001f)
        val scales = WaFontSize.entries.map { it.scale }
        for (i in 1 until scales.size) {
            assertTrue("Expected ${scales[i]} > ${scales[i - 1]}", scales[i] > scales[i - 1])
        }
    }
}
