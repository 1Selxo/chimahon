package eu.kanade.tachiyomi.ui.player.sync

import eu.kanade.tachiyomi.ui.player.utils.AudioTrack
import eu.kanade.tachiyomi.ui.player.utils.isImageSubtitleCodec
import java.io.File
import java.net.URI
import java.util.Locale
import kotlin.math.abs

internal data class SyncTrack(
    val id: Int,
    val title: String,
    val language: String = "",
    val filename: String? = null,
    val external: Boolean = filename != null,
    val codec: String? = null,
    val forced: Boolean = false,
    val default: Boolean = false,
    val ffIndex: Int? = null,
)

internal data class SubtitleReference(val track: SyncTrack, val map: String)

private val partial = Regex(
    """(?i)\b(signs?|songs?|lyrics?|forced|karaoke|commentary|op|ed|s\s*&\s*s)\b|signs?\s*and\s*songs?""",
)
private val full = Regex("""(?i)\b(full|dialogue|dialog|complete|sdh|cc)\b""")
private val english = Regex("""(?i)\b(en|eng|english)\b""")

/** Only embedded streams and sidecars supplied with this video can be timing references. */
internal fun subtitleReferences(
    tracks: List<SyncTrack>,
    supplied: List<Pair<String, String>>,
    target: SyncTrack,
): List<SubtitleReference> {
    var ordinal = 0
    val ranked = mutableListOf<Pair<Int, SubtitleReference>>()
    fun consider(track: SyncTrack, map: String) {
        if (track.id == target.id || track.forced || isImageSubtitleCodec(track.codec)) return
        if (track.filename != null && track.filename == target.filename) return
        val title = (track.title + " " + track.language).replace('_', ' ')
        if (partial.containsMatchIn(title)) return
        var score = if (full.containsMatchIn(title)) 8 else 0
        if (english.containsMatchIn(title)) score += 4
        if (track.default) score += 2
        // A standalone VTT/SRT avoids a second pass over the entire movie.
        if (track.external) score++
        ranked.add(score to SubtitleReference(track, map))
    }
    for (track in tracks) {
        if (track.external) continue
        // Count *all* embedded subtitles, including filtered bitmap/forced tracks.
        val map = track.ffIndex?.takeIf { it >= 0 }?.let { "0:$it" } ?: "0:s:$ordinal"
        ordinal++
        consider(track, map)
    }
    for ((url, label) in supplied.distinctBy { it.first }) {
        if (!url.isWebUrl()) continue
        val track = tracks.find { it.filename == url }
        consider(track?.copy(title = label + " " + track.title) ?: SyncTrack(-1, label, filename = url), "0:s:0")
    }
    return ranked.sortedByDescending { it.first }.map { it.second }
}

internal fun String.isWebUrl() = startsWith("https://", true) || startsWith("http://", true)

internal fun String.localPath(): String? = when {
    startsWith("file:", true) -> runCatching { File(URI(this)).absolutePath }.getOrNull()
    File(this).isAbsolute -> this
    else -> null
}

internal data class AudioSource(val input: String, val map: String)

internal fun selectedAudioSource(
    tracks: List<AudioTrack>,
    selectedAid: Int?,
    videoInput: String?,
): AudioSource? {
    // Only fall back when mpv has no selection. Never substitute a different dub for a known ID.
    val track = if (selectedAid == null) {
        tracks.firstOrNull { if (it.external) it.filename != null else videoInput != null }
    } else {
        tracks.find { it.id == selectedAid }
    } ?: return null
    val input = (if (track.external) track.filename else videoInput) ?: return null
    val map = track.ffIndex?.takeIf { it >= 0 }?.let { "0:$it" } ?: run {
        // FFmpeg audio ordinals are relative to one input, including for multi-stream sidecars.
        val ordinal = tracks.takeWhile { it.id != track.id }.count {
            it.external == track.external && it.filename == track.filename
        }
        "0:a:$ordinal"
    }
    return AudioSource(input, map)
}

internal const val AUDIO_WINDOW_SECONDS = 90

internal suspend fun matchAudioProbes(
    positionSec: Double,
    durationSec: Double,
    automatic: Boolean,
    probe: suspend (Double) -> SubtitleAlignment?,
): SubtitleAlignment? {
    val confirm = automatic && durationSec.isFinite() && durationSec >= 3 * AUDIO_WINDOW_SECONDS
    var first: SubtitleAlignment? = null
    for (start in audioProbeStartsSeconds(positionSec, durationSec, confirm)) {
        val match = probe(start) ?: continue
        if (!confirm) return match
        if (first != null) {
            // Reject a shared opening, a different cut or significant drift between scenes.
            return first.takeIf { abs(it.initialOffsetMs - match.initialOffsetMs) <= 250 }
        }
        first = match
    }
    return null
}

