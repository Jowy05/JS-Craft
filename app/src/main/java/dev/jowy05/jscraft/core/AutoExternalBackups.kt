package dev.jowy05.jscraft.core

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import java.util.concurrent.atomic.AtomicBoolean

enum class AutoBackupPeriod(val key: String, val label: String, val ms: Long) {
    OFF("off", "Desactivada", 0L),
    DAILY("daily", "Cada día", 24 * 3_600_000L),
    WEEKLY("weekly", "Cada semana", 7 * 24 * 3_600_000L)
}

enum class AutoBackupStep { WAIT, COPY, PAUSE_AND_COPY }

/** Cuándo toca una copia y si se puede hacer ahora. Sin Android ni reloj, para poder probarlo. */
object AutoBackupPlan {
    /** Tras un fallo se deja pasar un rato: la causa (sin espacio, carpeta perdida) no se arregla sola en una hora. */
    const val RETRY_MS = 6 * 3_600_000L
    const val TELL_AGAIN_MS = 24 * 3_600_000L

    fun isDue(period: AutoBackupPeriod, lastOkMs: Long, lastFailMs: Long, nowMs: Long): Boolean {
        if (period == AutoBackupPeriod.OFF || within(lastFailMs, RETRY_MS, nowMs)) return false
        return !within(lastOkMs, period.ms, nowMs)
    }

    /** Un aviso al día como mucho, aunque se reintente más veces. */
    fun shouldTell(lastToldMs: Long, nowMs: Long): Boolean = !within(lastToldMs, TELL_AGAIN_MS, nowMs)

    /** Una fecha futura (reloj cambiado) no cuenta: si no, no habría copias hasta que llegara. */
    private fun within(sinceMs: Long, spanMs: Long, nowMs: Long): Boolean = sinceMs in 1..nowMs && nowMs - sinceMs < spanMs

    /**
     * [active]: el motor está en marcha, arrancando o a punto de reiniciarse. [busy]: alguien usa sus ficheros.
     * Solo se para un servidor en marcha, sin nadie dentro y que no vaya a apagarse solo: al volver a
     * encenderlo se perdería el temporizador de apagado que puso el usuario.
     */
    fun step(active: Boolean, busy: Boolean, st: ServerRuntimeState): AutoBackupStep = when {
        busy -> AutoBackupStep.WAIT
        !active -> AutoBackupStep.COPY
        st.status != ServerStatus.ONLINE && st.status != ServerStatus.SLEEPING -> AutoBackupStep.WAIT
        st.onlineCount > 0 || st.onlinePlayers.isNotEmpty() -> AutoBackupStep.WAIT
        st.shutdownAtMs > 0L || st.idleShutdownMinutes > 0 -> AutoBackupStep.WAIT
        else -> AutoBackupStep.PAUSE_AND_COPY
    }
}

/**
 * Copias automáticas en la carpeta de [ExternalBackups]. Android despierta a la app cada hora (también
 * cerrada, o tras reiniciar el móvil) y aquí se mira qué servidores tienen la copia pendiente.
 *
 * Un mundo solo se copia con el motor cerrado: si está encendido y vacío se para, se empaqueta y se
 * vuelve a encender antes de escribir en la carpeta, que puede ser lenta.
 */
class AutoExternalBackups(private val app: JsCraftApp) {
    private val sp = app.getSharedPreferences("jscraft_auto_backups", Context.MODE_PRIVATE)
    private val external = ExternalBackups(app, app.repository)

    fun period(serverId: String): AutoBackupPeriod {
        val key = sp.getString("period_$serverId", null)
        return AutoBackupPeriod.entries.firstOrNull { it.key == key } ?: AutoBackupPeriod.OFF
    }

    fun setPeriod(serverId: String, period: AutoBackupPeriod) {
        sp.edit().putString("period_$serverId", period.key).remove("fail_ms_$serverId").remove("error_$serverId").apply()
        syncJob()
    }

    /** Por qué falló el último intento; `null` si fue bien. */
    fun lastError(serverId: String): String? = sp.getString("error_$serverId", null)

    fun lastOkMs(serverId: String): Long = external.lastOkMs(serverId)

