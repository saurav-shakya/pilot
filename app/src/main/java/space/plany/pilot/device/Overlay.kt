package space.plany.pilot.device

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import space.plany.pilot.R
import space.plany.pilot.Run
import space.plany.pilot.core.User
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What the user sees over other apps while the agent works: a status pill with Stop, and question cards. */
class Overlay(private val service: AccessibilityService) : User {
    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private val inflater = LayoutInflater.from(ContextThemeWrapper(service, R.style.Theme_Pilot))
    private var pill: View? = null
    private var card: View? = null
    @Volatile private var pending: CompletableFuture<String?>? = null
    private var voice: Voice? = null

    /** Sets the voice for the task that is starting; null for none. */
    fun use(voice: Voice?) = main.post { this.voice?.hush(); this.voice = voice }

    override fun status(text: String) {
        main.post {
            if (pill == null) {
                pill = inflater.inflate(R.layout.overlay_pill, null).also {
                    it.findViewById<View>(R.id.stop).setOnClickListener { Run.stop() }
                    windows.addView(it, params(Gravity.TOP or Gravity.CENTER_HORIZONTAL, LayoutParams.WRAP_CONTENT))
                }
            }
            pill?.findViewById<TextView>(R.id.status)?.text = text
        }
    }

    override fun acting(text: String) {
        status(text)
        Run.log(text)
    }

    override fun confirm(action: String): Boolean =
        await(action, R.string.allow, R.string.dont_allow, reply = false, spoken = null) != null

    override fun ask(question: String, canReply: Boolean): String? =
        await(if (canReply) question else "$question\n\n${service.getString(R.string.type_in_app)}", R.string.done, R.string.skip, canReply, question)

    /** Shows the outcome until dismissed. [english] means the text is the app's own, not the model's. */
    fun result(title: String, text: String, english: Boolean) = main.post {
        removePill()
        showCard(title, text, R.string.close, null, reply = false) {}
        voice?.say(text, english)
    }

    /** Removes everything and releases an agent that is waiting for an answer. */
    fun hide() {
        pending?.complete(null)
        main.post { voice?.hush(); removePill(); removeCard() }
    }

