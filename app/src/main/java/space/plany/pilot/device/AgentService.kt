package space.plany.pilot.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import space.plany.pilot.Run
import space.plany.pilot.core.ActionError
import space.plany.pilot.core.Element
import space.plany.pilot.core.Phone
import space.plany.pilot.core.Screen
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * The agent's eyes and hands. Everything in [Phone] is called from the agent's own thread and may block.
 */
class AgentService : AccessibilityService(), Phone {
    lateinit var overlay: Overlay
        private set
    private val reader = ScreenReader(this)
    private var scale = 1f
    @Volatile private var lastChange = 0L

    override fun onServiceConnected() {
        overlay = Overlay(this)
        instance = this
        Run.changed()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName != packageName) lastChange = SystemClock.uptimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) overlay.avoidKeyboard()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        Run.stop()
        overlay.hide()
        Run.changed()
        return false
    }

    // --- Seeing ---

    override fun observe(withImage: Boolean): Screen {
        val display = displayBounds()
        scale = minOf(1f, MAX_EDGE.toFloat() / max(display.width(), display.height()))
        val notes = mutableListOf<String>()
        // A window that has just opened can be empty for a moment.
        val deadline = SystemClock.uptimeMillis() + EMPTY_MAX
        while (reader.read(display, scale, null, notes).isBlank && SystemClock.uptimeMillis() < deadline) Thread.sleep(100)
        val jpeg = if (withImage) screenshot(display) else null
        if (withImage && jpeg == null) notes += "No screenshot: this app may block them. Rely on the text."
        // Read again, so the text is as fresh as the image.
        return reader.read(display, scale, jpeg, notes)
    }

    override fun settle() {
        val start = SystemClock.uptimeMillis()
        Thread.sleep(SETTLE_MIN)
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now - lastChange >= SETTLE_QUIET || now - start >= SETTLE_MAX) return
            Thread.sleep(40)
        }
    }

    private fun displayBounds(): Rect = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds

    private fun screenshot(display: Rect): ByteArray? = overlay.whileInvisible {
        repeat(3) {
            var shot: Bitmap? = null
            var error = 0
            val done = CountDownLatch(1)
            takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    result.hardwareBuffer.use { shot = Bitmap.wrapHardwareBuffer(it, result.colorSpace) }
                    done.countDown()
                }
                override fun onFailure(code: Int) { error = code; done.countDown() }
            })
            done.await(5, TimeUnit.SECONDS)
            shot?.let { hardware ->
                val soft = hardware.copy(Bitmap.Config.ARGB_8888, false)
                val small = Bitmap.createScaledBitmap(
                    soft, (display.width() * scale).toInt(), (display.height() * scale).toInt(), true,
                )
                return@whileInvisible ByteArrayOutputStream()
                    .also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
            }
            // Android limits how often screenshots can be taken.
            if (error != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) return@whileInvisible null
            Thread.sleep(350)
        }
        null
    }

    // --- Acting ---

    override fun tap(e: Element) {
        val node = fresh(e)
        if (!node.isEnabled) throw ActionError("[${e.id}] “${e.name}” is disabled.")
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        touch(node, TAP_MS)
    }

    override fun longPress(e: Element) {
        val node = fresh(e)
        if (node.isLongClickable && node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return
        touch(node, LONG_PRESS_MS)
    }

    override fun tapAt(x: Int, y: Int) = gesture(x / scale, y / scale, x / scale, y / scale, TAP_MS)

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int) =
        gesture(x1 / scale, y1 / scale, x2 / scale, y2 / scale, SWIPE_MS)

    override fun type(e: Element, text: String, submit: Boolean) {
        val node = fresh(e)
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            throw ActionError("[${e.id}] doesn't accept text. Tap it first, then type into the field that opens.")
        }
        if (submit) {
            settle()
            node.refresh()
            if (!node.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) {
                throw ActionError("The text is in the field, but enter could not be pressed. Tap the search or send button instead.")
            }
        }
    }

    override fun press(key: String) {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> throw ActionError("Unknown key $key.")
        }
        if (!performGlobalAction(action)) throw ActionError("Android refused to press $key.")
    }

    override fun openApp(name: String) {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
        val match = apps.firstOrNull { it.first.equals(name, true) }
            ?: apps.filter { it.first.startsWith(name, true) }.minByOrNull { it.first.length }
            ?: apps.filter { it.first.contains(name, true) }.minByOrNull { it.first.length }
            ?: throw ActionError("“$name” is not installed. Installed apps: ${apps.map { it.first }.distinct().sorted().joinToString()}")
        val intent = packageManager.getLaunchIntentForPackage(match.second)
            ?: throw ActionError("${match.first} can't be opened.")
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        // Wait for it to come to the front, so the next look isn't at the old screen.
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline && rootInActiveWindow?.packageName != match.second) Thread.sleep(60)
    }

    override fun pause(seconds: Int) = Thread.sleep(seconds * 1000L)

    /** The node behind an element, re-read from the app. Fails if it is gone or now shows something else. */
    private fun fresh(e: Element): AccessibilityNodeInfo {
        val stale = ActionError("[${e.id}] “${e.name}” is no longer on screen. Use the latest screen.")
        val node = reader.nodes[e.id] ?: throw stale
        if (!node.refresh() || !node.isVisibleToUser) throw stale
        // Lists recycle rows: the same node can turn into a different item between looking and tapping.
        if (!node.isEditable && reader.currentLabel(node) != e.label) throw stale
        return node
    }

    private fun touch(node: AccessibilityNodeInfo, ms: Long) {
        val r = Rect().also(node::getBoundsInScreen)
        if (!r.intersect(displayBounds())) throw ActionError("That element is off screen. Scroll to it first.")
        gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), ms)
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long) = overlay.whileUntouchable {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val done = CountDownLatch(1)
        var ok = false
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(g: GestureDescription?) = done.countDown()
        }, null)
        done.await(ms + 3_000, TimeUnit.MILLISECONDS)
        if (!ok) throw ActionError("The touch was interrupted. Try again.")
    }

    companion object {
        /** Set while the user has the service switched on. */
        @Volatile var instance: AgentService? = null
            private set

        private const val MAX_EDGE = 1280
        private const val SETTLE_MIN = 120L
        private const val SETTLE_QUIET = 250L
        private const val SETTLE_MAX = 3_000L
        private const val EMPTY_MAX = 2_000L
        private const val TAP_MS = 60L
        private const val LONG_PRESS_MS = 700L
        private const val SWIPE_MS = 400L
    }
}
