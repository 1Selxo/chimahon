package eu.kanade.tachiyomi.ui.dictionary

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Only receives change notifications during a user-started projection. No accessibility node access. */
class LiveReadingAccessibilityService : AccessibilityService() {
    private var changed: (() -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected.value = this
    }

    internal fun observe(listener: (() -> Unit)?) {
        changed = listener
        serviceInfo = serviceInfo?.apply {
            eventTypes = if (listener == null) 0 else
                AccessibilityEvent.TYPE_VIEW_SCROLLED or AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        } ?: return
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && event.packageName != packageName) changed?.invoke()
    }

    override fun onInterrupt() {
        changed?.invoke()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        changed = null
        connected.compareAndSet(this, null)
        return super.onUnbind(intent)
    }

    internal suspend fun replay(path: Path, duration: Long): Boolean = withTimeoutOrNull(1_500L) {
        suspendCancellableCoroutine { pending ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, duration.coerceIn(1L, 1_200L)))
                .build()
            val callback = object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (pending.isActive) pending.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (pending.isActive) pending.resume(false)
                }
            }
            if (!dispatchGesture(gesture, callback, null)) pending.resume(false)
        }
    } ?: false

    companion object {
        internal val connected = MutableStateFlow<LiveReadingAccessibilityService?>(null)
    }
}
