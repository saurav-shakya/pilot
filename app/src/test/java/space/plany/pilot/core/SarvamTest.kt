package space.plany.pilot.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.math.sin

/** Checks requests against a local server, and the end-of-speech detector against made-up audio. */
class SarvamTest {
    private class Request(val path: String, val headers: Map<String, String>, val body: ByteArray) { val json get() = JSONObject(String(body)) }
    private val requests = mutableListOf<Request>()
    private val replies = ArrayDeque<Pair<Int, String>>()
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) append(c.toChar()) } }
                    val path = line().split(" ")[1]
                    val h = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(":").lowercase() to it.substringAfter(": ") }
                    requests += Request(path, h, input.readNBytes(h.getValue("content-length").toInt()))
                    val (code, reply) = replies.removeFirst()
                    val bytes = reply.toByteArray()
                    socket.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes)
                }
            }
        }
    }

    private val sarvam = Sarvam(Http(tries = 1, sleep = {}), "http://127.0.0.1:${server.localPort}/v1", "k")
    @After fun close() = server.close()

    @Test fun `sends a recording and reads back text and language`() {
        replies += 200 to """{"transcript":" YouTube खोलो ","language_code":"hi-IN"}"""
        replies += 200 to """{"transcript":"","language_code":null}"""
        val heard = sarvam.transcribe(byteArrayOf(1, 2, 3))
        assertEquals("YouTube खोलो", heard.text)
        assertEquals("hi-IN", heard.language)
        assertNull(sarvam.transcribe(byteArrayOf()).language)
        val r = requests[0]
        assertEquals("/speech-to-text", r.path)
        assertEquals("k", r.headers["api-subscription-key"])
        val boundary = r.headers.getValue("content-type").substringAfter("boundary=")
        val body = String(r.body, Charsets.ISO_8859_1)
        assertTrue(body.contains("name=\"model\"\r\n\r\nsaaras:v4\r\n--$boundary\r\n"))
        assertTrue(body.contains("filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n\u0001\u0002\u0003\r\n--$boundary--\r\n"))
    }

    @Test fun `speaks and translates`() {
        replies += 200 to """{"audios":["${Base64.getEncoder().encodeToString(byteArrayOf(7, 8))}"]}"""
        replies += 200 to """{"translated_text":"हाँ"}"""
        assertArrayEquals(byteArrayOf(7, 8), sarvam.speak("हो गया", "hi-IN"))
        assertEquals("हाँ", sarvam.translate("Yes", "hi-IN"))
        assertEquals("हो गया", requests[0].json.getString("text"))
        assertEquals("bulbul:v4-flash", requests[0].json.getString("model"))
        assertEquals("/translate", requests[1].path)
    }

    @Test fun `judges a label by its probability`() {
        replies += 200 to """{"answers":{"risky":{"type":"noul","noul":0.93}}}"""
        replies += 200 to """{"answers":{"risky":{"type":"noul","noul":0.38}}}"""
        assertTrue(sarvam.isRisky("भुगतान करें"))
        assertFalse(sarvam.isRisky("कार्ट में जोड़ें"))
        assertEquals("/v2/systemone", requests[0].path)
        assertEquals("भुगतान करें", requests[0].json.getJSONObject("state").getString("button"))
    }

    @Test fun `running out of credits is explained`() {
        replies += 402 to """{"error":{"message":"No credits"}}"""
        val e = assertThrows(LlmError::class.java) { sarvam.isRisky("भेजें") }
        assertTrue(e.message!!, e.message!!.contains("credits"))
    }

    private fun sound(level: Int, ms: Int) = ShortArray(16 * ms) { (sin(it * 0.3) * level).toInt().toShort() }
    /** Milliseconds of audio taken before it decides the speaker is done, or null. */
    private fun EndOfSpeech.feed(vararg parts: ShortArray): Int? {
        val all = parts.fold(ShortArray(0)) { a, b -> a + b }
        for (i in 0 until all.size / 800) if (add(all.copyOfRange(i * 800, i * 800 + 800), 800)) return (i + 1) * 50
        return null
    }

    @Test fun `waits for speech, allows short pauses, stops after a long one`() {
        val quiet = 40
        assertNull(EndOfSpeech(16_000).feed(sound(quiet, 5000)))
        assertEquals(1000 + 800 + 600 + 800 + 1400,
            EndOfSpeech(16_000).feed(sound(quiet, 1000), sound(5000, 800), sound(quiet, 600), sound(5000, 800), sound(quiet, 3000)))
        // A noisy room: the background is loud, but speech is louder.
        assertEquals(500 + 1000 + 1400, EndOfSpeech(16_000).feed(sound(900, 500), sound(9000, 1000), sound(900, 3000)))
        // A click isn't speech.
        assertNull(EndOfSpeech(16_000).feed(sound(quiet, 500), sound(9000, 50), sound(quiet, 3000)))
    }

    @Test fun `writes a valid wav header`() {
        val w = wav(shortArrayOf(1, -2, 3), 2, 16_000)
        assertEquals(48, w.size)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals("data", String(w, 36, 4))
        assertEquals(4, w[40].toInt()); assertEquals(1, w[44].toInt()); assertEquals(-2, w[46].toInt())
    }
}
