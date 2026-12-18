package chimahon.local.ocr

import chimahon.ocr.live.LiveBox
import chimahon.ocr.live.LiveLine
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** DB connected components. Keep tight hit areas separate from the padded recognition crops. */
internal fun mangaBoxes(
    probabilities: FloatBuffer,
    width: Int,
    height: Int,
    screenWidth: Int,
    screenHeight: Int,
): List<LiveBox> {
    val pixels = width * height
    require(pixels == probabilities.remaining())
    val mask = BooleanArray(pixels) { probabilities[it] >= 0.15f }
    val queue = IntArray(pixels)
    val boxes = mutableListOf<LiveBox>()
    val scaleX = screenWidth.toFloat() / width
    val scaleY = screenHeight.toFloat() / height
    for (seed in mask.indices) {
        if (!mask[seed]) continue
        mask[seed] = false
        queue[0] = seed
        var end = 1
        var cursor = 0
        var left = width
        var top = height
        var right = 0
        var bottom = 0
        var score = 0f
        while (cursor < end) {
            val index = queue[cursor++]
            val x = index % width
            val y = index / width
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x + 1)
            bottom = maxOf(bottom, y + 1)
            score += probabilities[index]
            for (row in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                for (col in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                    val next = row * width + col
                    if (mask[next]) {
                        mask[next] = false
                        queue[end++] = next
                    }
                }
            }
        }
        val w = right - left
        val h = bottom - top
        if (end < 6 || minOf(w, h) < 2 || score / end < 0.25f) continue
        // Approximate the DB unclip distance (area * ratio / perimeter) for axis-aligned lines.
        val pad = end * 1.4f / (2 * (w + h))
        val box = LiveBox(
            ((left - pad) * scaleX).roundToInt().coerceAtLeast(0),
            ((top - pad) * scaleY).roundToInt().coerceAtLeast(0),
            ((right + pad) * scaleX).roundToInt().coerceAtMost(screenWidth),
            ((bottom + pad) * scaleY).roundToInt().coerceAtMost(screenHeight),
        )
        // A corrupt probability map must never turn the entire screen into a touch target.
        if (box.width * box.height < screenWidth * screenHeight / 5) boxes += box
        if (boxes.size == 128) break
    }
    return boxes
}

private data class Peak(val symbol: Int, var step: Int, var score: Float)

/** Collapse repeated classes, retaining the most confident timestep of each nonblank run. */
internal fun decodeMangaLine(
    values: FloatBuffer,
    vocab: List<String>,
    validWidth: Int,
    inputWidth: Int,
    leadingPad: Int,
    cropLength: Int,
    lineLength: Int,
): LiveLine {
    val steps = values.remaining() / vocab.size
    val peaks = mutableListOf<Peak>()
    var previous = -1
    for (step in 0 until steps) {
        if ((step + 0.5f) * inputWidth > validWidth * steps) break
        val base = step * vocab.size
        var best = 0
        var score = values[base]
        for (i in 1 until vocab.size) {
            val value = values[base + i]
            if (value > score) {
                score = value
                best = i
            }
        }
        if (best != 0) {
            if (previous != best) {
                peaks += Peak(best, step, score)
            } else if (score > peaks.last().score) {
                peaks.last().step = step
                peaks.last().score = score
            }
        }
        previous = best
    }
    val centers = peaks.map {
        val fraction = (it.step + 0.5f) * inputWidth / (steps * validWidth)
        ((fraction * cropLength - leadingPad) / lineLength).coerceIn(0f, 1f)
    }
    val spans = mutableListOf<Float>()
    val text = buildString {
        for ((i, peak) in peaks.withIndex()) {
            val start = if (i == 0) 0f else (centers[i - 1] + centers[i]) / 2
            val end = if (i == peaks.lastIndex) 1f else (centers[i] + centers[i + 1]) / 2
            val symbol = vocab[peak.symbol]
            append(symbol)
            repeat(symbol.length) {
                spans += start
                spans += end
            }
        }
    }
    return LiveLine(text, spans)
}
