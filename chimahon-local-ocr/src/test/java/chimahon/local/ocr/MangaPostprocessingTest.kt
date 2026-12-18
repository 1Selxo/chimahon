package chimahon.local.ocr

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.FloatBuffer

class MangaPostprocessingTest {
    @Test
    fun ctcCollapsesRunsButPreservesRepeatedLettersSeparatedByBlank() {
        val vocab = listOf("", "人", "口", " ")
        val steps = listOf(1, 1, 0, 1, 3, 2, 0, 1)
        val values = FloatArray(steps.size * vocab.size)
        for ((time, symbol) in steps.withIndex()) values[time * vocab.size + symbol] = if (time == 0) 0.5f else 1f
        val line = decodeMangaLine(FloatBuffer.wrap(values), vocab, 7, 8, 0, 70, 70)
        assertEquals("人人 口", line.text)
        assertEquals(0, line.offsetAt(0.2f))
        assertEquals(1, line.offsetAt(0.45f))
        assertNull(line.offsetAt(0.65f))
        assertEquals(3, line.offsetAt(0.91f))
    }

    @Test
    fun mapsTimestepPeaksBackThroughTheCropPadding() {
        val scores = FloatArray(20)
        scores[2 * 2 + 1] = 1f
        scores[6 * 2 + 1] = 1f
        val line = decodeMangaLine(FloatBuffer.wrap(scores), listOf("", "字"), 100, 100, 5, 100, 80)
        assertEquals(listOf(0f, 0.5f, 0.5f, 1f), line.spans)
    }

    @Test
    fun rejectsNoiseAndFullDisplayBlobs() {
        val map = FloatArray(64 * 64)
        for (y in 8..12) for (x in 10..31) map[y * 64 + x] = 0.9f
        for (y in 20..25) for (x in 7..40) map[y * 64 + x] = 0.2f
        map[2] = 1f
        val boxes = mangaBoxes(FloatBuffer.wrap(map), 64, 64, 640, 640)
        assertEquals(1, boxes.size)
        assertTrue(boxes.single().contains(110, 100))
        map.fill(1f)
        assertTrue(mangaBoxes(FloatBuffer.wrap(map), 64, 64, 640, 640).isEmpty())
    }
}
