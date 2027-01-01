package eu.kanade.tachiyomi.ui.player.sync

import eu.kanade.tachiyomi.ui.player.utils.AudioTrack
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.random.Random

class AudioSyncRegressionTest {
    @Test
    fun externalContainerUsesSelectedStreamIndex() {
        val path = "/tmp/multi.mka"
        val tracks = listOf(
            AudioTrack(id = 1, ffIndex = 1),
            AudioTrack(id = 2, filename = path, ffIndex = 0),
            AudioTrack(id = 3, filename = path, ffIndex = 1),
        )
        assertEquals(AudioSource(path, "0:1"), selectedAudioSource(tracks, 3, "/tmp/video.mp4"))
    }

    @Test
    fun unavailableSelectedTrackDoesNotSubstituteAnotherLanguage() {
        val tracks = listOf(
            AudioTrack(id = 1, ffIndex = 1),
            AudioTrack(id = 2, external = true, filename = null),
        )
        assertNull(selectedAudioSource(tracks, 2, "/tmp/video.mp4"))
        assertNull(selectedAudioSource(tracks, 3, "/tmp/video.mp4"))
    }

    @Test
    fun oneSpeechBurstCannotJustifyShiftingEveryCue() {
        val single = CueTime(320_000L, 325_760L)
        val later = List(9) { CueTime(810_000L + 3000 * it, 812_000L + 3000 * it) }
        val vad = FloatArray(2812) { if (it in 1000 until 1180) 0.98f else 0.02f }
        val match = AudioSubtitleAligner.align(listOf(single) + later, vad, 300_000L)
        assertNull(match?.apply(single))
    }

    @Test
    fun retryFromEpisodeStartCanReachPositive170SecondOffset() {
        val random = Random(42)
        var t = 0L
        val cues = List(220) {
            t += random.nextLong(1_500L, 3_500L)
            CueTime(t, t + random.nextLong(500L, 1_400L))
        }
        val offset = 170_000L
        fun matches(startMs: Long): Boolean {
            val vad = FloatArray(90_000 / SileroVad.FRAME_MS)
            for (cue in cues) {
                val from = ((cue.start + offset - startMs) / SileroVad.FRAME_MS).toInt()
                val to = ((cue.end + offset - startMs) / SileroVad.FRAME_MS).toInt()
                for (i in from.coerceAtLeast(0) until to.coerceAtMost(vad.size)) vad[i] = 1f
            }
            val match = AudioSubtitleAligner.align(cues, vad, startMs) ?: return false
            return abs(match.apply(cues.first()).start - cues.first().start - offset) <= 64L
        }
        assertTrue(matches(180_000L), "Control probe should recover the shift")
        val probes = audioProbeStartsSeconds(0.0, 1400.0)
        assertTrue(probes.any { matches((it * 1000).toLong()) }, "No probe recovered +170s from $probes")
    }

    @Test
    fun missingFfmpegIndicesUseAnOrdinalPerInput() {
        val tracks = listOf(
            AudioTrack(1),
            AudioTrack(2, "/a.mka"),
            AudioTrack(3, "/b.mka"),
            AudioTrack(4, "/a.mka"),
            AudioTrack(5),
        )
        assertEquals(AudioSource("/a.mka", "0:a:1"), selectedAudioSource(tracks, 4, "/movie.mkv"))
        assertEquals(AudioSource("/movie.mkv", "0:a:1"), selectedAudioSource(tracks, 5, "/movie.mkv"))
    }

    @Test
    fun repeatedLayersAndShortClustersCannotJustifyAWholeFileShift() {
        val lines = List(12) { CueTime(10_000L + it * 1_500L, 10_800L + it * 1_500L) }
        val vad = FloatArray(2812)
        for (cue in lines) vad.fill(1f, (cue.start / 32).toInt(), (cue.end / 32).toInt())
        assertNull(AudioSubtitleAligner.align(lines + lines, vad, 0L))
    }

    @Test
    fun rejectChanceOverlapButAllowMissingSpeech() {
        fun dialogue(seed: Long): List<CueTime> {
            val random = java.util.Random(seed)
            var time = 8_000L
            return List(220) {
                time += 1500 + random.nextInt(5000)
                CueTime(time, time + 800 + random.nextInt(2000))
            }
        }
        val start = 300_000L
        fun speech(lines: List<CueTime>): FloatArray {
            val vad = FloatArray(90_000 / SileroVad.FRAME_MS)
            fun frame(ms: Long) = ((ms - start) / SileroVad.FRAME_MS).toInt().coerceIn(0, vad.size)
            for (line in lines) vad.fill(1f, frame(line.start), frame(line.end))
            return vad
        }
        val cues = dialogue(42)
        // This pair has a large spurious peak at +69.856 seconds but only 10 of 23 onsets agree.
        assertNull(AudioSubtitleAligner.align(cues, speech(dialogue(287)), start))
        val partial = cues.filterIndexed { index, _ -> index % 4 != 0 }
        assertNotNull(AudioSubtitleAligner.align(cues, speech(partial), start))
    }

    @Test
    fun inverseSpeedAndSignedAudioDelayAreAppliedOnceToBothEnds() {
        val match = SubtitleAlignment(listOf(SubtitleAlignment.Part(0, 1.0, 500.0)))
        val cue = CueTime(10_000, 13_000)
        assertEquals(CueTime(7_500, 9_500), match.forPlayback(1.5, 0.75).apply(cue))
        assertEquals(CueTime(6_500, 8_500), match.forPlayback(1.5, -0.75).apply(cue))
        assertEquals(CueTime(7_000, 9_000), match.forPlayback(1.5).apply(cue))
    }

    @Test
    fun automaticSyncRequiresConsistentScenesOnLongVideos() = runBlocking {
        fun match(ms: Double) = SubtitleAlignment(listOf(SubtitleAlignment.Part(0, 1.0, ms)))
        val opening = match(1000.0)
        assertNull(matchAudioProbes(0.0, 1400.0, true) { if (it == 0.0) opening else null })
        assertNull(matchAudioProbes(0.0, 1400.0, true) { if (it == 0.0) opening else match(5000.0) })
        val starts = mutableListOf<Double>()
        val confirmed = matchAudioProbes(0.0, 1400.0, true) {
            starts += it
            when (starts.size) {
                1 -> null
                2 -> opening
                else -> match(1010.0)
            }
        }
        assertEquals(opening, confirmed)
        assertTrue(abs(starts[1] - starts[2]) >= AUDIO_WINDOW_SECONDS)
        assertEquals(opening, matchAudioProbes(0.0, 1400.0, false) { opening })
        assertEquals(opening, matchAudioProbes(0.0, 60.0, true) { opening })
    }
}
