package eu.kanade.tachiyomi.ui.dictionary

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import chimahon.ocr.live.LiveBox
import chimahon.ocr.live.LiveFrame
import chimahon.ocr.live.LiveOcr
import eu.kanade.tachiyomi.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Main owns the ImageReader and windows. The single inference worker owns both ONNX sessions. */
internal class LiveReadingSession(
    private val context: Context,
    private val accessibility: LiveReadingAccessibilityService,
    private val buttonBounds: () -> LiveBox?,
    private val showPopup: (LiveLookup, Bitmap) -> Unit,
    private val stop: (Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private val touches = LiveReadingTouches(accessibility, ::gesture)
    private val lockScreen = context.getSystemService(KeyguardManager::class.java)
    private var reader: ImageReader? = null
    private var pending: Image? = null
    private var engine: LiveOcr? = null
    private var page: LivePage? = null
    private var lastSample: IntArray? = null
    private var epoch = 0L
    private var detection: Job? = null
    private var lookup: Job? = null
    private var popup = false
    private var closed = false
    private var replaying = false
    var paused = false
        private set

    init {
        accessibility.observe(::changed)
        scope.launch {
            LiveReadingAccessibilityService.connected.collect {
                if (it !== accessibility) stop(R.string.live_reading_stopped)
            }
        }
    }

    fun bind(newReader: ImageReader?) {
        reader?.setOnImageAvailableListener(null, null)
        invalidate()
        touches.close()
        reader = newReader
        newReader?.setOnImageAvailableListener({ source ->
            if (closed || source !== reader) return@setOnImageAvailableListener
            val image = runCatching { source.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (paused || popup || lockScreen?.isKeyguardLocked == true) {
                    if (!paused && !popup) invalidate()
                    return@setOnImageAvailableListener
                }
                val sample = image.pixels().sample()
                if (!liveFrameChanged(lastSample, sample)) return@setOnImageAvailableListener
                val previous = cached
                invalidate()
                lastSample = sample
                if (previous != null && !liveFrameChanged(previous.first, sample) &&
                    previous.second.frame.width == image.width && previous.second.frame.height == image.height
                ) {
                    page = previous.second
                    publish()
                    return@setOnImageAvailableListener
                }
                pending = image
                schedule()
            } catch (_: Exception) {
                stop(R.string.live_reading_stopped)
            } finally {
                if (pending !== image) image.close()
            }
        }, main)
    }

    private fun Image.pixels(): LivePixels {
        val plane = planes[0]
        return LivePixels(plane.buffer, width, height, plane.rowStride, plane.pixelStride, buttonBounds())
    }

    private fun changed() {
        if (closed || paused || popup) return
        invalidate()
    }

    private fun invalidate() {
        epoch++
        cached = null
        touches.clear()
        detection?.cancel()
        if (!replaying) lookup?.cancel()
        pending?.close()
        pending = null
        page = null
        lastSample = null
    }

    private fun model(): LiveOcr = engine ?: LiveReadingModels.open(context).also { engine = it }

    private fun schedule() {
        val version = epoch
        detection = launchChecked {
            // A static display may send a single frame. Only a changed sample resets this timer.
            delay(280)
            if (version != epoch) return@launchChecked
            val image = pending ?: return@launchChecked
            pending = null
            val frame = image.use { it.pixels().copyFrame() }
            val detected = withContext(worker) { LivePage(frame, model().detect(frame)) }
            if (version != epoch) return@launchChecked
            page = detected
            publish()
        }
    }

    private fun publish() {
        val current = page ?: return
        if (closed || paused || popup || replaying || lookup?.isActive == true) return
        touches.show(current.boxes, current.frame.width, current.frame.height, buttonBounds())
    }

    private fun gesture(tap: LiveGesture) {
        val snapshot = page ?: return
        if (closed || paused || popup || lookup?.isActive == true) return
        val version = epoch
        touches.clear()
        lookup = launchChecked {
            try {
                if (tap.swipe == null) {
                    val hit = withContext(worker) { snapshot.lookup(context, model(), tap) }
                    if (version != epoch) return@launchChecked
                    if (hit != null) {
                        val screenshot = withContext(worker) { snapshot.frame.screenshot() }
                        popup = true
                        showPopup(hit, screenshot)
                        return@launchChecked
                    }
                    // A delayed miss must not click a new screen or turn a long wait into a surprise tap.
                    if (SystemClock.uptimeMillis() - tap.upTime > 900) return@launchChecked
                }

                // Let InputDispatcher observe the non-touchable windows before dispatching after UP.
                delay(64)
                if (version != epoch || lockScreen?.isKeyguardLocked == true) return@launchChecked
                val path = tap.swipe ?: Path().apply { moveTo(tap.x, tap.y) }
                replaying = true
                if (!accessibility.replay(path, if (tap.swipe == null) 55 else tap.duration)) {
                    Toast.makeText(context, R.string.live_reading_replay_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                replaying = false
                main.post { publish() }
            }
        }
    }

    private fun LiveFrame.screenshot(): Bitmap = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)

    fun popupClosed() {
        if (!popup) return
        popup = false
        // Wait for the first clean post-dismissal frame. Reuse OCR only if its fingerprint is unchanged.
        val previous = page
        val signature = lastSample
        lastSample = null
        if (previous != null && signature != null) {
            cached = signature to previous
        }
    }

    fun togglePause() {
        paused = !paused
        invalidate()
        cached = null
        accessibility.observe(if (paused) null else ::changed)
    }

    private var cached: Pair<IntArray, LivePage>? = null

    private fun launchChecked(block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            stop(R.string.live_reading_failed)
        } catch (_: LinkageError) {
            stop(R.string.live_reading_failed)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        bind(null)
        cached = null
        accessibility.observe(null)
        scope.cancel()
        // A cancelled native run still owns its tensors until run() returns.
        CoroutineScope(worker).launch {
            engine?.close()
            engine = null
        }
    }
}
