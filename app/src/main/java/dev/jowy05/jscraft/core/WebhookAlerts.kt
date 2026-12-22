package dev.jowy05.jscraft.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import dev.jowy05.jscraft.model.DeviceTelemetry
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Tipos de aviso que se pueden mandar fuera del móvil. */
enum class WebhookEvent(val key: String, val title: String, val hint: String, val onByDefault: Boolean = true) {
    SERVER_ON("server_on", "Servidor encendido", "Cuando ya se puede entrar"),
    SERVER_OFF("server_off", "Servidor apagado", "Al detenerlo, por temporizador o por batería crítica"),
    CRASH("crash", "Caídas y reinicios", "Si se cierra solo, si se reinicia o si no consigue arrancar"),
    BATTERY("battery", "Batería baja", "Por debajo del 10 % y sin cargar (una vez por descarga)"),
    HEAT("heat", "Temperatura alta", "A partir de 42 °C (máx. 1 cada 10 min)"),
    BACKUP_FAILED("backup_failed", "Copia fallida", "Si una copia de seguridad no se ha podido guardar"),
    PLAYERS("players", "Entrada y salida de jugadores", "Quien lea el canal verá sus nombres", onByDefault = false)
}

/** Decide cuándo avisar de la batería y el calor sin repetirse en cada lectura. */
class PhoneAlertState {
    private var batteryTold = false
    private var lastHeatMs = 0L

    fun check(batteryPct: Int, powered: Boolean, tempC: Float, nowMs: Long): List<WebhookEvent> {
        val out = ArrayList<WebhookEvent>(2)
        val low = !powered && batteryPct in 1 until ServerManager.LOW_BATTERY_THRESHOLD_PCT
        if (low && !batteryTold) out.add(WebhookEvent.BATTERY)
        // El margen evita repetirlo si el porcentaje baila justo en el límite.
        if (low) batteryTold = true else if (powered || batteryPct >= ServerManager.LOW_BATTERY_THRESHOLD_PCT + 2) batteryTold = false
        if (AdminAlertNotifier.shouldTriggerHighTempAlert(true, tempC, nowMs, lastHeatMs)) {
            lastHeatMs = nowMs
            out.add(WebhookEvent.HEAT)
        }
        return out
    }
}

/**
 * Avisos en un canal de Discord, para enterarse aunque el móvil del servidor esté lejos. Apagado hasta
 * que el usuario pega su webhook; sin él no sale nada del móvil.
 *
 * El webhook es un secreto (quien lo tenga puede escribir en el canal): vive en sus propias preferencias
 * y solo sale de aquí tapado. Ningún método espera a la red ni lanza errores: un fallo de Discord no
 * puede tocar al servidor.
 */
class WebhookAlerts(context: Context) {
    private val sp = context.getSharedPreferences("jscraft_webhook_alerts", Context.MODE_PRIVATE)
    private val queue = WebhookQueue()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val phone = PhoneAlertState()
    private val announcedStart = ConcurrentHashMap<String, Long>()
    /** Parados un momento para copiarlos: su vuelta no es noticia. */
    private val quietStart = ConcurrentHashMap.newKeySet<String>()

    // Al apagarse el servidor el móvil se duerme enseguida: sin esto, justo ese aviso no saldría.
    private val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JS-Craft::Webhook")
        ?.apply { setReferenceCounted(false) }

    private val url: String?
        get() = DiscordWebhook.parseUrl(sp.getString("url", null))

