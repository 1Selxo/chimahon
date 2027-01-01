package eu.kanade.tachiyomi.ui.player.sync

import android.content.Context
import android.net.Uri
import com.arthenica.ffmpegkit.FFmpegKitConfig
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.ui.player.mining.FfmpegCommandResult
import eu.kanade.tachiyomi.ui.player.mining.FfmpegRunner
import eu.kanade.tachiyomi.ui.player.mining.NativeCleanup
import eu.kanade.tachiyomi.ui.player.mining.selectFfmpegRawInput
import eu.kanade.tachiyomi.ui.player.utils.SubtitleListTrack
import eu.kanade.tachiyomi.ui.player.utils.decodeSubtitleCues
import eu.kanade.tachiyomi.ui.player.utils.delayKey
import eu.kanade.tachiyomi.ui.player.utils.isImageSubtitleCodec
import eu.kanade.tachiyomi.ui.player.utils.readMpvAudioSnapshot
import eu.kanade.tachiyomi.ui.player.utils.readMpvTracks
import eu.kanade.tachiyomi.ui.player.utils.readTiming
import eu.kanade.tachiyomi.ui.player.utils.sidKey
import eu.kanade.tachiyomi.util.system.toast
import `is`.xyz.mpv.MPVLib
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

enum class SubtitleSyncMode {
    Auto,
    Subtitles,
    Audio,
}

/** One cancellable job per player. Only the player thread reads or changes mpv state. */
internal class SubtitleAutoSync(private val context: Context, private val scope: CoroutineScope) {
    private val busy = MutableStateFlow(false)
    val running = busy.asStateFlow()
    private var job: Job? = null
    private val copies = mutableListOf<File>()
    private val contentUris = ConcurrentHashMap<String, Uri>()

    fun rememberUri(path: String, uri: Uri) {
        if (uri.scheme == "content") contentUris[path] = uri
    }

    fun cancel() {
        job?.cancel()
    }

    fun reset() {
        job?.cancel()
        contentUris.clear()
        copies.forEach { it.delete() }
        copies.clear()
    }

    private data class Target(val track: SyncTrack, val filename: String, val references: List<SubtitleReference>)

    private fun selectedTarget(slot: SubtitleListTrack, video: Video?): Target? {
        val selected = MPVLib.getPropertyString(slot.sidKey)?.toIntOrNull() ?: return null
        val all = subtitleTracks()
        val track = all.find { it.id == selected } ?: return null
        val filename = track.filename ?: return null
        if (isImageSubtitleCodec(track.codec) || copies.any { it.absolutePath == filename }) return null
        val supplied = video?.subtitleTracks.orEmpty().map { it.url to it.lang }
        return Target(track, filename, subtitleReferences(all, supplied, track))
    }

    fun hasReference(slot: SubtitleListTrack, video: Video?): Boolean =
        !selectedTarget(slot, video)?.references.isNullOrEmpty()

    fun start(
        slot: SubtitleListTrack,
        video: Video?,
        fallbackHeaders: List<Pair<String, String>>,
        jimakuPath: String? = null,
        mode: SubtitleSyncMode = SubtitleSyncMode.Auto,
    ) {
        if (busy.value) {
            if (jimakuPath == null) job?.cancel()
            return
        }
        busy.value = true
        job = scope.launch {
            try {
                val message = withTimeoutOrNull(180_000) {
                    sync(slot, video, fallbackHeaders, jimakuPath, mode)
                } ?: MR.strings.player_subtitle_sync_failed
                val succeeded = message == MR.strings.player_subtitle_sync_done ||
                    message == MR.strings.player_subtitle_sync_audio_done
                if (jimakuPath == null || succeeded) context.toast(message)
            } catch (e: CancellationException) {
                throw e
            } catch (_: AudioExtractionFailed) {
                if (jimakuPath == null) context.toast(MR.strings.player_subtitle_sync_audio_failed)
            } catch (_: Exception) {
                // Never log player paths, request headers or FFmpeg diagnostics containing signed URLs.
                if (jimakuPath == null) context.toast(MR.strings.player_subtitle_sync_failed)
            } finally {
                busy.value = false
            }
        }
    }

