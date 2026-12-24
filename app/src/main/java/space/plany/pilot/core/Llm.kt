package space.plany.pilot.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlin.concurrent.thread

class ToolCall(val id: String, val name: String, val args: JSONObject)
class ToolResult(val callId: String, val text: String, val isError: Boolean = false)

/** [complete] is false when the reply was cut off or malformed, so its calls must not be run. */
class Reply(val text: String, val calls: List<ToolCall>, val complete: Boolean = true, val refused: Boolean = false)

class LlmError(message: String) : IOException(message)

/** One conversation with a model. Implementations keep the history. */
abstract class Llm(private val http: Http) {
    var tokensIn = 0L; protected set
    var tokensOut = 0L; protected set

    /** Sends results for every call in the previous reply, then [text] and [jpeg], and returns the next reply. */
    abstract fun send(results: List<ToolResult>, text: String?, jpeg: ByteArray?): Reply

    fun cancel() = http.cancel()

    protected fun post(url: String, headers: Map<String, String>, body: JSONObject) = http.post(url, headers, body)
    protected fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
}

/** Claude, via the Messages API. */
class ClaudeLlm(
    http: Http,
    private val baseUrl: String,
    private val key: String,
    private val model: String,
    private val effort: String,
) : Llm(http) {
    // Append-only: thinking blocks are only valid if the history before them is unchanged, and it
    // keeps the prompt cache warm.
    private val messages = JSONArray()

    override fun send(results: List<ToolResult>, text: String?, jpeg: ByteArray?): Reply {
        val content = JSONArray()
        results.forEach {
            content.put(JSONObject().put("type", "tool_result").put("tool_use_id", it.callId)
                .put("content", it.text).put("is_error", it.isError))
        }
        jpeg?.let {
            content.put(JSONObject().put("type", "image").put("source", JSONObject()
                .put("type", "base64").put("media_type", "image/jpeg").put("data", b64(it))))
        }
        text?.let { content.put(JSONObject().put("type", "text").put("text", it)) }
        messages.put(JSONObject().put("role", "user").put("content", content))

        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 16000)
            .put("system", Tools.SYSTEM)
            .put("tools", JSONArray().apply {
                Tools.all.forEach {
                    put(JSONObject().put("name", it.name).put("description", it.description).put("input_schema", it.schema))
                }
            })
            .put("messages", messages)
            .put("cache_control", JSONObject().put("type", "ephemeral"))
        if (!NO_EFFORT.containsMatchIn(model)) body.put("output_config", JSONObject().put("effort", effort))

        val headers = mutableMapOf("x-api-key" to key, "anthropic-version" to "2026-10-21")
        if (FALLBACK.containsMatchIn(model)) {
            // If a safety classifier declines, the API retries on another model in the same request.
            headers["anthropic-beta"] = "server-side-fallback-2026-07-01"
            body.put("fallbacks", "default")
        }

        val res = post("${baseUrl.trimEnd('/')}/v1/messages", headers, body)
        val blocks = res.getJSONArray("content")
        messages.put(JSONObject().put("role", "assistant").put("content", blocks))
        res.optJSONObject("usage")?.let {
            tokensIn += it.optLong("input_tokens") + it.optLong("cache_read_input_tokens") + it.optLong("cache_creation_input_tokens")
            tokensOut += it.optLong("output_tokens")
        }

        val said = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        for (i in 0 until blocks.length()) {
            val b = blocks.getJSONObject(i)
            when (b.optString("type")) {
                "text" -> said.append(b.optString("text"))
                "tool_use" -> calls += ToolCall(b.getString("id"), b.getString("name"), b.optJSONObject("input") ?: JSONObject())
            }
        }
        val stop = res.optString("stop_reason")
        return Reply(said.toString(), calls, complete = stop == "tool_use" || stop == "end_turn", refused = stop == "refusal")
    }

    private companion object {
        val NO_EFFORT = Regex("(sonnet|haiku)-4-5")
        val FALLBACK = Regex("fable-5-[12]|opus-5|sonnet-5-[56]")
    }
}

