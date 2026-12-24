package space.plany.pilot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import space.plany.pilot.device.AgentService

class AdbReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val config = Config(context)
        intent.getStringExtra("provider")?.let { config.provider = Provider.valueOf(it) }
        intent.getStringExtra("url")?.let { config.baseUrl = it }
        intent.getStringExtra("model")?.let { config.model = it }
        intent.getStringExtra("key")?.let { config.apiKey = it }
        if (intent.hasExtra("vision")) config.vision = intent.getBooleanExtra("vision", true)
        val goal = intent.getStringExtra("goal") ?: return
        val service = AgentService.instance ?: return Run.log("Accessibility service is off")
        Run.start(goal, service, config, intent.getStringExtra("language"))
    }
}
