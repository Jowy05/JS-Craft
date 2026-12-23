package dev.jowy05.jscraft.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.StatFs
import android.system.Os
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.IpBanRecord
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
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
import java.util.zip.ZipOutputStream

class ServerRepository(private val context: Context) {
    /** Protege «arrancar» frente a «importar / restaurar / borrar» el mismo servidor. */
    val lifecycleLock = Any()
    private val busy = HashMap<String, String>()
    private val metaLock = Any()

    /** Lo pone [ServerManager]: indica si el motor de ese servidor está en marcha (o arrancando). */
    @Volatile
    var isServerActive: (String) -> Boolean = { false }

    /** Lo pone la app: se llama con un servidor justo antes de borrarlo. */
    @Volatile
    var beforeDelete: (ServerConfig) -> Unit = {}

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
            d.listFiles().orEmpty().filter { f ->
                when {
                    // «Crear servidor» puede estar esperando a volver del navegador o de elegir archivos: Android cierra la app mientras tanto.
                    f.name.startsWith(DRAFT_PREFIX) -> System.currentTimeMillis() - f.lastModified() > DRAFT_KEEP_MS
                    else -> LEFTOVER_PREFIXES.any { f.name.startsWith(it) } || (f.name.startsWith(".") && f.name.endsWith(".tmp"))
                }
            }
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
    fun applyChanges(base: ServerConfig, edited: ServerConfig): ServerConfig = synchronized(metaLock) {
        val current = loadServer(base.id) ?: edited
        val from = configJson(base)
        val to = configJson(edited)
        val out = configJson(current)
        for (k in to.keys()) if (to.get(k) != from.opt(k)) out.put(k, to.get(k))
        parseConfig(base.id, out).also { saveServer(it) }
    }

    /** Cambia algo de un servidor sin pisar lo que se esté guardando a la vez desde otro sitio. */
    fun edit(id: String, change: (ServerConfig) -> ServerConfig): Unit = synchronized(metaLock) {
        val cfg = loadServer(id) ?: return
        val updated = change(cfg)
        if (updated != cfg) saveServer(updated)
    }

    /** La dirección que inventa el servicio pasa a ser la del servidor: se ve aunque esté apagado y no se pierde al borrarlo. */
    fun keepGivenAddress(id: String, address: String): Unit = synchronized(metaLock) {
        val cfg = loadServer(id) ?: return
        val name = TunnelNames.ofAddress(address) ?: return
        TunnelKeys.noteName(serverDir(id), name)
        if (cfg.tunnelName.isEmpty()) saveServer(cfg.copy(tunnelName = name))
    }

