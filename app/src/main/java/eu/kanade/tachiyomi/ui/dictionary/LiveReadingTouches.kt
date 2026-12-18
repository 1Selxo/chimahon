package eu.kanade.tachiyomi.ui.dictionary

import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Region
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.annotation.RequiresApi
import chimahon.ocr.live.LiveBox
import kotlin.math.hypot
import kotlin.math.roundToInt

internal data class LiveGesture(
    val box: LiveBox,
    val x: Float,
    val y: Float,
    val swipe: Path?,
    val duration: Long,
    val upTime: Long,
)

/** The OS routes whitespace directly to the app below. Only a gesture starting on a line reaches us. */
internal class LiveReadingTouches(
    private val service: LiveReadingAccessibilityService,
    private val onGesture: (LiveGesture) -> Unit,
) {
    private val wm = checkNotNull(service.getSystemService(WindowManager::class.java))
    private val density = service.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(service).scaledTouchSlop
    private val views = mutableListOf<View>()
    private var useRegion = Build.VERSION.SDK_INT >= 33
    private var regions = emptyList<Pair<LiveBox, LiveBox>>()
    private var width = 0
    private var height = 0
    private var down: LiveBox? = null
    private var startX = 0f
    private var startY = 0f
    private var moved = false
    private var path = Path()
    private var samples = 0
    private var generation = 0

    fun show(lines: List<LiveBox>, width: Int, height: Int, blocked: LiveBox?) {
        this.width = width
        this.height = height
        val side = (12 * density).roundToInt()
        val top = (28 * density).roundToInt()
        val bottom = (32 * density).roundToInt()
        val margin = (4 * density).roundToInt()
        regions = lines.mapNotNull { line ->
            val hit = line.padded(margin, width, height)
            val box = LiveBox(
                maxOf(side, hit.left), maxOf(top, hit.top),
                minOf(width - side, hit.right), minOf(height - bottom, hit.bottom),
            )
            if (box.width <= 0 || box.height <= 0) return@mapNotNull null
            if (blocked != null && box.intersects(blocked)) return@mapNotNull null
            line to box
        }
        if (regions.isEmpty()) {
            clear()
        } else if (Build.VERSION.SDK_INT >= 33 && useRegion) {
            publishRegion()
        } else {
            publishWindows()
        }
    }

    @RequiresApi(33)
    private fun publishRegion() {
        val view = views.firstOrNull() ?: add(0, 0, width, height, enabled = false)
        val token = ++generation
        fun apply() {
            if (generation != token || !view.isAttachedToWindow) return
            val position = IntArray(2)
            view.getLocationOnScreen(position)
            val region = Region()
            for ((_, box) in regions) {
                region.op(
                    box.left - position[0], box.top - position[1],
                    box.right - position[0], box.bottom - position[1], Region.Op.UNION,
                )
            }
            try {
                val surface = checkNotNull(view.rootSurfaceControl)
                surface.setTouchableRegion(region)
                // Attach disabled first. Never intentionally expose an unrestricted full-screen window.
                val params = view.layoutParams as LayoutParams
                params.flags = params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                wm.updateViewLayout(view, params)
            } catch (_: RuntimeException) {
                useRegion = false
                removeAll()
                publishWindows()
            }
        }
        if (view.isAttachedToWindow) apply() else view.post { apply() }
    }

    private fun publishWindows() {
        val targets = regions.take(48)
        regions = targets
        for ((index, pair) in targets.withIndex()) {
            val box = pair.second
            val view = views.getOrNull(index)
            if (view == null) {
                add(box.left, box.top, box.width, box.height, enabled = true)
            } else {
                val params = view.layoutParams as LayoutParams
                params.x = box.left
                params.y = box.top
                params.width = box.width
                params.height = box.height
                params.flags = params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                wm.updateViewLayout(view, params)
            }
        }
        while (views.size > targets.size) wm.removeViewImmediate(views.removeAt(views.lastIndex))
    }

    private fun add(x: Int, y: Int, w: Int, h: Int, enabled: Boolean): View {
        val view = View(service).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnTouchListener { _, event -> touch(event) }
        }
        val params = LayoutParams(
            w, h, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = x
            this.y = y
            if (!enabled) flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
            if (Build.VERSION.SDK_INT >= 30) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        wm.addView(view, params)
        views += view
        return view
    }

    private fun touch(event: MotionEvent): Boolean {
        val x = event.rawX
        val y = event.rawY
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = regions.filter { it.second.contains(x.toInt(), y.toInt()) }
                    .minByOrNull { (_, hit) ->
                        hypot(x - (hit.left + hit.right) / 2f, y - (hit.top + hit.bottom) / 2f)
                    }?.first
                startX = x
                startY = y
                path = Path().apply { moveTo(x, y) }
                samples = 0
                moved = false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> down = null
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val line = down ?: return true
                moved = moved || hypot(x - startX, y - startY) > slop
                if (samples++ < 256 || event.actionMasked == MotionEvent.ACTION_UP) {
                    path.lineTo(x.coerceIn(0f, width - 1f), y.coerceIn(0f, height - 1f))
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    down = null
                    val duration = event.eventTime - event.downTime
                    if (moved || duration < ViewConfiguration.getLongPressTimeout()) {
                        onGesture(LiveGesture(line, startX, startY, path.takeIf { moved }, duration, event.eventTime))
                    }
                }
            }
        }
        return true
    }

    fun clear() {
        generation++
        down = null
        regions = emptyList()
        for (view in views) {
            val params = view.layoutParams as? LayoutParams ?: continue
            if (params.flags and LayoutParams.FLAG_NOT_TOUCHABLE != 0) continue
            params.flags = params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching {
                if (Build.VERSION.SDK_INT >= 33 && useRegion) view.rootSurfaceControl?.setTouchableRegion(Region())
                wm.updateViewLayout(view, params)
            }.onFailure { runCatching { wm.removeViewImmediate(view) } }
        }
    }

    private fun removeAll() {
        views.forEach { runCatching { wm.removeViewImmediate(it) } }
        views.clear()
    }

    fun close() {
        clear()
        removeAll()
    }
}

private fun LiveBox.intersects(other: LiveBox) =
    left < other.right && right > other.left && top < other.bottom && bottom > other.top
