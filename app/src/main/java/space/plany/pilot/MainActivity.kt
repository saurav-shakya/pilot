package space.plany.pilot

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import space.plany.pilot.device.AgentService
import space.plany.pilot.device.Voice

class MainActivity : Activity() {
    private lateinit var goal: EditText
    private lateinit var config: Config
    private lateinit var speak: Button
    private var voice: Voice? = null
    /** The phone's own speech recognition, for providers other than Sarvam. */
    private val phoneSpeech = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        config = Config(this)
        goal = findViewById(R.id.goal)
        val openSettings = View.OnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.settings).setOnClickListener(openSettings)
        findViewById<View>(R.id.add_key).setOnClickListener(openSettings)
        findViewById<View>(R.id.turn_on).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<View>(R.id.run).setOnClickListener {
            val service = AgentService.instance
            val text = goal.text.toString().trim()
            if (Run.active) Run.stop()
            else if (service != null && text.isNotEmpty()) Run.start(text, service, config)
            else goal.requestFocus()
        }
        speak = findViewById(R.id.speak)
        speak.setOnClickListener {
            val sarvam = config.sarvam()
            when {
                voice?.listening == true -> voice?.stopListening()
                sarvam == null -> try { startActivityForResult(phoneSpeech, SPEECH) } catch (e: ActivityNotFoundException) { speak.visibility = View.GONE }
                else -> Voice(this, sarvam, null).let {
                    voice = it
                    if (it.canListen) listen(it) else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), SPEECH)
                }
            }
        }
    }

    override fun onRequestPermissionsResult(request: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(request, permissions, results)
        voice?.let { if (it.canListen) listen(it) else goal.setHint(R.string.microphone_off) }
    }

    /** Hears a goal and starts on it. Stop and the confirmation cards cover anything misheard. */
    private fun listen(voice: Voice) {
        speak.setText(R.string.listening)
        voice.listen(onRecorded = { speak.setText(R.string.understanding) }) { heard ->
            speak.setText(R.string.speak)
            heard.onFailure { goal.text.clear(); goal.hint = it.message }
            val said = heard.getOrNull() ?: return@listen
            if (said.text.isEmpty()) { goal.text.clear(); goal.setHint(R.string.nothing_heard); return@listen }
            goal.setText(said.text)
            val service = AgentService.instance
            if (service != null && !Run.active && !isDestroyed) Run.start(said.text, service, config, said.language)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request == SPEECH && result == RESULT_OK) {
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(goal::setText)
        }
    }

    override fun onResume() {
        super.onResume()
        Run.listener = ::render
        render()
    }

    override fun onPause() {
        Run.listener = null
        voice?.stopListening()
        super.onPause()
    }

    private fun render() {
        val on = AgentService.instance != null
        findViewById<View>(R.id.setup_service).visibility = if (on) View.GONE else View.VISIBLE
        findViewById<View>(R.id.setup_key).visibility = if (config.ready) View.GONE else View.VISIBLE
        findViewById<Button>(R.id.run).apply {
            setText(if (Run.active) R.string.stop else R.string.run)
            isEnabled = Run.active || (on && config.ready)
        }
        val canSpeak = config.sarvam() != null || phoneSpeech.resolveActivity(packageManager) != null
        speak.visibility = if (canSpeak) View.VISIBLE else View.GONE
        val lines = Run.history
        findViewById<View>(R.id.log_title).visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.log).text = lines.joinToString("\n")
    }

    private companion object { const val SPEECH = 1 }
}
