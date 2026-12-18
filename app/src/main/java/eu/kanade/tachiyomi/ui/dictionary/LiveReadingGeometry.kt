package eu.kanade.tachiyomi.ui.dictionary

import chimahon.ocr.live.LiveBox
import chimahon.ocr.live.LiveFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** ImageReader may pad rows, including omitting padding on the last row. */
internal class LivePixels(
    bytes: ByteBuffer,
    val width: Int,
    val height: Int,
    private val rowStride: Int,
    private val pixelStride: Int,
    private val mask: LiveBox?,
) {
    private val rgba = bytes.slice().order(ByteOrder.BIG_ENDIAN)

    fun sample(): IntArray {
        val columns = 48
        val rows = 80
        return IntArray(columns * rows) { index ->
            val x = ((index % columns + 0.5f) * width / columns).toInt()
            val y = ((index / columns + 0.5f) * height / rows).toInt()
            if (mask?.contains(x, y) == true) {
                0
            } else {
                val value = rgba.getInt(y * rowStride + x * pixelStride)
                ((value ushr 24) + 2 * (value ushr 16 and 255) + (value ushr 8 and 255)) / 4
            }
        }
    }

    /** Copy only on settle, before releasing the Image. No Bitmap is needed for detection. */
    fun copyFrame(): LiveFrame {
        val argb = IntArray(width * height)
        val ints = rgba.asIntBuffer()
        for (row in 0 until height) {
            if (pixelStride == 4 && rowStride % 4 == 0) {
                ints.position(row * (rowStride / 4))
                ints.get(argb, row * width, width)
            } else {
                for (x in 0 until width) {
                    argb[row * width + x] = rgba.getInt(row * rowStride + x * pixelStride)
                }
            }
        }
        for (i in argb.indices) argb[i] = (argb[i] ushr 8) or 0xff000000.toInt()
        mask?.let {
            for (row in it.top.coerceIn(0, height) until it.bottom.coerceIn(0, height)) {
                argb.fill(0xff000000.toInt(), row * width + it.left.coerceIn(0, width), row * width + it.right.coerceIn(0, width))
            }
        }
        return LiveFrame(width, height, argb)
    }
}

internal fun liveFrameChanged(previous: IntArray?, next: IntArray): Boolean {
    if (previous == null || previous.size != next.size) return true
    var changed = 0
    for (i in next.indices) {
        if (abs(previous[i] - next[i]) > 14 && ++changed >= 6) return true
    }
    return false
}

private fun runType(c: Char) = when {
    c.code in 0x3400..0x9fff || c.code in 0xf900..0xfaff || c == '々' -> 1
    c.code in 0x30a1..0x30fa || c == 'ー' || c.code in 0xff66..0xff9f -> 2
    c.code in 0x3040..0x309f -> 0
    c.isLetterOrDigit() -> 3
    else -> 0
}

internal data class LiveMatch<T>(val start: Int, val length: Int, val value: T)

/** A longer prefix to the left wins only if its source spelling covers the touched character. */
internal fun <T> matchLiveWord(text: String, tap: Int, probe: (Int) -> Pair<Int, T>?): LiveMatch<T>? {
    if (tap !in text.indices) return null
    val group = runType(text[tap])
    var best: LiveMatch<T>? = null
    for (start in tap downTo maxOf(tap - 3, 0)) {
        if (start != tap && (group == 0 || runType(text[start]) != group)) break
        val (length, value) = probe(start) ?: continue
        if (length > tap - start && length <= text.length - start && length > (best?.length ?: 0)) {
            best = LiveMatch(start, length, value)
        }
    }
    return best
}

internal fun LiveBox.continuation(boxes: List<LiveBox>): LiveBox? {
    // Vertical manga columns advance to the left. Horizontal lines advance down.
    val thickness = if (vertical) width else height
    return boxes.mapNotNull { candidate ->
        if (candidate == this || candidate.vertical != vertical) return@mapNotNull null
        val gap = if (vertical) left - candidate.right else candidate.top - bottom
        val align = if (vertical) abs(candidate.top - top) else abs(candidate.left - left)
        val other = if (vertical) candidate.width else candidate.height
        if (gap !in -thickness / 4..thickness || align > thickness || other !in thickness / 2..thickness * 2) {
            return@mapNotNull null
        }
        candidate to (abs(gap) + align)
    }.minByOrNull { it.second }?.first
}
