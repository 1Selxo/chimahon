package eu.kanade.tachiyomi.ui.dictionary

import android.content.Context
import chimahon.ocr.live.LiveOcr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal object LiveReadingModels {
    private const val REVISION = "d65838996a00ef6b1c73ca3a700d7a8c5fbbef8a"
    private const val ROOT = "https://huggingface.co/Kellenok/PP-OCRv6_manga/resolve/$REVISION"
    private val lock = Mutex()

    private data class Model(val path: String, val bytes: Long, val sha256: String)

    private val models = listOf(
        Model("det/manga_det.onnx", 1816958, "97c434ae8deaad83513fb132b605d5085a3af8ffac2cb15e2aa096815c206172"),
        Model("rec/manga_rec.onnx", 21334702, "5288bd221a9a047c6b7d1ff56bb98de8c875fb613df98ebe8754946448bda540"),
        Model("ppocrv6_dict.txt", 76327, "4f0f8971ecb95e3a4d278985d6eaac154413e81fda0b4c941db17389580e9e9b"),
    )

    private fun directory(context: Context) = File(context.noBackupFilesDir, "live-reading/$REVISION")

    private fun Model.file(context: Context) = File(directory(context), path.substringAfterLast('/'))

    private fun Model.valid(file: File): Boolean {
        if (file.length() != bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    suspend fun ready(context: Context) = withContext(Dispatchers.IO) {
        models.all { it.valid(it.file(context)) }
    }

    suspend fun install(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            directory(context).mkdirs()
            for (model in models) {
                val target = model.file(context)
                if (model.valid(target)) continue
                val part = File(target.parentFile, target.name + ".part")
                val connection = URL(ROOT + "/" + model.path).openConnection() as HttpsURLConnection
                try {
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    connection.inputStream.use { input ->
                        part.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var received = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                received += count
                                check(received <= model.bytes)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    check(model.valid(part) && part.renameTo(target))
                } finally {
                    connection.disconnect()
                    part.delete()
                }
            }
        }
    }

    fun open(context: Context): LiveOcr = Class.forName("chimahon.local.ocr.MangaLiveOcr")
        .getConstructor(File::class.java)
        .newInstance(directory(context)) as LiveOcr
}
