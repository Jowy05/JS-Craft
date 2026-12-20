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
    val tunnelConfirmOffline: Boolean = false,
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
    val backupFormat: String = "incremental"
)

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
    val isWhitelisted: Boolean = false,
    val isBanned: Boolean = false,
    val isOnline: Boolean = false,
    val onlineSince: String? = null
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
    val batteryRemainingMin: Int = -1,
    val batteryMeasuredLive: Boolean = false,
    val localIp: String = "127.0.0.1"
) {
    fun formatRemainingTime(): String {
        if (batteryRemainingMin <= 0) return "Calculando…"
        val hours = batteryRemainingMin / 60
        val mins = batteryRemainingMin % 60
        val prefix = if (batteryMeasuredLive) "~" else "≈"
        return when {
            hours >= 48 -> "${prefix}+48 h"
            hours > 0 && mins > 0 -> "${prefix}${hours} h ${mins} min"
            hours > 0 -> "${prefix}${hours} h"
            else -> "${prefix}${mins} min"
        }
    }

    fun formatBatteryHeadline(): String {
        val dur = formatRemainingTime()
        return when {
            batteryPlugged && batteryPct >= 100 -> "100 % · Enchufado ($dur sin cable)"
            batteryPlugged -> "$batteryPct % · Cargando ($dur sin cable)"
            else -> "$batteryPct % · $dur sin enchufar"
        }
    }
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
    val tunnelAddress: String = "",
    val tunnelRelayMs: Int = -1,
    val tunnelCaptchaUrl: String? = null,
    val tpsHistory: List<Float> = emptyList(),
    val activityEvents: List<ActivityEvent> = emptyList(),
    val consoleLines: List<ConsoleLine> = emptyList(),
    val lastError: String? = null,
    val uptimeMinutes: Int = 0
)
