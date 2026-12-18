package chimahon.local.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import chimahon.ocr.live.LiveBox
import chimahon.ocr.live.LiveFrame
import chimahon.ocr.live.LiveLine
import chimahon.ocr.live.LiveOcr
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** Kellen PP-OCRv6_manga v0.3 FP32. Reuse CPU sessions for the lifetime of one projection. */
class MangaLiveOcr(private val directory: File) : LiveOcr {
    private val env = OrtEnvironment.getEnvironment()
    private val vocab = listOf("") + File(directory, "ppocrv6_dict.txt").readLines() + " "
    private val detector = session("manga_det.onnx")
    private var recognizer: OrtSession? = null

    private fun session(filename: String) = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 3))
        options.setInterOpNumThreads(1)
        env.createSession(File(directory, filename).absolutePath, options)
    }

    private fun <T> infer(
        session: OrtSession,
        width: Int,
        height: Int,
        pixels: FloatArray,
        decode: (FloatBuffer, LongArray) -> T,
    ): T {
        val shape = longArrayOf(1, 3, height.toLong(), width.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(pixels), shape).use { tensor ->
            session.run(mapOf(session.inputNames.single() to tensor)).use { outputs ->
                val output = outputs[0] as OnnxTensor
                return decode(output.floatBuffer, output.info.shape)
            }
        }
    }

    override fun detect(frame: LiveFrame): List<LiveBox> {
        val scale = minOf(1f, 736f / maxOf(frame.width, frame.height))
        fun aligned(length: Int) = (length * scale / 32).roundToInt().coerceAtLeast(1) * 32
        val w = aligned(frame.width)
        val h = aligned(frame.height)
        val pixels = frame.resize(LiveBox(0, 0, frame.width, frame.height), w, h, w, false, true)
        return infer(detector, w, h, pixels) { values, shape ->
            mangaBoxes(values, shape[3].toInt(), shape[2].toInt(), frame.width, frame.height)
        }
    }

    override fun recognize(frame: LiveFrame, line: LiveBox): LiveLine {
        val model = recognizer ?: session("manga_rec.onnx").also { recognizer = it }
        val crop = line.padded(5, frame.width, frame.height)
        val length = if (line.vertical) crop.height else crop.width
        val thickness = if (line.vertical) crop.width else crop.height
        val valid = (48f * length / thickness).roundToInt().coerceIn(16, 1024)
        val width = intArrayOf(64, 128, 256, 384, 512, 768, 1024).first { it >= valid }
        val pixels = frame.resize(crop, valid, 48, width, line.vertical, false)
        return infer(model, width, 48, pixels) { values, shape ->
            require(shape.last() == vocab.size.toLong())
            decodeMangaLine(
                values, vocab, valid, width,
                if (line.vertical) line.top - crop.top else line.left - crop.left,
                length,
                if (line.vertical) line.height else line.width,
            )
        }
    }

    override fun close() {
        try {
            recognizer?.close()
        } finally {
            detector.close()
        }
    }
}

// OpenCV BGR channel order. Rotate vertical crops counterclockwise while resampling.
// The padded region stays zero in normalized space, and is excluded from the CTC decoder.
private fun LiveFrame.resize(
    crop: LiveBox,
    w: Int,
    h: Int,
    stride: Int,
    rotate: Boolean,
    detection: Boolean,
): FloatArray {
    val plane = stride * h
    val out = FloatArray(plane * 3)
    val mean = if (detection) floatArrayOf(0.485f, 0.456f, 0.406f) else FloatArray(3) { 0.5f }
    val std = if (detection) floatArrayOf(0.229f, 0.224f, 0.225f) else FloatArray(3) { 0.5f }
    for (y in 0 until h) {
        for (x in 0 until w) {
            val u = if (rotate) 1f - (y + 0.5f) / h else (x + 0.5f) / w
            val v = if (rotate) (x + 0.5f) / w else (y + 0.5f) / h
            val sx = (crop.left + u * crop.width - 0.5f).coerceIn(crop.left.toFloat(), crop.right - 1f)
            val sy = (crop.top + v * crop.height - 0.5f).coerceIn(crop.top.toFloat(), crop.bottom - 1f)
            val x0 = sx.toInt()
            val y0 = sy.toInt()
            val x1 = minOf(x0 + 1, crop.right - 1)
            val y1 = minOf(y0 + 1, crop.bottom - 1)
            val dx = sx - x0
            val dy = sy - y0
            val a = argb[y0 * width + x0]
            val b = argb[y0 * width + x1]
            val c = argb[y1 * width + x0]
            val d = argb[y1 * width + x1]
            for (channel in 0..2) {
                val shift = channel * 8
                val top = (a ushr shift and 255) * (1 - dx) + (b ushr shift and 255) * dx
                val bottom = (c ushr shift and 255) * (1 - dx) + (d ushr shift and 255) * dx
                val value = (top + dy * (bottom - top)) / 255f
                out[channel * plane + y * stride + x] = (value - mean[channel]) / std[channel]
            }
        }
    }
    return out
}
