package dev.jowy05.jscraft

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import dev.jowy05.jscraft.core.AdminAlertNotifier
import dev.jowy05.jscraft.core.AppPrefs
import dev.jowy05.jscraft.core.AutoExternalBackups
import dev.jowy05.jscraft.core.LocalWebPanelServer
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.kiosk.KioskManager
import dev.jowy05.jscraft.kiosk.PowerAndNetworkReceiver
import java.io.File

class JsCraftApp : Application() {
    lateinit var prefs: AppPrefs
        private set
    lateinit var repository: ServerRepository
        private set
    lateinit var historyStore: TelemetryHistoryStore
        private set
    lateinit var adminAlerts: AdminAlertNotifier
        private set
    lateinit var serverManager: ServerManager
        private set
    lateinit var kioskManager: KioskManager
        private set
    lateinit var webPanel: LocalWebPanelServer
        private set
    lateinit var autoBackups: AutoExternalBackups
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        repository = ServerRepository(this)
        repository.sweepLeftoversAsync()
        repository.migrateEnableTunnelByDefault(prefs)
        historyStore = TelemetryHistoryStore(File(filesDir, "telemetry_history.csv"))
        adminAlerts = AdminAlertNotifier(this, prefs)
        kioskManager = KioskManager(this, prefs)
        serverManager = ServerManager(this, repository, prefs, historyStore, adminAlerts)
        webPanel = LocalWebPanelServer(repository, serverManager, prefs, historyStore)
        autoBackups = AutoExternalBackups(this).apply { syncJob() }
        kioskManager.resumeSuspendedApps()
        if (prefs.webPanelEnabled) {
            webPanel.start(prefs.webPanelPort)
        }
        registerAutoResumeHooks()
    }

    private fun registerAutoResumeHooks() {
        try {
            val filter = IntentFilter(Intent.ACTION_POWER_CONNECTED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(PowerAndNetworkReceiver(), filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(PowerAndNetworkReceiver(), filter)
            }
        } catch (_: Throwable) {
        }
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    serverManager.tryAutoResumeIfPreviouslyRunning("Wi-Fi reconectado")
                }
            })
        } catch (_: Throwable) {
        }
    }

    companion object {
        lateinit var instance: JsCraftApp
            private set
    }
}
