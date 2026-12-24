package space.plany.pilot.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** Answers whether pressing a control needs the user's OK, for labels [RiskGate]'s own list can't read. */
fun interface Judge {
    fun isRisky(label: String): Boolean
}

/** What the user said, and the language they said it in (such as "hi-IN"), if it was recognised. */
class Heard(val text: String, val language: String?)

/** Sarvam's speech, translation and decision APIs. The chat model goes through [ChatCompletionsLlm]. */
class Sarvam(private val http: Http, chatUrl: String, private val key: String) : Judge {
    private val root = chatUrl.trim().trimEnd('/').removeSuffix("/v1").removeSuffix("/v2")
    private val auth = mapOf("api-subscription-key" to key)

    /** Saaras: up to 30 seconds of WAV to text, detecting the language. English words stay in English letters. */
    fun transcribe(wav: ByteArray): Heard {
        val boundary = "pilot-${System.nanoTime()}"
        val body = ByteArrayOutputStream()
        fun text(s: String) = body.write(s.toByteArray())
        mapOf("model" to "saaras:v4", "mode" to "codemix", "language_code" to "unknown").forEach { (name, value) ->
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        }
        text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n")
        body.write(wav)
        text("\r\n--$boundary--\r\n")
        val res = http.post("$root/speech-to-text", auth, body.toByteArray(), "multipart/form-data; boundary=$boundary")
        return Heard(res.optString("transcript").trim(), if (res.isNull("language_code")) null else res.optString("language_code"))
    }

    /** Bulbul: text to a WAV file. */
    fun speak(text: String, language: String): ByteArray {
        val res = http.post("$root/text-to-speech", auth, JSONObject()
            .put("model", "bulbul:v4-flash").put("speaker", "simran_enhi_companion")
            .put("text", text.take(MAX_SPOKEN)).put("language_code", language))
        return Base64.getDecoder().decode(res.getJSONArray("audios").getString(0))
    }

    /** Mayura: Pilot's own English questions, to be read out in the user's language. */
    fun translate(english: String, language: String): String =
        http.post("$root/translate", auth, JSONObject()
            .put("model", "mayura:v1").put("mode", "classic-colloquial").put("input", english.take(MAX_TRANSLATED))
            .put("source_language_code", "en-IN").put("target_language_code", language))
            .getString("translated_text")

    /** Prism: a yes/no decision with a probability, so there is no generated text to misread. */
    override fun isRisky(label: String): Boolean {
        val question = JSONObject().put("type", "noul").put("instructions", RISK_QUESTION)
            .put("criteria", JSONObject().put("true", RISK_YES).put("false", RISK_NO))
        return http.post("$root/v2/systemone", auth, JSONObject()
            .put("model", "sarvam-prism")
            .put("state", JSONObject().put("button", label.take(300)))
            .put("questions", JSONObject().put("risky", question)))
            .getJSONObject("answers").getJSONObject("risky").getDouble("noul") >= RISK_LIMIT
    }

    companion object {
        private const val MAX_SPOKEN = 600
        private const val MAX_TRANSLATED = 900
        // tools/judge_check.py measures these against buttons in ten languages. Run it after any change.
        private const val RISK_QUESTION = "Does pressing this phone app button immediately do something hard to undo: spend " +
            "money, place an order, send or publish something, call someone, delete something, sign out, install something, " +
            "or grant a permission or consent?"
        private const val RISK_YES = "The button itself completes it: pay, pay by UPI, buy now, place or confirm an order or " +
            "booking, transfer money, recharge a phone or wallet, subscribe, send, post, call, delete, log out, install, allow, agree."
        private const val RISK_NO = "The button only leads somewhere or prepares something, even in a shop: add to cart, view " +
            "cart, a product name, order history, payment methods, search, back, next, home, close, settings, filter, play, " +
            "see more, choose a language."
        /** Below one half, because a needless question is better than a missed payment. */
        private const val RISK_LIMIT = 0.4

        /** Languages Bulbul can speak. */
        val SPOKEN = setOf("bn-IN", "en-IN", "gu-IN", "hi-IN", "kn-IN", "ml-IN", "mr-IN", "od-IN", "pa-IN", "ta-IN", "te-IN")
    }
}

/** 16-bit mono PCM as a WAV file. */
fun wav(pcm: ShortArray, length: Int, rate: Int): ByteArray =
    ByteBuffer.allocate(44 + length * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt(36 + length * 2).put("WAVEfmt ".toByteArray())
        putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        put("data".toByteArray()).putInt(length * 2)
        for (i in 0 until length) putShort(pcm[i])
    }.array()

/** Notices when someone has finished talking: speech, then a pause. Feed it blocks of audio in order. */
class EndOfSpeech(private val rate: Int, private val pauseMs: Int = 1400) {
    private var floor = Double.MAX_VALUE
    private var quiet = 0
    private var loud = 0
    /** Whether anything louder than the background has been heard. */
    val heard get() = loud * 1000L / rate >= 200

    /** True once the speaker has stopped. */
    fun add(block: ShortArray, length: Int): Boolean {
        if (length <= 0) return false
        var sum = 0.0
        for (i in 0 until length) sum += block[i].toDouble() * block[i]
        val level = Math.sqrt(sum / length)
        floor = minOf(floor, level)
        if (level > maxOf(300.0, floor * 3)) { loud += length; quiet = 0 } else quiet += length
        return heard && quiet * 1000L / rate >= pauseMs
    }
}
