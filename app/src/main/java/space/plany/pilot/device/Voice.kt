package space.plany.pilot.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONException
import space.plany.pilot.core.EndOfSpeech
import space.plany.pilot.core.Heard
import space.plany.pilot.core.Sarvam
import space.plany.pilot.core.wav
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Listens and talks, using Sarvam. Talks only if [language] is one it can speak; it is null for tasks
 * that were typed, which stay silent. Call everything on the main thread.
 */
class Voice(private val context: Context, private val sarvam: Sarvam, private val language: String?) {
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    /** Goes up whenever earlier speech is no longer wanted, so late replies are dropped. */
    private var turn = 0
    @Volatile private var recording = false

    val canListen get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val listening get() = recording

    /** Reads [text] out. Set [english] for the app's own wording, which is translated first. */
    fun say(text: String, english: Boolean = false) {
        hush()
        val to = language?.takeIf { it in Sarvam.SPOKEN } ?: return
        val mine = turn
        thread(name = "speech") {
            try {
                val words = if (english && to != "en-IN") sarvam.translate(text, to) else text
                val file = File.createTempFile("speech", ".wav", context.cacheDir)
                file.writeBytes(sarvam.speak(words, to))
                main.post { if (mine == turn) play(file) else file.delete() }
            } catch (e: IOException) {
                Log.w("Pilot", "Couldn't speak: ${e.message}") // The same text is on screen.
            } catch (e: JSONException) {
                Log.w("Pilot", "Couldn't speak: ${e.message}")
            }
        }
    }

    /** Stops talking. */
    fun hush() {
        turn++
        player?.release()
        player = null
    }

    private fun play(file: File) {
        val p = MediaPlayer()
        fun end() { file.delete(); if (player === p) { p.release(); player = null } }
        player = p
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            p.setOnCompletionListener { end() }
            p.setOnErrorListener { _, _, _ -> end(); true }
            // The player keeps the file open, so it can be removed from the folder straight away.
            file.inputStream().use { p.setDataSource(it.fd) }
            p.prepare()
            file.delete()
            p.start()
            Log.i("Pilot", "Speaking ${p.duration} ms in $language")
        } catch (e: IOException) {
            Log.w("Pilot", "Couldn't play speech: ${e.message}")
            end()
        }
    }

    /** Records until the speaker pauses or [stopListening], then calls back on the main thread. */
    fun listen(onRecorded: () -> Unit, onDone: (Result<Heard>) -> Unit) {
        if (recording) return
        hush()
        recording = true
        thread(name = "microphone") {
            val result = try {
                val audio = record()
                main.post(onRecorded)
                if (audio == null) Result.success(Heard("", null)) else Result.success(sarvam.transcribe(audio))
            } catch (e: IOException) { Result.failure(e) } catch (e: JSONException) { Result.failure(e) } finally { recording = false }
            main.post { onDone(result) }
        }
    }

    fun stopListening() { recording = false }

    /** Null if nobody spoke. */
    @SuppressLint("MissingPermission") // Callers check canListen.
    private fun record(): ByteArray? {
        val size = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(RATE)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        try {
            if (mic.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone isn't available.")
            mic.startRecording()
            val all = ShortArray(RATE * MAX_SECONDS)
            val block = ShortArray(RATE / 20)
            val end = EndOfSpeech(RATE)
            var length = 0
            while (recording && length < all.size) {
                val n = mic.read(block, 0, minOf(block.size, all.size - length))
                if (n <= 0) throw IOException("The microphone stopped working.")
                block.copyInto(all, length, 0, n)
                length += n
                if (end.add(block, n)) break
                if (!end.heard && length > RATE * GIVE_UP_SECONDS) break
            }
            return if (end.heard) wav(all, length, RATE) else null
        } finally {
            mic.release()
        }
    }

    private companion object {
        const val RATE = 16_000
        const val MAX_SECONDS = 29 // Saaras takes up to 30.
        const val GIVE_UP_SECONDS = 8
    }
}
