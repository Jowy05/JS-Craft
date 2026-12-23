package dev.jowy05.jscraft.core

import android.app.admin.DevicePolicyManager
import android.content.Context

class AppPrefs(private val context: Context) {
    private val sp = context.getSharedPreferences("jscraft_prefs", Context.MODE_PRIVATE)

    var eulaAccepted: Boolean
        get() = sp.getBoolean("eula_accepted", false)
        set(value) = sp.edit().putBoolean("eula_accepted", value).apply()

    /**
     * Móvil dedicado solo a servidor (Device Owner). En un móvil personal el kiosco viene apagado: fijar la
     * pantalla o suspender apps sin haberlo pedido deja a su dueño sin teléfono.
     */
    private val dedicatedDevice: Boolean by lazy {
        try {
            (context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager)
                .isDeviceOwnerApp(context.packageName)
        } catch (_: Exception) {
            false
        }
    }

    var kioskAutoLock: Boolean
        get() = if (sp.contains("kiosk_auto_lock")) sp.getBoolean("kiosk_auto_lock", false) else dedicatedDevice
        set(value) = sp.edit().putBoolean("kiosk_auto_lock", value).apply()

    var kioskSuspendApps: Boolean
        get() = if (sp.contains("kiosk_suspend_apps")) sp.getBoolean("kiosk_suspend_apps", false) else dedicatedDevice
        set(value) = sp.edit().putBoolean("kiosk_suspend_apps", value).apply()

    var kioskAllowScreenOff: Boolean
        get() = sp.getBoolean("kiosk_allow_screen_off", true)
        set(value) = sp.edit().putBoolean("kiosk_allow_screen_off", value).apply()

    var kioskAutoStartOnBoot: Boolean
        get() = sp.getBoolean("kiosk_auto_start_boot", false)
        set(value) = sp.edit().putBoolean("kiosk_auto_start_boot", value).apply()

    var autoResumeOnPowerOrWifi: Boolean
        get() = sp.getBoolean("auto_resume_power_wifi", true)
        set(value) = sp.edit().putBoolean("auto_resume_power_wifi", value).apply()

    var wasServerRunningServerId: String?
        get() = sp.getString("was_server_running_id", null)
        set(value) {
            val ed = sp.edit()
            if (value == null) ed.remove("was_server_running_id") else ed.putString("was_server_running_id", value)
            ed.apply()
        }

    var lastActiveServerId: String?
        get() = sp.getString("last_active_server_id", null)
        set(value) = sp.edit().putString("last_active_server_id", value).apply()

    var measuredDischargeMaActive: Int
        get() = sp.getInt("measured_discharge_ma_active", 0)
        set(value) = sp.edit().putInt("measured_discharge_ma_active", value).apply()

    var measuredDischargeMaIdle: Int
        get() = sp.getInt("measured_discharge_ma_idle", 0)
        set(value) = sp.edit().putInt("measured_discharge_ma_idle", value).apply()

    var electricityPriceEurKwh: Float
        get() = sp.getFloat("electricity_price_eur_kwh", 0.204f)
        set(value) = sp.edit().putFloat("electricity_price_eur_kwh", value).apply()

    var electricityHoursPerDay: Int
        get() = sp.getInt("electricity_hours_per_day", 24)
        set(value) = sp.edit().putInt("electricity_hours_per_day", value).apply()

    var electricityAssumeDimmed: Boolean
        get() = sp.getBoolean("electricity_assume_dimmed", true)
        set(value) = sp.edit().putBoolean("electricity_assume_dimmed", value).apply()

    var lowBatteryAutoSaveAlert: Boolean
        get() = sp.getBoolean("low_battery_autosave_alert", true)
        set(value) = sp.edit().putBoolean("low_battery_autosave_alert", value).apply()

    var criticalBatteryShutdownPct: Int
        get() = sp.getInt("critical_battery_shutdown_pct", 4)
        set(value) = sp.edit().putInt("critical_battery_shutdown_pct", value).apply()

    var thermalProtectionEnabled: Boolean
        get() = sp.getBoolean("thermal_protection_enabled", true)
        set(value) = sp.edit().putBoolean("thermal_protection_enabled", value).apply()

