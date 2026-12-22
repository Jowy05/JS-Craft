package dev.jowy05.jscraft.core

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
    private val backupFailedRegex = Regex("""^Backup of level '.{1,64}' failed: (.+)$""")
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

    fun tunnelStopReason(line: String): String? = stoppedRegex.find(line)?.groupValues?.get(1)

    /** Por qué ha fallado una copia, también las que hace el motor por su cuenta. */
    fun backupFailure(line: String): String? = backupFailedRegex.find(line)?.groupValues?.get(1)

    /** Nombre interno del datapack que impide generar el mundo, o null si el arranque falló por otra cosa. */
    fun brokenDatapack(line: String): String? =
        worldgenRegex.find(line)?.groupValues?.get(1)?.takeIf { it != "minecraft" }

    /** Nombre del archivo de una copia terminada, sin la ruta interna de la app. */
    fun backupFile(line: String): String? = backupRegex.find(line)?.groupValues?.get(1)

    fun isDone(line: String): Boolean = doneRegex.containsMatchIn(line)
}
