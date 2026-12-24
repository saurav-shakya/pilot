package space.plany.pilot.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

class Outcome(val success: Boolean, val summary: String)

/** The loop: look at the screen, let the model choose actions, carry them out, look again. */
class Agent(
    private val phone: Phone,
    private val user: User,
    private val llm: Llm,
    private val vision: Boolean,
    private val today: String,
    private val maxSteps: Int = 60,
    private val judge: Judge? = null,
    /** The language the goal was spoken in, such as "hi-IN", if known. */
    private val language: String? = null,
) {
    @Volatile private var stopped = false
    private lateinit var screen: Screen

    fun stop() {
        stopped = true
        llm.cancel()
    }

    fun run(goal: String): Outcome {
        user.status("Looking at the screen")
        // Its contents are left out: shown the icons, models hunt through them instead of using open_app.
        screen = phone.observe(false)
        var reply = think(emptyList(), "Goal: $goal\nToday: $today\n${replyIn()}\nThe phone is on its home screen. Open the app you need.", null)
        var nudged = false

        repeat(maxSteps) {
            if (reply.refused) return Outcome(false, "The model declined this request.")
            if (!reply.complete) {
                val results = reply.calls.map { ToolResult(it.id, "Not run: your reply was cut off. Try again.", true) }
                reply = think(results, if (results.isEmpty()) "Your reply was cut off. Try again." else null, null)
                return@repeat
            }
            if (reply.calls.isEmpty()) {
                if (nudged) return Outcome(false, reply.text.ifBlank { "The model stopped without finishing." })
                nudged = true
                reply = think(emptyList(), "Continue with a tool call, or call finish if you are done.", null)
                return@repeat
            }
            nudged = false

            reply.calls.singleOrNull { it.name == "finish" }?.takeIf { reply.calls.size == 1 }?.let { call ->
                if (call.args.has("success") && call.args.has("summary")) {
                    return Outcome(call.args.optBoolean("success"), call.args.optString("summary"))
                }
            }

            val before = screen.describe()
            val results = perform(reply.calls)
            user.status("Looking at the screen")
            phone.settle()
            checkStopped()
            screen = phone.observe(vision)
            val after = screen.describe()
            val text = if (after == before) "The screen's text did not change.\n$after" else after
            reply = think(results, text, screen.jpeg)
        }
        return Outcome(false, "Stopped after $maxSteps steps without finishing.")
    }

    private fun replyIn(): String {
        val name = Locale.forLanguageTag(language ?: return "").getDisplayLanguage(Locale.ENGLISH)
        return "The user speaks $name. Write every ask_user question and the finish summary in $name, in its own script.\n"
    }

    private fun think(results: List<ToolResult>, text: String?, jpeg: ByteArray?): Reply {
        checkStopped()
        user.status("Thinking")
        return llm.send(results, text, jpeg).also { checkStopped() }
    }

    /** Runs calls in order. Once one fails the rest are skipped, because they assumed it worked. */
    private fun perform(calls: List<ToolCall>): List<ToolResult> {
        var failed = false
        return calls.mapIndexed { i, call ->
            checkStopped()
            if (failed) return@mapIndexed ToolResult(call.id, "Skipped because an earlier action failed.", true)
            try {
                if (i > 0) phone.settle()
                ToolResult(call.id, act(call))
            } catch (e: ActionError) {
                failed = true
                ToolResult(call.id, e.message.orEmpty(), true)
            } catch (e: JSONException) {
                failed = true
                ToolResult(call.id, "Invalid arguments: ${e.message}", true)
            }
        }
    }

    private fun act(call: ToolCall): String {
        val a = call.args
        when (call.name) {
            "open_app" -> a.getString("name").let { user.acting("Opening $it"); phone.openApp(it) }
            "tap", "long_press" -> {
                val e = element(a)
                val purpose = a.optString("purpose")
                user.acting(purpose.ifBlank { "Tapping ${e.name}" })
                gate(e, purpose)
                if (call.name == "tap") phone.tap(e) else phone.longPress(e)
            }
            "tap_xy" -> {
                val (x, y) = point(a, "x", "y")
                val purpose = a.getString("purpose")
                user.acting(purpose)
                gate(screen.at(x, y), purpose)
                phone.tapAt(x, y)
            }
            "swipe" -> {
                val (x1, y1) = point(a, "x1", "y1")
                val (x2, y2) = point(a, "x2", "y2")
                val purpose = a.getString("purpose")
                user.acting(purpose)
                gate(screen.at(x1, y1), purpose) // "Slide to pay"
                phone.swipe(x1, y1, x2, y2)
            }
            "type_text" -> {
                val e = element(a)
                val text = a.getString("text")
                if (e.isPassword) throw ActionError("That is a password or PIN field. Use ask_user to have the user fill it in.")
                user.acting("Typing “${text.take(40)}”")
                val submit = a.optBoolean("submit")
                if (submit && e.role != "field") throw ActionError("[${e.id}] “${e.name}” is not a text field.")
                if (submit && RiskGate.isRiskySubmit(e)) confirm("Should I enter “$text” and submit it in ${screen.app}?")
                phone.type(e, text, submit)
            }
            "scroll" -> {
                user.acting("Scrolling")
                val direction = a.getString("direction")
                val area = if (a.has("element")) element(a).box else
                    screen.elements.filter { "scrollable" in it.flags }.maxByOrNull { it.box.width.toLong() * it.box.height }?.box
                        ?: Box(0, 0, screen.width, screen.height)
                scroll(area, direction)
            }
            "press" -> a.getString("key").let { user.acting("Pressing $it"); phone.press(it) }
            "wait" -> { user.status("Waiting"); phone.pause(a.getInt("seconds").coerceIn(1, 10)) }
            "ask_user" -> {
                // With a password or PIN field showing, take no reply: the user might give the secret to us, and so to the model.
                val secret = screen.elements.any { it.isPassword }
                val answer = user.ask(a.getString("question"), canReply = !secret) ?: throw ActionError("The user dismissed the question.")
                return "The user answered: ${answer.ifBlank { "(done)" }}"
            }
            "finish" -> throw ActionError("Call finish on its own with success and summary, after checking the latest screen.")
            else -> throw ActionError("There is no tool called ${call.name}.")
        }
        return "Done"
    }

    private fun scroll(area: Box, direction: String) {
        // Stay clear of the edges, where Android reads a swipe as back or home.
        val near = 0.25; val far = 0.75
        fun x(f: Double) = area.left + (area.width * f).toInt()
        fun y(f: Double) = area.top + (area.height * f).toInt()
        when (direction) {
            "down" -> phone.swipe(x(.5), y(far), x(.5), y(near))
            "up" -> phone.swipe(x(.5), y(near), x(.5), y(far))
            "right" -> phone.swipe(x(far), y(.5), x(near), y(.5))
            "left" -> phone.swipe(x(near), y(.5), x(far), y(.5))
            else -> throw ActionError("Unknown direction $direction.")
        }
    }

    private fun gate(target: Element?, purpose: String) {
        if (!RiskGate.isRisky(target, purpose) && !judgedRisky(target?.label.orEmpty())) return
        val what = target?.label?.ifBlank { null } ?: purpose.ifBlank { target?.name.orEmpty() }
        confirm("Should I press “${what.take(120)}” in ${screen.app}?")
    }

    private fun judgedRisky(label: String): Boolean {
        if (judge == null || !RiskGate.needsJudge(label)) return false
        // If the check can't be made, ask the user instead of assuming it is safe.
        val risky = try { judge.isRisky(label) } catch (e: IOException) { true } catch (e: JSONException) { true }
        checkStopped()
        return risky
    }

    private fun confirm(question: String) {
        val ok = user.confirm(question)
        checkStopped()
        if (!ok) throw ActionError("The user said no to this. Don't try to reach the same result another way.")
    }

    private fun element(a: JSONObject): Element {
        val id = a.getInt("element")
        return screen.byId(id) ?: throw ActionError("There is no element [$id] on the latest screen.")
    }

    private fun point(a: JSONObject, kx: String, ky: String): Pair<Int, Int> {
        val x = a.getInt(kx); val y = a.getInt(ky)
        if (x !in 0 until screen.width || y !in 0 until screen.height) {
            throw ActionError("($x, $y) is outside the ${screen.width}x${screen.height} screen.")
        }
        return x to y
    }

    private fun checkStopped() {
        if (stopped) throw Stopped()
    }
}