internal fun audioProbeStartsSeconds(
    positionSec: Double,
    durationSec: Double,
    confirm: Boolean = false,
): List<Double> {
    val duration = durationSec.takeIf { it.isFinite() && it > 0.0 }
    val maxStart = duration?.minus(AUDIO_WINDOW_SECONDS)?.coerceAtLeast(0.0) ?: Double.MAX_VALUE
    val position = positionSec.takeIf { it.isFinite() } ?: 0.0
    val primary = (position - AUDIO_WINDOW_SECONDS / 2.0).coerceIn(0.0, maxStart)
    // A probe at zero cannot see a positive three-minute shift. Retry far enough inside either edge.
    val inset = AudioSubtitleAligner.MAX_OFFSET_MS / 1000.0
    val retry = if (primary <= maxStart / 2) {
        maxOf(primary + 120.0, inset).coerceAtMost(maxStart)
    } else {
        minOf(primary - 120.0, maxStart - inset).coerceAtLeast(0.0)
    }
    if (confirm && duration != null) {
        // Check another scene, away from a potentially shared opening or ending.
        val far = if (primary <= maxStart / 2) maxStart * 0.75 else maxStart * 0.25
        val other = if (abs(far - primary) >= AUDIO_WINDOW_SECONDS) far else retry
        return buildList {
            add(primary)
            add(other)
            if (abs(retry - other) >= AUDIO_WINDOW_SECONDS) add(retry)
        }
    }
    return if (abs(retry - primary) >= 30.0) listOf(primary, retry) else listOf(primary)
}

private fun MutableList<String>.addInputArgs(
    input: String,
    headers: List<Pair<String, String>>,
    forceMpegTs: Boolean,
    caFile: String?,
) {
    addAll(listOf("-nostdin", "-loglevel", "error"))
    if (input.isWebUrl()) {
        addAll(listOf("-rw_timeout", "15000000", "-protocol_whitelist", "http,https,tcp,tls,crypto,data"))
        if (input.startsWith("https:", true) && caFile != null) {
            addAll(listOf("-tls_verify", "1", "-ca_file", caFile))
        }
        val safe = headers.filter { (key, value) ->
            key.isNotBlank() && key.none { it == '\r' || it == '\n' || it == ':' } &&
                value.none { it == '\r' || it == '\n' }
        }
        if (safe.isNotEmpty()) {
            addAll(listOf("-headers", safe.joinToString("") { (name, value) -> "$name: $value\r\n" }))
        }
        // Loopback also serves plain MKV/MP4 files. HLS-only options break those inputs.
        if (input.substringBefore('?').endsWith(".m3u8", true) || forceMpegTs) {
            addAll(listOf("-allowed_extensions", "ALL", "-allowed_segment_extensions", "ALL", "-extension_picky", "0"))
        }
        if (forceMpegTs) addAll(listOf("-force_mpegts", "1"))
    }
}

internal fun subtitleExtractionArgs(
    input: String,
    map: String,
    output: String,
    headers: List<Pair<String, String>>,
    forceMpegTs: Boolean,
    caFile: String?,
): Array<String> = buildList {
    addInputArgs(input, headers, forceMpegTs, caFile)
    addAll(listOf("-i", input, "-map", map, "-vn", "-an", "-dn"))
    addAll(listOf("-c:s", "srt", "-f", "srt", "-fs", "4194304", "-y", output))
}.toTypedArray()

internal fun audioExtractionArgs(
    input: String,
    map: String,
    startSeconds: Double,
    durationSeconds: Int,
    output: String,
    headers: List<Pair<String, String>>,
    forceMpegTs: Boolean,
    caFile: String?,
): Array<String> = buildList {
    addInputArgs(input, headers, forceMpegTs, caFile)
    if (startSeconds > 0.0) {
        addAll(listOf("-ss", String.format(Locale.ROOT, "%.3f", startSeconds)))
    }
    addAll(listOf("-i", input, "-map", map, "-vn", "-sn", "-dn", "-t", durationSeconds.toString()))
    // Raw PCM carries no PTS. Pad a late first packet and preserve gaps relative to the seek point.
    addAll(listOf("-af", "aresample=async=1:first_pts=0"))
    addAll(listOf("-ac", "1", "-ar", SileroVad.SAMPLE_RATE.toString(), "-f", "s16le", "-fs", "6291456", "-y", output))
}.toTypedArray()
