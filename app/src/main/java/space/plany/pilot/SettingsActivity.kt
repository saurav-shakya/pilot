package space.plany.pilot

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch

class SettingsActivity : Activity() {
    private val efforts = listOf("low", "medium", "high")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_settings)
        val config = Config(this)
        val provider = findViewById<Spinner>(R.id.provider)
        val key = findViewById<EditText>(R.id.key)
        val model = findViewById<EditText>(R.id.model)
        val baseUrl = findViewById<EditText>(R.id.base_url)
        val effort = findViewById<Spinner>(R.id.effort)
        val vision = findViewById<Switch>(R.id.vision)

        provider.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Provider.entries.map { it.label })
        effort.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Low (fastest)", "Medium", "High"))
        provider.setSelection(config.provider.ordinal)
        effort.setSelection(efforts.indexOf(config.effort).coerceAtLeast(0))
        model.setText(config.model)
        baseUrl.setText(config.baseUrl)
        vision.isChecked = config.vision

        var shown = config.provider
        fun showProvider() {
            val claude = if (shown == Provider.CLAUDE) View.VISIBLE else View.GONE
            effort.visibility = claude
            findViewById<View>(R.id.effort_label).visibility = claude
            // A key is only ever offered to the provider it was saved for.
            val saved = shown == config.provider && config.apiKey.isNotEmpty()
            key.hint = if (saved) getString(R.string.api_key_saved) else ""
        }
        showProvider()
        provider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val picked = Provider.entries[position]
                if (picked == shown) return
                shown = picked
                baseUrl.setText(picked.baseUrl)
                model.setText(picked.model)
                vision.isChecked = picked.vision
                key.text.clear()
                showProvider()
            }
        }
        findViewById<View>(R.id.save).setOnClickListener {
            val typed = key.text.toString()
            if (typed.isNotBlank()) config.apiKey = typed
            else if (shown != config.provider || baseUrl.text.toString().trim() != config.baseUrl) config.apiKey = ""
            config.provider = shown
            config.baseUrl = baseUrl.text.toString()
            config.model = model.text.toString()
            config.effort = efforts[effort.selectedItemPosition]
            config.vision = vision.isChecked
            finish()
        }
    }
}
