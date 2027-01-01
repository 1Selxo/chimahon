package eu.kanade.tachiyomi.ui.player.utils

import `is`.xyz.mpv.MPVLib

internal inline fun <T> readMpvTracks(type: String, build: (String, Int, String?, Boolean, Int?) -> T): List<T> =
    buildList {
        for (index in 0 until (MPVLib.getPropertyInt("track-list/count") ?: 0)) {
            val base = "track-list/$index"
            if (MPVLib.getPropertyString("$base/type") != type) continue
            val id = MPVLib.getPropertyInt("$base/id") ?: continue
            val external = MPVLib.getPropertyBoolean("$base/external")
            val filename = if (external != false) {
                MPVLib.getPropertyString("$base/external-filename")?.takeIf { it.isNotBlank() }
            } else {
                null
            }
            val ffIndex = MPVLib.getPropertyInt("$base/ff-index")?.takeIf { it >= 0 }
            add(build(base, id, filename, external == true || filename != null, ffIndex))
        }
    }

internal data class AudioTrack(
    val id: Int,
    val filename: String? = null,
    val external: Boolean = filename != null,
    val ffIndex: Int? = null,
)

internal data class MpvAudioSnapshot(val path: String?, val aid: Int?, val tracks: List<AudioTrack>)

internal fun readMpvAudioSnapshot() = MpvAudioSnapshot(
    path = MPVLib.getPropertyString("path"),
    aid = MPVLib.getPropertyString("aid")?.toIntOrNull() ?: MPVLib.getPropertyInt("aid")?.takeIf { it > 0 },
    tracks = readMpvTracks("audio") { _, id, filename, external, ffIndex ->
        AudioTrack(id, filename, external, ffIndex)
    },
)

internal val SubtitleListTrack.sidKey: String
    get() = if (this == SubtitleListTrack.Primary) "sid" else "secondary-sid"

internal val SubtitleListTrack.delayKey: String
    get() = if (this == SubtitleListTrack.Primary) "sub-delay" else "secondary-sub-delay"

internal fun SubtitleListTrack.readTiming() = SubtitleListTiming(
    speed = MPVLib.getPropertyDouble("sub-speed")?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0,
    delaySeconds = MPVLib.getPropertyDouble(delayKey)?.takeIf { it.isFinite() } ?: 0.0,
)