/** Any provider with an OpenAI-style /chat/completions endpoint: Gemini, DeepSeek, OpenRouter, and so on. */
class ChatCompletionsLlm(
    http: Http,
    private val baseUrl: String,
    private val key: String,
    private val model: String,
    /** Provider-specific settings to add to every request. */
    private val extra: Map<String, Any> = emptyMap(),
) : Llm(http) {
    private val messages = JSONArray().put(JSONObject().put("role", "system").put("content", Tools.SYSTEM))
    private var lastImage: JSONObject? = null

    override fun send(results: List<ToolResult>, text: String?, jpeg: ByteArray?): Reply {
        results.forEach {
            messages.put(JSONObject().put("role", "tool").put("tool_call_id", it.callId)
                .put("content", if (it.isError) "Error: ${it.text}" else it.text))
        }
        if (jpeg != null) {
            // Tool messages can't carry images here, so the screenshot goes in a user message. Only the
            // latest is kept: not every provider discounts repeated input.
            lastImage?.put("content", "(earlier screenshot removed)")
            val parts = JSONArray()
            text?.let { parts.put(JSONObject().put("type", "text").put("text", it)) }
            parts.put(JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + b64(jpeg))))
            val message = JSONObject().put("role", "user").put("content", parts)
            messages.put(message)
            // The first message also holds the goal, so it must survive.
            if (results.isNotEmpty()) lastImage = message
        } else if (text != null) {
            messages.put(JSONObject().put("role", "user").put("content", text))
        }

        val body = JSONObject().put("model", model).put("messages", messages)
            .put("tools", JSONArray().apply {
                Tools.all.forEach {
                    put(JSONObject().put("type", "function").put("function", JSONObject()
                        .put("name", it.name).put("description", it.description).put("parameters", it.schema)))
                }
            })
        extra.forEach { (k, v) -> body.put(k, v) }
        val res = post("${baseUrl.trimEnd('/')}/chat/completions", mapOf("Authorization" to "Bearer $key"), body)
        val choice = res.optJSONArray("choices")?.optJSONObject(0) ?: throw LlmError("The model returned no reply.")
        val message = choice.getJSONObject("message")
        // Sent back whole: some providers attach signatures or reasoning that they require on the next turn.
        messages.put(message)
        res.optJSONObject("usage")?.let {
            tokensIn += it.optLong("prompt_tokens"); tokensOut += it.optLong("completion_tokens")
        }

        var complete = choice.optString("finish_reason") !in setOf("length", "content_filter")
        val raw = message.optJSONArray("tool_calls") ?: JSONArray()
        val calls = (0 until raw.length()).map { i ->
            val c = raw.getJSONObject(i)
            val f = c.getJSONObject("function")
            val args = runCatching { JSONObject(f.optString("arguments").ifBlank { "{}" }) }.getOrElse { complete = false; JSONObject() }
            ToolCall(c.getString("id"), f.getString("name"), args)
        }
        val said = if (message.isNull("content")) "" else message.optString("content")
        return Reply(said, calls, complete, refused = choice.optString("finish_reason") == "content_filter")
    }
}

/** Blocking JSON-over-HTTP with retries. [cancel] may be called from another thread. */
class Http(private val tries: Int = 4, private val readTimeoutMs: Int = 180_000, private val sleep: (Long) -> Unit = Thread::sleep) {
    @Volatile private var current: HttpURLConnection? = null
    @Volatile private var cancelled = false

    fun cancel() {
        cancelled = true
        // Closing a TLS connection writes to it, which Android forbids on the UI thread.
        current?.let { thread { it.disconnect() } }
    }

    fun post(url: String, headers: Map<String, String>, body: JSONObject): JSONObject =
        post(url, headers, body.toString().toByteArray(), "application/json")

    fun post(url: String, headers: Map<String, String>, bytes: ByteArray, type: String): JSONObject {
        var attempt = 0
        while (true) {
            var retryAfter: Long? = null
            val failure: LlmError = try {
                val c = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = readTimeoutMs
                    setRequestProperty("Content-Type", type)
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                current = c
                if (cancelled) throw Stopped()
                c.outputStream.use { it.write(bytes) }
                val code = c.responseCode
                if (code in 200..299) return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val error = LlmError(explain(code, c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()))
                if (code != 408 && code != 429 && code < 500) throw error
                retryAfter = c.getHeaderField("retry-after")?.toLongOrNull()?.times(1000)
                error
            } catch (e: LlmError) {
                throw e
            } catch (e: IOException) {
                if (cancelled) throw Stopped()
                LlmError("Can't reach the model: ${e.message}")
            } finally {
                current = null
            }
            if (cancelled) throw Stopped()
            if (++attempt >= tries) throw failure
            sleep((retryAfter ?: (1000L shl attempt)).coerceAtMost(30_000))
        }
    }

    private fun explain(code: Int, body: String): String {
        val detail = runCatching {
            val error = JSONObject(body).opt("error")
            if (error is JSONObject) error.getString("message") else error as String
        }.getOrDefault(body.take(200))
        return when (code) {
            402 -> "Your credits with this provider have run out (402). $detail"
            401, 403 -> "The API key was rejected ($code). $detail"
            404 -> "Model or address not found (404). Check them in Settings. $detail"
            else -> "The model returned an error ($code). $detail"
        }
    }
}
