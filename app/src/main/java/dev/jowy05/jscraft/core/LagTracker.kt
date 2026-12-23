package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.LagInfo
import java.util.Locale

/**
 * Cuenta los parones de un servidor. El motor mide los TPS con los ciclos ya terminados y nunca pasa de 20:
 * durante un parón no contesta, y después vuelve a dar 20 enseguida. Lo que queda son dos líneas de su registro
 * ([EngineLog.behindMs] y [EngineLog.terrainWaitMs]) y, como la primera sale una vez cada 15 s como mucho, lo que
 * tardó en contestar. Aquí se juntan los que van seguidos.
 */
class LagTracker {
    private var info = LagInfo()
    private val recent = ArrayDeque<Long>()
    private var lastAlertMs = 0L
    private var sampleCount = 0
    private var sampleWorstMs = 0L
    private var lastLateAtMs = 0L
    /** El último retraso se ha contado por lo que tardó en contestar, y esto es lo que se le ha puesto. */
    private var guessedMs = 0L

    /** Desde que arrancó: retrasos, el peor y lo que ha esperado por terreno. Para las mediciones. */
    @get:Synchronized
    var total = LagInfo()
        private set

    /**
     * Suma un retraso ([lateMs]) o una espera de terreno ([terrainMs]) a la racha, o empieza otra. Con [guessed] el
     * retraso sale de lo que tardó en contestar; si no, lo ha escrito el motor.
     */
    @Synchronized
    fun add(lateMs: Long, terrainMs: Long, nowMs: Long, time: String, guessed: Boolean = false): LagInfo {
        val late = lateMs > 0
        if (late && !guessed && guessedMs > 0 && nowMs - lastLateAtMs < ENGINE_MUTE_MS + lateMs) {
            // El motor se calla 15 s entre dos avisos y luego escribe el retraso que arrastra: es el que ya se contó.
            val more = (lateMs - guessedMs).coerceAtLeast(0L)
            guessedMs = 0L
            info = info.copy(worstMs = maxOf(info.worstMs, lateMs), lastMs = info.lastMs + more)
            total = total.copy(worstMs = maxOf(total.worstMs, lateMs), lastMs = total.lastMs + more)
            sampleWorstMs = maxOf(sampleWorstMs, lateMs)
            return info
        }
        total = plus(total, late, lateMs, terrainMs, nowMs, time)
        // El motor suma las esperas de todo un minuto: muchas cortas no se notan.
        if (!late && terrainMs < MIN_TERRAIN_MS) return info
        val sameBurst = info.lastAtMs > 0 && nowMs - info.lastAtMs in 0 until BURST_GAP_MS
        info = plus(if (sameBurst) info else LagInfo(sinceMs = nowMs), late, lateMs, terrainMs, nowMs, time)
        if (late) {
            lastLateAtMs = nowMs
            guessedMs = if (guessed) lateMs else 0L
            recent.addLast(nowMs)
            sampleCount++
            sampleWorstMs = maxOf(sampleWorstMs, lateMs)
        }
        return info
    }

    private fun plus(to: LagInfo, late: Boolean, lateMs: Long, terrainMs: Long, nowMs: Long, time: String) = to.copy(
        count = to.count + if (late) 1 else 0,
        worstMs = maxOf(to.worstMs, lateMs),
        terrainMs = to.terrainMs + terrainMs,
        lastMs = if (late) lateMs else to.lastMs,
        lastAtMs = nowMs,
        lastTime = if (late) time else to.lastTime
    )

    /** ¿Ya consta algún retraso desde ese momento? */
    @Synchronized
    fun lateSince(ms: Long): Boolean = lastLateAtMs >= ms

    /** ¿Toca avisar? Con gente dentro, un retraso largo o varios seguidos, y no más de una vez cada 10 minutos. */
    @Synchronized
    fun alertDue(players: Int, nowMs: Long): Boolean {
        while (recent.isNotEmpty() && nowMs - recent.first() > BURST_GAP_MS) recent.removeFirst()
        if (players <= 0 || recent.isEmpty() || (info.lastMs < LONG_LAG_MS && recent.size < MANY_LAGS)) return false
        if (lastAlertMs != 0L && nowMs - lastAlertMs < ALERT_COOLDOWN_MS) return false
        lastAlertMs = nowMs
        return true
    }

    @Synchronized
    fun hasPending(): Boolean = sampleCount > 0

    /** Retrasos y el peor desde la vez anterior que se pidieron, para el histórico. */
    @Synchronized
    fun takeSample(): Pair<Int, Long> = (sampleCount to sampleWorstMs).also {
        sampleCount = 0
        sampleWorstMs = 0L
    }

    companion object {
        const val BURST_GAP_MS = 5 * 60_000L
        const val ALERT_COOLDOWN_MS = 10 * 60_000L
        const val LONG_LAG_MS = 5_000L
        const val MANY_LAGS = 3
        const val MIN_TERRAIN_MS = 5_000L
        /** Entre dos avisos del motor pasan al menos 15 s; con margen por si va atrasado. */
        const val ENGINE_MUTE_MS = 20_000L

        fun seconds(ms: Long): String =
            if (ms >= 60_000) "${ms / 60_000} min ${ms / 1000 % 60} s" else String.format(Locale.US, "%.1f s", ms / 1000.0)

        /** Para el resumen del histórico. */
        fun summary(count: Int, worstMs: Long): String = when {
            count < 0 -> "sin datos"
            count == 0 -> "ninguno"
            else -> "$count, el peor ${seconds(worstMs)}"
        }

        fun title(lag: LagInfo): String = when (lag.count) {
            0 -> "El servidor se paró a esperar terreno"
            1 -> "El servidor se retrasó ${seconds(lag.worstMs)}"
            else -> "El servidor se retrasó ${lag.count} veces"
        }

        fun detail(lag: LagInfo): String = listOfNotNull(
            if (lag.count > 1) "El peor, ${seconds(lag.worstMs)}" else null,
            if (lag.terrainMs >= MIN_TERRAIN_MS) "${seconds(lag.terrainMs)} esperando terreno nuevo" else null
        ).joinToString(" · ").ifEmpty { "Los jugadores lo notan como un tirón" }
    }
}
