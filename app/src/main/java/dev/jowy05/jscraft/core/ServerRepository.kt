package dev.jowy05.jscraft.core

import android.content.Context
import android.net.Uri
import android.system.Os
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerProfile
import dev.jowy05.jscraft.model.WorldFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

class ServerRepository(private val context: Context) {
    val serversRoot: File
        get() = File(context.filesDir, "servers").apply { mkdirs() }

    val sharedCacheDir: File
        get() = File(context.filesDir, "shared_cache").apply { mkdirs() }

    fun serverDir(id: String): File = File(serversRoot, id)

    fun listServers(): List<ServerConfig> {
        val dirs = serversRoot.listFiles { f -> f.isDirectory && File(f, "jscraft.json").exists() }
            ?: return emptyList()
        return dirs.mapNotNull { loadServer(it.name) }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun loadServer(id: String): ServerConfig? {
        val dir = serverDir(id)
        val metaFile = File(dir, "jscraft.json")
        if (!metaFile.exists()) return null
        return try {
            val j = JSONObject(metaFile.readText())
            ServerConfig(
                id = id,
                name = j.optString("name", id),
                motd = j.optString("motd", "Servidor JS-Craft"),
                gamemode = j.optString("gamemode", "survival"),
                difficulty = j.optString("difficulty", "normal"),
                hardcore = j.optBoolean("hardcore", false),
                seed = j.optString("seed", ""),
                levelType = j.optString("levelType", "minecraft:normal"),
                generateStructures = j.optBoolean("generateStructures", true),
                maxPlayers = j.optInt("maxPlayers", 8),
                onlineMode = j.optBoolean("onlineMode", true),
                whitelist = j.optBoolean("whitelist", false),
                enforceWhitelist = j.optBoolean("enforceWhitelist", false),
                spawnProtection = j.optInt("spawnProtection", 0),
                multiversion = j.optString("multiversion", "all"),
                javaPort = j.optInt("javaPort", 25565),
                tunnelEnabled = j.optBoolean("tunnelEnabled", false),
                tunnelName = j.optString("tunnelName", ""),
                tunnelConfirmOffline = j.optBoolean("tunnelConfirmOffline", false),
                bedrockEnabled = j.optBoolean("bedrockEnabled", false),
                bedrockPort = j.optInt("bedrockPort", 19132),
                bedrockOnlineMode = j.optBoolean("bedrockOnlineMode", true),
                bedrockPrefix = j.optString("bedrockPrefix", "."),
                profile = ServerProfile.entries.firstOrNull { it.key == j.optString("profile") }
                    ?: ServerProfile.BALANCED,
                viewDistance = j.optInt("viewDistance", 8),
                simulationDistance = j.optInt("simulationDistance", 6),
                computeThreads = j.optInt("computeThreads", 3),
                autoMemory = j.optBoolean("autoMemory", true),
                manualMemoryMb = j.optInt("manualMemoryMb", 768),
                pauseWhenEmptySec = j.optInt("pauseWhenEmptySec", 60),
                releaseWhenEmpty = j.optBoolean("releaseWhenEmpty", true),
                worldFormat = WorldFormat.entries.firstOrNull { it.key == j.optString("worldFormat") }
                    ?: WorldFormat.SOULSHALE,
                backupIntervalMin = j.optInt("backupIntervalMin", 0),
                backupKeep = j.optInt("backupKeep", 5),
                backupFormat = j.optString("backupFormat", "incremental")
            )
        } catch (_: Exception) {
            null
        }
    }

    fun nextFreePort(): Int {
        val used = listServers().map { it.javaPort }.toSet()
        var p = 25565
        while (p in used && p < 25650) p++
        return p
    }

    fun slugify(name: String): String {
        val base = name.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifEmpty { "servidor" }
            .take(28)
        var candidate = base
        var idx = 2
        while (serverDir(candidate).exists()) {
            candidate = "$base-$idx"
            idx++
        }
        return candidate
    }

    fun saveServer(config: ServerConfig) {
        val dir = serverDir(config.id).apply { mkdirs() }
        ensureSharedCacheLink(dir)

        val j = JSONObject().apply {
            put("name", config.name)
            put("motd", config.motd)
            put("gamemode", config.gamemode)
            put("difficulty", config.difficulty)
            put("hardcore", config.hardcore)
            put("seed", config.seed)
            put("levelType", config.levelType)
            put("generateStructures", config.generateStructures)
            put("maxPlayers", config.maxPlayers)
            put("onlineMode", config.onlineMode)
            put("whitelist", config.whitelist)
            put("enforceWhitelist", config.enforceWhitelist)
            put("spawnProtection", config.spawnProtection)
            put("multiversion", config.multiversion)
            put("javaPort", config.javaPort)
            put("tunnelEnabled", config.tunnelEnabled)
            put("tunnelName", config.tunnelName)
            put("tunnelConfirmOffline", config.tunnelConfirmOffline)
            put("bedrockEnabled", config.bedrockEnabled)
            put("bedrockPort", config.bedrockPort)
            put("bedrockOnlineMode", config.bedrockOnlineMode)
            put("bedrockPrefix", config.bedrockPrefix)
            put("profile", config.profile.key)
            put("viewDistance", config.viewDistance)
            put("simulationDistance", config.simulationDistance)
            put("computeThreads", config.computeThreads)
            put("autoMemory", config.autoMemory)
            put("manualMemoryMb", config.manualMemoryMb)
            put("pauseWhenEmptySec", config.pauseWhenEmptySec)
            put("releaseWhenEmpty", config.releaseWhenEmpty)
            put("worldFormat", config.worldFormat.key)
            put("backupIntervalMin", config.backupIntervalMin)
            put("backupKeep", config.backupKeep)
            put("backupFormat", config.backupFormat)
        }
        File(dir, "jscraft.json").writeText(j.toString(2))
        writeEula(dir)
        writeServerProperties(dir, config)
        writeSoulshaleToml(dir, config)
    }

    fun deleteServer(id: String): Boolean {
        return serverDir(id).deleteRecursively()
    }

    fun ensureSharedCacheLink(serverDir: File) {
        val link = File(serverDir, "cache")
        if (!link.exists()) {
            try {
                Os.symlink(sharedCacheDir.absolutePath, link.absolutePath)
            } catch (_: Throwable) {
                link.mkdirs()
            }
        }
    }

    private fun writeEula(dir: File) {
        File(dir, "eula.txt").writeText(
            "# Accepted via JS-Craft (https://aka.ms/MinecraftEULA)\neula=true\n"
        )
    }

    private fun writeServerProperties(dir: File, c: ServerConfig) {
        val sb = StringBuilder()
        sb.appendLine("# Generated by JS-Craft")
        sb.appendLine("motd=${c.motd.replace("\n", " ")}")
        sb.appendLine("gamemode=${c.gamemode}")
        sb.appendLine("difficulty=${c.difficulty}")
        sb.appendLine("hardcore=${c.hardcore}")
        sb.appendLine("level-name=world")
        sb.appendLine("level-seed=${c.seed}")
        sb.appendLine("level-type=${c.levelType}")
        sb.appendLine("generate-structures=${c.generateStructures}")
        sb.appendLine("max-players=${c.maxPlayers}")
        sb.appendLine("online-mode=${c.onlineMode}")
        sb.appendLine("white-list=${c.whitelist}")
        sb.appendLine("enforce-whitelist=${c.enforceWhitelist}")
        sb.appendLine("spawn-protection=${c.spawnProtection}")
        sb.appendLine("server-port=${c.javaPort}")
        sb.appendLine("view-distance=${c.viewDistance}")
        sb.appendLine("simulation-distance=${c.simulationDistance}")
        sb.appendLine("pause-when-empty-seconds=${c.pauseWhenEmptySec}")
        sb.appendLine("enforce-secure-profile=${c.onlineMode}")
        sb.appendLine("op-permission-level=4")
        sb.appendLine("function-permission-level=2")
        sb.appendLine("enable-status=true")
        sb.appendLine("sync-chunk-writes=true")
        File(dir, "server.properties").writeText(sb.toString())
    }

    private fun writeSoulshaleToml(dir: File, c: ServerConfig) {
        val releaseLine = if (c.releaseWhenEmpty) "60" else "\"disabled\""
        val backupIntervalLine = if (c.backupIntervalMin > 0) "${c.backupIntervalMin}" else "\"disabled\""
        val tunnelEscaped = c.tunnelName.trim().lowercase(Locale.ROOT).replace("\"", "")
        val prefixEscaped = c.bedrockPrefix.replace("\"", "")
        val toml = """
            # Generated by JS-Craft
            profile = "${c.profile.key}"

            [admin]
            control-socket = "@jscraft-${c.id}"

            [performance.threads]
            compute = ${c.computeThreads}

            [performance.budget]
            cpu = ${c.computeThreads}.0
            memory = ${if (c.autoMemory) 0 else c.manualMemoryMb}

            [performance.memory]
            release-when-empty = $releaseLine

            [performance.sleep]
            after = "disabled"

            [storage]
            world-format = "${c.worldFormat.key}"

            [backup]
            interval = $backupIntervalLine
            keep = ${c.backupKeep}
            format = "${c.backupFormat}"

            [multiversion]
            versions = "${c.multiversion}"

            [bedrock]
            enabled = ${c.bedrockEnabled}
            port = ${c.bedrockPort}
            online-mode = ${c.bedrockOnlineMode}
            name-prefix = "$prefixEscaped"

            [tunnel]
            enabled = ${c.tunnelEnabled}
            name = "$tunnelEscaped"

            [updates]
            check = false
            auto-update = false

            [plugins]
            enabled = false
        """.trimIndent() + "\n"
        File(dir, "soulshale.toml").writeText(toml)
    }

    fun listDatapacks(id: String): List<File> {
        val dpDir = File(serverDir(id), "world/datapacks")
        if (!dpDir.exists()) return emptyList()
        return dpDir.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: emptyList()
    }

    fun importDatapack(id: String, uri: Uri, displayName: String): File? {
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".zip", true)) it else "$it.zip" }
        val dpDir = File(serverDir(id), "world/datapacks").apply { mkdirs() }
        val target = File(dpDir, safeName)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output -> input.copyTo(output) }
            }
            target
        } catch (_: Exception) {
            null
        }
    }

    fun listBackups(id: String): List<File> {
        val bDir = File(serverDir(id), "backups")
        if (!bDir.exists()) return emptyList()
        return bDir.listFiles()
            ?.filter { !it.name.startsWith(".") && it.name != "exports" }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun loadOfflineLists(id: String): List<PlayerRecord> {
        val dir = serverDir(id)
        val map = LinkedHashMap<String, PlayerRecord>()

        fun readArray(fileName: String, onObj: (JSONObject) -> Unit) {
            val f = File(dir, fileName)
            if (!f.exists()) return
            try {
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(onObj)
                }
            } catch (_: Exception) {
            }
        }

        readArray("ops.json") { o ->
            val name = o.optString("name")
            if (name.isNotEmpty()) {
                val cur = map[name.lowercase(Locale.ROOT)] ?: PlayerRecord(name, o.optString("uuid"))
                map[name.lowercase(Locale.ROOT)] = cur.copy(isOp = true, opLevel = o.optInt("level", 4))
            }
        }
        readArray("whitelist.json") { o ->
            val name = o.optString("name")
            if (name.isNotEmpty()) {
                val cur = map[name.lowercase(Locale.ROOT)] ?: PlayerRecord(name, o.optString("uuid"))
                map[name.lowercase(Locale.ROOT)] = cur.copy(isWhitelisted = true)
            }
        }
        readArray("banned-players.json") { o ->
            val name = o.optString("name")
            if (name.isNotEmpty()) {
                val cur = map[name.lowercase(Locale.ROOT)] ?: PlayerRecord(name, o.optString("uuid"))
                map[name.lowercase(Locale.ROOT)] = cur.copy(isBanned = true)
            }
        }
        return map.values.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun worldSizeBytes(id: String): Long {
        val worldDir = File(serverDir(id), "world")
        if (!worldDir.exists()) return 0L
        return worldDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
