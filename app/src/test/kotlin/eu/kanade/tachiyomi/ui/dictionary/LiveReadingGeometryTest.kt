package eu.kanade.tachiyomi.ui.dictionary

import chimahon.ocr.live.LiveBox
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

class LiveReadingGeometryTest {
    @Test
    fun readsRgbaWithPaddingAndMasksTheFloatingButton() {
        val bytes = ByteBuffer.allocate(20)
        bytes.putInt(0, 0x112233ff)
        bytes.putInt(4, 0x223344ff)
        bytes.putInt(12, 0x334455ff)
        bytes.putInt(16, 0x445566ff)
        val pixels = LivePixels(bytes, 2, 2, 12, 4, LiveBox(1, 0, 2, 1))
        assertEquals(
            listOf(0xff112233.toInt(), 0xff000000.toInt(), 0xff334455.toInt(), 0xff445566.toInt()),
            pixels.copyFrame().argb.toList(),
        )
        assertFalse(liveFrameChanged(pixels.sample(), pixels.sample()))
        bytes.putInt(12, -1)
        assertTrue(liveFrameChanged(pixels.sample(), IntArray(48 * 80)))
    }

    @Test
    fun requiresTheSourceMatchToIncludeTheTap() {
        val lengths = listOf(2, 3, 1, 1)
        val hit = matchLiveWord("日本語学", 2) { lengths[it] to it }
        assertEquals(1, hit?.start)
        assertEquals(3, hit?.length)
        assertNull(matchLiveWord("日本語学", 3) { if (it == 0) 3 to it else null })
    }

    @Test
    fun limitsLeftProbesAndStopsAtBoundaries() {
        val visited = mutableListOf<Int>()
        matchLiveWord<Int>("abcde", 4) { visited.add(it); null }
        assertEquals(listOf(4, 3, 2, 1), visited)
        visited.clear()
        matchLiveWord<Int>("東京・大阪", 4) { visited.add(it); null }
        assertEquals(listOf(4, 3), visited)
    }

    @Test
    fun followsAdjacentAlignedLinesInReadingOrder() {
        val a = LiveBox(110, 40, 150, 400)
        val b = LiveBox(60, 40, 100, 400)
        val c = LiveBox(60, 270, 100, 350)
        assertEquals(b, a.continuation(listOf(a, c, b)))
        assertNull(b.continuation(listOf(a, b)))
        val row = LiveBox(20, 50, 390, 80)
        val below = LiveBox(22, 90, 200, 120)
        assertEquals(below, row.continuation(listOf(row, below)))
    }
}