    private fun subtitleTracks(): List<SyncTrack> = readMpvTracks("sub") { base, id, filename, external, ffIndex ->
        fun text(key: String) = MPVLib.getPropertyString("$base/$key")?.takeIf { it.isNotBlank() }
        SyncTrack(
            id = id,
            title = text("title").orEmpty(),
            language = text("lang").orEmpty(),
            filename = filename,
            external = external,
            codec = text("codec"),
            forced = MPVLib.getPropertyBoolean("$base/forced") == true,
            default = MPVLib.getPropertyBoolean("$base/default") == true,
            ffIndex = ffIndex,
        )
    }

    private data class ActiveAudio(val aid: Int?, val source: AudioSource, val delaySeconds: Double)

    private fun activeAudio(videoInput: String?): ActiveAudio? {
        val snapshot = readMpvAudioSnapshot()
        val source = selectedAudioSource(snapshot.tracks, snapshot.aid, videoInput) ?: return null
        val delay = MPVLib.getPropertyDouble("audio-delay")?.takeIf { it.isFinite() } ?: 0.0
        return ActiveAudio(snapshot.aid, source, delay)
    }

    private suspend fun sync(
        slot: SubtitleListTrack,
        video: Video?,
        fallbackHeaders: List<Pair<String, String>>,
        jimakuPath: String?,
        mode: SubtitleSyncMode,
    ): StringResource {
        val (target, filename, references) = selectedTarget(slot, video)
            ?: return MR.strings.player_subtitle_sync_external
        if (jimakuPath != null && filename != jimakuPath) return MR.strings.player_subtitle_sync_external
        if (mode == SubtitleSyncMode.Subtitles && references.isEmpty()) return MR.strings.player_subtitle_sync_missing
        val path = MPVLib.getPropertyString("path")
        val timing = slot.readTiming()
        val videoInput = selectFfmpegRawInput(path, video?.videoUrl)
        val audio = if (mode == SubtitleSyncMode.Audio || references.isEmpty()) {
            activeAudio(videoInput) ?: return MR.strings.player_subtitle_sync_no_audio
        } else {
            null
        }
        fun stillCurrent() = MPVLib.getPropertyString("path") == path &&
            MPVLib.getPropertyString(slot.sidKey)?.toIntOrNull() == target.id && slot.readTiming() == timing &&
            (audio == null || activeAudio(videoInput) == audio) &&
            subtitleTracks().any { it.id == target.id && it.filename == filename }

        val extractor = SubtitleExtractor(
            context,
            videoInput,
            video?.headers?.toList() ?: fallbackHeaders,
            video?.ffmpegStreamArgs.orEmpty().any { it.first == "force_mpegts" && it.second == "1" },
            contentUris,
        )
        val uri = contentUris[filename]
        val document = withContext(Dispatchers.IO) {
            when {
                uri != null -> context.contentResolver.openInputStream(uri)?.let(SubtitleDocument::read)
                filename.isWebUrl() -> extractor.extract(filename, "0:s:0")
                else -> filename.localPath()?.let { SubtitleDocument.read(File(it).inputStream()) }
            }
        } ?: return MR.strings.player_subtitle_sync_external

        val alignment = if (audio != null) {
            matchAudio(document, extractor, audio, automatic = jimakuPath != null)
                ?: return MR.strings.player_subtitle_sync_audio_poor_match
        } else {
            matchSubtitles(slot, document, references, videoInput, extractor)
                ?: return MR.strings.player_subtitle_sync_poor_match
        }

        if (!stillCurrent()) throw CancellationException()
        val name = target.title.ifBlank { uri?.lastPathSegment ?: File(filename.substringBefore('?')).name }
        val output = File.createTempFile("synced-", ".${document.extension}", context.cacheDir)
        var applied = false
        try {
            val adjusted = alignment.forPlayback(timing.speed, audio?.delaySeconds ?: 0.0)
            withContext(Dispatchers.IO) { document.write(output, adjusted) }
            if (!stillCurrent()) throw CancellationException()
            val label = context.stringResource(MR.strings.player_subtitle_sync_label, name)
            MPVLib.command(arrayOf("sub-add", output.absolutePath, "auto", label, target.language))
            // sub-add may finish asynchronously. Select only our own copy, in the requested slot.
            val loaded = withTimeoutOrNull(3000) {
                var found = subtitleTracks().find { it.filename == output.absolutePath }
                while (found == null) {
                    delay(50)
                    found = subtitleTracks().find { it.filename == output.absolutePath }
                }
                found
            } ?: return MR.strings.player_subtitle_sync_failed
            if (!stillCurrent()) {
                MPVLib.command(arrayOf("sub-remove", loaded.id.toString()))
                throw CancellationException()
            }
            MPVLib.setPropertyInt(slot.sidKey, loaded.id)
            if (MPVLib.getPropertyString(slot.sidKey)?.toIntOrNull() != loaded.id) return MR.strings.player_subtitle_sync_failed
            MPVLib.setPropertyDouble(slot.delayKey, 0.0)
            copies += output
            applied = true
            return if (audio != null) MR.strings.player_subtitle_sync_audio_done else MR.strings.player_subtitle_sync_done
        } finally {
            if (!applied) output.delete()
        }
    }

