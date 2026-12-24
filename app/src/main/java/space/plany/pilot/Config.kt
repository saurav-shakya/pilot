package space.plany.pilot

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import space.plany.pilot.core.ChatCompletionsLlm
import space.plany.pilot.core.ClaudeLlm
import space.plany.pilot.core.Http
import space.plany.pilot.core.Llm
import space.plany.pilot.core.Sarvam
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Provider(val label: String, val baseUrl: String, val model: String, val vision: Boolean) {
    SARVAM("Sarvam", "https://api.sarvam.ai/v1", "sarvam-105b", false),
    CLAUDE("Claude", "https://api.anthropic.com", "claude-opus-5-6", true),
    GEMINI("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "", true),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "", true),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "", false),
    CUSTOM("Other (OpenAI-compatible)", "", "", true),
}

/** Model settings. The API key is encrypted with a key that never leaves the phone's keystore. */
class Config(context: Context) {
    private val prefs = context.getSharedPreferences("config", Context.MODE_PRIVATE)

    var provider: Provider
        get() = Provider.entries.firstOrNull { it.name == prefs.getString("provider", null) } ?: Provider.SARVAM
        set(v) = put("provider", v.name)
    var baseUrl: String
        get() = prefs.getString("baseUrl", null) ?: provider.baseUrl
        set(v) = put("baseUrl", v.trim())
    var model: String
        get() = prefs.getString("model", null) ?: provider.model
        set(v) = put("model", v.trim())
    var effort: String
        get() = prefs.getString("effort", null) ?: "low"
        set(v) = put("effort", v)
    var vision: Boolean
        get() = prefs.getBoolean("vision", provider.vision)
        set(v) = prefs.edit().putBoolean("vision", v).apply()
    var apiKey: String
        get() = prefs.getString("key", null)?.let { runCatching { decrypt(it) }.getOrNull() }.orEmpty()
        set(v) = put("key", if (v.isBlank()) "" else encrypt(v.trim()))

    val ready get() = apiKey.isNotEmpty() && model.isNotEmpty() && baseUrl.isNotEmpty()

    fun llm(): Llm = when (provider) {
        Provider.CLAUDE -> ClaudeLlm(Http(), baseUrl, apiKey, model, effort)
        // Its default of 2048 tokens can cut a reply off while it is still thinking.
        Provider.SARVAM -> ChatCompletionsLlm(Http(), baseUrl, apiKey, model, mapOf("reasoning_effort" to "low", "max_tokens" to 8000))
        else -> ChatCompletionsLlm(Http(), baseUrl, apiKey, model)
    }

    /** Speech and safety checks, which need a Sarvam key. Short timeouts, because someone is waiting. */
    fun sarvam(): Sarvam? = if (provider == Provider.SARVAM && ready) Sarvam(Http(tries = 2, readTimeoutMs = 15_000), baseUrl, apiKey) else null

    private fun put(name: String, value: String) = prefs.edit().putString(name, value).apply()

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val data = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, data, 0, 12)) }
        return String(c.doFinal(data, 12, data.size - 12))
    }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("pilot", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("pilot", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private companion object { const val AES = "AES/GCM/NoPadding" }
}
