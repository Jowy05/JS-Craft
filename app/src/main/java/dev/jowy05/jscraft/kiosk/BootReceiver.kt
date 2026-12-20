package dev.jowy05.jscraft.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.ui.MainActivity

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = JsCraftApp.instance.prefs
        if (prefs.kioskAutoStartOnBoot) {
            val launch = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("auto_start_last", true)
            }
            context.startActivity(launch)
        }
    }
}
