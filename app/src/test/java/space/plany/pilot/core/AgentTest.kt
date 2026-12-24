package space.plany.pilot.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class AgentTest {
    private fun el(id: Int, label: String, vararg flags: String, res: String = "", role: String = "button") =
        Element(id, role, label, res, Box(0, id * 100, 200, id * 100 + 80), flags.toSet())

    private val elements = listOf(
        el(1, "Search products", role = "field"), el(2, "Add rice"), el(3, "Place order"),
        el(4, "Card PIN", "password", role = "field"), el(5, "Message", role = "field"), el(6, "", res = "send_button"),
    )

    private inner class FakePhone : Phone {
        val log = mutableListOf<String>()
        override fun observe(withImage: Boolean) = Screen("Shop", 540, 1170, elements)
        override fun settle() = Unit
        override fun tap(e: Element) { log += "tap ${e.id}" }
        override fun longPress(e: Element) { log += "hold ${e.id}" }
        override fun tapAt(x: Int, y: Int) { log += "tapAt $x,$y" }
        override fun type(e: Element, text: String, submit: Boolean) { log += "type ${e.id} $text $submit" }
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int) { log += "swipe $x1,$y1 $x2,$y2" }
        override fun press(key: String) { log += "press $key" }
        override fun openApp(name: String) { if (name == "Nope") throw ActionError("not installed"); log += "open $name" }
        override fun pause(seconds: Int) = Unit
    }

    private class FakeUser(val allow: Boolean = true, val answer: String? = "ok") : User {
        val asked = mutableListOf<String>()
        val replies = mutableListOf<Boolean>()
        override fun status(text: String) = Unit
        override fun confirm(action: String): Boolean { asked += action; return allow }
        override fun ask(question: String, canReply: Boolean): String? { asked += question; replies += canReply; return answer }
    }

    /** Replays scripted replies and records what it was sent. */
    private class Script(vararg val replies: Reply) : Llm(Http()) {
        val sent = mutableListOf<List<ToolResult>>()
        var first: String? = null
        override fun send(results: List<ToolResult>, text: String?, jpeg: ByteArray?): Reply {
            sent += results
            if (first == null) first = text
            return replies[sent.size - 1]
        }
    }

    private var n = 0
    private fun call(name: String, vararg args: Pair<String, Any>) =
        ToolCall("c${n++}", name, JSONObject().apply { args.forEach { put(it.first, it.second) } })
    private fun reply(vararg calls: ToolCall) = Reply("", calls.toList())
    private val finish get() = reply(call("finish", "success" to true, "summary" to "ok"))

    private fun run(phone: FakePhone, user: FakeUser, llm: Llm, steps: Int = 10) =
        Agent(phone, user, llm, false, "today", steps).run("goal")

    @Test fun `runs a batch in order and finishes`() {
        val phone = FakePhone(); val user = FakeUser()
        val out = run(phone, user, Script(
            reply(call("type_text", "element" to 1, "text" to "rice", "submit" to true), call("tap", "element" to 2, "purpose" to "Add")),
            finish))
        assertTrue(out.success)
        assertEquals(listOf("type 1 rice true", "tap 2"), phone.log)
        assertTrue(user.asked.isEmpty())
    }

    @Test fun `asks before a risky tap and obeys a no`() {
        val phone = FakePhone(); val user = FakeUser(allow = false)
        val llm = Script(reply(call("tap", "element" to 3, "purpose" to "Continue")), finish)
        run(phone, user, llm)
        assertEquals(1, user.asked.size)
        assertTrue(phone.log.isEmpty())
        assertTrue(llm.sent[1].single().isError)
    }

    @Test fun `coordinates cannot be used to get round the confirmation`() {
        val phone = FakePhone(); val user = FakeUser(allow = false)
        run(phone, user, Script(
            reply(call("tap_xy", "x" to 100, "y" to 340, "purpose" to "Close banner")),
            reply(call("swipe", "x1" to 100, "y1" to 340, "x2" to 190, "y2" to 340, "purpose" to "Slide")), finish))
        assertEquals(2, user.asked.size)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun `unlabelled send icon and message submit need an ok`() {
        val phone = FakePhone(); val user = FakeUser()
        run(phone, user, Script(
            reply(call("tap", "element" to 6, "purpose" to "Next")),
            reply(call("type_text", "element" to 5, "text" to "hi", "submit" to true)), finish))
        assertEquals(2, user.asked.size)
        assertEquals(listOf("tap 6", "type 5 hi true"), phone.log)
    }

    @Test fun `never types into password fields`() {
        val phone = FakePhone()
        run(phone, FakeUser(), Script(reply(call("type_text", "element" to 4, "text" to "1234")), finish))
        assertTrue(phone.log.isEmpty())
    }

    @Test fun `a failure skips the rest of the batch but answers every call`() {
        val phone = FakePhone()
        val llm = Script(reply(call("open_app", "name" to "Nope"), call("tap", "element" to 2, "purpose" to "Add")), finish)
        run(phone, FakeUser(), llm)
        assertTrue(phone.log.isEmpty())
        assertEquals(2, llm.sent[1].size)
        assertTrue(llm.sent[1].all { it.isError })
    }

    @Test fun `bad arguments and unknown tools are reported, not thrown`() {
        val llm = Script(reply(call("tap", "purpose" to "x")), reply(call("fly")), reply(call("tap", "element" to 99, "purpose" to "x")),
            reply(call("tap_xy", "x" to 9999, "y" to 1, "purpose" to "x")), finish)
        assertTrue(run(FakePhone(), FakeUser(), llm).success)
        assertTrue(llm.sent.drop(1).all { it.single().isError })
    }

    @Test fun `submitting into something that is not a field fails without asking`() {
        val phone = FakePhone(); val user = FakeUser()
        run(phone, user, Script(reply(call("type_text", "element" to 2, "text" to "x", "submit" to true)), finish))
        assertTrue(user.asked.isEmpty() && phone.log.isEmpty())
    }

    @Test fun `calls from a cut off reply are not run`() {
        val phone = FakePhone()
        val llm = Script(Reply("", listOf(call("tap", "element" to 2, "purpose" to "x")), complete = false), finish)
        run(phone, FakeUser(), llm)
        assertTrue(phone.log.isEmpty())
        assertEquals(1, llm.sent[1].size)
    }

    @Test fun `finish must be on its own`() {
        val phone = FakePhone()
        val llm = Script(reply(call("tap", "element" to 2, "purpose" to "x"), call("finish", "success" to true, "summary" to "s")), finish)
        run(phone, FakeUser(), llm)
        assertTrue(llm.sent[1][1].isError)
    }

    @Test fun `gives up at the step limit and on refusal`() {
        val waits = Array(5) { reply(call("wait", "seconds" to 1)) }
        assertFalse(run(FakePhone(), FakeUser(), Script(*waits), steps = 3).success)
        assertFalse(run(FakePhone(), FakeUser(), Script(Reply("", emptyList(), complete = false, refused = true))).success)
    }

    @Test fun `stop ends the run before the next action`() {
        val phone = FakePhone()
        lateinit var agent: Agent
        val user = object : User {
            override fun status(text: String) = Unit
            override fun confirm(action: String): Boolean { agent.stop(); return false }
            override fun ask(question: String, canReply: Boolean): String? = null
        }
        agent = Agent(phone, user, Script(reply(call("tap", "element" to 3, "purpose" to "x")), finish), false, "today")
        assertThrows(Stopped::class.java) { agent.run("goal") }
        assertTrue(phone.log.isEmpty())
    }

    @Test fun `search boxes are recognised in Indian languages`() {
        listOf("Search products", "सामान खोजें", "தேடுக", "ಹುಡುಕಿ").forEach { assertFalse(it, RiskGate.isRiskySubmit(el(1, it, role = "field"))) }
        listOf("Message", "संदेश लिखें").forEach { assertTrue(it, RiskGate.isRiskySubmit(el(1, it, role = "field"))) }
    }

    @Test fun `risk rules`() {
        fun risky(label: String, purpose: String = "") = RiskGate.isRisky(el(1, label), purpose)
        listOf("Place order", "Pay ₹499", "Buy now", "Proceed to Pay", "Send", "Delete chat", "Allow", "Subscribe", "Log out", "CHECKOUT", "मोबाइल रिचार्ज करें")
            .forEach { assertTrue(it, risky(it)) }
        listOf("Add to cart", "Search", "Next", "Payments history settings", "Mom · please send me the photos from the trip when you get home tonight ok")
            .forEach { assertFalse(it, risky(it)) }
        assertTrue(risky("", "Send the message"))
        assertFalse(risky("Next", "Go on to pay"))
    }

    @Test fun `takes no reply while a password field is showing`() {
        val user = FakeUser(); val open = FakeUser()
        run(FakePhone(), user, Script(reply(call("ask_user", "question" to "Tell me your PIN")), finish))
        val phone = object : Phone by FakePhone() { override fun observe(withImage: Boolean) = Screen("Shop", 540, 1170, listOf(el(1, "Next"))) }
        Agent(phone, open, Script(reply(call("ask_user", "question" to "Which size?")), finish), false, "today").run("goal")
        assertEquals(listOf(false), user.replies)
        assertEquals(listOf(true), open.replies)
    }

    @Test fun `tells the model which language was spoken`() {
        val spoken = Script(finish); val typed = Script(finish)
        Agent(FakePhone(), FakeUser(), spoken, false, "today", language = "hi-IN").run("goal")
        Agent(FakePhone(), FakeUser(), typed, false, "today").run("goal")
        assertTrue(spoken.first!!.contains("The user speaks Hindi."))
        assertFalse(typed.first!!.contains("speaks"))
    }

    @Test fun `labels in other scripts are judged, and an unavailable judge means asking`() {
        fun tapsOn(label: String, judge: Judge?): Pair<List<String>, List<String>> {
            val phone = object : Phone by FakePhone() {
                val log = mutableListOf<String>()
                override fun observe(withImage: Boolean) = Screen("Shop", 540, 1170, listOf(el(1, label)))
                override fun tap(e: Element) { log += e.label }
            }
            val user = FakeUser(allow = false)
            Agent(phone, user, Script(reply(call("tap", "element" to 1, "purpose" to "Next")), finish), false, "today", judge = judge).run("goal")
            return user.asked to phone.log
        }
        val judged = mutableListOf<String>()
        val judge = Judge { judged += it; it == "भुगतान करें" }
        assertTrue(tapsOn("भुगतान करें", judge).let { (asked, log) -> asked.size == 1 && log.isEmpty() })
        assertTrue(tapsOn("खोजें", judge).let { (asked, log) -> asked.isEmpty() && log.size == 1 })
        assertTrue(tapsOn("Next", judge).first.isEmpty())
        assertEquals(listOf("भुगतान करें", "खोजें"), judged)
        assertTrue(tapsOn("खोजें") { throw LlmError("offline") }.let { (asked, log) -> asked.size == 1 && log.isEmpty() })
    }
}
