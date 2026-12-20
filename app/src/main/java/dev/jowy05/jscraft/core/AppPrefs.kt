package dev.jowy05.jscraft.core

import android.content.Context

class AppPrefs(context: Context) {
    private val sp = context.getSharedPreferences("jscraft_prefs", Context.MODE_PRIVATE)

    var eulaAccepted: Boolean
        get() = sp.getBoolean("eula_accepted", false)
        set(value) = sp.edit().putBoolean("eula_accepted", value).apply()

    var kioskAutoLock: Boolean
        get() = sp.getBoolean("kiosk_auto_lock", true)
        set(value) = sp.edit().putBoolean("kiosk_auto_lock", value).apply()

    var kioskSuspendApps: Boolean
        get() = sp.getBoolean("kiosk_suspend_apps", true)
        set(value) = sp.edit().putBoolean("kiosk_suspend_apps", value).apply()

    var kioskAllowScreenOff: Boolean
        get() = sp.getBoolean("kiosk_allow_screen_off", true)
        set(value) = sp.edit().putBoolean("kiosk_allow_screen_off", value).apply()

    var kioskAutoStartOnBoot: Boolean
        get() = sp.getBoolean("kiosk_auto_start_boot", false)
        set(value) = sp.edit().putBoolean("kiosk_auto_start_boot", value).apply()

    var lastActiveServerId: String?
        get() = sp.getString("last_active_server_id", null)
        set(value) = sp.edit().putString("last_active_server_id", value).apply()
}
