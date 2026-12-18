package chimahon.ocr.live

import java.io.Closeable

/** All coordinates are in the same full-display pixel space. Right and bottom are exclusive. */
data class LiveBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val vertical get() = height > width * 1.3f

    fun contains(x: Int, y: Int) = x in left until right && y in top until bottom

    fun padded(pixels: Int, w: Int, h: Int) = LiveBox(
        (left - pixels).coerceAtLeast(0),
        (top - pixels).coerceAtLeast(0),
        (right + pixels).coerceAtMost(w),
        (bottom + pixels).coerceAtMost(h),
    )
}

class LiveFrame(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(width > 0 && height > 0 && argb.size == width * height)
    }
}

/** Normalized start/end pairs for each UTF-16 offset, relative to the unpadded line. */
data class LiveLine(val text: String, val spans: List<Float>) {
    fun offsetAt(fraction: Float): Int? {
        val hit = text.indices.firstOrNull { fraction >= spans[2 * it] && fraction <= spans[2 * it + 1] }
        return hit?.takeUnless { text[it].isWhitespace() }
    }
}

/** Implemented by the optional local OCR module. A session is confined to one worker. */
interface LiveOcr : Closeable {
    fun detect(frame: LiveFrame): List<LiveBox>
    fun recognize(frame: LiveFrame, line: LiveBox): LiveLine
}
