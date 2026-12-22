package dev.jowy05.jscraft.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.StatFs
import android.system.Os
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.IpBanRecord
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerProfile
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.StorageBreakdown
import dev.jowy05.jscraft.model.Waypoint
import dev.jowy05.jscraft.model.WorldFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class ServerRepository(private val context: Context) {
    /** Protege «arrancar» frente a «importar / restaurar / borrar» el mismo servidor. */
    val lifecycleLock = Any()
    private val busy = HashMap<String, String>()
    private val metaLock = Any()

    /** Lo pone [ServerManager]: indica si el motor de ese servidor está en marcha (o arrancando). */
    @Volatile
    var isServerActive: (String) -> Boolean = { false }

    fun busyReason(id: String): String? = synchronized(lifecycleLock) { busy[id] }

    /**
     * Reserva en exclusiva los ficheros de un servidor detenido. Devuelve `null` si ya está
     * reservado, o el mensaje de por qué no se puede.
     */
    fun acquireStopped(id: String, reason: String): String? = synchronized(lifecycleLock) {
        busy[id]?.let { return "Espera a que termine: $it" }
        if (isServerActive(id)) return "Detén el servidor primero"
        busy[id] = reason
        null
    }

    fun release(id: String) {
        synchronized(lifecycleLock) { busy.remove(id) }
    }

    /** Borra lo que una descarga, subida o importación dejó a medias al cerrarse la app. */
    fun sweepLeftoversAsync() {
        // La lista se toma ya, antes de que empiece ninguna operación nueva; el borrado va aparte.
        val dirs = listOf(serversRoot) + serversRoot.listFiles().orEmpty().filter { it.isDirectory && isValidServerId(it.name) }
        val junk = dirs.flatMap { d ->
            d.listFiles().orEmpty().filter { f -> LEFTOVER_PREFIXES.any { f.name.startsWith(it) } || (f.name.startsWith(".") && f.name.endsWith(".tmp")) }
        }
        if (junk.isNotEmpty()) Thread { junk.forEach { SafeFiles.deleteTree(it) } }.start()
    }

    val serversRoot: File
        get() = File(context.filesDir, "servers").apply { mkdirs() }

    val sharedCacheDir: File
        get() = File(context.filesDir, "shared_cache").apply { mkdirs() }

    fun serverDir(id: String): File {
        require(isValidServerId(id)) { "ID de servidor inválido: $id" }
        return File(serversRoot, id)
    }

    fun listServers(): List<ServerConfig> {
        val dirs = serversRoot.listFiles { f -> f.isDirectory && isValidServerId(f.name) && File(f, "jscraft.json").exists() }
            ?: return emptyList()
        return dirs.mapNotNull { loadServer(it.name) }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    /**
     * One-time migration for v0.3.0: enables external network access (Soulshale tunnel)
     * by default on every existing server so friends outside LAN can join right away.
     */
    fun migrateEnableTunnelByDefault(prefs: AppPrefs): Int {
        if (prefs.migratedDefaultTunnelV030) return 0
        var updated = 0
        for (cfg in listServers()) {
            if (!cfg.tunnelEnabled) {
                saveServer(
                    cfg.copy(
                        tunnelEnabled = true,
                        tunnelConfirmOffline = !cfg.onlineMode
                    )
                )
                updated++
            }
        }
        prefs.migratedDefaultTunnelV030 = true
        return updated
    }

    fun loadServer(id: String): ServerConfig? {
        if (!isValidServerId(id)) return null
        val dir = serverDir(id)
        val metaFile = File(dir, "jscraft.json")
        if (!metaFile.exists()) return null
        return try {
            parseConfig(id, JSONObject(metaFile.readText()))
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Guarda solo lo que se cambió en un formulario. [base] es la configuración con la que se abrió:
     * lo que haya cambiado mientras tanto por otro lado (lista blanca desde la consola, formato al
     * importar un mundo…) se respeta.
     */
    fun applyChanges(base: ServerConfig, edited: ServerConfig): ServerConfig {
        val current = loadServer(base.id) ?: edited
        val from = configJson(base)
        val to = configJson(edited)
        val out = configJson(current)
        for (k in to.keys()) if (to.get(k) != from.opt(k)) out.put(k, to.get(k))
        return parseConfig(base.id, out).also { saveServer(it) }
    }

    private fun parseConfig(id: String, j: JSONObject): ServerConfig {
        val rawGm = j.optString("gamemode", "survival").lowercase(Locale.ROOT)
        val safeGm = if (rawGm in setOf("survival", "creative", "adventure", "spectator")) rawGm else "survival"
        val rawDiff = j.optString("difficulty", "normal").lowercase(Locale.ROOT)
        val safeDiff = if (rawDiff in setOf("peaceful", "easy", "normal", "hard")) rawDiff else "normal"
        return ServerConfig(
            id = id,
            name = sanitizeSingleLine(j.optString("name", id)).ifEmpty { id }.take(64),
            motd = sanitizeSingleLine(j.optString("motd", "Servidor JS-Craft")).ifEmpty { "Servidor JS-Craft" }.take(160),
            gamemode = safeGm,
            difficulty = safeDiff,
            hardcore = j.optBoolean("hardcore", false),
            seed = sanitizeSingleLine(j.optString("seed", "")).take(64),
            levelType = sanitizeSingleLine(j.optString("levelType", "minecraft:normal")).ifEmpty { "minecraft:normal" }.take(64),
            generateStructures = j.optBoolean("generateStructures", true),
            maxPlayers = j.optInt("maxPlayers", 8).coerceIn(1, ServerConfig.MAX_PLAYERS_LIMIT),
            onlineMode = j.optBoolean("onlineMode", true),
            whitelist = j.optBoolean("whitelist", false),
            enforceWhitelist = j.optBoolean("enforceWhitelist", false),
            spawnProtection = j.optInt("spawnProtection", 0).coerceIn(0, 256),
            multiversion = sanitizeSingleLine(j.optString("multiversion", "all")).ifEmpty { "all" }.take(200),
            javaPort = j.optInt("javaPort", 25565).coerceIn(1024, 65535),
            tunnelEnabled = j.optBoolean("tunnelEnabled", true),
            tunnelName = sanitizeSingleLine(j.optString("tunnelName", "")).take(48),
            tunnelConfirmOffline = j.optBoolean("tunnelConfirmOffline", false),
            bedrockEnabled = j.optBoolean("bedrockEnabled", false),
            bedrockPort = j.optInt("bedrockPort", 19132).coerceIn(1024, 65535),
            bedrockOnlineMode = j.optBoolean("bedrockOnlineMode", true),
            bedrockPrefix = sanitizeSingleLine(j.optString("bedrockPrefix", ".")).take(8),
            profile = ServerProfile.entries.firstOrNull { it.key == j.optString("profile") }
                ?: ServerProfile.BALANCED,
            viewDistance = j.optInt("viewDistance", 8).coerceIn(2, 32),
            simulationDistance = j.optInt("simulationDistance", 6).coerceIn(2, 32),
            computeThreads = j.optInt("computeThreads", 3).coerceIn(1, 16),
            autoMemory = j.optBoolean("autoMemory", true),
            manualMemoryMb = j.optInt("manualMemoryMb", 768).coerceIn(128, 8192),
            pauseWhenEmptySec = j.optInt("pauseWhenEmptySec", 60).coerceIn(0, 86400),
            releaseWhenEmpty = j.optBoolean("releaseWhenEmpty", true),
            worldFormat = WorldFormat.entries.firstOrNull { it.key == j.optString("worldFormat") }
                ?: WorldFormat.SOULSHALE,
            backupIntervalMin = j.optInt("backupIntervalMin", 0).coerceIn(0, 10080),
            backupKeep = j.optInt("backupKeep", 5).coerceIn(1, 50),
            backupFormat = sanitizeSingleLine(j.optString("backupFormat", "incremental")).ifEmpty { "incremental" }.take(24),
            welcomeGreetingEnabled = j.optBoolean("welcomeGreetingEnabled", true),
            welcomeGreetingEveryJoin = j.optBoolean("welcomeGreetingEveryJoin", false),
            welcomeGreetingText = sanitizeSingleLine(j.optString("welcomeGreetingText", ServerConfig.DEFAULT_WELCOME_GREETING)).take(180),
            resourcePackUrl = sanitizeSingleLine(j.optString("resourcePackUrl", "")).take(512),
            resourcePackSha1 = j.optString("resourcePackSha1", "").lowercase(Locale.ROOT).replace(Regex("[^0-9a-f]"), "").take(40),
            resourcePackRequired = j.optBoolean("resourcePackRequired", false),
            resourcePackPrompt = sanitizeSingleLine(j.optString("resourcePackPrompt", "")).take(180),
            resourcePackLocalFile = File(j.optString("resourcePackLocalFile", "")).name.takeIf { !it.contains("..") } ?: ""
        )
    }

    fun nextFreePort(): Int {
        val used = usedPorts()
        var p = 25565
        while (p in used && p < 25650) p++
        return p
    }

    /** Puertos ya asignados: Java de todos y Bedrock de quien lo tenga activado. */
    fun usedPorts(exceptId: String? = null): Set<Int> = listServers().filter { it.id != exceptId }
        .flatMap { listOfNotNull(it.javaPort, it.bedrockPort.takeIf { _ -> it.bedrockEnabled }) }.toSet()

    fun nextFreeBedrockPort(exceptId: String? = null): Int {
        val used = usedPorts(exceptId)
        var p = 19132
        while (p in used && p < 19232) p++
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
        SafeFiles.writeAtomically(File(dir, "jscraft.json"), configJson(config).toString(2))
        // Con el motor en marcha esos ficheros son suyos (guarda en ellos whitelist, tareas o
        // `config set`): se regeneran en el siguiente arranque.
        if (!isServerActive(config.id)) writeEngineFiles(config)
    }

    private fun configJson(config: ServerConfig): JSONObject = JSONObject().apply {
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
        put("welcomeGreetingEnabled", config.welcomeGreetingEnabled)
        put("welcomeGreetingEveryJoin", config.welcomeGreetingEveryJoin)
        put("welcomeGreetingText", config.welcomeGreetingText)
        put("resourcePackUrl", config.resourcePackUrl)
        put("resourcePackSha1", config.resourcePackSha1)
        put("resourcePackRequired", config.resourcePackRequired)
        put("resourcePackPrompt", config.resourcePackPrompt)
        put("resourcePackLocalFile", config.resourcePackLocalFile)
    }

    /** Escribe lo que lee el motor al arrancar. */
    fun writeEngineFiles(config: ServerConfig) {
        val dir = serverDir(config.id)
        writeEula(dir)
        writeServerProperties(dir, config)
        writeSoulshaleToml(dir, config)
    }

    /**
     * El motor guarda `whitelist on/off` en su propio fichero. Si alguien la cambió desde el juego o la
     * consola ([startedWith] es el valor con el que arrancó), se copia a la configuración. Si el motor
     * no la ha tocado manda lo que diga la app: puede haberse activado ahí para el próximo arranque.
     */
    fun syncWhitelistFromEngine(id: String, startedWith: Boolean) {
        try {
            val cfg = loadServer(id) ?: return
            val live = EngineConfigFiles.readProperty(File(serverDir(id), "server.properties").readText(), "white-list")
                ?.toBooleanStrictOrNull() ?: return
            if (live != startedWith && live != cfg.whitelist) saveServer(cfg.copy(whitelist = live))
        } catch (_: Exception) {
        }
    }

    fun deleteServer(id: String): Boolean {
        if (!isValidServerId(id)) return false
        if (acquireStopped(id, "eliminando el servidor") != null) return false
        return try {
            // `cache` es un enlace a la caché Vanilla de todos los servidores: solo se quita el enlace.
            synchronized(metaLock) { panicMemory.remove(id) }
            SafeFiles.deleteTree(serverDir(id))
        } finally {
            release(id)
        }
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
        val file = File(dir, "server.properties")
        val cleanPrompt = sanitizeSingleLine(c.resourcePackPrompt)
        val owned = linkedMapOf(
            "motd" to decodeUnicodeEscapes(sanitizeSingleLine(c.motd)),
            "gamemode" to sanitizeSingleLine(c.gamemode),
            "difficulty" to sanitizeSingleLine(c.difficulty),
            "hardcore" to c.hardcore.toString(),
            "level-name" to "world",
            "level-seed" to sanitizeSingleLine(c.seed),
            "level-type" to sanitizeSingleLine(c.levelType),
            "generate-structures" to c.generateStructures.toString(),
            "max-players" to c.maxPlayers.coerceIn(1, ServerConfig.MAX_PLAYERS_LIMIT).toString(),
            "online-mode" to c.onlineMode.toString(),
            "white-list" to c.whitelist.toString(),
            "enforce-whitelist" to c.enforceWhitelist.toString(),
            "spawn-protection" to c.spawnProtection.coerceIn(0, 256).toString(),
            "server-port" to c.javaPort.coerceIn(1024, 65535).toString(),
            "view-distance" to c.viewDistance.coerceIn(2, 32).toString(),
            "simulation-distance" to c.simulationDistance.coerceIn(2, 32).toString(),
            "pause-when-empty-seconds" to c.pauseWhenEmptySec.coerceIn(0, 86400).toString(),
            "enforce-secure-profile" to c.onlineMode.toString(),
            "op-permission-level" to "4",
            "function-permission-level" to "2",
            "enable-status" to "true",
            "sync-chunk-writes" to "true",
            // Las órdenes de la app no deben llenar de avisos grises el chat de los operadores.
            "broadcast-rcon-to-ops" to "false",
            "resource-pack" to sanitizeSingleLine(c.resourcePackUrl),
            "resource-pack-sha1" to c.resourcePackSha1.trim().lowercase(Locale.ROOT).replace(Regex("[^0-9a-f]"), "").take(40),
            "require-resource-pack" to c.resourcePackRequired.toString(),
            "resource-pack-prompt" to if (cleanPrompt.isBlank()) "" else mcJson(JSONObject().put("text", cleanPrompt))
        )
        val existing = if (file.exists()) file.readText() else null
        SafeFiles.writeAtomically(file, EngineConfigFiles.mergeProperties(existing, owned), durable = false)
    }

    private fun writeSoulshaleToml(dir: File, c: ServerConfig) {
        fun str(v: String) = "\"${escapeTomlString(v)}\""
        val owned = linkedMapOf<String, Map<String, String>>(
            "" to linkedMapOf("profile" to str(c.profile.key)),
            "admin" to linkedMapOf("control-socket" to str("@jscraft-${c.id}")),
            "performance.threads" to linkedMapOf("compute" to "${c.computeThreads.coerceIn(1, 16)}"),
            "performance.budget" to linkedMapOf(
                "cpu" to "${c.computeThreads.coerceIn(1, 16)}.0",
                "memory" to "${if (c.autoMemory) 0 else c.manualMemoryMb.coerceIn(128, 8192)}"
            ),
            "performance.memory" to linkedMapOf("release-when-empty" to if (c.releaseWhenEmpty) "60" else str("disabled")),
            "performance.sleep" to linkedMapOf("after" to str("disabled")),
            "storage" to linkedMapOf("world-format" to str(c.worldFormat.key)),
            "backup" to linkedMapOf(
                "interval" to if (c.backupIntervalMin > 0) "${c.backupIntervalMin.coerceIn(1, 10080)}" else str("disabled"),
                "keep" to "${c.backupKeep.coerceIn(1, 50)}",
                "format" to str(c.backupFormat)
            ),
            "multiversion" to linkedMapOf("versions" to str(normalizeVersions(c.multiversion) ?: "all")),
            "bedrock" to linkedMapOf(
                "enabled" to "${c.bedrockEnabled}",
                "port" to "${c.bedrockPort.coerceIn(1024, 65535)}",
                "online-mode" to "${c.bedrockOnlineMode}",
                "name-prefix" to str(c.bedrockPrefix.takeIf(::isValidBedrockPrefix) ?: ".")
            ),
            "tunnel" to linkedMapOf(
                "enabled" to "${c.tunnelEnabled}",
                "name" to str(c.tunnelName.trim().lowercase(Locale.ROOT).takeIf(::isValidTunnelName) ?: "")
            ),
            "updates" to linkedMapOf("check" to "false", "auto-update" to "false"),
            "plugins" to linkedMapOf("enabled" to "false")
        )
        // La protección térmica y el modo noche bajan estas distancias en caliente; si el servidor se
        // corta en ese momento no deben quedarse bajas para siempre.
        val dropped = hashSetOf(
            "performance.distances.view-distance",
            "performance.distances.simulation-distance"
        )
        val file = File(dir, "soulshale.toml")
        val existing = if (file.exists()) file.readText() else null
        val defaults = linkedMapOf<String, Map<String, String>>(
            // Con poca memoria, bajar la visión en cualquier perfil: la otra salida es que Android cierre el servidor.
            "performance.overload" to linkedMapOf("memory-percent" to "85", "min-view-distance" to "4")
        )
        // Sin cargar las esquinas que nadie ve: un 8 % menos de RAM y se mueven los mismos trozos. El perfil
        // Vanilla se queda como el original, y el de alto rendimiento ya lo trae.
        when (c.profile) {
            ServerProfile.BALANCED -> defaults["performance.chunks"] = linkedMapOf("full-ring-shape" to str("circle"))
            ServerProfile.VANILLA -> dropped.add("performance.chunks.full-ring-shape")
            ServerProfile.PERFORMANCE -> {}
        }
        val added = defaults.mapValues { (table, keys) -> EngineConfigFiles.missing(existing, table, keys) }.filterValues { it.isNotEmpty() }
        SafeFiles.writeAtomically(file, EngineConfigFiles.mergeToml(existing, owned + added, dropped), durable = false)
    }

    fun listDatapacks(id: String): List<File> {
        val dpDir = File(serverDir(id), "world/datapacks")
        if (!dpDir.exists()) return emptyList()
        return dpDir.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: emptyList()
    }

    fun importDatapack(id: String, uri: Uri, displayName: String): File? {
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_").trimStart('.').ifBlank { "datapack" }
            .let { if (it.endsWith(".zip", true)) it else "$it.zip" }
        val temp = File(serverDir(id), ".import_dp_${UUID.randomUUID().toString().take(8)}.zip")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { i -> FileOutputStream(temp).use { o -> i.copyTo(o) } }
            installDatapack(id, temp, safeName)
        } catch (_: Exception) {
            null
        } finally {
            temp.delete()
        }
    }

    /** Comprueba que [zip] es un datapack de verdad y lo deja en su sitio sin pasar por un estado a medias. */
    fun installDatapack(id: String, zip: File, fileName: String): File? {
        if (!isDatapackZip(zip)) return null
        val target = File(File(serverDir(id), "world/datapacks").apply { mkdirs() }, fileName)
        SafeFiles.moveReplacing(zip, target)
        return target
    }

    fun listBackups(id: String): List<File> {
        // En `backups/` el motor guarda además `objects/` (los datos de TODAS las copias) y `exports/`:
        // una copia es solo un `.manifest` (incremental) o un `.zip`.
        return File(serverDir(id), "backups").listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") && (it.name.endsWith(".manifest") || it.name.endsWith(".zip")) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    /** Tamaño del mundo que guarda una copia (no el de su índice). */
    fun backupSizeBytes(backup: File): Long {
        if (!backup.name.endsWith(".manifest")) return SafeFiles.sizeBytes(backup)
        return try {
            backup.useLines { ls -> ls.take(8).firstOrNull { it.startsWith("size ") } }?.substring(5)?.trim()?.toLongOrNull()
        } catch (_: Exception) {
            null
        } ?: backup.length()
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

    fun loadBannedIps(id: String): List<IpBanRecord> {
        val f = File(serverDir(id), "banned-ips.json")
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            val out = ArrayList<IpBanRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ip = o.optString("ip").trim()
                if (ip.isNotEmpty()) {
                    out.add(
                        IpBanRecord(
                            ip = ip,
                            reason = o.optString("reason", ""),
                            created = o.optString("created", ""),
                            source = o.optString("source", "")
                        )
                    )
                }
            }
            out.sortedBy { it.ip }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // -------------------------------------------------------------------------
    // Resource Pack local hosting + SHA-1 computation (#8)
    // -------------------------------------------------------------------------
    fun resourcePacksDir(id: String): File = File(serverDir(id), "resourcepacks").apply { mkdirs() }

    fun importResourcePackZip(id: String, uri: Uri, displayName: String): Pair<File, String>? {
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".zip", true)) it else "$it.zip" }
        val rpDir = resourcePacksDir(id)
        val target = File(rpDir, safeName)
        val temp = File(rpDir, ".$safeName.part")
        return try {
            context.contentResolver.openInputStream(uri)?.use { rawIn ->
                BufferedInputStream(rawIn).use { input ->
                    val magic = ByteArray(4)
                    val first = input.read(magic)
                    val isZip = first == 4 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
                        (magic[2] == 0x03.toByte() || magic[2] == 0x05.toByte())
                    if (!isZip) return null
                    FileOutputStream(temp).use { fos ->
                        fos.write(magic, 0, first)
                        val buf = ByteArray(16 * 1024)
                        var total = first.toLong()
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > MAX_RESOURCE_PACK_BYTES) {
                                temp.delete()
                                return null
                            }
                            fos.write(buf, 0, n)
                        }
                    }
                }
            } ?: return null
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            target to computeSha1Hex(target)
        } catch (_: Exception) {
            temp.delete()
            null
        }
    }

    /** SHA-1 del pack: del fichero local si lo sirve este móvil, o descargándolo si es un enlace. */
    fun packSha1(cfg: ServerConfig): Pair<Boolean, String> {
        val local = cfg.resourcePackLocalFile.takeIf { it.isNotBlank() }?.let { File(resourcePacksDir(cfg.id), it) }
        if (local?.isFile == true) return true to computeSha1Hex(local)
        return computeSha1FromRemoteUrl(cfg.resourcePackUrl)
    }

    fun computeSha1FromRemoteUrl(urlStr: String): Pair<Boolean, String> {
        val cleanUrl = urlStr.trim()
        if (!cleanUrl.startsWith("https://", true)) {
            return false to "Para calcularlo hace falta un enlace https:// (Android bloquea http://)"
        }
        return try {
            val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 25000
                setRequestProperty("User-Agent", "JS-Craft/${dev.jowy05.jscraft.BuildConfig.VERSION_NAME}")
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return false to "HTTP ${conn.responseCode}"
            }
            val md = MessageDigest.getInstance("SHA-1")
            val buf = ByteArray(16 * 1024)
            var total = 0L
            conn.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    total += n
                    if (total > 150L * 1024L * 1024L) {
                        conn.disconnect()
                        return false to "Archivo demasiado grande (> 150 MB)"
                    }
                }
            }
            conn.disconnect()
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            true to hex
        } catch (e: Exception) {
            false to (e.message ?: "Error al descargar pack")
        }
    }

    // -------------------------------------------------------------------------
    // Full Server Bundle Migration (#9 — 1-file export/import across phones)
    // -------------------------------------------------------------------------
    fun exportFullServerBundle(serverId: String, destZip: File): Pair<Boolean, String> {
        val cfg = loadServer(serverId) ?: return false to "Servidor no encontrado"
        acquireStopped(serverId, "exportando el servidor completo")?.let { return false to it }
        val srcDir = serverDir(serverId)
        return try {
            destZip.parentFile?.mkdirs()
            val manifest = JSONObject()
                .put("bundleVersion", 1)
                .put("appVersion", dev.jowy05.jscraft.BuildConfig.VERSION_NAME)
                .put("serverId", cfg.id)
                .put("serverName", cfg.name)
                .put("exportedAtMs", System.currentTimeMillis())
                .toString(2)

            var fileCount = 0
            ZipOutputStream(FileOutputStream(destZip).buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("jscraft-bundle.json"))
                zos.write(manifest.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                for (f in SafeFiles.walkFiles(srcDir, ::isExcludedFromBundle)) {
                    if (f == destZip) continue
                    val rel = f.relativeTo(srcDir).invariantSeparatorsPath
                    if (rel == "jscraft-bundle.json") continue
                    zos.putNextEntry(ZipEntry(rel))
                    FileInputStream(f).use { it.copyTo(zos, 16 * 1024) }
                    zos.closeEntry()
                    fileCount++
                }
            }
            val sizeMb = String.format(Locale.US, "%.1f MB", destZip.length() / (1024.0 * 1024.0))
            true to "Servidor «${cfg.name}» empaquetado ($fileCount archivos · $sizeMb)"
        } catch (e: Exception) {
            destZip.delete()
            false to "Error al exportar servidor: ${e.message}"
        } finally {
            release(serverId)
        }
    }

    fun importFullServerBundle(uri: Uri): Pair<ServerConfig?, String> {
        return try {
            context.contentResolver.openInputStream(uri)?.use { rawIn ->
                importFullServerBundleFromStream(rawIn)
            } ?: (null to "No se pudo abrir el archivo ZIP")
        } catch (e: Exception) {
            null to "Error al importar servidor: ${e.message}"
        }
    }

    fun importFullServerBundleFromStream(rawIn: InputStream): Pair<ServerConfig?, String> {
        val stageDir = File(serversRoot, ".bundle_import_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        return try {
            val extracted = extractZipSafely(rawIn, stageDir, maxBytes = importLimitBytes(), maxFiles = MAX_IMPORT_FILES)
            if (extracted == 0) return null to "El archivo ZIP está vacío"

            val metaFile = stageDir.walkTopDown().maxDepth(3)
                .firstOrNull { it.isFile && it.name == "jscraft.json" }
                ?: return null to "No es un paquete completo de JS-Craft (falta jscraft.json)"

            val bundleRoot = metaFile.parentFile ?: stageDir
            val rawJson = JSONObject(metaFile.readText())
            val origName = rawJson.optString("name", "Servidor importado").trim().ifEmpty { "Servidor importado" }
            val newId = slugify(origName)

            // Paquetes de versiones anteriores metían toda la caché Vanilla en `data/data/…`.
            for (junk in listOf("cache", "jscraft-bundle.json")) SafeFiles.deleteTree(File(bundleRoot, junk))
            val oldCache = File(bundleRoot, "data")
            if (oldCache.walkTopDown().maxDepth(7).any { it.isDirectory && it.name == "shared_cache" }) SafeFiles.deleteTree(oldCache)
            bundleRoot.listFiles()?.filter { it.name.startsWith("world_prev_") }?.forEach { SafeFiles.deleteTree(it) }
            // Un solo renombrado: o aparece entero o no aparece (y no hace falta el doble de espacio).
            SafeFiles.moveReplacing(bundleRoot, serverDir(newId))

            // Load parsed config, resolve any port collision on the target phone, fix local RP slug, and rewrite configs
            val usedPorts = usedPorts(exceptId = newId)
            val loaded = loadServer(newId) ?: ServerConfig(id = newId, name = origName)
            val finalPort = if (loaded.javaPort in usedPorts) nextFreePort() else loaded.javaPort
            val localRpFile = loaded.resourcePackLocalFile
            val migratedRpUrl = rewriteMigratedLocalPackUrl(loaded.resourcePackUrl, newId, localRpFile)
            val migratedRpSha = if (localRpFile.isNotBlank() && loaded.resourcePackSha1.isBlank()) {
                val f = File(resourcePacksDir(newId), localRpFile)
                if (f.exists() && f.isFile) computeSha1Hex(f) else ""
            } else {
                loaded.resourcePackSha1
            }
            val finalCfg = loaded.copy(
                id = newId,
                javaPort = finalPort,
                bedrockPort = if (loaded.bedrockPort in usedPorts) nextFreeBedrockPort(newId) else loaded.bedrockPort,
                resourcePackUrl = migratedRpUrl,
                resourcePackSha1 = migratedRpSha
            )
            saveServer(finalCfg)

            finalCfg to "Servidor «${finalCfg.name}» importado ($extracted archivos · puerto ${finalCfg.javaPort})"
        } catch (e: Exception) {
            null to "Error al importar servidor completo: ${e.message}"
        } finally {
            SafeFiles.deleteTree(stageDir)
        }
    }

    fun hasWorld(id: String): Boolean = File(serverDir(id), "world/level.dat").isFile

    fun worldSizeBytes(id: String): Long = dirSizeBytes(File(serverDir(id), "world"))

    fun serverIconFile(id: String): File = File(serverDir(id), "server-icon.png")

    fun saveServerIcon(id: String, uri: Uri): Boolean {
        return try {
            val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, optsBounds)
            }
            if (optsBounds.outWidth <= 0 || optsBounds.outHeight <= 0) return false
            var sample = 1
            val minSide = minOf(optsBounds.outWidth, optsBounds.outHeight)
            while (minSide / (sample * 2) >= 128) sample *= 2

            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return false

            val side = minOf(raw.width, raw.height)
            val x = (raw.width - side) / 2
            val y = (raw.height - side) / 2
            val square = Bitmap.createBitmap(raw, x, y, side, side)
            if (square !== raw) raw.recycle()
            val scaled = Bitmap.createScaledBitmap(square, 64, 64, true)
            if (scaled !== square) square.recycle()

            val target = serverIconFile(id)
            target.parentFile?.mkdirs()
            FileOutputStream(target).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            scaled.recycle()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun deleteServerIcon(id: String): Boolean {
        val f = serverIconFile(id)
        return !f.exists() || f.delete()
    }

    /** Clona un servidor. Si algo falla (p. ej. falta espacio) no deja una copia a medias. */
    fun cloneServer(sourceId: String, newName: String, includeWorld: Boolean): Pair<ServerConfig?, String> {
        val srcCfg = loadServer(sourceId) ?: return null to "Servidor no encontrado"
        if (includeWorld) acquireStopped(sourceId, "clonando el mundo")?.let { return null to it }
        val cleanName = newName.trim().ifEmpty { "${srcCfg.name} (copia)" }
        val newId = slugify(cleanName)
        return try {
            val srcDir = serverDir(sourceId)
            val dstDir = serverDir(newId).apply { mkdirs() }
            for (fileName in listOf("ops.json", "whitelist.json", "banned-players.json", "banned-ips.json", "server-icon.png")) {
                val f = File(srcDir, fileName)
                if (f.isFile) f.copyTo(File(dstDir, fileName), overwrite = true)
            }
            for (dirName in listOfNotNull("resourcepacks", "world".takeIf { includeWorld })) {
                val from = File(srcDir, dirName)
                if (from.isDirectory) from.copyRecursively(File(dstDir, dirName), overwrite = true)
            }
            val newCfg = srcCfg.copy(
                id = newId,
                name = cleanName,
                javaPort = nextFreePort(),
                bedrockPort = nextFreeBedrockPort(),
                tunnelName = "",
                resourcePackUrl = rewriteMigratedLocalPackUrl(srcCfg.resourcePackUrl, newId, srcCfg.resourcePackLocalFile)
            )
            saveServer(newCfg)
            newCfg to "Clonado como «${newCfg.name}» (puerto ${newCfg.javaPort})"
        } catch (e: Exception) {
            SafeFiles.deleteTree(serverDir(newId))
            null to "No se pudo clonar: ${e.message ?: "error de disco"}"
        } finally {
            if (includeWorld) release(sourceId)
        }
    }

    fun importWorldZip(serverId: String, uri: Uri): Pair<Boolean, String> {
        return try {
            context.contentResolver.openInputStream(uri)?.use { rawIn ->
                // Si el archivo está en la nube, la espera es aquí: antes de reservar el servidor.
                val input = BufferedInputStream(rawIn).apply { mark(8); read(); reset() }
                importWorldZipFromStream(serverId, input)
            } ?: (false to "No se pudo abrir el archivo ZIP")
        } catch (e: Exception) {
            false to "Error al importar mundo: ${e.message ?: "formato inválido"}"
        }
    }

    fun importWorldZipFromStream(serverId: String, rawIn: InputStream): Pair<Boolean, String> {
        if (!isValidServerId(serverId)) return false to "ID de servidor inválido"
        // Mientras dure la importación no se puede arrancar: el motor escribiría en el mundo que se cambia.
        acquireStopped(serverId, "importando un mundo")?.let { return false to it }
        val dir = serverDir(serverId)
        val stageDir = File(dir, ".import_stage_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        return try {
            val extractedFiles = extractZipSafely(rawIn, stageDir, maxBytes = importLimitBytes(), maxFiles = MAX_IMPORT_FILES)
            if (extractedFiles == 0) return false to "El archivo ZIP está vacío"

            // Locate the folder containing level.dat (works for root or nested single folder)
            val levelDat = stageDir.walkTopDown()
                .maxDepth(4)
                .firstOrNull { it.isFile && it.name == "level.dat" }
                ?: return false to "No se encontró level.dat dentro del ZIP (no es un mundo válido de Minecraft)"

            val worldSourceDir = levelDat.parentFile ?: stageDir
            val targetWorld = File(dir, "world")
            val previous = File(dir, "world_prev_${System.currentTimeMillis() / 1000}")
            val hadWorld = targetWorld.exists()
            if (hadWorld) SafeFiles.moveReplacing(targetWorld, previous)
            try {
                SafeFiles.moveReplacing(worldSourceDir, targetWorld)
            } catch (e: Exception) {
                if (hadWorld) SafeFiles.moveReplacing(previous, targetWorld)
                throw e
            }

            // Detect Anvil (.mca) vs Soulshale (.vwr) and keep config aligned
            val hasVwr = SafeFiles.walkFiles(targetWorld).any { it.name.endsWith(".vwr", true) }
            val hasMca = SafeFiles.walkFiles(targetWorld).any { it.name.endsWith(".mca", true) }
            loadServer(serverId)?.let { cfg ->
                val fmt = when {
                    hasVwr -> WorldFormat.SOULSHALE
                    hasMca -> WorldFormat.ANVIL
                    else -> cfg.worldFormat
                }
                if (fmt != cfg.worldFormat) saveServer(cfg.copy(worldFormat = fmt))
            }
            val fmtLabel = if (hasVwr) "Soulshale (.vwr)" else "Anvil / Vanilla"
            val prevNote = if (hadWorld) " El mundo anterior queda guardado (Almacenamiento → Mundos anteriores)." else ""
            true to "Mundo importado ($fmtLabel · $extractedFiles archivos). Inicia el servidor para cargarlo.$prevNote"
        } catch (e: Exception) {
            false to "Error al importar mundo: ${e.message ?: "formato inválido"}"
        } finally {
            SafeFiles.deleteTree(stageDir)
            release(serverId)
        }
    }

    /** Mundos que había antes de cada importación. */
    fun listPreviousWorlds(id: String): List<File> = serverDir(id)
        .listFiles { f -> f.isDirectory && f.name.startsWith("world_prev_") }
        ?.sortedByDescending { it.name } ?: emptyList()

    fun deletePreviousWorlds(id: String): Long {
        var freed = 0L
        for (w in listPreviousWorlds(id)) {
            val size = SafeFiles.sizeBytes(w)
            if (SafeFiles.deleteTree(w)) freed += size
        }
        return freed
    }

    /** Sitio libre donde se guardan los mundos. */
    fun freeStorageBytes(): Long = try {
        StatFs(serversRoot.absolutePath).availableBytes
    } catch (_: Exception) {
        MAX_EXTRACT_BYTES
    }

    /** Límite al descomprimir un ZIP elegido por el usuario: lo que cabe dejando 512 MB libres. */
    private fun importLimitBytes(): Long {
        val free = freeStorageBytes()
        return (free - 512L * 1024 * 1024).coerceIn(16L * 1024 * 1024, MAX_IMPORT_BYTES)
    }

    // -------------------------------------------------------------------------
    // Waypoints CRUD
    // -------------------------------------------------------------------------
    fun listWaypoints(serverId: String): List<Waypoint> {
        val f = File(serverDir(serverId), "waypoints.json")
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            val out = ArrayList<Waypoint>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    Waypoint(
                        id = o.optString("id", "wp_$i"),
                        name = o.optString("name", "Punto $i"),
                        x = o.optInt("x", 0),
                        y = o.optInt("y", 64),
                        z = o.optInt("z", 0),
                        dimension = o.optString("dimension", "overworld")
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveWaypoint(serverId: String, wp: Waypoint): List<Waypoint> = synchronized(metaLock) {
        val existing = listWaypoints(serverId).filterNot { it.id == wp.id }
        val list = (existing + wp).takeLast(MAX_WAYPOINTS_PER_SERVER)
        writeWaypoints(serverId, list)
        list
    }

    fun deleteWaypoint(serverId: String, wpId: String): List<Waypoint> = synchronized(metaLock) {
        val list = listWaypoints(serverId).filterNot { it.id == wpId }
        writeWaypoints(serverId, list)
        list
    }

    private fun writeWaypoints(serverId: String, list: List<Waypoint>) {
        val arr = JSONArray()
        for (wp in list) {
            arr.put(
                JSONObject()
                    .put("id", wp.id)
                    .put("name", wp.name)
                    .put("x", wp.x)
                    .put("y", wp.y)
                    .put("z", wp.z)
                    .put("dimension", wp.dimension)
            )
        }
        SafeFiles.writeAtomically(File(serverDir(serverId), "waypoints.json"), arr.toString(2))
    }

    // -------------------------------------------------------------------------
    // Known players (first-join greeting tracking + offline UUID name resolution)
    // -------------------------------------------------------------------------
    fun hasSeenPlayer(serverId: String, name: String): Boolean {
        val f = File(serverDir(serverId), "known_players.json")
        if (!f.exists()) return false
        return try {
            val obj = JSONObject(f.readText())
            obj.has(name.lowercase(Locale.ROOT))
        } catch (_: Exception) {
            false
        }
    }

    fun markPlayerSeen(serverId: String, name: String): Unit = synchronized(metaLock) {
        val f = File(serverDir(serverId), "known_players.json")
        val obj = try {
            if (f.exists()) JSONObject(f.readText()) else JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
        val offlineUuid = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray(Charsets.UTF_8)).toString()
        obj.put(
            name.lowercase(Locale.ROOT),
            JSONObject()
                .put("name", name)
                .put("offlineUuid", offlineUuid)
                .put("lastSeen", System.currentTimeMillis())
        )
        SafeFiles.writeAtomically(f, obj.toString(2))
    }

    // -------------------------------------------------------------------------
    // Modo pánico: sobrevive a reinicios y recuerda el modo de juego de cada jugador
    // -------------------------------------------------------------------------
    /** [active]: pánico en vigor. [frozen]: jugador en minúsculas → modo de juego que tenía. */
    data class PanicState(val active: Boolean = false, val frozen: Map<String, String> = emptyMap())

    /** Copia en memoria: con el disco lleno el pánico sigue valiendo hasta cerrar la app. */
    private val panicMemory = HashMap<String, PanicState>()

    fun loadPanic(serverId: String): PanicState = synchronized(metaLock) {
        panicMemory.getOrPut(serverId) {
            try {
                val f = File(serverDir(serverId), "panic.json")
                if (!f.exists()) return@getOrPut PanicState()
                val o = JSONObject(f.readText())
                val frozen = LinkedHashMap<String, String>()
                o.optJSONObject("frozen")?.let { m -> m.keys().forEach { k -> frozen[k] = m.optString(k, "survival") } }
                PanicState(o.optBoolean("active", false), frozen)
            } catch (_: Exception) {
                PanicState()
            }
        }
    }

    /** Cambia el estado de una vez. `false` si no se ha podido guardar en disco. */
    fun updatePanic(serverId: String, change: (PanicState) -> PanicState): Boolean = synchronized(metaLock) {
        val state = change(loadPanic(serverId))
        panicMemory[serverId] = state
        val f = File(serverDir(serverId), "panic.json")
        try {
            if (!state.active && state.frozen.isEmpty()) {
                f.delete()
            } else {
                val o = JSONObject().put("active", state.active)
                    .put("frozen", JSONObject().apply { state.frozen.forEach { (k, v) -> put(k, v) } })
                SafeFiles.writeAtomically(f, o.toString(2))
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun loadKnownPlayerUuids(serverId: String): Map<String, String> {
        val f = File(serverDir(serverId), "known_players.json")
        if (!f.exists()) return emptyMap()
        val out = HashMap<String, String>()
        try {
            val obj = JSONObject(f.readText())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rec = obj.optJSONObject(k) ?: continue
                val n = rec.optString("name")
                val u = rec.optString("offlineUuid").lowercase(Locale.ROOT)
                if (n.isNotEmpty() && u.isNotEmpty()) out[u] = n
            }
        } catch (_: Exception) {
        }
        return out
    }

    // -------------------------------------------------------------------------
    // Ready-to-share invite card (WhatsApp / Discord)
    // -------------------------------------------------------------------------
    fun buildServerInviteText(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): String {
        return formatServerInvite(
            cfg = cfg,
            tunnelAddress = state.tunnelAddress,
            localIp = tel.localIp,
            onlineCount = state.onlineCount,
            isOnline = state.status == dev.jowy05.jscraft.model.ServerStatus.ONLINE,
            datapackNames = listDatapacks(cfg.id).map { it.nameWithoutExtension }
        )
    }

    /** [prefix]: carpeta en la que quedan los ficheros dentro del ZIP (p. ej. "world/"). */
    fun zipDirectoryToStream(sourceDir: File, out: OutputStream, prefix: String = "") {
        ZipOutputStream(out.buffered()).use { zos ->
            for (f in SafeFiles.walkFiles(sourceDir)) {
                zos.putNextEntry(ZipEntry(prefix + f.relativeTo(sourceDir).invariantSeparatorsPath))
                FileInputStream(f).use { it.copyTo(zos, 16 * 1024) }
                zos.closeEntry()
            }
        }
    }

    companion object {
        const val MAX_EXTRACT_FILES = 25_000
        const val MAX_EXTRACT_BYTES = 768L * 1024L * 1024L // 768 MB max uncompressed (stops ZIP bombs)
        const val MAX_IMPORT_FILES = 200_000
        const val MAX_IMPORT_BYTES = 8L * 1024L * 1024L * 1024L
        private const val BOMB_CHECK_BYTES = 64L * 1024L * 1024L
        private const val BOMB_RATIO = 150L // un mundo real rara vez comprime más de 20 a 1
        private val LEFTOVER_PREFIXES = listOf(".tmp_dl_", ".web_upload_", ".import_stage_", ".import_dp_", ".bundle_import_", ".export_")
        const val MAX_RESOURCE_PACK_BYTES = 150L * 1024L * 1024L
        const val MAX_WAYPOINTS_PER_SERVER = 100
        private val serverIdRegex = Regex("^[a-z0-9][a-z0-9_-]{0,40}$")
        private val localRpPathRegex = Regex("""/rp/[^/]+/[^/?#]+""")

        fun rewriteMigratedLocalPackUrl(url: String, newServerId: String, localFile: String): String {
            if (localFile.isBlank() || !url.contains("/rp/")) return url
            return localRpPathRegex.replaceFirst(url, "/rp/$newServerId/$localFile")
        }

        fun isValidServerId(id: String): Boolean = serverIdRegex.matches(id)

        private fun isExcludedFromBundle(name: String): Boolean =
            name.startsWith(".") || name.startsWith("world_prev_") || name.lowercase(Locale.ROOT) in setOf("cache", "logs", "backups")

        /**
         * JSON para órdenes de Minecraft: `org.json` de Android escribe «/» como «\/», y el motor
         * rechaza ese escape (una URL o «24/7» rompían títulos y barras).
         */
        fun mcJson(o: JSONObject): String = o.toString().replace("\\/", "/")

        /** `\u00A7a` escrito a mano en el MOTD → `§a`. */
        fun decodeUnicodeEscapes(value: String): String =
            Regex("""\\u([0-9a-fA-F]{4})""").replace(value) { it.groupValues[1].toInt(16).toChar().toString() }
                .replace(Regex("[\\x00-\\x1f]"), " ")

        /** El motor exige de 1 a 8 caracteres ASCII con algún símbolo que no valga en un nombre Java. */
        fun isValidBedrockPrefix(prefix: String): Boolean = prefix.length in 1..8 &&
            prefix.all { it.code in 0x21..0x7e } && prefix.any { !it.isLetterOrDigit() && it != '_' } && prefix.none { it == '"' || it == '\\' }

        fun isValidTunnelName(name: String): Boolean = Regex("^[a-z0-9](?:[a-z0-9-]{1,30}[a-z0-9])$").matches(name)

        /** Versiones Java que entiende el motor (`soulshale-multiversion`), de la más antigua a la más nueva. */
        val SUPPORTED_VERSIONS = listOf(
            "1.20", "1.20.1", "1.20.2", "1.20.3", "1.20.4", "1.20.5", "1.20.6", "1.21", "1.21.1", "1.21.2", "1.21.3",
            "1.21.4", "1.21.5", "1.21.6", "1.21.7", "1.21.8", "1.21.9", "1.21.10", "1.21.11",
            "26.1", "26.1.1", "26.1.2", "26.2", "26.3", "26.4"
        )

        /** «all», «none» o lista «1.21.4, 26.1». `null` si el motor no la aceptaría. */
        fun normalizeVersions(raw: String): String? {
            val v = raw.trim().lowercase(Locale.ROOT)
            if (v.isEmpty() || v == "all" || v == "none") return v.ifEmpty { "all" }
            val parts = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.any { it !in SUPPORTED_VERSIONS }) return null
            return parts.distinct().joinToString(",")
        }

        fun isDatapackZip(zip: File): Boolean = try {
            java.util.zip.ZipFile(zip).use { z ->
                z.entries().asSequence().any { it.name == "pack.mcmeta" || it.name.count { c -> c == '/' } == 1 && it.name.endsWith("/pack.mcmeta") }
            }
        } catch (_: Exception) {
            false
        }

        fun sanitizeSingleLine(value: String): String =
            value.replace("\r", " ").replace("\n", " ").replace("\u0000", "").trim()

        fun escapeTomlString(value: String): String =
            sanitizeSingleLine(value).replace("\\", "\\\\").replace("\"", "\\\"")

        /**
         * Safely unpacks a ZIP stream with strict Zip-Slip protection, entry-count cap,
         * and total uncompressed bytes cap (defeats ZIP bombs before disk fills up).
         */
        fun extractZipSafely(
            rawIn: InputStream,
            stageDir: File,
            maxBytes: Long = MAX_EXTRACT_BYTES,
            maxFiles: Int = MAX_EXTRACT_FILES
        ): Int {
            val counted = object : java.io.FilterInputStream(rawIn) {
                var count = 0L
                override fun read(): Int = super.read().also { if (it >= 0) count++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
            }
            val canonicalStage = stageDir.canonicalPath + File.separator
            var extractedFiles = 0
            var totalBytes = 0L
            ZipInputStream(BufferedInputStream(counted)).use { zis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val rawName = entry.name.replace('\\', '/')
                    if (rawName.startsWith("/") || rawName.contains("../") || rawName == "..") {
                        throw SecurityException("Entrada ZIP insegura: ${entry.name}")
                    }
                    val outFile = File(stageDir, rawName)
                    val canonicalOut = outFile.canonicalPath
                    if (!canonicalOut.startsWith(canonicalStage)) {
                        throw SecurityException("Entrada ZIP insegura: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        extractedFiles++
                        if (extractedFiles > maxFiles) {
                            throw SecurityException("ZIP rechazado: demasiados archivos (máx. $maxFiles)")
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n <= 0) break
                                totalBytes += n
                                if (totalBytes > maxBytes) {
                                    throw SecurityException("ZIP rechazado: tamaño descomprimido supera el límite seguro (${maxBytes / (1024 * 1024)} MB)")
                                }
                                if (totalBytes > BOMB_CHECK_BYTES && totalBytes / BOMB_RATIO > counted.count) {
                                    throw SecurityException("ZIP rechazado: compresión anormal (parece una bomba ZIP)")
                                }
                                fos.write(buf, 0, n)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
            return extractedFiles
        }

        /**
         * Quita de `objects/` lo que no menciona ningún `.manifest`. Ante cualquier índice que no se
         * entienda no borra nada.
         */
        fun deleteOrphanBackupObjects(backupsDir: File): Long {
            val hash = Regex("^[0-9a-f]{64}$")
            val used = HashSet<String>()
            val manifests = backupsDir.listFiles()?.filter { it.isFile && it.name.endsWith(".manifest") }.orEmpty()
            if (manifests.isEmpty()) return 0L
            for (m in manifests) {
                val lines = try {
                    m.readLines()
                } catch (_: Exception) {
                    return 0L
                }
                if (lines.firstOrNull() != "soulshale-backup 1") return 0L
                for (l in lines) {
                    if (!l.startsWith("file ")) continue
                    val h = l.split(' ').getOrNull(1).orEmpty()
                    if (!hash.matches(h)) return 0L
                    used.add(h)
                }
            }
            var freed = 0L
            for (f in SafeFiles.walkFiles(File(backupsDir, "objects")).toList()) {
                val name = f.name.removeSuffix(".zst")
                if (hash.matches(name) && name !in used) {
                    val size = f.length()
                    if (f.delete()) freed += size
                }
            }
            return freed
        }

        fun computeSha1Hex(file: File): String {
            val md = MessageDigest.getInstance("SHA-1")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun escapePropertiesValue(value: String): String {
            if (value.isEmpty()) return ""
            val sb = StringBuilder(value.length + 8)
            for ((i, c) in value.withIndex()) {
                when (c) {
                    ' ' -> sb.append(if (i == 0) "\\ " else " ")
                    '\\', ':', '=', '#', '!' -> sb.append('\\').append(c)
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        fun formatServerInvite(
            cfg: ServerConfig,
            tunnelAddress: String,
            localIp: String,
            onlineCount: Int,
            isOnline: Boolean,
            datapackNames: List<String>
        ): String {
            val mainAddr = when {
                tunnelAddress.isNotEmpty() -> tunnelAddress
                cfg.tunnelEnabled && cfg.tunnelName.isNotEmpty() -> "${cfg.tunnelName}.tunnel.soulshale.org"
                else -> "$localIp:${cfg.javaPort}"
            }
            val modeEs = when (cfg.gamemode) {
                "creative" -> "Creativo"
                "adventure" -> "Aventura"
                else -> "Supervivencia"
            }
            val diffEs = when (cfg.difficulty) {
                "peaceful" -> "Pacífico"
                "easy" -> "Fácil"
                "hard" -> "Difícil"
                else -> "Normal"
            }
            val sb = StringBuilder()
            sb.appendLine("🎮 *${cfg.name}* — Servidor Minecraft (JS-Servers)")
            sb.appendLine("🌐 Dirección Java: `$mainAddr`")
            if (cfg.bedrockEnabled) {
                sb.appendLine("📱 Bedrock (LAN/UDP): `$localIp` · Puerto `${cfg.bedrockPort}`")
            }
            sb.appendLine("📦 Versiones: Java 1.20 – 26.4.1 (0 mods necesarios)")
            sb.appendLine("⚔️ Modo: $modeEs · Dificultad: $diffEs${if (cfg.hardcore) " · Hardcore" else ""}")
            if (isOnline) {
                sb.appendLine("🟢 En línea ahora ($onlineCount/${cfg.maxPlayers} jugadores)")
            }
            if (datapackNames.isNotEmpty()) {
                val preview = datapackNames.take(5).joinToString(", ")
                val more = if (datapackNames.size > 5) " (+${datapackNames.size - 5})" else ""
                sb.appendLine("🧩 Packs activos: $preview$more")
            }
            if (cfg.whitelist) {
                sb.appendLine("🔒 Lista blanca activa: avisa al admin con tu nombre para entrar.")
            }
            return sb.toString().trim()
        }
    }

    fun storageBreakdown(id: String): StorageBreakdown {
        val dir = serverDir(id)
        val worldDir = File(dir, "world")
        val backupsDir = File(dir, "backups")
        val logsDir = File(dir, "logs")
        val backups = listBackups(id)
        val logFiles = logsDir.listFiles()?.filter { it.isFile } ?: emptyList()
        val freeBytes = try {
            StatFs(serversRoot.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
        return StorageBreakdown(
            worldBytes = dirSizeBytes(worldDir),
            previousWorldsBytes = listPreviousWorlds(id).sumOf { SafeFiles.sizeBytes(it) },
            previousWorldsCount = listPreviousWorlds(id).size,
            backupsBytes = dirSizeBytes(backupsDir),
            logsBytes = dirSizeBytes(logsDir),
            sharedCacheBytes = dirSizeBytes(sharedCacheDir),
            deviceFreeBytes = freeBytes,
            backupCount = backups.size,
            logCount = logFiles.size
        )
    }

    fun cleanOldLogs(id: String): Long {
        val logsDir = File(serverDir(id), "logs")
        if (!logsDir.exists()) return 0L
        var freed = 0L
        logsDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name != "latest.log") {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        return freed
    }

    /**
     * Borra las copias más antiguas y, con el servidor detenido, los datos que ya no usa ninguna.
     * (Encendido, el motor limpia esos datos él solo al hacer la siguiente copia.)
     */
    fun pruneOldBackups(id: String, keepCount: Int): Pair<Int, Long> {
        var removed = 0
        var freed = 0L
        for (b in listBackups(id).drop(keepCount.coerceAtLeast(1))) {
            val sz = b.length()
            if (b.delete()) {
                removed++
                freed += sz
            }
        }
        if (removed > 0 && acquireStopped(id, "limpiando copias") == null) {
            try {
                freed += deleteOrphanBackupObjects(File(serverDir(id), "backups"))
            } finally {
                release(id)
            }
        }
        return removed to freed
    }

    private fun dirSizeBytes(file: File): Long = SafeFiles.sizeBytes(file)
}
