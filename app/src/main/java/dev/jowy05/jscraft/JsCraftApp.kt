package dev.jowy05.jscraft

import android.app.Application
import dev.jowy05.jscraft.core.AppPrefs
import dev.jowy05.jscraft.core.LocalWebPanelServer
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.kiosk.KioskManager

class JsCraftApp : Application() {
    lateinit var prefs: AppPrefs
        private set
    lateinit var repository: ServerRepository
        private set
    lateinit var serverManager: ServerManager
        private set
    lateinit var kioskManager: KioskManager
        private set
    lateinit var webPanel: LocalWebPanelServer
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        repository = ServerRepository(this)
        kioskManager = KioskManager(this, prefs)
        serverManager = ServerManager(this, repository, prefs)
        webPanel = LocalWebPanelServer(repository, serverManager, prefs)
        if (prefs.webPanelEnabled) {
            webPanel.start(prefs.webPanelPort)
        }
    }

    companion object {
        lateinit var instance: JsCraftApp
            private set
    }
}
