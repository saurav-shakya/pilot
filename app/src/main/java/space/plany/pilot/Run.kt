package space.plany.pilot

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import space.plany.pilot.core.Agent
import space.plany.pilot.core.LlmError
import space.plany.pilot.core.Stopped
import space.plany.pilot.device.AgentService
import space.plany.pilot.device.Voice
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.concurrent.thread

/** The one task that can be running, and its log. */
object Run {
    private val main = Handler(Looper.getMainLooper())
    private var agent: Agent? = null
    private var worker: Thread? = null
    private val lines = ArrayDeque<String>()
    /** Called on the main thread when anything here changes. */
    var listener: (() -> Unit)? = null

    val active @Synchronized get() = agent != null
    val history: List<String> @Synchronized get() = lines.toList()

    /** [language] is the one the goal was spoken in, such as "hi-IN"; replies are then read out in it. */
    @Synchronized
    fun start(goal: String, service: AgentService, config: Config, language: String? = null) {
        if (agent != null) return
        lines.clear()
        val llm = config.llm()
        val today = LocalDate.now().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))
        val sarvam = config.sarvam()
        service.overlay.use(sarvam?.let { Voice(service, it, language) })
        val a = Agent(service, service.overlay, llm, config.vision, today, judge = sarvam, language = language)
        agent = a
        worker = thread(name = "agent") {
            val began = SystemClock.elapsedRealtime()
            var title = "Couldn't finish"
            var text: String? = null
            var english = true
            try {
                service.press("home")
                service.settle()
                val outcome = a.run(goal)
                if (outcome.success) title = "Done"
                text = outcome.summary
                english = false
            } catch (e: Stopped) {
                // The user pressed Stop; nothing to report.
            } catch (e: InterruptedException) {
                // Same.
            } catch (e: LlmError) {
                text = e.message
            } catch (e: Exception) {
                Log.e("Pilot", "Run failed", e)
                text = "Something went wrong: ${e.message ?: e.javaClass.simpleName}"
            }
            synchronized(this) { agent = null; worker = null }
            val seconds = (SystemClock.elapsedRealtime() - began) / 1000
            log("${text?.let { "$title: $it" } ?: "Stopped"} (${seconds}s, ${llm.tokensIn} tokens in, ${llm.tokensOut} out)")
            if (text == null) service.overlay.hide() else service.overlay.result(title, text, english)
        }
        changed()
    }

    @Synchronized
    fun stop() {
        agent?.stop()
        worker?.interrupt()
    }

    fun log(line: String) {
        synchronized(this) {
            if (lines.lastOrNull() != line) lines += line
            while (lines.size > 200) lines.removeFirst()
        }
        Log.i("Pilot", line)
        changed()
    }

    fun changed() { main.post { listener?.invoke() } }
}
