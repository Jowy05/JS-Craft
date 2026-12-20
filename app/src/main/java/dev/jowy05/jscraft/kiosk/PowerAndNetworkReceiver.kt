package dev.jowy05.jscraft.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jowy05.jscraft.JsCraftApp

/**
 * Watches for charger re-connection when the app process is alive and restarts the server
 * ONLY if it was already running before power/battery interruption.
 */
class PowerAndNetworkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_POWER_CONNECTED) {
            JsCraftApp.instance.serverManager.tryAutoResumeIfPreviouslyRunning("corriente reconectada")
        }
    }
}
