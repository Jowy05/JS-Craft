package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.PregenProgress

/**
 * Lee lo que el motor escribe en el log, anclado a sus plantillas exactas. Un jugador puede meter
 * texto en el log con el chat, `/me`, `/msg` o el nombre de un mob, así que nunca se busca «en
 * cualquier parte» de la línea.
 */
object EngineLog {
    private const val RELAY_HOST = """(?:[a-z0-9-]+\.)*soulshale\.org"""
    private val captchaRegex = Regex("""^Tunnel: .*?(https://$RELAY_HOST(?::\d{1,5})?/[^\s"'<>]*captcha\?[^\s"'<>]+)""", RegexOption.IGNORE_CASE)
    private val onlineRegex = Regex("""^Tunnel online via (.+): players join (\S+) \(up to \d+ at once\)$""")
    private val doneRegex = Regex("""^Done \([\d.,]+\s*m?s\)!""")
    private val relayMsRegex = Regex("""(\d+)\s*ms""")
    private val worldgenRegex = Regex("""^Failed to start the server: .{0,120}cannot load world generation data: [a-z_/ ]{1,60} ([a-z0-9_.-]{1,64}):""")
    private val stoppedRegex = Regex("""^Tunnel stopped: (.+)$""")
    private val backupRegex = Regex("""^Backup saved to (?:.*/)?([^/]+) \([\d.]+s\)$""")

    fun captchaUrl(line: String): String? = captchaRegex.find(line)?.groupValues?.get(1)

    /** Dirección pública del túnel cuando el motor anuncia que ya está en línea. */
    fun tunnelAddress(line: String): String? =
        onlineRegex.find(line)?.groupValues?.get(2)?.takeIf { it.contains('.') && it.length <= 253 }

    fun tunnelRelayMs(line: String): Int? =
        onlineRegex.find(line)?.groupValues?.get(1)?.let { relayMsRegex.find(it) }?.groupValues?.get(1)?.toIntOrNull()

    /** El túnel se ha apagado o el relay lo ha rechazado: la dirección anterior ya no vale. */
    fun tunnelEnded(line: String): Boolean = line == "Tunnel off" || stoppedRegex.matches(line)

    /** El servicio solo deja estrenar unos pocos nombres al día desde cada red. */
    fun noMoreNamesToday(line: String): Boolean = stoppedRegex.find(line)?.groupValues?.get(1)?.startsWith(NO_MORE_NAMES) == true

    private const val NO_MORE_NAMES = "Too many new names"

    fun tunnelStopReason(line: String): String? = stoppedRegex.find(line)?.groupValues?.get(1)?.let { why ->
        when {
            why.startsWith("This name belongs to another server") -> "Esa dirección es ya de otro servidor. Elige otra en Conexión."
            why.startsWith(NO_MORE_NAMES) -> "Hoy ya no se pueden estrenar más direcciones desde tu red. De momento sale con la que da el servicio; mañana, al encenderlo, con la tuya."
            why.startsWith("This name is reserved") -> "Esa dirección no se puede usar. Elige otra en Conexión."
            why.contains("connected again", true) || why.contains("another connection", true) || why.contains("same key", true) ->
                "Hay otro servidor encendido con esta misma dirección."
            else -> why
        }
    }

    /** Nombre del archivo de una copia terminada, sin la ruta interna de la app. */
    fun backupFile(line: String): String? = backupRegex.find(line)?.groupValues?.get(1)

    /** Quién acaba de entrar y desde qué IP. Minecraft le pone una barra delante, y lo del otro lado de los dos puntos es su puerto. */
    fun cameFrom(line: String): Pair<String, String>? = cameFromRegex.find(line)?.let { it.groupValues[1] to it.groupValues[2] }

    private val cameFromRegex = Regex("""^(\S{1,32}?)\[/?\[?([0-9a-fA-F.:]{2,45})(?:%[^\s\[\]]{1,16})?]?:\d{1,5}] logged in with entity id """)