    /** Deja programada la revisión solo si algún servidor la usa. */
    fun syncJob() {
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        val wanted = sp.all.any { (key, value) -> key.startsWith("period_") && value != AutoBackupPeriod.OFF.key }
        try {
            if (!wanted) {
                scheduler.cancel(JOB_ID)
            } else if (scheduler.getPendingJob(JOB_ID) == null) {
                scheduler.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(app, AutoBackupJobService::class.java))
                        .setPeriodic(CHECK_EVERY_MS)
                        .setPersisted(true)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
            }
        } catch (_: Exception) {
            // Sin programador no hay copias automáticas, pero la app tiene que abrirse igual.
        }
    }

    /** Hace las copias que toquen. Tarda minutos: nunca en el hilo principal. */
    fun runDue() {
        if (!working.compareAndSet(false, true)) return
        try {
            for (cfg in app.repository.listServers()) {
                try {
                    check(cfg)
                } catch (e: Exception) {
                    failed(cfg, "Error inesperado (${e.javaClass.simpleName})")
                }
            }
        } finally {
            working.set(false)
        }
    }

    private fun check(cfg: ServerConfig) {
        val id = cfg.id
        val period = period(id)
        if (period == AutoBackupPeriod.OFF) return
        if (sp.contains("started_$id")) {
            // La marca se quita siempre al acabar: si sigue ahí, la app murió copiando.
            sp.edit().remove("started_$id").apply()
            return failed(cfg, "La última copia automática se cortó a medias (Android cerró la app o el móvil se apagó)")
        }
        if (!AutoBackupPlan.isDue(period, external.lastOkMs(id), sp.getLong("fail_ms_$id", 0L), System.currentTimeMillis())) return
        if (ExternalBackups.isBusy || !app.repository.hasWorld(id)) return
        var step = stepFor(id)
        if (step == AutoBackupStep.PAUSE_AND_COPY) {
            // Quien acaba de caerse vuelve a entrar enseguida: no se le cierra la puerta.
            Thread.sleep(EMPTY_CONFIRM_MS)
            step = stepFor(id)
        }
        // Debería estar encendido y no lo está (Android cerró la app): primero volver a abrirlo, ya se copiará.
        if (step == AutoBackupStep.COPY && app.serverManager.tryAutoResumeIfPreviouslyRunning("Revisión automática")) return
        if (step != AutoBackupStep.WAIT) copy(cfg, pause = step == AutoBackupStep.PAUSE_AND_COPY)
    }

    private fun stepFor(id: String): AutoBackupStep =
        AutoBackupPlan.step(app.repository.isServerActive(id), app.repository.busyReason(id) != null, app.serverManager.getState(id))

    private fun copy(cfg: ServerConfig, pause: Boolean) {
        val id = cfg.id
        // `commit`: tiene que estar en disco antes de empezar, por si la app muere.
        sp.edit().putLong("started_$id", System.currentTimeMillis()).commit()
        val result = try {
            external.backupNow(id) { dest ->
                if (pause) app.serverManager.exportBundlePaused(id, dest) else app.repository.exportFullServerBundle(id, dest)
            }
        } finally {
            sp.edit().remove("started_$id").commit()
        }
        when {
            result.ok -> sp.edit().remove("fail_ms_$id").remove("error_$id").remove("told_ms_$id").apply()
            // Ha entrado alguien o han encendido el servidor justo ahora: no es un fallo, se mira en la próxima.
            result.message == ServerManager.COPY_POSTPONED -> Unit
            !pause && (app.repository.isServerActive(id) || app.repository.busyReason(id) != null) -> Unit
            else -> failed(cfg, result.message)
        }
    }

    private fun failed(cfg: ServerConfig, reason: String) {
        val now = System.currentTimeMillis()
        sp.edit().putLong("fail_ms_${cfg.id}", now).putString("error_${cfg.id}", reason).apply()
        if (!AutoBackupPlan.shouldTell(sp.getLong("told_ms_${cfg.id}", 0L), now)) return
        sp.edit().putLong("told_ms_${cfg.id}", now).apply()
        app.adminAlerts.notifyBackupFailed(cfg.id, cfg.name, reason)
    }

    companion object {
        private const val JOB_ID = 7001
        private const val CHECK_EVERY_MS = 3_600_000L
        private const val EMPTY_CONFIRM_MS = 2 * 60_000L
        private val working = AtomicBoolean(false)
    }
}

/** Lo despierta Android. Si corta el trabajo por tiempo, la copia sigue mientras la app siga viva. */
class AutoBackupJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread({
            try {
                JsCraftApp.instance.autoBackups.runDue()
            } finally {
                jobFinished(params, false)
            }
        }, "jscraft-copia-auto").start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