    private fun parseConfig(id: String, j: JSONObject): ServerConfig {
        val rawGm = j.optString("gamemode", "survival").lowercase(Locale.ROOT)
        val safeGm = if (rawGm in setOf("survival", "creative", "adventure", "spectator")) rawGm else "survival"
        val kind = ServerKind.entries.firstOrNull { it.key == j.optString("kind") } ?: ServerKind.VANILLA
        val rawDiff = j.optString("difficulty", "normal").lowercase(Locale.ROOT)
        val safeDiff = if (rawDiff in setOf("peaceful", "easy", "normal", "hard")) rawDiff else "normal"
        return ServerConfig(
            id = id,
            name = sanitizeSingleLine(j.optString("name", id)).ifEmpty { id }.take(64),
            kind = kind,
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
            tunnelEnabled = j.optBoolean("tunnelEnabled", false) && OutsideAccess.TUNNEL in OutsideAccess.of(kind),
            tunnelName = sanitizeSingleLine(j.optString("tunnelName", "")).take(48),
            tunnelConfirmOffline = j.optBoolean("tunnelConfirmOffline", false),
            directEnabled = j.optBoolean("directEnabled", false),
            directName = j.optString("directName", "").takeIf(TunnelNames::isValid) ?: "",
            guests = parseGuests(j.optString("guests", "")),
            bedrockEnabled = j.optBoolean("bedrockEnabled", false),
            bedrockPort = j.optInt("bedrockPort", 19132).coerceIn(1024, 65535),
            bedrockOnlineMode = j.optBoolean("bedrockOnlineMode", true),
            bedrockPrefix = j.optString("bedrockPrefix").takeIf(::isValidBedrockPrefix) ?: ".",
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

    /** Nombre del servidor de este móvil que ya usa esa dirección. */
    fun ownerOfAddress(name: String, except: String? = null): String? = listServers().firstOrNull { it.id != except && it.tunnelName == name }?.name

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
        put("kind", config.kind.key)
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
        put("directEnabled", config.directEnabled)
        put("directName", config.directName)
        put("guests", config.guests.joinToString(","))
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

    /**
     * Mientras exista, el servidor cierra la puerta a quien no llame desde la red de casa, aunque el router siga teniendo el puerto abierto.
     * Lo mira en cada llamada, así que vale también con él encendido. Solo lo quita la entrada directa, y no antes de comprobar que se puede.
     */
    fun homeOnlyFile(id: String): File = File(serverDir(id), HOME_ONLY_FILE)

    fun setHomeOnly(id: String, on: Boolean) {
        val file = homeOnlyFile(id)
        if (!on) file.delete() else if (!file.exists()) file.createNewFile()
    }

    /** La última IP de casa con la que se llegó desde fuera a un servidor con entrada directa. Vacía si aún no se ha llegado. */
    fun lastPublicIp(id: String): String = try {
        File(serverDir(id), LAST_IP_FILE).takeIf { it.isFile }?.readText()?.takeIf { OutsideWorld.IPV4.matches(it) }.orEmpty()
    } catch (_: java.io.IOException) {
        ""
    }

    /** La apunta. `true` si antes era otra: la dirección que tienen los amigos ya no vale. */
    fun notePublicIp(id: String, ip: String): Boolean {
        val before = lastPublicIp(id)
        if (before == ip || !serverDir(id).isDirectory) return false
        SafeFiles.writeAtomically(File(serverDir(id), LAST_IP_FILE), ip)
        return before.isNotEmpty()
    }

    /** La dirección que hay que dar para entrar en él. */
    fun friendAddress(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): FriendAddress =
        FriendAddress.of(cfg, state, tel.localIp, { lastPublicIp(cfg.id) }, { TunnelKeys.nameOfKey(serverDir(cfg.id)).orEmpty() })

    /**
     * Hasta la 0.7.0 no se apuntaba de qué dirección es la clave de cada servidor, y sin eso no se puede volver a ella ni guardarla al borrarlo.
     * Lo que dice el registro del motor va por delante de lo que se escribió: puede que aún no se la hubieran dado.
     * Devuelve si no ha quedado ninguno sin apuntar: con el móvil lleno no se puede escribir, y hay que volver a probar otro día.
     */
    fun noteOldTunnelNames(): Boolean = listServers().map { cfg ->
        try {
            noteOldTunnelName(cfg)
            true
        } catch (e: java.io.IOException) {
            android.util.Log.e("JSCraft", "No se ha podido apuntar la dirección de ${cfg.id}", e)
            false
        }
    }.all { it }

    private fun noteOldTunnelName(cfg: ServerConfig) {
        val dir = serverDir(cfg.id)
        if (!File(dir, TunnelKeys.KEY_FILE).isFile || TunnelKeys.nameOfKey(dir) != null) return
        val seen = try {
            File(dir, "logs/latest.log").takeIf { it.isFile }?.useLines { lines ->
                lines.filter(EngineLog::isOwn).mapNotNull { EngineLog.tunnelAddress(it.replace(EngineLog.PREFIX, "")) }.lastOrNull()
            }
        } catch (_: java.io.IOException) {
            null
        }
        val name = seen?.let(TunnelNames::ofAddress) ?: cfg.tunnelName.takeIf(TunnelNames::isValid) ?: return
        TunnelKeys.noteName(dir, name)
        edit(cfg.id) { if (it.tunnelName.isEmpty()) it.copy(tunnelName = name) else it }
    }

    /** Escribe lo que lee el motor al arrancar. */
    fun writeEngineFiles(config: ServerConfig) {
        val dir = serverDir(config.id)
        writeEula(dir)
        writeServerProperties(dir, config)
        if (config.kind != ServerKind.MODS) writeSoulshaleToml(dir, config)
    }

    /** Si el motor se quedó con la lista blanca puesta, lo apunta. Al revés no: ante la duda, cerrado. */
    fun keepWhitelistOn(id: String) = syncWhitelistFromEngine(id, startedWith = false)

    /**
     * El motor guarda `whitelist on/off` en su propio fichero. Si alguien la cambió desde el juego o la
     * consola ([startedWith] es el valor con el que arrancó), se copia a la configuración. Si el motor
     * no la ha tocado manda lo que diga la app: puede haberse activado ahí para el próximo arranque.
     * Quitarla desde el juego en un servidor abierto a internet vale solo para esa vez.
     */
    fun syncWhitelistFromEngine(id: String, startedWith: Boolean) {
        try {
            val live = engineWhitelist(id) ?: return
            if (live != startedWith) edit(id) { if (live || it.outside == OutsideAccess.HOME) it.copy(whitelist = live) else it }
        } catch (_: Exception) {
        }
    }

    /** Si el motor tiene puesta la lista blanca, también encendido. `null` si no se sabe. */
    fun engineWhitelist(id: String): Boolean? = engineSwitch(id, "white-list")

    private fun engineSwitch(id: String, key: String): Boolean? = try {
        EngineConfigFiles.readProperty(File(serverDir(id), "server.properties").readText(), key)?.toBooleanStrictOrNull()
    } catch (_: java.io.IOException) {
        null
    }

    fun deleteServer(id: String): Boolean {
        if (!isValidServerId(id)) return false
        if (acquireStopped(id, "eliminando el servidor") != null) return false
        return try {
            // `cache` es un enlace a la caché Vanilla de todos los servidores: solo se quita el enlace.
            synchronized(metaLock) { panicMemory.remove(id) }
            try {
                loadServer(id)?.let(beforeDelete)
            } catch (_: java.io.IOException) {
                // Con el móvil lleno no se puede guardar su clave, y es cuando más falta hace poder borrarlo.
            }
            SafeFiles.deleteTree(serverDir(id))
        } finally {
            release(id)
        }
    }

    /** Otro servidor de este móvil con la misma clave del túnel: hasta la 0.7.0 pasaba al importar un ZIP con el original delante. */
    fun sharesKeyWith(id: String): String? {
        val key = readKey(id) ?: return null
        return listServers().firstOrNull { it.id != id && readKey(it.id) == key }?.name
    }

    /** Le quita la clave: la dirección que compartía se la queda el otro. */
    fun forgetKey(id: String) {
        for (f in listOf(TunnelKeys.KEY_FILE, TunnelKeys.PASS_FILE, TunnelKeys.NAME_FILE)) File(serverDir(id), f).delete()
    }

    private fun readKey(id: String): String? = File(serverDir(id), TunnelKeys.KEY_FILE).takeIf { it.isFile }?.readText()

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
            // Quien recorre internet preguntando a cada servidor no tiene por qué ver cómo se llama la gente que hay dentro.
            "hide-online-players" to "true",
            // Otras puertas al servidor que la app no usa. Un ZIP de otra persona las podría traer abiertas.
            "enable-rcon" to "false",
            "enable-query" to "false",
            "management-server-enabled" to "false",
            "server-ip" to "",
            "resource-pack" to sanitizeSingleLine(c.resourcePackUrl),
            "resource-pack-sha1" to c.resourcePackSha1.trim().lowercase(Locale.ROOT).replace(Regex("[^0-9a-f]"), "").take(40),
            "require-resource-pack" to c.resourcePackRequired.toString(),
            "resource-pack-prompt" to if (cleanPrompt.isBlank()) "" else mcJson(JSONObject().put("text", cleanPrompt))
        )
        if (c.kind == ServerKind.MODS) {
            owned["sync-chunk-writes"] = "false" // con el almacenamiento de un móvil, esperar a cada escritura son parones
            owned["use-native-transport"] = "false" // esa parte de Netty es para Linux, no para Android
            owned["max-tick-time"] = "-1" // Minecraft se cierra solo si un ciclo pasa de un minuto; aquí ya vigila la app
        }
        val existing = if (file.exists()) file.readText() else null
        val listsAre = appliedOnlineMode(c.id)
        if (listsAre != null && listsAre != c.onlineMode) PlayerIdentities.switch(dir, c.onlineMode, opsMayEnter = c.whitelist)
        SafeFiles.writeAtomically(file, EngineConfigFiles.mergeProperties(existing, owned), durable = false)
    }

