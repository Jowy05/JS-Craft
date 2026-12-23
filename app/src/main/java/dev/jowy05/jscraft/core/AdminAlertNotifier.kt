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
import dev.jowy05.jscraft.model.LagInfo
import dev.jowy05.jscraft.ui.ServerDetailActivity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Smart Android admin alerts (separate NotificationChannel from silent foreground service).
 * Covers: player join/leave, low TPS (< 15) and high phone temperature (>= 42 C). Whitelist rejections
 * are not covered: the engine does not log them (only at debug level, and without the name).
 */
class AdminAlertNotifier(
    private val context: Context,
    private val prefs: AppPrefs
) {
    private val lastLowTpsAlertMs = ConcurrentHashMap<String, Long>()
    private val lastHighTempAlertMs = ConcurrentHashMap<String, Long>()
    private val lowTpsStreak = ConcurrentHashMap<String, Int>()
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
                    description = "Avisos cuando entra o sale un jugador, bajan los TPS o sube la temperatura"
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

    /** La IP de casa ha cambiado y con ella la dirección directa: hay que dar la nueva a los amigos. */
    fun notifyNewAddress(serverId: String, serverName: String, address: String) {
        post(
            notifId = NOTIF_BASE_START + (serverId.hashCode() and 0xFF),
            serverId = serverId,
            title = "«$serverName» tiene otra dirección",
            body = "Tu operadora te ha cambiado la IP. La nueva es $address"
        )
    }

    /** Ya no es de entrada directa, pero la regla sigue en el router. */
    fun notifyStillOpen(serverId: String, serverName: String, port: Int) {
        post(
            notifId = NOTIF_BASE_START + (serverId.hashCode() and 0xFF),
            serverId = serverId,
            title = "En «$serverName» todavía se entra desde fuera",
            body = "El puerto $port sigue abierto en tu router. Borra allí esa regla."
        )
    }

    /** Android 12+ no dejó arrancar el servidor con la app en segundo plano. */
    fun notifyBackupFailed(serverId: String, serverName: String, why: String) {
        post(
            notifId = NOTIF_BASE_BACKUP + (serverId.hashCode() and 0xFF),
            serverId = serverId,
            title = "«$serverName» se ha quedado sin su copia",
            body = why
        )
    }

    fun notifyStartBlocked(serverId: String, serverName: String) {
        post(
            notifId = NOTIF_BASE_START + (serverId.hashCode() and 0xFF),
            serverId = serverId,
            title = "«$serverName» no se ha podido reanudar",
            body = "Android no deja iniciar servidores en segundo plano. Toca para abrirlo, o quita el ahorro de batería a JS-Craft."
        )
    }

    /** Si el usuario no ha dado permiso de notificaciones (Android 13+) o las ha apagado. */
    fun canNotify(): Boolean = try {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
    } catch (_: Exception) {
        true
    }

    fun checkTpsAndTemp(
        serverId: String,
        serverName: String,
        tps: Double,
        tempC: Float,
        players: Int,
        uptimeMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        // Sin nadie el motor se pausa, y al volver mide el hueco como un tick larguísimo: solo cuenta
        // una bajada que se mantenga varias lecturas seguidas (~10 s) con gente dentro.
        val lowStreak = if (players > 0 && tps.isFinite() && tps < LOW_TPS_THRESHOLD) (lowTpsStreak[serverId] ?: 0) + 1 else 0
        lowTpsStreak[serverId] = lowStreak
        if (lowStreak >= LOW_TPS_READINGS && prefs.alertOnLowTps && shouldTriggerLowTpsAlert(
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

    /** Un parón o varios seguidos: los TPS vuelven a 20 antes de que [checkTpsAndTemp] los vea bajos. */
    fun notifyLag(serverId: String, serverName: String, lag: LagInfo) {
        if (!prefs.alertOnLowTps) return
        val terrain = lag.terrainMs >= LagTracker.MIN_TERRAIN_MS
        post(
            notifId = NOTIF_BASE_TPS + (serverId.hashCode() and 0xFF),
            serverId = serverId,
            title = "Tirones en $serverName",
            body = "${LagTracker.title(lag)}. ${LagTracker.detail(lag)}." +
                if (terrain) " Con «Pregenerar mundo» el terreno ya está hecho cuando llegan." else ""
        )
    }

    fun sendTestNotification(serverId: String?, serverName: String) {
        post(
            notifId = NOTIF_TEST,
            serverId = serverId,
            title = "Alertas de JS-Craft activas",
            body = "Recibirás avisos de jugadores, TPS < 15 y temperatura >= 42 °C para $serverName."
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
        const val LOW_TPS_READINGS = 4

        private const val NOTIF_BASE_PLAYER = 2100
        private const val NOTIF_BASE_TPS = 2400
        private const val NOTIF_BASE_TEMP = 2700
        private const val NOTIF_BASE_BACKUP = 3300
        private const val NOTIF_BASE_START = 3000
        private const val NOTIF_TEST = 3999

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
    }
}
