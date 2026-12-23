package space.plany.pilot.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Checks the exact requests put on the wire, against a local server. */
class LlmTest {
    private val requests = mutableListOf<JSONObject>()
    private val headers = mutableListOf<Map<String, String>>()
    private val replies = ArrayDeque<Pair<Int, String>>()
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching { server.accept().use(::serve) }
        }
    }

    private fun serve(socket: Socket) {
        val input = socket.getInputStream()
        fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) append(c.toChar()) } }
        line()
        val h = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(":").lowercase() to it.substringAfter(": ") }
        val body = String(input.readNBytes(h.getValue("content-length").toInt()))
        headers += h
        requests += JSONObject(body)
        val (code, reply) = replies.removeFirstOrNull() ?: run { Thread.sleep(5000); return }
        socket.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${reply.toByteArray().size}\r\nConnection: close\r\n\r\n$reply".toByteArray())
    }

    private val url = "http://127.0.0.1:${server.localPort}"
    private val http = Http(sleep = {})

    @After fun close() = server.close()

    @Test fun `claude conversation`() {
        replies += 200 to """{"stop_reason":"tool_use","usage":{"input_tokens":5,"cache_read_input_tokens":10,"output_tokens":3},
            "content":[{"type":"thinking","thinking":"","signature":"sig"},{"type":"tool_use","id":"t1","name":"press","input":{"key":"back"}}]}"""
        replies += 200 to """{"stop_reason":"end_turn","content":[{"type":"text","text":"bye"}]}"""
        val llm = ClaudeLlm(http, url, "k", "claude-opus-5-6", "low")
        val r = llm.send(emptyList(), "Goal", byteArrayOf(1))
        assertEquals("back", r.calls.single().args.getString("key"))
        assertTrue(r.complete)
        llm.send(listOf(ToolResult("t1", "Done")), "screen", byteArrayOf(2))

        val (first, second) = requests
        assertEquals("k", headers[0]["x-api-key"])
        assertEquals("server-side-fallback-2026-07-01", headers[0]["anthropic-beta"])
        assertEquals("low", first.getJSONObject("output_config").getString("effort"))
        assertFalse(first.has("tool_choice")); assertFalse(first.has("thinking"))
        val m = second.getJSONArray("messages")
        assertEquals(3, m.length())
        // History is append-only: turn one is unchanged and the thinking block goes back as received.
        assertTrue(m.getJSONObject(0).similar(first.getJSONArray("messages").getJSONObject(0)))
        assertEquals("sig", m.getJSONObject(1).getJSONArray("content").getJSONObject(0).getString("signature"))
        assertEquals("tool_result", m.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("type"))
        assertEquals(15, llm.tokensIn)
    }

    @Test fun `older claude models get no newer parameters`() {
        replies += 200 to """{"stop_reason":"end_turn","content":[]}"""
        ClaudeLlm(http, url, "k", "claude-haiku-4-5", "low").send(emptyList(), "Goal", null)
        assertFalse(requests[0].has("output_config")); assertFalse(requests[0].has("fallbacks"))
    }

    @Test fun `chat completions conversation keeps the goal and only the latest later screenshot`() {
        fun tool(id: String) = 200 to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
            "tool_calls":[{"id":"$id","type":"function","extra_content":{"google":{"thought_signature":"s"}},
            "function":{"name":"wait","arguments":"{\"seconds\":1}"}}]}}]}"""
        replies += listOf(tool("a"), tool("b"), tool("c"))
        val llm = ChatCompletionsLlm(http, url, "k", "m")
        llm.send(emptyList(), "Goal", byteArrayOf(1))
        llm.send(listOf(ToolResult("a", "Done")), "s1", byteArrayOf(2))
        val r = llm.send(listOf(ToolResult("b", "bad", true)), "s2", byteArrayOf(3))
        assertEquals(1, r.calls.single().args.getInt("seconds"))
        assertEquals("", r.text)

        val m = requests[2].getJSONArray("messages")
        val roles = (0 until m.length()).map { m.getJSONObject(it).getString("role") }
        assertEquals(listOf("system", "user", "assistant", "tool", "user", "assistant", "tool", "user"), roles)
        assertTrue(m.getJSONObject(1).toString().contains("Goal"))
        assertTrue(m.getJSONObject(2).toString().contains("thought_signature"))
        assertFalse(m.getJSONObject(4).toString().contains("image_url"))
        assertTrue(m.getJSONObject(7).toString().contains("image_url"))
        assertEquals("Error: bad", m.getJSONObject(6).getString("content"))
    }

    @Test fun `broken arguments mark the reply incomplete`() {
        replies += 200 to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant",
            "tool_calls":[{"id":"a","function":{"name":"tap","arguments":"{\"element\":"}}]}}]}"""
        assertFalse(ChatCompletionsLlm(http, url, "k", "m").send(emptyList(), "Goal", null).complete)
    }

    @Test fun `retries overload but not a bad key`() {
        replies += 529 to """{"error":{"message":"busy"}}"""
        replies += 200 to """{"stop_reason":"end_turn","content":[]}"""
        ClaudeLlm(http, url, "k", "claude-opus-5-6", "low").send(emptyList(), "Goal", null)
        assertEquals(2, requests.size)
        replies += 401 to """{"error":{"message":"invalid x-api-key"}}"""
        val e = assertThrows(LlmError::class.java) { ClaudeLlm(http, url, "k", "claude-opus-5-6", "low").send(emptyList(), "g", null) }
        assertTrue(e.message!!.contains("invalid x-api-key"))
        assertEquals(3, requests.size)
    }

    @Test(timeout = 4000) fun `cancel interrupts a request in flight`() {
        val llm = ClaudeLlm(http, url, "k", "claude-opus-5-6", "low")
        thread { Thread.sleep(500); llm.cancel() }
        assertThrows(Stopped::class.java) { llm.send(emptyList(), "Goal", null) }
    }
}
