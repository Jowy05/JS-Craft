package dev.jowy05.jscraft.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.ui.MainActivity

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = JsCraftApp.instance
        val prefs = app.prefs
        val resumePrev = prefs.autoResumeOnPowerOrWifi && !prefs.wasServerRunningServerId.isNullOrBlank()
        if (prefs.kioskAutoStartOnBoot || resumePrev) {
            val targetId = (if (resumePrev) prefs.wasServerRunningServerId else prefs.lastActiveServerId) ?: return
            // Desde Android 10 no se puede abrir una pantalla al encender (salvo Device Owner), pero sí
            // arrancar el servidor: lo permite expresamente BOOT_COMPLETED.
            app.serverManager.startServer(targetId)
            if (!app.kioskManager.isDeviceOwner()) return
            val launch = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra("auto_start_last", true)
                putExtra("auto_start_server_id", targetId)
            }
            context.startActivity(launch)
        }
    }
}
