package space.plany.pilot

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

class MainActivity : Activity() {
    private lateinit var goal: EditText
    private lateinit var config: Config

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
        findViewById<View>(R.id.speak).apply {
            val listen = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (listen.resolveActivity(packageManager) == null) visibility = View.GONE
            setOnClickListener {
                try { startActivityForResult(listen, SPEECH) } catch (e: ActivityNotFoundException) { visibility = View.GONE }
            }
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
        val lines = Run.history
        findViewById<View>(R.id.log_title).visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.log).text = lines.joinToString("\n")
    }

    private companion object { const val SPEECH = 1 }
}
