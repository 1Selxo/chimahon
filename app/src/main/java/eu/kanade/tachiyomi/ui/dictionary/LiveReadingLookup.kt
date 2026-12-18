package eu.kanade.tachiyomi.ui.dictionary

import android.content.Context
import chimahon.DictionaryRepository
import chimahon.anki.AnkiProfile
import chimahon.ocr.extractOcrLookupText
import chimahon.ocr.live.LiveBox
import chimahon.ocr.live.LiveFrame
import chimahon.ocr.live.LiveLine
import chimahon.ocr.live.LiveOcr
import kotlinx.coroutines.ensureActive
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.coroutines.coroutineContext

internal data class LiveLookup(
    val sentence: String,
    val match: LiveMatch<DictionaryRepository.LookupResult2>,
    val anchor: LiveBox,
    val vertical: Boolean,
    val profile: AnkiProfile,
)

/** All recognition and dictionary calls run on the session worker, serially. */
internal class LivePage(val frame: LiveFrame, val boxes: List<LiveBox>) {
    private val lines = mutableMapOf<LiveBox, LiveLine>()

    suspend fun lookup(context: Context, model: LiveOcr, tap: LiveGesture): LiveLookup? {
        val box = tap.box
        val line = lines.getOrPut(box) { model.recognize(frame, box) }
        coroutineContext.ensureActive()
        val fraction = if (box.vertical) (tap.y - box.top) / box.height else (tap.x - box.left) / box.width
        val offset = line.offsetAt(fraction.coerceIn(0f, 1f)) ?: return null
        val suffix = if (line.text.length - offset <= 3) {
            box.continuation(boxes)?.let { next -> lines.getOrPut(next) { model.recognize(frame, next) }.text }
        } else {
            null
        }
        val sentence = line.text + suffix.orEmpty()
        val profile = Injekt.get<DictionaryPreferences>().profileStore.getActiveProfile()
        val paths = getDictionaryPaths(context, profile)
        val repository = Injekt.get<DictionaryRepository>()
        val job = coroutineContext
        val match = matchLiveWord(sentence, offset) { start ->
            job.ensureActive()
            val query = extractOcrLookupText(sentence, start).take(48)
            if (query.isBlank()) return@matchLiveWord null
            val result = repository.lookup(query, paths, profile.languageCode)
            val length = result.results.maxOfOrNull { it.matched.length } ?: return@matchLiveWord null
            length to result
        } ?: return null
        val first = line.spans[2 * match.start]
        val end = minOf(line.text.length, match.start + match.length)
        val last = line.spans[2 * end - 1]
        val anchor = if (box.vertical) {
            box.copy(top = box.top + (first * box.height).toInt(), bottom = box.top + (last * box.height).toInt())
        } else {
            box.copy(left = box.left + (first * box.width).toInt(), right = box.left + (last * box.width).toInt())
        }
        return LiveLookup(sentence, match, anchor, box.vertical, profile)
    }
}