    /** Por qué no ha salido una copia. De las automáticas no se entera nadie más. */
    fun backupFailure(line: String): String? = backupFailedRegex.find(line)?.groupValues?.get(1)?.let { why ->
        if (why.contains("No space left", true) || why.contains("os error 28")) "No queda sitio en el móvil." else why
    }

    private val backupFailedRegex = Regex("""^Backup of level '[^']{1,64}' failed: (.{1,300})""")

    /** Nombre interno del datapack que impide generar el mundo, o null si el arranque falló por otra cosa. */
    fun brokenDatapack(line: String): String? =
        worldgenRegex.find(line)?.groupValues?.get(1)?.takeIf { it != "minecraft" }

    private val ownRegex = Regex("""^\[\d{2}:\d{2}:\d{2}] \[[^\]]+/[A-Z]+]: """)

    /** Lo que va delante de cada línea: la hora y quién la escribe. */
    val PREFIX = Regex("""^\[\d{2}:\d{2}:\d{2}\]\s*\[[^\]]+\]:\s*""")

    /**
     * Si la línea la empieza el motor. Lo que sigue a un salto de línea lo escribe sangrado y sin hora, porque puede
     * venir de un jugador (el nombre de un arma, por ejemplo): se enseña, pero no se interpreta.
     */
    fun isOwn(raw: String): Boolean = ownRegex.containsMatchIn(raw)

    fun isDone(line: String): Boolean = doneRegex.containsMatchIn(line)

    // Lo que el motor apunta cuando se atasca y mientras genera terreno por adelantado.
    private val behindRegex = Regex("""^Can't keep up! Is the server overloaded\? Running (\d{1,12})ms or \d{1,12} ticks behind$""")
    private val terrainWaitRegex =
        Regex("""^[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,128}: \d{1,9} synchronous chunk loads blocked the tick for (\d{1,12}) ms in the last minute$""")
    private val pregenRegex =
        Regex("""^Pregenerating ([a-z0-9_.:/-]{1,190}): (\d{1,3}\.\d)% \(\d+/\d+ chunks(?:, \d+ not loadable)?, [\d.]+ chunks/s(?:, about ([\dhms ]{2,24}) left)?, ([\d.]+ (?:B|KiB|MiB|GiB)) on disk\)$""")
    private val pregenEndRegex =
        Regex("""^Pregeneration of ([a-z0-9_.:/-]{1,190}) (?:(finished): \d+ chunks, ([\d.]+ (?:B|KiB|MiB|GiB)) on disk|cancelled after \d+ of \d+ chunks)$""")

    /** Lo que se ha retrasado el servidor en un parón: el motor lo escribe al acabar, si pasa de 2 s. */
    fun behindMs(line: String): Long? = behindRegex.find(line)?.groupValues?.get(1)?.toLongOrNull()

    /** Tiempo que el ciclo estuvo parado esperando terreno en el último minuto. */
    fun terrainWaitMs(line: String): Long? = terrainWaitRegex.find(line)?.groupValues?.get(1)?.toLongOrNull()

    fun pregenProgress(line: String): PregenProgress? {
        val (dimension, percent, left, disk) = pregenRegex.find(line)?.destructured ?: return null
        return PregenProgress(dimension, percent.toDoubleOrNull() ?: return null, durationSeconds(left), size(disk))
    }

    /** La pregeneración ha acabado: lo que ocupa en disco, o cadena vacía si se canceló. */
    fun pregenEnded(line: String): String? = pregenEndRegex.find(line)?.let { size(it.groupValues[3]) }

    /** El motor escribe `MiB`; en la app son MB. */
    private fun size(text: String) = text.replace("iB", "B")

    /** `1h 2m 3s`, como lo escribe el motor. */
    private fun durationSeconds(text: String): Long? {
        val parts = Regex("""(\d+)([dhms])""").findAll(text).toList()
        if (parts.isEmpty()) return null
        return parts.sumOf { (it.groupValues[1].toLongOrNull() ?: 0L) * when (it.groupValues[2]) { "d" -> 86_400L; "h" -> 3_600L; "m" -> 60L; else -> 1L } }
    }
}