    private suspend fun matchSubtitles(
        slot: SubtitleListTrack,
        document: SubtitleDocument,
        references: List<SubtitleReference>,
        videoInput: String?,
        extractor: SubtitleExtractor,
    ): SubtitleAlignment? {
        // Reuse already decoded cues before streaming a potentially large movie again.
        val primary = slot == SubtitleListTrack.Primary
        val otherSid = MPVLib.getPropertyString(if (primary) "secondary-sid" else "sid")?.toIntOrNull()
        val raw = if (references.any { it.track.id == otherSid }) {
            MPVLib.getPropertyString(if (primary) "secondary-sub-lines" else "sub-lines")
        } else {
            null
        }
        return withContext(Dispatchers.IO) {
            val coroutine = currentCoroutineContext()
            fun match(cues: List<CueTime>) = SubtitleAligner.align(document.cues, cues) { coroutine.ensureActive() }
            if (!raw.isNullOrBlank()) {
                val times = decodeSubtitleCues(raw, Json { ignoreUnknownKeys = true }).mapNotNull { cue ->
                    val end = cue.endPositionSeconds ?: return@mapNotNull null
                    CueTime((cue.positionSeconds * 1000).toLong(), (end * 1000).toLong())
                }
                match(times)?.let { return@withContext it }
            }
            // At most one pass over a potentially very large remote video.
            var scannedVideo = false
            for (reference in references.take(3)) {
                val input = reference.track.filename ?: videoInput ?: continue
                if (!reference.track.external && input.isWebUrl()) {
                    if (scannedVideo) continue
                    scannedVideo = true
                }
                val cues = extractor.extract(input, reference.map)?.cues ?: continue
                match(cues)?.let { return@withContext it }
            }
            null
        }
    }

    private suspend fun matchAudio(
        document: SubtitleDocument,
        extractor: SubtitleExtractor,
        audio: ActiveAudio,
        automatic: Boolean,
    ): SubtitleAlignment? {
        val position = (MPVLib.getPropertyDouble("time-pos") ?: 0.0) - audio.delaySeconds
        val duration = MPVLib.getPropertyDouble("duration") ?: 0.0
        val vad by lazy { SileroVad.load(context) }
        return matchAudioProbes(position, duration, automatic) { start ->
            val pcm = withContext(Dispatchers.IO) { extractor.extractAudioPcm(audio.source, start) }
                ?: throw AudioExtractionFailed()
            withContext(Dispatchers.Default) {
                val coroutine = currentCoroutineContext()
                val probs = vad.score(pcm) { coroutine.ensureActive() }
                AudioSubtitleAligner.align(document.cues, probs, (start * 1000).toLong()) { coroutine.ensureActive() }
            }
        }
    }
}