    val hasWebhook: Boolean get() = url != null
    val maskedUrl: String? get() = url?.let(DiscordWebhook::masked)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false) && hasWebhook
        set(value) = sp.edit().putBoolean("enabled", value).apply()

    /** Discord ha dicho que ese webhook ya no existe: no se le manda nada más hasta cambiarlo o probarlo. */
    val rejected: Boolean get() = sp.getBoolean("rejected", false)

    /** Guarda el webhook y enciende los avisos. `false` si no es una dirección de webhook de Discord. */
    fun setUrl(raw: String): Boolean {
        val clean = DiscordWebhook.parseUrl(raw) ?: return false
        sp.edit().putString("url", clean).putBoolean("enabled", true).remove("rejected").apply()
        return true
    }

    fun clearUrl() = sp.edit().remove("url").remove("enabled").remove("rejected").apply()

    fun isOn(event: WebhookEvent): Boolean = sp.getBoolean("on_${event.key}", event.onByDefault)

    fun setOn(event: WebhookEvent, on: Boolean) = sp.edit().putBoolean("on_${event.key}", on).apply()

    /** [done] recibe en el hilo principal si ha llegado y un mensaje para el usuario. */
    fun sendTest(done: (Boolean, String) -> Unit) {
        // Un solo intento: hay alguien mirando la pantalla.
        enqueue({ url }, "Prueba de JS-Craft: los avisos llegan a este canal.", attempts = 1) { result ->
            if (result == WebhookResult.SENT) sp.edit().remove("rejected").apply()
            mainHandler.post { done(result == WebhookResult.SENT, testMessage(result)) }
        }
    }

    /** [startedAtMs] distingue cada arranque: el registro del motor y el sondeo avisan los dos. */
    fun serverOnline(serverId: String, serverName: String, startedAtMs: Long) {
        if (announcedStart.put(serverId, startedAtMs) == startedAtMs) return
        if (sp.contains("start_fail_$serverId")) sp.edit().remove("start_fail_$serverId").apply()
        if (quietStart.remove(serverId)) return
        send(WebhookEvent.SERVER_ON, "${bold(serverName)} está encendido.")
    }

    fun serverPausedForCopy(serverId: String) {
        quietStart.add(serverId)
    }

    /** Se paró para copiarlo y al final no vuelve: ahora sí es un apagado. */
    fun serverStaysOff(serverId: String, serverName: String) {
        if (serverId in quietStart) serverClosed(serverId, serverName, planned = true)
    }

    /** [planned]: lo ha pedido alguien o una tarea programada. [reason]: por qué se ha caído, si se ha caído. */
    fun serverClosed(
        serverId: String,
        serverName: String,
        planned: Boolean,
        restarting: Boolean = false,
        criticalBattery: Boolean = false,
        reason: String = ""
    ) {
        quietStart.remove(serverId)
        val event = when {
            restarting || !planned -> WebhookEvent.CRASH
            criticalBattery && !isOn(WebhookEvent.SERVER_OFF) -> WebhookEvent.BATTERY
            else -> WebhookEvent.SERVER_OFF
        }
        send(event, closedText(serverName, planned, restarting, criticalBattery, reason))
    }

    fun serverStartFailed(serverId: String, serverName: String) {
        quietStart.remove(serverId)
        // Al reanudarse solo puede fallar muchas veces seguidas (Wi-Fi que va y viene, app recién revivida).
        val now = System.currentTimeMillis()
        if (now - sp.getLong("start_fail_$serverId", 0L) in 0 until START_FAIL_COOLDOWN_MS) return
        sp.edit().putLong("start_fail_$serverId", now).apply()
        send(WebhookEvent.CRASH, "${bold(serverName)} no ha podido arrancar. Abre JS-Craft para ver el motivo.")
    }

    fun backupFailed(serverName: String, reason: String) {
        send(WebhookEvent.BACKUP_FAILED, "Ha fallado una copia de ${bold(serverName)}: ${DiscordWebhook.escape(reason.take(300))}")
    }

    fun playerEvent(serverName: String, playerName: String, joined: Boolean, online: Int, max: Int) {
        send(WebhookEvent.PLAYERS, "${bold(playerName)} ${if (joined) "ha entrado en" else "ha salido de"} ${bold(serverName)} ($online/$max).")
    }

    /** Se llama en cada sondeo con el servidor en marcha. */
    fun checkPhone(serverName: String, tel: DeviceTelemetry) {
        if (!enabled) return
        val powered = tel.batteryPlugged && !tel.batteryDraining
        for (event in phone.check(tel.batteryPct, powered, tel.batteryTempC, System.currentTimeMillis())) {
            val text = if (event == WebhookEvent.BATTERY) {
                val left = if (tel.batteryRemainingMin > 0) " (${tel.formatRemainingTime()})" else ""
                "Batería baja en el móvil de ${bold(serverName)}: ${tel.batteryPct} %$left. Enchúfalo."
            } else {
                String.format(Locale.US, "El móvil de %s está a %.1f °C. Mejora la ventilación.", bold(serverName), tel.batteryTempC)
            }
            send(event, text)
        }
    }

    private fun send(event: WebhookEvent, text: String) {
        if (!enabled || rejected || !isOn(event)) return
        enqueue({ url?.takeIf { enabled && !rejected } }, text, minor = event == WebhookEvent.PLAYERS) { result ->
            if (result == WebhookResult.REJECTED) sp.edit().putBoolean("rejected", true).apply()
        }
    }

    private fun enqueue(
        target: () -> String?,
        text: String,
        minor: Boolean = false,
        attempts: Int = WebhookQueue.MAX_ATTEMPTS,
        done: (WebhookResult) -> Unit
    ) {
        try {
            wakeLock?.acquire(WAKE_MS)
        } catch (_: Exception) {
        }
        queue.offer(target, text, minor, attempts) { result ->
            done(result)
            try {
                if (queue.isIdle() && wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val WAKE_MS = 60_000L
        private const val START_FAIL_COOLDOWN_MS = 6 * 3_600_000L

        private fun bold(name: String): String = "**${DiscordWebhook.escape(name)}**"

        fun closedText(serverName: String, planned: Boolean, restarting: Boolean, criticalBattery: Boolean, reason: String): String {
            val name = bold(serverName)
            return when {
                criticalBattery -> "$name se ha apagado: el móvil casi no tiene batería. El mundo se ha guardado antes."
                planned && restarting -> "$name se está reiniciando."
                planned -> "$name se ha apagado."
                restarting -> "$name se ha caído ($reason). Se reinicia solo en unos segundos."
                else -> "$name se ha caído ($reason) y no se va a reiniciar solo. Abre JS-Craft."
            }
        }

        fun testMessage(result: WebhookResult): String = when (result) {
            WebhookResult.SENT -> "Prueba enviada: mira el canal de Discord"
            WebhookResult.RATE_LIMITED -> "Discord pide esperar un poco antes de mandar más mensajes"
            WebhookResult.REJECTED -> "Discord no reconoce ese webhook: puede que se haya borrado. Crea otro y pégalo"
            WebhookResult.NO_NETWORK -> "No se ha podido conectar con Discord. ¿Hay internet?"
            WebhookResult.FAILED -> "Discord ha rechazado el mensaje. Prueba más tarde"
            WebhookResult.DROPPED -> "Hay muchos avisos en espera. Prueba en un momento"
        }
    }
}
