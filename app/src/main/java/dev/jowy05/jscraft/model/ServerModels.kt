package dev.jowy05.jscraft.model

enum class ServerProfile(val key: String, val label: String, val desc: String) {
    BALANCED("balanced", "Equilibrado", "Rendimiento estable y consumo moderado."),
    VANILLA("vanilla", "Vanilla", "Compatibilidad total tick a tick."),
    PERFORMANCE("performance", "Alto rendimiento", "Máximo ahorro de CPU y memoria.")
}

enum class WorldFormat(val key: String, val label: String, val desc: String) {
    SOULSHALE("soulshale", "Soulshale (.vwr)", "Formato nativo más rápido y compacto."),
    ANVIL("anvil", "Anvil", "Compatibilidad directa con Vanilla y PC.")
}

/** Qué lleva el servidor. Vanilla y Datapacks van con Soulshale; Mods, con el servidor original de Minecraft y Fabric. */
enum class ServerKind(val key: String, val label: String, val desc: String) {
    VANILLA("vanilla", "Vanilla", "Minecraft tal cual, sin nada añadido."),
    DATAPACKS("datapacks", "Datapacks", "Minecraft con los datapacks que traigas. Tus amigos entran sin instalar nada."),
    MODS("mods", "Mods", "Con los mods de Fabric que traigas. Tarda más en encenderse, y con algunos tus amigos tendrán que instalarlos también.")
}

/** Cómo entran los amigos que están fuera de casa. */
enum class OutsideAccess(val label: String, val desc: String) {
    DIRECT("Directa", "Entran derechos a tu casa, sin pasar por nadie. Hay que abrir un puerto en tu router, una sola vez. La dirección lleva dentro tu IP: dásela solo a tus amigos."),
    HOME("Solo en casa", "Solo entra quien esté en tu Wi-Fi. El servidor no deja pasar a nadie más."),
    TUNNEL("Por el túnel", "Sin tocar el router y sin enseñar tu IP, pero pasando por una máquina gratuita que paga otra persona: puede llenarse o dejar de funcionar. Úsala solo si no puedes abrir el puerto.");

    companion object {
        /** El túnel es el de Soulshale, y solo se usa con lo que es Soulshale tal cual. */
        fun of(kind: ServerKind): List<OutsideAccess> = if (kind == ServerKind.VANILLA) entries else listOf(DIRECT, HOME)
    }
}

/** Cómo va la entrada directa de un servidor encendido. [reachable]: si se llega desde fuera; `null` si no se ha podido mirar. [ip]: la de casa. */
data class DirectState(val address: String, val reachable: Boolean?, val note: String, val ip: String = "")

enum class ServerStatus {
    STOPPED,
    STARTING,
    ONLINE,
    SLEEPING,
    STOPPING,
    ERROR
}

data class ServerConfig(
    val id: String,
    val name: String,
    val kind: ServerKind = ServerKind.VANILLA,
    val motd: String = "Servidor JS-Craft",
    val gamemode: String = "survival",
    val difficulty: String = "normal",
    val hardcore: Boolean = false,
    val seed: String = "",
    val levelType: String = "minecraft:normal",
    val generateStructures: Boolean = true,
    val maxPlayers: Int = 8,
    val onlineMode: Boolean = true,
    val whitelist: Boolean = false,
    val enforceWhitelist: Boolean = false,
    val spawnProtection: Int = 0,
    val multiversion: String = "all",
    val javaPort: Int = 25565,
    val tunnelEnabled: Boolean = false,
    val tunnelName: String = "",
    /** Se ha avisado de que, abierto a internet y sin Modo Online, cualquiera puede entrar con el nombre de otro. */
    val tunnelConfirmOffline: Boolean = false,
    val directEnabled: Boolean = false,
    /** Lo de delante de la dirección directa. */
    val directName: String = "",
    /** Nombres de Minecraft por apuntar en la lista blanca en cuanto arranque: los de quien crea el servidor. */
    val guests: List<String> = emptyList(),
    val bedrockEnabled: Boolean = false,
    val bedrockPort: Int = 19132,
    val bedrockOnlineMode: Boolean = true,
    val bedrockPrefix: String = ".",
    val profile: ServerProfile = ServerProfile.BALANCED,
    val viewDistance: Int = 8,
    val simulationDistance: Int = 6,
    val computeThreads: Int = 3,
    val autoMemory: Boolean = true,
    val manualMemoryMb: Int = 768,
    val pauseWhenEmptySec: Int = 60,
    val releaseWhenEmpty: Boolean = true,
    val worldFormat: WorldFormat = WorldFormat.SOULSHALE,
    val backupIntervalMin: Int = 0,
    val backupKeep: Int = 5,
    val backupFormat: String = "incremental",
    val welcomeGreetingEnabled: Boolean = true,
    val welcomeGreetingEveryJoin: Boolean = false,
    val welcomeGreetingText: String = DEFAULT_WELCOME_GREETING,
    val resourcePackUrl: String = "",
    val resourcePackSha1: String = "",
    val resourcePackRequired: Boolean = false,
    val resourcePackPrompt: String = "",
    val resourcePackLocalFile: String = ""
) {
    val outside: OutsideAccess
        get() = if (tunnelEnabled) OutsideAccess.TUNNEL else if (directEnabled) OutsideAccess.DIRECT else OutsideAccess.HOME

    fun withOutside(way: OutsideAccess): ServerConfig = copy(tunnelEnabled = way == OutsideAccess.TUNNEL, directEnabled = way == OutsideAccess.DIRECT)

    companion object {
        const val MAX_PLAYERS_LIMIT = 100
        const val DEFAULT_WELCOME_GREETING = "Bienvenido al server gracias por confiar en JS-Servers"
    }
}