    /** ¿Tiene alguien algo que perder si pasa a ser otra persona? Sus cosas, si ya ha jugado, o ser operador. */
    fun knowsPlayers(id: String): Boolean =
        File(serverDir(id), "world/players/data").list().orEmpty().any { it.endsWith(".dat") } || loadOfflineLists(id).any { it.isOp }

    /** El Modo Online de la última vez que se escribieron sus ajustes: el que tiene puesto el servidor, y del que son sus listas. */
    fun appliedOnlineMode(id: String): Boolean? = engineSwitch(id, "online-mode")

    private fun writeSoulshaleToml(dir: File, c: ServerConfig) {
        fun str(v: String) = "\"${escapeTomlString(v)}\""
        val file = File(dir, "soulshale.toml")
        val existing = if (file.exists()) file.readText() else null
        val owned = linkedMapOf<String, Map<String, String>>(
            "" to linkedMapOf("profile" to str(c.profile.key)),
            "admin" to linkedMapOf("control-socket" to str("@jscraft-${c.id}"), "rcon-bind" to str("127.0.0.1"), "query-bind" to str("127.0.0.1")),
            // Con esto, la comprobación de la cuenta y la lista blanca se dejan en manos de otro servidor que va delante. Aquí no hay ninguno.
            "proxy" to linkedMapOf(
                "bungeecord" to "false", "velocity-secret" to str(""), "bungeeguard-tokens" to "[]", "trusted-proxies" to "[]", "allow-direct-connections" to "false"
            ),
            // Sin comprobar cuentas, alguien se podía llamar «@a», que en una orden son todos los que hay dentro.
            "security" to linkedMapOf("reasonable-player-names" to "true", "max-new-connections-per-ip" to "20", "max-pending-connections" to "64"),
            // Son para la app: un operador podía quitar desde el chat la comprobación de las cuentas, y se quedaba así para siempre.
            // Se suman a las que haya bloqueado el dueño por su cuenta.
            "commands" to linkedMapOf("blocked" to (ENGINE_ONLY_COMMANDS + EngineConfigFiles.readList(existing, "commands.blocked")).distinct().joinToString(", ", "[", "]") { str(it) }),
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
                // El motor lo abre al arrancar aunque no compruebe las cuentas: eso solo si se ha aceptado.
                "enabled" to "${c.tunnelEnabled && (c.onlineMode || c.tunnelConfirmOffline)}",
                "name" to str(TunnelNames.forEngine(c.tunnelName))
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

    /** Carpeta de un servidor que todavía no existe. Si no se llega a crear, se borra al abrir la app otro día. */
    fun newDraft(): File = File(serversRoot, "$DRAFT_PREFIX${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }

    /** Crea el servidor con los archivos que se fueron dejando en [draft]. */
    fun createServer(config: ServerConfig, draft: File?) {
        val dir = serverDir(config.id)
        try {
            if (draft != null && draft.isDirectory) {
                // Se añadieron mods y luego se cambió de tipo: a Soulshale no le sirven.
                if (config.kind != ServerKind.MODS) draft.listFiles().orEmpty().filter { it.name != "world" }.forEach { SafeFiles.deleteTree(it) }
                SafeFiles.moveReplacing(draft, dir)
            }
            saveServer(config)
        } catch (e: Exception) {
            SafeFiles.deleteTree(dir)
            throw e
        }
    }

    /** Lo que ha entrado, y el nombre y el motivo de lo que no. */
    class Added(val files: List<UserFile>, val rejected: List<Pair<String, String>>)

    /**
     * Copia lo que ha elegido el usuario y lo deja en su sitio dentro de [root], que es la carpeta de un servidor o la de
     * uno por crear. Lo que no vale no deja rastro. [progress] recibe qué se está haciendo, listo para enseñar. Si se cancela a mitad,
     * lo que ya había entrado se queda.
     */
    fun addUserFiles(root: File, picked: List<Pair<Uri, String>>, wantMods: Boolean, cancelled: () -> Boolean = { false }, progress: (String) -> Unit): Added {
        val intake = FileIntake(this, root, wantMods, progress, cancelled)
        try {
            for ((n, pick) in picked.withIndex()) {
                if (cancelled()) break
                val (uri, name) = pick
                progress(if (picked.size > 1) "${n + 1} de ${picked.size}: $name" else name)
                intake.take(name) { context.contentResolver.openInputStream(uri) }
            }
            // Se miran ya, fuera del hilo de la pantalla: al pintar la lista estarán recordados.
            listMods(root)
            listDatapackFiles(root)
        } finally {
            intake.close()
        }
        return Added(intake.ok, intake.rejected)
    }

    private val inspected = java.util.concurrent.ConcurrentHashMap<String, UserFile>()

    /** Sin la carpeta: al crear el servidor, la suya cambia de nombre. */
    private fun seenAs(f: File) = "${f.name.removeSuffix(MOD_OFF)}|${f.length()}|${f.lastModified()}"

    private fun seen(f: File, wantMods: Boolean): UserFile =
        inspected.getOrPut(seenAs(f)) { UserFiles.inspect(f, f.name.removeSuffix(MOD_OFF), wantMods) }.let { if (it.file == f) it else it.copy(file = f) }

    private fun modFiles(root: File): List<File> =
        File(root, MODS_DIR).listFiles { f -> f.isFile && !f.name.startsWith(".") && (f.name.endsWith(".jar") || f.name.endsWith(".jar$MOD_OFF")) }.orEmpty().toList()

    /** Mods de un servidor (o de uno por crear), también los apagados. Mirar cada uno por dentro cuesta: se recuerda. */
    fun listMods(root: File): List<UserFile> = modFiles(root).map { seen(it, wantMods = true) }.sortedBy { it.title.lowercase(Locale.ROOT) }

    /** Cuántos mods encendidos hay, sin abrirlos. */
    fun countMods(root: File): Int = modFiles(root).count { !it.name.endsWith(MOD_OFF) }

    /** Si [listMods] va a contestar al momento, o antes hay que abrir unos cuantos. */
    fun modsSeen(root: File): Boolean = modFiles(root).count { !inspected.containsKey(seenAs(it)) } < 6

    fun listDatapackFiles(root: File): List<UserFile> = File(root, "world/datapacks").listFiles().orEmpty()
        .filter { !it.name.startsWith(".") }
        .map { f ->
            if (f.isDirectory) return@map UserFile(f, UserFile.Kind.DATAPACK, f.name)
            // Antes de la 0.7.0 entraban tal cual, y el juego solo mira en la raíz del ZIP.
            seen(f, wantMods = false).let { if (it.nested) it.copy(problem = "El juego no lo ve: va metido en una carpeta. Quítalo y añádelo otra vez.") else it }
        }.sortedBy { it.title.lowercase(Locale.ROOT) }

    /** Un mod apagado se queda en la carpeta con otra extensión, y Fabric no lo mira. */
    fun setModEnabled(mod: UserFile, enabled: Boolean): Boolean {
        val name = mod.file.name.removeSuffix(MOD_OFF)
        val target = File(mod.file.parentFile, if (enabled) name else name + MOD_OFF)
        return target == mod.file || mod.file.renameTo(target)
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

    /** Pone el mundo de una copia de un servidor con mods. El que había se guarda como mundo anterior. */
    fun restoreZipBackup(id: String, name: String): Pair<Boolean, String> {
        val dir = serverDir(id)
        val zip = listBackups(id).firstOrNull { it.name == name && name.endsWith(".zip") } ?: return false to "esa copia ya no está"
        val stage = File(dir, ".import_stage_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        return try {
            val size = java.util.zip.ZipFile(zip).use { z -> z.entries().asSequence().sumOf { it.size.coerceAtLeast(0) } }
            Copier(::freeStorageBytes).requireRoom(size)
            // Es una copia nuestra: no hay más límite que el sitio.
            FileInputStream(zip).use { extractZipSafely(it, stage, maxBytes = Long.MAX_VALUE, maxFiles = Int.MAX_VALUE, foreign = false) }
            val fresh = File(stage, "world").takeIf { File(it, "level.dat").isFile } ?: return false to "la copia no tiene un mundo dentro"
            swapWorld(dir, fresh)
            true to ""
        } catch (e: Exception) {
            false to (e.message ?: "error de disco")
        } finally {
            SafeFiles.deleteTree(stage)
        }
    }

    /** Pone [fresh] como mundo de un servidor apagado y devuelve dónde queda el que había. Si algo falla, todo sigue como estaba. */
    private fun swapWorld(dir: File, fresh: File): File? {
        val world = File(dir, "world")
        val now = System.currentTimeMillis() / 1000
        val previous = if (!world.exists()) null else (now..now + 100).map { File(dir, "$PREVIOUS_PREFIX$it") }.first { !it.exists() }
        if (previous != null) SafeFiles.moveReplacing(world, previous)
        try {
            SafeFiles.moveReplacing(fresh, world)
        } catch (e: Exception) {
            if (previous != null) SafeFiles.moveReplacing(previous, world)
            throw e
        }
        return previous
    }

    /** Vuelve a uno de los mundos anteriores. El de ahora pasa a ser uno de ellos, así que se puede ir y volver. */
    fun returnToWorld(id: String, previous: File): Pair<Boolean, String> {
        acquireStopped(id, "cambiando de mundo")?.let { return false to it }
        return try {
            if (previous !in listPreviousWorlds(id)) return false to "Ese mundo ya no está"
            swapWorld(serverDir(id), previous)
            alignWorldFormat(id)
            true to "Hecho. El mundo que había queda en «Mundos anteriores»."
        } catch (e: Exception) {
            false to "No se ha podido cambiar: ${e.message ?: "error de disco"}"
        } finally {
            release(id)
        }
    }

    /** Los ajustes tienen que decir en qué formato está el mundo que hay. Devuelve si es el de Soulshale. */
    private fun alignWorldFormat(id: String): Boolean {
        val files = SafeFiles.walkFiles(File(serverDir(id), "world")).map { it.name.lowercase(Locale.ROOT) }
        val soulshale = files.any { it.endsWith(".vwr") }
        loadServer(id)?.let { cfg ->
            val fmt = when {
                soulshale -> WorldFormat.SOULSHALE
                files.any { it.endsWith(".mca") } -> WorldFormat.ANVIL
                else -> cfg.worldFormat
            }
            if (fmt != cfg.worldFormat) saveServer(cfg.copy(worldFormat = fmt))
        }
        return soulshale
    }

    /** Los datapacks son del servidor, aunque vivan dentro del mundo: al cambiarlo por otro se vienen los que el nuevo no traiga. */
    private fun keepDatapacks(from: File, id: String): Int {
        val dir = File(serverDir(id), "world/datapacks")
        val coming = File(from, "datapacks").listFiles().orEmpty().filter { !it.name.startsWith(".") && !File(dir, it.name).exists() }
        return coming.count {
            try {
                it.copyRecursively(File(dir, it.name))
            } catch (_: java.io.IOException) {
                false
            }
        }
    }

    fun loadOfflineLists(id: String): List<PlayerRecord> {
        val dir = serverDir(id)
        val map = LinkedHashMap<String, PlayerRecord>()

        fun readArray(fileName: String, onObj: (JSONObject) -> Unit) {
            val f = File(dir, fileName)
            if (!f.exists()) return
            try {
                val arr = foreignJsonArray(f.readSmall())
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
        readArray(PlayerIdentities.WHITELIST) { o ->
            val name = o.optString("name")
            if (name.isNotEmpty()) {
                val cur = map[name.lowercase(Locale.ROOT)] ?: PlayerRecord(name, o.optString("uuid"))
                map[name.lowercase(Locale.ROOT)] = cur.copy(isWhitelisted = true)
            }
        }
        readArray(PlayerIdentities.BANS) { o ->
            val name = o.optString("name")
            if (name.isNotEmpty()) {
                val cur = map[name.lowercase(Locale.ROOT)] ?: PlayerRecord(name, o.optString("uuid"))
                map[name.lowercase(Locale.ROOT)] = cur.copy(isBanned = true)
            }
        }
        // Los que esperan a que el servidor sepa su cuenta también están en la lista.
        fun waiting(list: String, mark: (PlayerRecord) -> PlayerRecord) {
            for (w in PlayerIdentities.waiting(dir, list)) map[w.name.lowercase(Locale.ROOT)] = mark(map[w.name.lowercase(Locale.ROOT)] ?: PlayerRecord(w.name, ""))
        }
        waiting(PlayerIdentities.WHITELIST) { it.copy(isWhitelisted = true) }
        waiting(PlayerIdentities.BANS) { it.copy(isBanned = true) }
        return map.values.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun loadBannedIps(id: String): List<IpBanRecord> {
        val f = File(serverDir(id), "banned-ips.json")
        if (!f.exists()) return emptyList()
        return try {
            val arr = foreignJsonArray(f.readSmall())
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

    /**
     * [mine]: es un servidor propio que cambia de móvil. Si no, entran el mundo, los datapacks y los mods, pero no lo que manda en el servidor:
     * operadores, listas, tareas programadas y ajustes escritos a mano.
     */
    fun importFullServerBundle(uri: Uri, mine: Boolean): Pair<ServerConfig?, String> {
        return try {
            context.contentResolver.openInputStream(uri)?.use { rawIn ->
                importFullServerBundleFromStream(rawIn, mine)
            } ?: (null to "No se pudo abrir el archivo ZIP")
        } catch (e: Exception) {
            null to "Error al importar servidor: ${e.message}"
        }
    }

    fun importFullServerBundleFromStream(rawIn: InputStream, mine: Boolean = true): Pair<ServerConfig?, String> {
        val stageDir = File(serversRoot, ".bundle_import_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        return try {
            val extracted = extractZipSafely(rawIn, stageDir, maxBytes = importLimitBytes(), maxFiles = MAX_IMPORT_FILES)
            if (extracted == 0) return null to "El archivo ZIP está vacío"

            val metaFile = stageDir.walkTopDown().maxDepth(3)
                .firstOrNull { it.isFile && it.name == "jscraft.json" }
                ?: return null to "No es un paquete completo de JS-Craft (falta jscraft.json)"

            val bundleRoot = metaFile.parentFile ?: stageDir
            val rawJson = foreignJson(metaFile.readSmall())
            val origName = rawJson.optString("name", "Servidor importado").trim().ifEmpty { "Servidor importado" }
            val newId = slugify(origName)

            // Paquetes de versiones anteriores metían toda la caché Vanilla en `data/data/…`.
            for (junk in listOf("cache", "jscraft-bundle.json")) SafeFiles.deleteTree(File(bundleRoot, junk))
            val oldCache = File(bundleRoot, "data")
            if (oldCache.walkTopDown().maxDepth(7).any { it.isDirectory && it.name == "shared_cache" }) SafeFiles.deleteTree(oldCache)
            bundleRoot.listFiles()?.filter { it.name.startsWith(PREVIOUS_PREFIX) || !mine && it.name !in FOREIGN_KEEPS }?.forEach { SafeFiles.deleteTree(it) }
            // Un solo renombrado: o aparece entero o no aparece (y no hace falta el doble de espacio).
            SafeFiles.moveReplacing(bundleRoot, serverDir(newId))

            // Load parsed config, resolve any port collision on the target phone, fix local RP slug, and rewrite configs
            val usedPorts = usedPorts(exceptId = newId)
            val loaded = (loadServer(newId) ?: ServerConfig(id = newId, name = origName)).let {
                // El riesgo se acepta en cada móvil. Y el servidor de otra persona empieza cerrado.
                val here = it.copy(tunnelConfirmOffline = false)
                if (mine) here else here.withOutside(OutsideAccess.HOME).copy(tunnelName = "", directName = "", onlineMode = true, guests = emptyList(), resourcePackUrl = "")
            }
            val finalPort = if (loaded.javaPort in usedPorts) nextFreePort() else loaded.javaPort
            val localRpFile = loaded.resourcePackLocalFile
            val migratedRpUrl = rewriteMigratedLocalPackUrl(loaded.resourcePackUrl, newId, localRpFile)
            val migratedRpSha = if (localRpFile.isNotBlank() && loaded.resourcePackSha1.isBlank()) {
                val f = File(resourcePacksDir(newId), localRpFile)
                if (f.exists() && f.isFile) computeSha1Hex(f) else ""
            } else {
                loaded.resourcePackSha1
            }
            // Si el servidor del que salió el ZIP sigue aquí, la dirección del túnel es suya: con la misma clave se echarían el uno al otro.
            val original = sharesKeyWith(newId) ?: loaded.tunnelName.takeIf { it.isNotEmpty() }?.let { ownerOfAddress(it, except = newId) }
            if (original != null) forgetKey(newId)
            val finalCfg = loaded.copy(
                id = newId,
                tunnelName = if (original != null) "" else loaded.tunnelName,
                javaPort = finalPort,
                bedrockPort = if (loaded.bedrockPort in usedPorts) nextFreeBedrockPort(newId) else loaded.bedrockPort,
                resourcePackUrl = migratedRpUrl,
                resourcePackSha1 = migratedRpSha
            )
            saveServer(finalCfg)
            noteOldTunnelNames()

            val note = if (original == null) "" else ". La dirección del túnel la sigue teniendo «$original»: este saldrá con otra."
            finalCfg to "Servidor «${finalCfg.name}» importado ($extracted archivos · puerto ${finalCfg.javaPort})$note\n\n${howItComes(finalCfg)}"
        } catch (e: Exception) {
            null to "Error al importar servidor completo: ${e.message}"
        } finally {
            SafeFiles.deleteTree(stageDir)
        }
    }

    /** Lo que hay que saber de un servidor recién importado antes de encenderlo. */
    private fun howItComes(cfg: ServerConfig): String {
        val ops = loadOfflineLists(cfg.id).filter { it.isOp }.map { it.name }
        val mods = if (cfg.kind == ServerKind.MODS) countMods(serverDir(cfg.id)) else 0
        return listOfNotNull(
            "Cómo entran: ${cfg.outside.label}" +
                if (cfg.outside == OutsideAccess.HOME || cfg.onlineMode) "" else ". Falta aceptar en Conexión que entren sin comprobar las cuentas: hasta entonces solo se entra desde casa",
            "Lista blanca: ${if (cfg.whitelist) "puesta" else "quitada"}",
            "Cuentas: ${if (cfg.onlineMode) "se comprueban" else "sin comprobar, cualquiera puede decir que es otro"}",
            if (ops.isEmpty()) "Operadores: ninguno" else "Operadores: ${ModsLog.listed(ops)}",
            if (mods == 0) null else "Mods: $mods. Un mod es un programa: enciéndelo solo si te fías de quien te lo dio."
        ).joinToString("\n") { "· $it" }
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
            // `server.properties` se vuelve a escribir, pero dice con qué Modo Online se hicieron las listas.
            for (fileName in listOf("server.properties", "ops.json", "whitelist.json", "banned-players.json", "banned-ips.json", "usercache.json", "server-icon.png") + PlayerIdentities.FILES) {
                val f = File(srcDir, fileName)
                if (f.isFile) f.copyTo(File(dstDir, fileName), overwrite = true)
            }
            val dirs = if (srcCfg.kind != ServerKind.MODS) listOf("resourcepacks") else {
                // Cada mod guarda sus ajustes donde quiere: se copia todo menos lo que es de ese servidor.
                srcDir.listFiles().orEmpty().filter { it.isDirectory && !SafeFiles.isLink(it) && it.name != "world" && !isExcludedFromBundle(it.name) }.map { it.name }
            }
            // Los datapacks van dentro del mundo, pero son del servidor.
            for (dirName in dirs + if (includeWorld) "world" else "world/datapacks") {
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
            if (loadServer(serverId)?.kind == ServerKind.MODS && SafeFiles.walkFiles(worldSourceDir).any { it.name.endsWith(".vwr", true) }) {
                return false to "Ese mundo está en el formato de Soulshale y un servidor con mods no lo abre. Expórtalo antes desde su servidor: Copias y migración → Exportar mundo a Vanilla."
            }
            val previous = swapWorld(dir, worldSourceDir)
            val kept = if (previous == null) 0 else keepDatapacks(previous, serverId)
            val fmtLabel = if (alignWorldFormat(serverId)) "Soulshale (.vwr)" else "Anvil / Vanilla"
            val packNote = when (kept) { 0 -> ""; 1 -> " Sigue puesto el datapack que tenías."; else -> " Siguen puestos los $kept datapacks que tenías." }
            // Recién creado con datapacks, hay una carpeta pero ningún mundo que guardar.
            val onlyPacks = previous != null && previous.list().orEmpty().all { it == "datapacks" }
            if (previous != null && onlyPacks) SafeFiles.deleteTree(previous)
            val prevNote = if (previous != null && !onlyPacks) " El mundo anterior queda guardado (Almacenamiento → Mundos anteriores)." else ""
            true to "Mundo importado ($fmtLabel · $extractedFiles archivos). Inicia el servidor para cargarlo.$packNote$prevNote"
        } catch (e: Exception) {
            false to "Error al importar mundo: ${e.message ?: "formato inválido"}"
        } finally {
            SafeFiles.deleteTree(stageDir)
            release(serverId)
        }
    }

    /** Mundos que había antes de importar otro o de restaurar una copia. */
    fun listPreviousWorlds(id: String): List<File> = serverDir(id)
        .listFiles { f -> f.isDirectory && f.name.startsWith(PREVIOUS_PREFIX) }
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
        val f = File(serverDir(serverId), WAYPOINTS_FILE)
        if (!f.exists()) return emptyList()
        return try {
            val arr = foreignJsonArray(f.readSmall())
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
        SafeFiles.writeAtomically(File(serverDir(serverId), WAYPOINTS_FILE), arr.toString(2))
    }

    // -------------------------------------------------------------------------
    // Known players (first-join greeting tracking + offline UUID name resolution)
    // -------------------------------------------------------------------------
    fun hasSeenPlayer(serverId: String, name: String): Boolean {
        val f = File(serverDir(serverId), "known_players.json")
        if (!f.exists()) return false
        return try {
            val obj = foreignJson(f.readSmall())
            obj.has(name.lowercase(Locale.ROOT))
        } catch (_: Exception) {
            false
        }
    }

    fun markPlayerSeen(serverId: String, name: String): Unit = synchronized(metaLock) {
        val f = File(serverDir(serverId), "known_players.json")
        val obj = try {
            if (f.exists()) foreignJson(f.readSmall()) else JSONObject()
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
                val o = foreignJson(f.readSmall())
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
            val obj = foreignJson(f.readSmall())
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
            address = friendAddress(cfg, state, tel).text,
            localIp = tel.localIp,
            onlineCount = state.onlineCount,
            isOnline = state.status == dev.jowy05.jscraft.model.ServerStatus.ONLINE,
            datapackNames = listDatapacks(cfg.id).map { it.nameWithoutExtension },
            modNames = if (cfg.kind != ServerKind.MODS) emptyList() else listMods(serverDir(cfg.id)).filter { !it.file.name.endsWith(MOD_OFF) }.map { it.title }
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
        private val LEFTOVER_PREFIXES = listOf(".tmp_dl_", ".web_upload_", ".import_stage_", FileIntake.STAGE_PREFIX, ".bundle_import_", ".export_")
        /** Detrás va el momento en que se cambió, en segundos. */
        const val PREVIOUS_PREFIX = "world_prev_"
        private const val DRAFT_PREFIX = ".draft_"
        private const val DRAFT_KEEP_MS = 24 * 60 * 60 * 1000L
        private const val LAST_IP_FILE = "direct.ip"
        private const val HOME_ONLY_FILE = "solo-en-casa"
        private const val WAYPOINTS_FILE = "waypoints.json"
        private const val KEPT_LOGS = 20
        private val ENGINE_ONLY_COMMANDS = listOf("config", "schedule", "tunnel", "plugins", "reload", "dump").map { "soulshale $it" }
        /** Lo único que entra del servidor de otra persona. */
        private val FOREIGN_KEEPS = setOf("jscraft.json", "world", "mods", "config", "resourcepacks", "server-icon.png", WAYPOINTS_FILE)
        /** Los de Bedrock llevan un símbolo delante. */
        private val playerName = Regex("[.+-]?[A-Za-z0-9_]{2,16}")
        private val bedrockPrefix = Regex("(?=.*[.+-])[A-Za-z0-9_.+-]{1,8}")

        private fun splitNames(text: String) = text.split(',', ';', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }

        /** Nombres de Minecraft escritos seguidos, separados como sea. Lo que no puede ser un nombre se descarta. */
        fun parseGuests(text: String): List<String> = splitNames(text).filter { playerName.matches(it) }.take(50)

        /** Lo que [parseGuests] descarta. */
        fun badGuests(text: String): List<String> = splitNames(text).filterNot { playerName.matches(it) }
        const val MODS_DIR = "mods"
        const val MOD_OFF = ".off"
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
            name.startsWith(".") || name.startsWith(PREVIOUS_PREFIX) || name.lowercase(Locale.ROOT) in setOf("cache", "logs", "backups", LAST_IP_FILE, HOME_ONLY_FILE)

        /**
         * JSON para órdenes de Minecraft: `org.json` de Android escribe «/» como «\/», y el motor
         * rechaza ese escape (una URL o «24/7» rompían títulos y barras).
         */
        fun mcJson(o: JSONObject): String = o.toString().replace("\\/", "/")

        /** `\u00A7a` escrito a mano en el MOTD → `§a`. */
        fun decodeUnicodeEscapes(value: String): String =
            Regex("""\\u([0-9a-fA-F]{4})""").replace(value) { it.groupValues[1].toInt(16).toChar().toString() }
                .replace(Regex("[\\x00-\\x1f]"), " ")

        /**
         * El motor exige de 1 a 8 caracteres ASCII con algún símbolo que no valga en un nombre Java. Y de esos, solo los que se pueden escribir
         * en una orden sin comillas: con otros no se podría echar, vetar ni congelar a quien los lleve, y «@» delante de una «a» son todos.
         */
        fun isValidBedrockPrefix(prefix: String): Boolean = bedrockPrefix.matches(prefix)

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

        /** Nombre de archivo sin nada que pueda molestar al sistema ni al juego, con su extensión. */
        fun safeFileName(name: String): String {
            val clean = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._+-]"), "_").trimStart('.', '-').ifBlank { "archivo" }
            val ext = clean.substringAfterLast('.', "").take(8)
            return if (ext.isEmpty() || ext == clean) clean.take(80) else clean.substringBeforeLast('.').take(80) + "." + ext.lowercase(Locale.ROOT)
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
            maxFiles: Int = MAX_EXTRACT_FILES,
            /** Lo trae alguien: puede ser una bomba. */
            foreign: Boolean = true
        ): Int {
            val counted = object : java.io.FilterInputStream(rawIn) {
                var count = 0L
                override fun read(): Int = super.read().also { if (it >= 0) count++ }
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
            }
            val canonicalStage = stageDir.canonicalPath + File.separator
            var extractedFiles = 0
            var totalBytes = 0L
            ForeignZipStream(BufferedInputStream(counted)).use { zis ->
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
                                if (foreign && totalBytes > BOMB_CHECK_BYTES && totalBytes / BOMB_RATIO > counted.count) {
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
            /** Vacía si aún no se sabe. */
            address: String,
            localIp: String,
            onlineCount: Int,
            isOnline: Boolean,
            datapackNames: List<String>,
            modNames: List<String> = emptyList()
        ): String {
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
            sb.appendLine(when {
                address.isEmpty() -> "🌐 Dirección Java: te la paso cuando lo encienda"
                cfg.outside == OutsideAccess.HOME -> "🌐 Dirección Java: `$address` (solo en mi Wi-Fi)"
                else -> "🌐 Dirección Java: `$address`"
            })
            if (cfg.bedrockEnabled) {
                sb.appendLine("📱 Bedrock (LAN/UDP): `$localIp` · Puerto `${cfg.bedrockPort}`")
            }
            if (cfg.kind == ServerKind.MODS) {
                sb.appendLine("📦 Versión: Java ${UserFiles.MINECRAFT} con Fabric")
                if (modNames.isNotEmpty()) {
                    sb.appendLine("🧩 Mods (${modNames.size}): ${modNames.take(12).joinToString(", ")}${if (modNames.size > 12) "…" else ""}")
                    sb.appendLine("Si alguno añade bloques o criaturas, instálalo tú también.")
                }
            } else {
                sb.appendLine("📦 Versiones: Java 1.20 – 26.4.1 (0 mods necesarios)")
            }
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

    /** Nadie borra los registros viejos, y llevan las IP y el chat de quien ha entrado: se quedan los últimos. */
    fun trimLogs(id: String) = File(serverDir(id), "logs").listFiles { f -> f.name.endsWith(".log.gz") }.orEmpty()
        .sortedByDescending { it.lastModified() }.drop(KEPT_LOGS).forEach { it.delete() }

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
