package dev.jowy05.jscraft.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.ui.ServerDetailActivity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Smart Android admin alerts (separate NotificationChannel from silent foreground service).
 * Covers: player join/leave, low TPS (< 15), high phone temperature (>= 42 C), and whitelist blocks.
 */
class AdminAlertNotifier(
    private val context: Context,
    private val prefs: AppPrefs
) {
    private val lastLowTpsAlertMs = ConcurrentHashMap<String, Long>()
    private val lastHighTempAlertMs = ConcurrentHashMap<String, Long>()
    private val lastWhitelistAlertMs = ConcurrentHashMap<String, Long>()
    @Volatile
    private var cachedLogo: Bitmap? = null

    init {
        ensureChannel()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Alertas de administrador",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Avisos cuando entra un jugador, bajan los TPS, sube la temperatura o alguien choca con la whitelist"
                    enableVibration(true)
                }
                nm.createNotificationChannel(ch)
            } catch (_: Exception) {
            }
        }
    }

    fun notifyPlayerEvent(serverId: String, serverName: String, playerName: String, joined: Boolean, onlineCount: Int, maxPlayers: Int) {
        if (!prefs.alertOnPlayerJoinLeave) return
        val title = if (joined) "$playerName entró en $serverName" else "$playerName salió de $serverName"
        val body = "Jugadores en línea: $onlineCount/$maxPlayers"
        post(
            notifId = NOTIF_BASE_PLAYER + (serverId.hashCode() and 0xFF),
            serverId = serverId,
            title = title,
            body = body
        )
    }

    fun notifyWhitelistBlocked(serverId: String, serverName: String, who: String) {
        if (!prefs.alertOnWhitelistBlocked) return
        val key = "$serverId:${who.lowercase(Locale.ROOT)}"
        val now = System.currentTimeMillis()
        if (lastWhitelistAlertMs.size > 128) {
            lastWhitelistAlertMs.entries.removeIf { now - it.value > 5 * 60_000L }
        }
        val prev = lastWhitelistAlertMs[key] ?: 0L
        if (now - prev < WHITELIST_COOLDOWN_MS) return
        lastWhitelistAlertMs[key] = now
        post(
            notifId = NOTIF_BASE_WHITELIST + (key.hashCode() and 0xFF),
            serverId = serverId,
            title = "Acceso bloqueado por whitelist ($serverName)",
            body = "$who intentó entrar pero no está en la lista blanca."
        )
    }

    fun checkTpsAndTemp(
        serverId: String,
        serverName: String,
        tps: Double,
        tempC: Float,
        uptimeMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (prefs.alertOnLowTps && shouldTriggerLowTpsAlert(
                enabled = true,
                tps = tps,
                uptimeMs = uptimeMs,
                nowMs = nowMs,
                lastAlertMs = lastLowTpsAlertMs[serverId] ?: 0L
            )
        ) {
            lastLowTpsAlertMs[serverId] = nowMs
            post(
                notifId = NOTIF_BASE_TPS + (serverId.hashCode() and 0xFF),
                serverId = serverId,
                title = "TPS bajos en $serverName",
                body = String.format(Locale.US, "El servidor cayó a %.1f TPS. Revisa el Detector de lag o limpia ítems.", tps)
            )
        }

        if (prefs.alertOnHighTemp && shouldTriggerHighTempAlert(
                enabled = true,
                tempC = tempC,
                nowMs = nowMs,
                lastAlertMs = lastHighTempAlertMs[serverId] ?: 0L
            )
        ) {
            lastHighTempAlertMs[serverId] = nowMs
            post(
                notifId = NOTIF_BASE_TEMP + (serverId.hashCode() and 0xFF),
                serverId = serverId,
                title = String.format(Locale.US, "Temperatura alta (%.1f °C)", tempC),
                body = "El teléfono está caliente ejecutando $serverName. Mejora la ventilación o usa modo Pantalla."
            )
        }
    }

    fun sendTestNotification(serverId: String?, serverName: String) {
        post(
            notifId = NOTIF_TEST,
            serverId = serverId,
            title = "Alertas de JS-Craft activas",
            body = "Recibirás avisos de jugadores, TPS < 15, temperatura >= 42 °C y whitelist para $serverName."
        )
    }

    private fun post(notifId: Int, serverId: String?, title: String, body: String) {
        try {
            ensureChannel()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val openIntent = if (!serverId.isNullOrEmpty()) {
                Intent(context, ServerDetailActivity::class.java).apply {
                    putExtra(ServerDetailActivity.EXTRA_SERVER_ID, serverId)
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                context.packageManager.getLaunchIntentForPackage(context.packageName)
            }
            val pi = openIntent?.let {
                PendingIntent.getActivity(
                    context,
                    notifId,
                    it,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val builder = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_server_stack)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
            if (pi != null) builder.setContentIntent(pi)
            val logo = cachedLogo?.takeIf { !it.isRecycled } ?: try {
                BitmapFactory.decodeResource(context.resources, R.drawable.ic_app_logo)?.also { cachedLogo = it }
            } catch (_: Throwable) {
                null
            }
            logo?.let { builder.setLargeIcon(it) }
            nm.notify(notifId, builder.build())
        } catch (_: Exception) {
        }
    }

    companion object {
        const val CHANNEL_ID = "jscraft_admin_alerts"
        const val LOW_TPS_THRESHOLD = 15.0
        const val HIGH_TEMP_THRESHOLD_C = 42.0f
        const val STARTUP_GRACE_MS = 30_000L
        const val LOW_TPS_COOLDOWN_MS = 5 * 60 * 1000L
        const val HIGH_TEMP_COOLDOWN_MS = 10 * 60 * 1000L
        const val WHITELIST_COOLDOWN_MS = 30_000L

        private const val NOTIF_BASE_PLAYER = 2100
        private const val NOTIF_BASE_TPS = 2400
        private const val NOTIF_BASE_TEMP = 2700
        private const val NOTIF_BASE_WHITELIST = 3000
        private const val NOTIF_TEST = 3999

        private val wlDisconnectRegex = Regex(
            """^(?:Disconnecting\s+)?([A-Za-z0-9_.]{1,32})(?:\s*\([^)]+\))?\s*(?:\[[^\]]+\])?\s*:.*(?:not\s+white-?listed|whitelist)""",
            RegexOption.IGNORE_CASE
        )

        fun shouldTriggerLowTpsAlert(
            enabled: Boolean,
            tps: Double,
            uptimeMs: Long,
            nowMs: Long,
            lastAlertMs: Long
        ): Boolean {
            if (!enabled || uptimeMs < STARTUP_GRACE_MS) return false
            if (!tps.isFinite() || tps <= 0.1 || tps >= LOW_TPS_THRESHOLD) return false
            return lastAlertMs == 0L || (nowMs - lastAlertMs) >= LOW_TPS_COOLDOWN_MS
        }

        fun shouldTriggerHighTempAlert(
            enabled: Boolean,
            tempC: Float,
            nowMs: Long,
            lastAlertMs: Long
        ): Boolean {
            if (!enabled || !tempC.isFinite() || tempC < HIGH_TEMP_THRESHOLD_C) return false
            return lastAlertMs == 0L || (nowMs - lastAlertMs) >= HIGH_TEMP_COOLDOWN_MS
        }

        fun extractWhitelistBlockedName(logLine: String): String? {
            val trimmed = logLine.trim()
            if (trimmed.startsWith("<") || trimmed.contains("> ") && trimmed.startsWith("[")) return null
            if (!trimmed.contains("whitelist", ignoreCase = true) && !trimmed.contains("white-listed", ignoreCase = true)) {
                return null
            }
            val m = wlDisconnectRegex.find(trimmed) ?: return null
            return m.groupValues[1].takeIf { it.isNotBlank() && !it.equals("Disconnecting", true) }
        }
    }
}