private class AudioExtractionFailed : Exception()

private class SubtitleExtractor(
    private val context: Context,
    private val videoInput: String?,
    private val headers: List<Pair<String, String>>,
    private val forceMpegTs: Boolean,
    private val contentUris: Map<String, Uri>,
) {
    suspend fun extract(input: String, map: String): SubtitleDocument? = runFfmpeg(
        input = input,
        prefix = "reference-",
        suffix = ".srt",
        maxBytes = 4L * 1024 * 1024,
        buildArgs = { source, output, ca ->
            subtitleExtractionArgs(
                input = source,
                map = map,
                output = output,
                headers = requestHeaders(input),
                forceMpegTs = input == videoInput && forceMpegTs,
                caFile = ca,
            )
        },
        parse = { SubtitleDocument.read(it.inputStream()) },
    )

    suspend fun extractAudioPcm(audio: AudioSource, startSeconds: Double): ShortArray? = runFfmpeg(
        input = audio.input,
        prefix = "audio-sync-",
        suffix = ".pcm",
        maxBytes = 6L * 1024 * 1024,
        buildArgs = { source, output, ca ->
            audioExtractionArgs(
                input = source,
                map = audio.map,
                startSeconds = startSeconds,
                durationSeconds = AUDIO_WINDOW_SECONDS,
                output = output,
                headers = requestHeaders(audio.input),
                forceMpegTs = audio.input == videoInput && forceMpegTs,
                caFile = ca,
            )
        },
        parse = { file ->
            val bytes = file.readBytes()
            if (bytes.size < 2 || bytes.size % 2 != 0) return@runFfmpeg null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            ShortArray(buffer.remaining()).also { buffer.get(it) }
        },
    )

    private suspend fun <T> runFfmpeg(
        input: String,
        prefix: String,
        suffix: String,
        maxBytes: Long,
        buildArgs: (source: String, output: String, caFile: String?) -> Array<String>,
        parse: (File) -> T?,
    ): T? {
        val resolvedInput = contentUris[input]?.toString() ?: input
        val source = when {
            resolvedInput.startsWith("content://") -> FFmpegKitConfig.getSafParameterForRead(context, Uri.parse(resolvedInput))
            resolvedInput.isWebUrl() -> resolvedInput
            else -> resolvedInput.localPath()
        } ?: return null
        val output = File.createTempFile(prefix, suffix, context.cacheDir)
        val cleanup = NativeCleanup(output::delete)
        try {
            val ca = File(context.filesDir, "cacert.pem").takeIf { it.isFile }?.absolutePath
            val result = FfmpegRunner.ffmpeg(buildArgs(source, output.absolutePath, ca), cleanup::nativeFinished)
            if (result !is FfmpegCommandResult.Success) return null
            if (output.length() !in 1 until maxBytes) return null
            return parse(output)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            cleanup.nativeFinished()
            return null
        } finally {
            cleanup.release()
        }
    }

    private fun requestHeaders(input: String): List<Pair<String, String>> {
        if (!input.isWebUrl()) return emptyList()
        val origin = videoInput?.toHttpUrlOrNull()
        val destination = input.toHttpUrlOrNull() ?: return emptyList()
        if (origin != null && origin.host == destination.host &&
            origin.scheme == destination.scheme && origin.port == destination.port
        ) {
            return headers
        }
        // A third-party CDN should never receive cookies or authorization intended for the video.
        return headers.filter { it.first.lowercase() in setOf("referer", "origin", "user-agent", "accept") }
    }
}