data class ActivityEvent(
    val time: String,
    val title: String,
    val subtitle: String? = null,
    val kind: String = "info",
    val copyText: String? = null
)

data class ConsoleLine(
    val time: String,
    val text: String
)

data class PlayerRecord(
    val name: String,
    val uuid: String = "",
    val isOp: Boolean = false,
    val opLevel: Int = 4,
    val opCaseMismatch: Boolean = false,
    val opStoredName: String? = null,
    val isWhitelisted: Boolean = false,
    val isBanned: Boolean = false,
    val isOnline: Boolean = false,
    val onlineSince: String? = null,
    val pingMs: Int = -1,
    val clientVersion: String = "",
    val dimension: String = ""
)

data class SuggestionResult(
    val start: Int,
    val suggestions: List<String>
)

data class DeviceTelemetry(
    val availRamMb: Int = 0,
    val totalRamMb: Int = 0,
    val batteryPct: Int = 0,
    val batteryTempC: Float = 0f,
    val batteryPlugged: Boolean = false,
    val batteryCharging: Boolean = false,
    val batteryCurrentMa: Int = 0,
    val batteryChargeMah: Int = 0,
    val batteryFullMah: Int = 4000,
    val batteryRemainingMin: Int = -1,
    val batteryMeasuredLive: Boolean = false,
    val batteryMethod: String = "",
    val localIp: String = "127.0.0.1",
    /** Estado térmico de Android (0 normal … 3 grave … 6 apagado); mide el chip, no solo la batería. */
    val thermalStatus: Int = 0,
    /** Enchufado, pero el cargador no da abasto y el porcentaje sigue bajando. */
    val batteryDraining: Boolean = false,
    /** Con el ahorro de energía puesto el procesador va más lento, y el servidor con él. */
    val powerSave: Boolean = false
) {
    fun formatRemainingTime(includeTag: Boolean = false): String {
        if (batteryRemainingMin <= 0) return "Calculando…"
        val hours = batteryRemainingMin / 60
        val mins = batteryRemainingMin % 60
        val prefix = if (batteryMeasuredLive) "~" else "≈"
        val core = when {
            hours >= 48 -> "${prefix}+48 h"
            hours > 0 && mins > 0 -> "${prefix}${hours} h ${mins} min"
            hours > 0 -> "${prefix}${hours} h"
            else -> "${prefix}${mins} min"
        }
        return if (includeTag && !batteryMeasuredLive) "$core (est.)" else core
    }

    fun formatBatteryHeadline(): String {
        val dur = formatRemainingTime()
        return when {
            batteryPlugged && batteryPct >= 100 -> "100 % · Enchufado ($dur sin cable)"
            batteryPlugged -> "$batteryPct % · Cargando ($dur sin cable)"
            else -> "$batteryPct % · $dur sin enchufar"
        }
    }

    fun formatCurrentSummary(): String {
        val capPart = if (batteryChargeMah > 0 && batteryFullMah > 0) {
            "$batteryChargeMah / $batteryFullMah mAh"
        } else if (batteryChargeMah > 0) {
            "$batteryChargeMah mAh"
        } else {
            ""
        }
        val currPart = when {
            batteryPlugged && batteryCurrentMa >= 35 -> "Cargando a $batteryCurrentMa mA"
            batteryPlugged && batteryPct >= 99 -> "Carga completa"
            batteryPlugged -> "Enchufado"
            batteryCurrentMa >= 20 -> "Descarga: $batteryCurrentMa mA"
            else -> ""
        }
        return listOf(currPart, capPart).filter { it.isNotEmpty() }.joinToString(" · ")
    }
}

data class PowerCostEstimate(
    val drawMa: Int,
    val phoneWatts: Double,
    val wallWatts: Double,
    val kwhPerDay: Double,
    val kwhPerMonth: Double,
    val eurPerDay: Double,
    val eurPerMonth: Double,
    val eurPerYear: Double,
    val priceEurKwh: Double,
    val hoursPerDay: Int,
    val isCalibrated: Boolean
)

data class StorageBreakdown(
    val worldBytes: Long = 0L,
    val previousWorldsBytes: Long = 0L,
    val previousWorldsCount: Int = 0,
    val backupsBytes: Long = 0L,
    val logsBytes: Long = 0L,
    val sharedCacheBytes: Long = 0L,
    val deviceFreeBytes: Long = 0L,
    val backupCount: Int = 0,
    val logCount: Int = 0
)