    /** [spoken] is what to read out if the model wrote it; null means [text], in the app's own English. */
    private fun await(text: String, yes: Int, no: Int, reply: Boolean, spoken: String?): String? {
        val answer = CompletableFuture<String?>()
        pending = answer
        status("Waiting for you")
        Run.log(text)
        main.post {
            showCard(null, text, yes, no, reply) { answer.complete(it) }
            voice?.say(spoken ?: text, english = spoken == null)
        }
        return try { answer.get() } finally {
            pending = null
            onMain { removeCard() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showCard(title: String?, text: String, yes: Int, no: Int?, reply: Boolean, answer: (String?) -> Unit) {
        removeCard()
        val view = inflater.inflate(R.layout.overlay_card, null)
        val lp = params(Gravity.BOTTOM, LayoutParams.MATCH_PARENT)
        title?.let { view.findViewById<TextView>(R.id.title).text = it }
        view.findViewById<TextView>(R.id.message).text = text
        val field = view.findViewById<EditText>(R.id.reply)
        view.findViewById<TextView>(R.id.yes).apply {
            setText(yes)
            setOnClickListener { voice?.hush(); removeCard(); answer(field.text.toString()) }
        }
        view.findViewById<TextView>(R.id.no).apply {
            if (no == null) visibility = View.GONE else setText(no)
            setOnClickListener { voice?.hush(); removeCard(); answer(null) }
        }
        if (reply) {
            field.visibility = View.VISIBLE
            voice?.takeIf { it.canListen }?.let { offerMicrophone(view.findViewById(R.id.speak), field, it) }
            // Take keyboard focus only while the reply box is in use, so the user can still type a
            // PIN or password into the app underneath.
            fun focusable(on: Boolean) {
                val flags = if (on) lp.flags and LayoutParams.FLAG_NOT_FOCUSABLE.inv() else lp.flags or LayoutParams.FLAG_NOT_FOCUSABLE
                if (flags != lp.flags && view.isAttachedToWindow) { lp.flags = flags; windows.updateViewLayout(view, lp) }
            }
            field.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) focusable(true); false }
            // The first tap lands before the window can take focus, so ask for the keyboard once it has.
            view.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
                if (focused) {
                    field.requestFocus()
                    service.getSystemService(InputMethodManager::class.java).showSoftInput(field, 0)
                }
            }
            view.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) focusable(false); false }
        }
        windows.addView(view, lp)
        card = view
        view.post { if (card === view) avoidKeyboard() }
    }

    /** Lets the user speak a reply. It goes in the box for them to check, not straight to the agent. */
    private fun offerMicrophone(button: TextView, field: EditText, voice: Voice) {
        button.visibility = View.VISIBLE
        button.setOnClickListener {
            if (voice.listening) { voice.stopListening(); return@setOnClickListener }
            button.setText(R.string.listening)
            voice.listen(onRecorded = { button.setText(R.string.understanding) }) { heard ->
                button.setText(R.string.speak)
                heard.onSuccess { if (it.text.isNotEmpty()) field.setText(it.text) else field.setHint(R.string.nothing_heard) }
                    .onFailure { field.hint = it.message }
            }
        }
    }

    /**
     * Keeps the card just above the keyboard. Call on the main thread when windows change.
     *
     * Android may or may not lift the card itself, depending on version and on who has focus, so this
     * measures where the card ended up and corrects it, checking again after each move.
     */
    fun avoidKeyboard(tries: Int = 5) {
        val view = card ?: return
        if (tries == 0 || !view.isLaidOut) return
        val lp = view.layoutParams as LayoutParams
        val keyboard = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val y = if (keyboard == null) 0 else {
            val top = Rect().also(keyboard::getBoundsInScreen).top
            val at = IntArray(2).also(view::getLocationOnScreen)
            (lp.y + at[1] + view.height - top).coerceAtLeast(0)
        }
        if (y == lp.y) return
        lp.y = y
        windows.updateViewLayout(view, lp)
        view.postDelayed({ if (card === view) avoidKeyboard(tries - 1) }, 120)
    }

    /** Keeps the overlay out of a screenshot. */
    fun <T> whileInvisible(block: () -> T): T {
        val hidden = CountDownLatch(1)
        main.post {
            val v = pill
            if (v == null) hidden.countDown() else {
                v.alpha = 0f
                // Two frames: one to draw it transparent, one for that to reach the display.
                v.postOnAnimation { v.postOnAnimation { hidden.countDown() } }
            }
        }
        hidden.await(500, TimeUnit.MILLISECONDS)
        return try { block() } finally { main.post { pill?.alpha = 1f } }
    }

    /** Lets the agent's own touches pass through, so it can't press Stop. */
    fun <T> whileUntouchable(block: () -> T): T {
        onMain { touchable(false) }
        Thread.sleep(50)
        return try { block() } finally { main.post { touchable(true) } }
    }

    private fun touchable(on: Boolean) {
        val v = pill ?: return
        val lp = v.layoutParams as LayoutParams
        lp.flags = if (on) lp.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv() else lp.flags or LayoutParams.FLAG_NOT_TOUCHABLE
        windows.updateViewLayout(v, lp)
    }

    private fun removePill() { pill?.let(windows::removeView); pill = null }
    private fun removeCard() { voice?.stopListening(); card?.let(windows::removeView); card = null }

    private fun onMain(block: () -> Unit) {
        val done = CountDownLatch(1)
        main.post { block(); done.countDown() }
        done.await(1, TimeUnit.SECONDS)
    }

    private fun params(gravity: Int, width: Int) = LayoutParams(
        width, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
            LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or LayoutParams.FLAG_KEEP_SCREEN_ON,
        PixelFormat.TRANSLUCENT,
    ).apply { this.gravity = gravity }
}
