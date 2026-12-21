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
            val j = JSONObject(metaFile.readText())
            val rawGm = j.optString("gamemode", "survival").lowercase(Locale.ROOT)
            val safeGm = if (rawGm in setOf("survival", "creative", "adventure", "spectator")) rawGm else "survival"
            val rawDiff = j.optString("difficulty", "normal").lowercase(Locale.ROOT)
            val safeDiff = if (rawDiff in setOf("peaceful", "easy", "normal", "hard")) rawDiff else "normal"
            ServerConfig(
                id = id,
                name = sanitizeSingleLine(j.optString("name", id)).ifEmpty { id }.take(64),
                motd = sanitizeSingleLine(j.optString("motd", "Servidor JS-Craft")).ifEmpty { "Servidor JS-Craft" }.take(160),
                gamemode = safeGm,
                difficulty = safeDiff,
                hardcore = j.optBoolean("hardcore", false),
                seed = sanitizeSingleLine(j.optString("seed", "")).take(64),
                levelType = sanitizeSingleLine(j.optString("levelType", "minecraft:normal")).ifEmpty { "minecraft:normal" }.take(64),
                generateStructures = j.optBoolean("generateStructures", true),
                maxPlayers = j.optInt("maxPlayers", 8).coerceIn(1, 100),
                onlineMode = j.optBoolean("onlineMode", true),
                whitelist = j.optBoolean("whitelist", false),
                enforceWhitelist = j.optBoolean("enforceWhitelist", false),
                spawnProtection = j.optInt("spawnProtection", 0).coerceIn(0, 256),
                multiversion = sanitizeSingleLine(j.optString("multiversion", "all")).ifEmpty { "all" }.take(48),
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
            put("welcomeGreetingEnabled", config.welcomeGreetingEnabled)
            put("welcomeGreetingEveryJoin", config.welcomeGreetingEveryJoin)
            put("welcomeGreetingText", config.welcomeGreetingText)
            put("resourcePackUrl", config.resourcePackUrl)
            put("resourcePackSha1", config.resourcePackSha1)
            put("resourcePackRequired", config.resourcePackRequired)
            put("resourcePackPrompt", config.resourcePackPrompt)
            put("resourcePackLocalFile", config.resourcePackLocalFile)
        }
        File(dir, "jscraft.json").writeText(j.toString(2))
        writeEula(dir)
        writeServerProperties(dir, config)
        writeSoulshaleToml(dir, config)
    }

    fun deleteServer(id: String): Boolean {
        if (!isValidServerId(id)) return false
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
        sb.appendLine("motd=${sanitizeSingleLine(c.motd)}")
        sb.appendLine("gamemode=${sanitizeSingleLine(c.gamemode)}")
        sb.appendLine("difficulty=${sanitizeSingleLine(c.difficulty)}")
        sb.appendLine("hardcore=${c.hardcore}")
        sb.appendLine("level-name=world")
        sb.appendLine("level-seed=${sanitizeSingleLine(c.seed)}")
        sb.appendLine("level-type=${sanitizeSingleLine(c.levelType)}")
        sb.appendLine("generate-structures=${c.generateStructures}")
        sb.appendLine("max-players=${c.maxPlayers.coerceIn(1, 100)}")
        sb.appendLine("online-mode=${c.onlineMode}")
        sb.appendLine("white-list=${c.whitelist}")
        sb.appendLine("enforce-whitelist=${c.enforceWhitelist}")
        sb.appendLine("spawn-protection=${c.spawnProtection.coerceIn(0, 256)}")
        sb.appendLine("server-port=${c.javaPort.coerceIn(1024, 65535)}")
        sb.appendLine("view-distance=${c.viewDistance.coerceIn(2, 32)}")
        sb.appendLine("simulation-distance=${c.simulationDistance.coerceIn(2, 32)}")
        sb.appendLine("pause-when-empty-seconds=${c.pauseWhenEmptySec.coerceIn(0, 86400)}")
        sb.appendLine("enforce-secure-profile=${c.onlineMode}")
        sb.appendLine("op-permission-level=4")
        sb.appendLine("function-permission-level=2")
        sb.appendLine("enable-status=true")
        sb.appendLine("sync-chunk-writes=true")
        sb.appendLine("resource-pack=${escapePropertiesValue(sanitizeSingleLine(c.resourcePackUrl))}")
        sb.appendLine("resource-pack-sha1=${c.resourcePackSha1.trim().lowercase(Locale.ROOT).replace(Regex("[^0-9a-f]"), "").take(40)}")
        sb.appendLine("require-resource-pack=${c.resourcePackRequired}")
        val cleanPrompt = sanitizeSingleLine(c.resourcePackPrompt)
        if (cleanPrompt.isNotBlank()) {
            val promptJson = JSONObject().put("text", cleanPrompt).toString()
            sb.appendLine("resource-pack-prompt=${escapePropertiesValue(promptJson)}")
        } else {
            sb.appendLine("resource-pack-prompt=")
        }
        File(dir, "server.properties").writeText(sb.toString())
    }

    private fun writeSoulshaleToml(dir: File, c: ServerConfig) {
        val releaseLine = if (c.releaseWhenEmpty) "60" else "\"disabled\""
        val backupIntervalLine = if (c.backupIntervalMin > 0) "${c.backupIntervalMin.coerceIn(1, 10080)}" else "\"disabled\""
        val tunnelEscaped = escapeTomlString(c.tunnelName.trim().lowercase(Locale.ROOT))
        val prefixEscaped = escapeTomlString(c.bedrockPrefix)
        val multiEscaped = escapeTomlString(c.multiversion)
        val fmtEscaped = escapeTomlString(c.backupFormat)
        val tomlFile = File(dir, "soulshale.toml")
        val preservedTail = extractPreservedTomlSections(tomlFile)
        val toml = """
            # Generated by JS-Craft
            profile = "${c.profile.key}"

            [admin]
            control-socket = "@jscraft-${c.id}"

            [performance.threads]
            compute = ${c.computeThreads.coerceIn(1, 16)}

            [performance.budget]
            cpu = ${c.computeThreads.coerceIn(1, 16)}.0
            memory = ${if (c.autoMemory) 0 else c.manualMemoryMb.coerceIn(128, 8192)}

            [performance.memory]
            release-when-empty = $releaseLine

            [performance.sleep]
            after = "disabled"

            [storage]
            world-format = "${c.worldFormat.key}"

            [backup]
            interval = $backupIntervalLine
            keep = ${c.backupKeep.coerceIn(1, 50)}
            format = "$fmtEscaped"

            [multiversion]
            versions = "$multiEscaped"

            [bedrock]
            enabled = ${c.bedrockEnabled}
            port = ${c.bedrockPort.coerceIn(1024, 65535)}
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
        """.trimIndent() + "\n" + preservedTail
        tomlFile.writeText(toml)
    }

    private fun extractPreservedTomlSections(file: File): String {
        if (!file.exists()) return ""
        return try {
            val lines = file.readLines()
            val out = StringBuilder()
            var keeping = false
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                    keeping = trimmed.startsWith("[schedule") || trimmed.startsWith("[pregen")
                    if (keeping) out.append('\n')
                }
                if (keeping) out.appendLine(line)
            }
            out.toString()
        } catch (_: Exception) {
            ""
        }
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

    fun computeSha1FromRemoteUrl(urlStr: String): Pair<Boolean, String> {
        val cleanUrl = urlStr.trim()
        if (!cleanUrl.startsWith("https://", true) && !cleanUrl.startsWith("http://", true)) {
            return false to "Solo se permiten enlaces http:// o https://"
        }
        return try {
            val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 25000
                setRequestProperty("User-Agent", "Jowy05/JS-Craft/0.5.0")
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
        val srcDir = serverDir(serverId)
        return try {
            destZip.parentFile?.mkdirs()
            val manifest = JSONObject()
                .put("bundleVersion", 1)
                .put("appVersion", "0.5.0")
                .put("serverId", cfg.id)
                .put("serverName", cfg.name)
                .put("exportedAtMs", System.currentTimeMillis())
                .toString(2)

            var fileCount = 0
            FileOutputStream(destZip).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    zos.putNextEntry(ZipEntry("jscraft-bundle.json"))
                    zos.write(manifest.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    val basePath = srcDir.canonicalPath
                    val buf = ByteArray(16 * 1024)
                    val skipTopDirs = setOf("cache", "logs", "backups")
                    srcDir.walkTopDown()
                        .onEnter { dir ->
                            if (dir == srcDir) return@onEnter true
                            val rel = dir.canonicalPath.removePrefix(basePath).trimStart(File.separatorChar, '/')
                            val top = rel.substringBefore(File.separatorChar).substringBefore('/')
                            !top.startsWith(".") && !skipTopDirs.contains(top.lowercase(Locale.ROOT))
                        }
                        .filter { it.isFile && !it.name.startsWith(".tmp") && !it.name.startsWith(".web_upload") }
                        .forEach { f ->
                            val rel = f.canonicalPath.removePrefix(basePath)
                                .trimStart(File.separatorChar, '/')
                                .replace('\\', '/')
                            if (rel.isNotEmpty() && rel != "jscraft-bundle.json") {
                                zos.putNextEntry(ZipEntry(rel))
                                FileInputStream(f).use { fis ->
                                    while (true) {
                                        val n = fis.read(buf)
                                        if (n <= 0) break
                                        zos.write(buf, 0, n)
                                    }
                                }
                                zos.closeEntry()
                                fileCount++
                            }
                        }
                }
            }
            val sizeMb = String.format(Locale.US, "%.1f MB", destZip.length() / (1024.0 * 1024.0))
            true to "Servidor «${cfg.name}» empaquetado ($fileCount archivos · $sizeMb)"
        } catch (e: Exception) {
            destZip.delete()
            false to "Error al exportar servidor: ${e.message}"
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
            val extracted = extractZipSafely(rawIn, stageDir, maxBytes = MAX_EXTRACT_BYTES, maxFiles = MAX_EXTRACT_FILES)
            if (extracted == 0) return null to "El archivo ZIP está vacío"

            val metaFile = stageDir.walkTopDown().maxDepth(3)
                .firstOrNull { it.isFile && it.name == "jscraft.json" }
                ?: return null to "No es un paquete completo de JS-Craft (falta jscraft.json)"

            val bundleRoot = metaFile.parentFile ?: stageDir
            val rawJson = JSONObject(metaFile.readText())
            val origName = rawJson.optString("name", "Servidor importado").trim().ifEmpty { "Servidor importado" }
            val newId = slugify(origName)
            val destDir = serverDir(newId).apply { mkdirs() }

            // Copy all files from bundleRoot except cache symlink & temporary files
            bundleRoot.listFiles()?.forEach { child ->
                if (child.name == "cache" || child.name == "jscraft-bundle.json") return@forEach
                val target = File(destDir, child.name)
                if (child.isDirectory) {
                    child.copyRecursively(target, overwrite = true)
                } else {
                    child.copyTo(target, overwrite = true)
                }
            }

            // Load parsed config, resolve any port collision on the target phone, fix local RP slug, and rewrite configs
            val usedPorts = listServers().filter { it.id != newId }.map { it.javaPort }.toSet()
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
                resourcePackUrl = migratedRpUrl,
                resourcePackSha1 = migratedRpSha
            )
            saveServer(finalCfg)

            finalCfg to "Servidor «${finalCfg.name}» importado ($extracted archivos · puerto ${finalCfg.javaPort})"
        } catch (e: Exception) {
            null to "Error al importar servidor completo: ${e.message}"
        } finally {
            stageDir.deleteRecursively()
        }
    }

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

    fun cloneServer(sourceId: String, newName: String, includeWorld: Boolean): ServerConfig? {
        val srcCfg = loadServer(sourceId) ?: return null
        val cleanName = newName.trim().ifEmpty { "${srcCfg.name} (copia)" }
        val newId = slugify(cleanName)
        val newCfg = srcCfg.copy(
            id = newId,
            name = cleanName,
            javaPort = nextFreePort(),
            tunnelName = ""
        )
        saveServer(newCfg)

        val srcDir = serverDir(sourceId)
        val dstDir = serverDir(newId)
        for (fileName in listOf("ops.json", "whitelist.json", "banned-players.json", "server-icon.png")) {
            val f = File(srcDir, fileName)
            if (f.exists() && f.isFile) {
                try {
                    f.copyTo(File(dstDir, fileName), overwrite = true)
                } catch (_: Exception) {
                }
            }
        }
        if (includeWorld) {
            val srcWorld = File(srcDir, "world")
            val dstWorld = File(dstDir, "world")
            if (srcWorld.exists() && srcWorld.isDirectory) {
                try {
                    srcWorld.copyRecursively(dstWorld, overwrite = true)
                } catch (_: Exception) {
                }
            }
        }
        return newCfg
    }

    fun importWorldZip(serverId: String, uri: Uri): Pair<Boolean, String> {
        return try {
            context.contentResolver.openInputStream(uri)?.use { rawIn ->
                importWorldZipFromStream(serverId, rawIn)
            } ?: (false to "No se pudo abrir el archivo ZIP")
        } catch (e: Exception) {
            false to "Error al importar mundo: ${e.message ?: "formato inválido"}"
        }
    }

    fun importWorldZipFromStream(serverId: String, rawIn: InputStream): Pair<Boolean, String> {
        if (!isValidServerId(serverId)) return false to "ID de servidor inválido"
        val dir = serverDir(serverId)
        val stageDir = File(dir, ".import_stage_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        return try {
            val extractedFiles = extractZipSafely(rawIn, stageDir, maxBytes = MAX_EXTRACT_BYTES, maxFiles = MAX_EXTRACT_FILES)

            if (extractedFiles == 0) {
                return false to "El archivo ZIP está vacío"
            }

            // Locate the folder containing level.dat (works for root or nested single folder)
            val levelDat = stageDir.walkTopDown()
                .maxDepth(4)
                .firstOrNull { it.isFile && it.name == "level.dat" }
                ?: return false to "No se encontró level.dat dentro del ZIP (no es un mundo válido de Minecraft)"

            val worldSourceDir = levelDat.parentFile ?: stageDir
            val targetWorld = File(dir, "world")
            if (targetWorld.exists()) {
                val backupPrev = File(dir, "world_prev_${System.currentTimeMillis() / 1000}")
                if (!targetWorld.renameTo(backupPrev)) {
                    targetWorld.deleteRecursively()
                }
            }
            if (!worldSourceDir.renameTo(targetWorld)) {
                worldSourceDir.copyRecursively(targetWorld, overwrite = true)
            }

            // Detect Anvil (.mca) vs Soulshale (.vwr) and keep config aligned
            val hasVwr = targetWorld.walkTopDown().any { it.isFile && it.name.endsWith(".vwr", true) }
            val hasMca = targetWorld.walkTopDown().any { it.isFile && it.name.endsWith(".mca", true) }
            val cfg = loadServer(serverId)
            if (cfg != null) {
                val fmt = when {
                    hasVwr -> WorldFormat.SOULSHALE
                    hasMca -> WorldFormat.ANVIL
                    else -> cfg.worldFormat
                }
                if (fmt != cfg.worldFormat) saveServer(cfg.copy(worldFormat = fmt))
            }
            val fmtLabel = if (hasVwr) "Soulshale (.vwr)" else "Anvil / Vanilla"
            true to "Mundo importado ($fmtLabel · $extractedFiles archivos). Inicia el servidor para cargarlo."
        } catch (e: Exception) {
            false to "Error al importar mundo: ${e.message ?: "formato inválido"}"
        } finally {
            stageDir.deleteRecursively()
        }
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

    fun saveWaypoint(serverId: String, wp: Waypoint): List<Waypoint> {
        val existing = listWaypoints(serverId).filterNot { it.id == wp.id }
        val list = (existing + wp).takeLast(MAX_WAYPOINTS_PER_SERVER)
        writeWaypoints(serverId, list)
        return list
    }

    fun deleteWaypoint(serverId: String, wpId: String): List<Waypoint> {
        val list = listWaypoints(serverId).filterNot { it.id == wpId }
        writeWaypoints(serverId, list)
        return list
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
        val f = File(serverDir(serverId), "waypoints.json")
        f.parentFile?.mkdirs()
        f.writeText(arr.toString(2))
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

    fun markPlayerSeen(serverId: String, name: String) {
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
        f.parentFile?.mkdirs()
        f.writeText(obj.toString(2))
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

    fun zipDirectoryToStream(sourceDir: File, out: OutputStream) {
        ZipOutputStream(out).use { zos ->
            val basePath = sourceDir.canonicalPath
            val buf = ByteArray(16 * 1024)
            sourceDir.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = f.canonicalPath.removePrefix(basePath).trimStart(File.separatorChar, '/').replace('\\', '/')
                if (rel.isNotEmpty()) {
                    zos.putNextEntry(ZipEntry(rel))
                    FileInputStream(f).use { fis ->
                        while (true) {
                            val n = fis.read(buf)
                            if (n <= 0) break
                            zos.write(buf, 0, n)
                        }
                    }
                    zos.closeEntry()
                }
            }
        }
    }

    companion object {
        const val MAX_EXTRACT_FILES = 25_000
        const val MAX_EXTRACT_BYTES = 768L * 1024L * 1024L // 768 MB max uncompressed (stops ZIP bombs)
        const val MAX_RESOURCE_PACK_BYTES = 150L * 1024L * 1024L
        const val MAX_WAYPOINTS_PER_SERVER = 100
        private val serverIdRegex = Regex("^[a-z0-9][a-z0-9_-]{0,40}$")
        private val localRpPathRegex = Regex("""/rp/[^/]+/[^/?#]+""")

        fun rewriteMigratedLocalPackUrl(url: String, newServerId: String, localFile: String): String {
            if (localFile.isBlank() || !url.contains("/rp/")) return url
            return localRpPathRegex.replaceFirst(url, "/rp/$newServerId/$localFile")
        }

        fun isValidServerId(id: String): Boolean = serverIdRegex.matches(id)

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
            val canonicalStage = stageDir.canonicalPath + File.separator
            var extractedFiles = 0
            var totalBytes = 0L
            ZipInputStream(BufferedInputStream(rawIn)).use { zis ->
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
                                fos.write(buf, 0, n)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
            return extractedFiles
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

    fun pruneOldBackups(id: String, keepCount: Int): Pair<Int, Long> {
        val backups = listBackups(id)
        val keep = keepCount.coerceAtLeast(1)
        if (backups.size <= keep) return 0 to 0L
        var removed = 0
        var freed = 0L
        for (b in backups.drop(keep)) {
            val sz = dirSizeBytes(b)
            if (b.deleteRecursively()) {
                removed++
                freed += sz
            }
        }
        return removed to freed
    }

    private fun dirSizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