enum class HealthStatus {
    OK,
    WARN,
    ERROR
}

data class HealthCheckItem(
    val title: String,
    val detail: String,
    val status: HealthStatus
)

data class PlayerPosition(
    val name: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val dimension: String = "overworld",
    val pingMs: Int = -1,
    val isOp: Boolean = false
)

data class CuratedSeed(
    val name: String,
    val seed: String,
    val description: String
)

data class Waypoint(
    val id: String,
    val name: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val dimension: String = "overworld"
)

data class IpBanRecord(
    val ip: String,
    val reason: String = "",
    val created: String = "",
    val source: String = ""
)

data class BossBarState(
    val active: Boolean = false,
    val title: String = "",
    val color: String = "purple",
    val style: String = "progress",
    val progressPct: Int = 100
)

data class PlayerStatsEntry(
    val uuid: String,
    val name: String,
    val playTimeMinutes: Int,
    val blocksMined: Long,
    val diamondsMined: Long,
    val mobKills: Long,
    val deaths: Long,
    val distanceMeters: Long
)

data class TelemetrySample(
    val timestampMs: Long,
    val serverId: String,
    val tps: Float,
    val serverRamMb: Int,
    val availRamMb: Int,
    val players: Int,
    val tempC: Float,
    val batteryPct: Int,
    val batteryPlugged: Boolean,
    val drawMa: Int,
    val wallWatts: Float,
    /** Retrasos del servidor desde la muestra anterior, y el peor. -1: las muestras de antes de la 0.6.3 no lo dicen. */
    val lags: Int = 0,
    val worstLagMs: Long = 0L
)

data class HistorySummary(
    val sampleCount: Int = 0,
    val avgTps: Float = 0f,
    val minTps: Float = 0f,
    val maxPlayers: Int = 0,
    val avgRamMb: Int = 0,
    val maxRamMb: Int = 0,
    val avgTempC: Float = 0f,
    val maxTempC: Float = 0f,
    val avgBatteryPct: Int = 0,
    val minBatteryPct: Int = 0,
    val avgDrawMa: Int = 0,
    val avgWallWatts: Float = 0f,
    val estimatedWh: Double = 0.0,
    val estimatedEur: Double = 0.0,
    val lags: Int = 0,
    val worstLagMs: Long = 0L
)

/** Una racha de parones del servidor: los que van seguidos se cuentan juntos. */
data class LagInfo(
    val count: Int = 0,
    val worstMs: Long = 0L,
    /** Tiempo que el juego estuvo parado esperando a que se generara o cargara terreno. */
    val terrainMs: Long = 0L,
    val lastMs: Long = 0L,
    val lastTime: String = "",
    val sinceMs: Long = 0L,
    val lastAtMs: Long = 0L
)

/** Avance de la pregeneración, según lo apunta el motor cada 30 s. */
data class PregenProgress(
    val dimension: String,
    val percent: Double,
    val secondsLeft: Long?,
    val disk: String,
    /** Cuándo llegó. En pausa el motor deja de escribirlo. */
    val atMs: Long = 0L
) {
    fun isPaused(nowMs: Long): Boolean = nowMs - atMs > 75_000L
}

data class ServerRuntimeState(
    val serverId: String,
    val status: ServerStatus = ServerStatus.STOPPED,
    val startPercent: Int = 0,
    val startStep: String = "",
    val tps: Double = 20.0,
    val msptMean: Double = 0.0,
    val msptP95: Double = 0.0,
    val chunks: Int = 0,
    val entities: Int = 0,
    val onlineCount: Int = 0,
    val maxPlayers: Int = 8,
    val onlinePlayers: List<String> = emptyList(),
    val onlineSinceMap: Map<String, String> = emptyMap(),
    val serverRamMb: Int = 0,
    /** Con qué dirección se entra ahora mismo desde fuera, por el túnel o directa. */
    val tunnelAddress: String = "",
    val tunnelRelayMs: Int = -1,
    val tunnelCaptchaUrl: String? = null,
    /** Por qué el servicio del túnel no le da su dirección. La que hay guardada no vale. */
    val tunnelProblem: String? = null,
    val direct: DirectState? = null,
    /** No es de entrada directa, pero desde fuera se llega: el puerto sigue abierto en el router. */
    val leftOpen: Boolean = false,
    val tpsHistory: List<Float> = emptyList(),
    val activityEvents: List<ActivityEvent> = emptyList(),
    val consoleLines: List<ConsoleLine> = emptyList(),
    val lastError: String? = null,
    val uptimeMinutes: Int = 0,
    val thermalThrottled: Boolean = false,
    val crashRestartCount: Int = 0,
    val panicModeActive: Boolean = false,
    val nightModeActive: Boolean = false,
    val shutdownAtMs: Long = 0L,
    val idleShutdownMinutes: Int = 0,
    val activeBossBar: BossBarState = BossBarState(),
    /** Desde cuándo no contesta el motor (0 = contesta): el ciclo en curso no ha terminado. */
    val silentSinceMs: Long = 0L,
    val lag: LagInfo = LagInfo(),
    val pregen: PregenProgress? = null
)
