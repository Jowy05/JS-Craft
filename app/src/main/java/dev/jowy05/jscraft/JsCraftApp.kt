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
import dev.jowy05.jscraft.core.LocalWebPanelServer
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.core.TunnelKeys
import dev.jowy05.jscraft.kiosk.KioskManager
import dev.jowy05.jscraft.kiosk.PowerAndNetworkReceiver
import dev.jowy05.jscraft.model.ServerConfig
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
    val tunnelKeys: TunnelKeys by lazy { TunnelKeys(filesDir) }
    lateinit var webPanel: LocalWebPanelServer
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        repository = ServerRepository(this)
        repository.sweepLeftoversAsync()
        historyStore = TelemetryHistoryStore(File(filesDir, "telemetry_history.csv"))
        adminAlerts = AdminAlertNotifier(this, prefs)
        kioskManager = KioskManager(this, prefs)
        serverManager = ServerManager(this, repository, prefs, historyStore, adminAlerts)
        // Dos servidores con la misma clave solo los hay de antes de la 0.7.0: mientras quede el otro, sigue siendo suya.
        repository.beforeDelete = { cfg -> if (repository.sharesKeyWith(cfg.id) == null) tunnelKeys.keep(repository.serverDir(cfg.id)) }
        serverManager.beforeStart = { cfg ->
            if (cfg.tunnelEnabled) {
                // Con la clave compartida, pedir otro nombre dejaría sin el suyo al que se queda con el de antes.
                if (changesName(cfg) && repository.sharesKeyWith(cfg.id) != null) repository.forgetKey(cfg.id)
                tunnelKeys.equip(repository.serverDir(cfg.id), cfg.tunnelName)
            }
        }
        serverManager.needsOtherKey = { cfg -> tunnelKeys.isKept(cfg.tunnelName) || changesName(cfg) && repository.sharesKeyWith(cfg.id) != null }
        if (!prefs.tunnelNamesNoted) Thread { if (repository.noteOldTunnelNames()) prefs.tunnelNamesNoted = true }.start()
        webPanel = LocalWebPanelServer(repository, serverManager, prefs, historyStore)
        kioskManager.resumeSuspendedApps()
        if (prefs.webPanelEnabled) {
            webPanel.start(prefs.webPanelPort)
        }
        registerAutoResumeHooks()
    }

    private fun changesName(cfg: ServerConfig) = cfg.tunnelName.isNotEmpty() && TunnelKeys.nameOfKey(repository.serverDir(cfg.id)) != cfg.tunnelName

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