    var thermalThresholdC: Float
        get() = sp.getFloat("thermal_threshold_c", 44.0f)
        set(value) = sp.edit().putFloat("thermal_threshold_c", value).apply()

    var watchdogAutoRestart: Boolean
        get() = sp.getBoolean("watchdog_auto_restart", true)
        set(value) = sp.edit().putBoolean("watchdog_auto_restart", value).apply()

    var nightModeEnabled: Boolean
        get() = sp.getBoolean("night_mode_enabled", false)
        set(value) = sp.edit().putBoolean("night_mode_enabled", value).apply()

    var nightModeStartHour: Int
        get() = sp.getInt("night_mode_start_hour", 2)
        set(value) = sp.edit().putInt("night_mode_start_hour", value.coerceIn(0, 23)).apply()

    var nightModeEndHour: Int
        get() = sp.getInt("night_mode_end_hour", 10)
        set(value) = sp.edit().putInt("night_mode_end_hour", value.coerceIn(0, 23)).apply()

    var nightModeDimScreen: Boolean
        get() = sp.getBoolean("night_mode_dim_screen", true)
        set(value) = sp.edit().putBoolean("night_mode_dim_screen", value).apply()

    var alertOnPlayerJoinLeave: Boolean
        get() = sp.getBoolean("alert_player_join_leave", true)
        set(value) = sp.edit().putBoolean("alert_player_join_leave", value).apply()

    var alertOnLowTps: Boolean
        get() = sp.getBoolean("alert_low_tps", true)
        set(value) = sp.edit().putBoolean("alert_low_tps", value).apply()

    var alertOnHighTemp: Boolean
        get() = sp.getBoolean("alert_high_temp", true)
        set(value) = sp.edit().putBoolean("alert_high_temp", value).apply()

    /** Ya se ha dicho que un mod es un programa. */
    var warnedAboutMods: Boolean
        get() = sp.getBoolean("warned_about_mods", false)
        set(value) = sp.edit().putBoolean("warned_about_mods", value).apply()

    /** Permiso de notificaciones (Android 13+) ya pedido una vez. */
    var askedNotifications: Boolean
        get() = sp.getBoolean("asked_notifications", false)
        set(value) = sp.edit().putBoolean("asked_notifications", value).apply()

    /** Apps suspendidas por el modo kiosco: hay que poder liberarlas aunque la app se haya cerrado. */
    var suspendedPackages: Set<String>
        get() = sp.getStringSet("suspended_packages", emptySet())?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet("suspended_packages", value).apply()

    /**
     * Puertos por los que se ha llegado desde fuera, o no se sabe. La regla la puso una persona en su router y solo ella la puede quitar: hasta que
     * no se vea cerrado, se le recuerda.
     */
    fun mayBeOpen(port: Int): Boolean = port in openedPorts()

    fun openedPorts(): Set<Int> = sp.getStringSet("opened_ports", emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()

    @Synchronized
    fun notePort(port: Int, open: Boolean) {
        val before = openedPorts()
        val after = if (open) before + port else before - port
        if (after != before) sp.edit().putStringSet("opened_ports", after.map { it.toString() }.toSet()).apply()
    }

    /** Ya se ha apuntado de qué dirección es la clave de los servidores de antes de la 0.7.0. */
    var tunnelNamesNoted: Boolean
        get() = sp.getBoolean("tunnel_names_noted", false)
        set(value) = sp.edit().putBoolean("tunnel_names_noted", value).apply()

    var webPanelEnabled: Boolean
        get() = sp.getBoolean("web_panel_enabled", false)
        set(value) = sp.edit().putBoolean("web_panel_enabled", value).apply()

    var webPanelPort: Int
        get() = sp.getInt("web_panel_port", 8080)
        set(value) = sp.edit().putInt("web_panel_port", value).apply()

    var webPanelPin: String
        get() {
            val saved = sp.getString("web_panel_pin", null)
            if (!saved.isNullOrBlank()) return saved
            val generated = String.format(java.util.Locale.US, "%06d", java.security.SecureRandom().nextInt(1_000_000))
            sp.edit().putString("web_panel_pin", generated).apply()
            return generated
        }
        set(value) = sp.edit().putString("web_panel_pin", value).apply()
}
