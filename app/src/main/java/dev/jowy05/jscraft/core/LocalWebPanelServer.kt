package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.ServerKind
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.Waypoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-lightweight local Wi-Fi web panel (pure java.net.ServerSocket, zero external libraries).
 * Protected by a configurable PIN with constant-time comparison and brute-force backoff.
 */
class LocalWebPanelServer(
    private val repository: ServerRepository,
    private val serverManager: ServerManager,
    private val prefs: AppPrefs,
    private val historyStore: TelemetryHistoryStore
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var boundPort: Int = 0
    @Volatile
    var lastError: String? = null
        private set

    private val workerPool = ThreadPoolExecutor(
        16,
        16,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(16)
    ).apply { allowCoreThreadTimeOut(true) }
    private val sessions = ConcurrentHashMap<String, Long>()
    private val failTracker = ConcurrentHashMap<String, Pair<Int, Long>>()
    /** Cuándo han sido los últimos PIN equivocados, sean de quien sean. */
    private val recentFails = ArrayDeque<Long>()
    private val random = SecureRandom()

    fun isRunning(): Boolean = running.get()

    fun currentPort(): Int = if (running.get()) boundPort else prefs.webPanelPort

    fun start(port: Int = prefs.webPanelPort): Boolean {
        if (running.get() && boundPort == port) return true
        stop()
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), 64)
            serverSocket = ss
            boundPort = ss.localPort
            lastError = null
            running.set(true)
            Thread({ acceptLoop(ss) }, "jscraft-web-panel").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            lastError = e.message ?: "No se pudo abrir el puerto $port"
            running.set(false)
            false
        }
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        sessions.clear()
    }

    fun clearSessions() {
        sessions.clear()
    }

    private fun acceptLoop(ss: ServerSocket) {
        // `running` puede volver a ser cierto con OTRO socket (cambio de puerto): este hilo se va con el suyo.
        while (running.get() && !ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: Exception) {
                if (!running.get() || ss.isClosed) break
                continue
            }
            try {
                workerPool.execute { handleClient(client) }
            } catch (_: RejectedExecutionException) {
                try {
                    client.use { s ->
                        writeJson(s.getOutputStream(), 503, JSONObject().put("ok", false).put("error", "Servidor ocupado"))
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            // Es solo para la red de casa: a quien llegue de otra (datos móviles, IPv6, un puerto abierto en el router) no se le contesta.
            if (!isFromHome(s.inetAddress)) return
            try {
                s.soTimeout = 2500
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()

                val headerBlock = when (val hdrRes = readHeaders(input)) {
                    is HeaderReadResult.Eof -> return
                    is HeaderReadResult.TooLarge -> {
                        writeJson(out, 431, JSONObject().put("ok", false).put("error", "Cabeceras HTTP demasiado grandes"))
                        return
                    }
                    is HeaderReadResult.Ok -> hdrRes.raw
                }
                s.soTimeout = 5000
                val lines = headerBlock.split("\r\n")
                if (lines.isEmpty()) return
                val reqParts = lines[0].split(" ")
                if (reqParts.size < 2) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Petición HTTP inválida"))
                    return
                }
                val method = reqParts[0].uppercase(Locale.ROOT)
                val fullPath = reqParts[1]
                val path = fullPath.substringBefore("?")
                val query = parseQuery(fullPath.substringAfter("?", "")) ?: run {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Parámetros URL inválidos"))
                    return
                }

                val headers = HashMap<String, String>()
                for (i in 1 until lines.size) {
                    val idx = lines[i].indexOf(':')
                    if (idx > 0) {
                        headers[lines[i].substring(0, idx).trim().lowercase(Locale.ROOT)] =
                            lines[i].substring(idx + 1).trim()
                    }
                }

                val rawContentLenHeader = headers["content-length"]
                val rawContentLen = if (rawContentLenHeader != null) {
                    val parsed = rawContentLenHeader.toLongOrNull()
                    if (parsed == null || parsed < 0L) {
                        writeJson(out, 400, JSONObject().put("ok", false).put("error", "Content-Length inválido"))
                        return
                    }
                    parsed
                } else {
                    0L
                }
                val clientIp = s.inetAddress?.hostAddress ?: "unknown"

                // Una página de internet puede hacer que su nombre lleve hasta este móvil: aquí solo se entra por la IP.
                if (!isIpHost(headers["host"])) {
                    writeJson(out, 403, JSONObject().put("ok", false).put("error", "Entra con la dirección que sale en la app"))
                    return
                }

                // CSRF: if Origin is sent on state-changing POST, it must match Host
                if (method == "POST" && !isOriginAllowed(headers)) {
                    writeJson(out, 403, JSONObject().put("ok", false).put("error", "Origen HTTP no autorizado"))
                    drain(s, input, maxMs = 1000, maxBytes = 512L * 1024)
                    return
                }

                // Large binary uploads stream directly to disk (constant ~16 KB RAM)
                if (method == "POST" && (path == "/api/files/upload-datapack" || path == "/api/files/upload-world")) {
                    if (!isAuthenticated(headers)) {
                        writeJson(out, 401, JSONObject().put("ok", false).put("error", "PIN requerido"))
                        drain(s, input)
                        return
                    }
                    s.soTimeout = 60_000
                    handleBinaryUpload(out, input, path, query, rawContentLen)
                    drain(s, input)
                    return
                }

                if (rawContentLen > MAX_BODY_BYTES.toLong()) {
                    writeJson(out, 413, JSONObject().put("ok", false).put("error", "Cuerpo de petición demasiado grande"))
                    drain(s, input, maxMs = 1000, maxBytes = 512L * 1024)
                    return
                }
                // Sin PIN solo se acepta el cuerpo mínimo del login.
                if (rawContentLen > MAX_LOGIN_BYTES && !isAuthenticated(headers)) {
                    writeJson(out, 413, JSONObject().put("ok", false).put("error", "Cuerpo de petición demasiado grande"))
                    drain(s, input, maxMs = 1000, maxBytes = 512L * 1024)
                    return
                }
                val contentLen = rawContentLen.toInt()
                val bodyBytes = if (contentLen > 0) readExact(input, contentLen) else ByteArray(0)
                val bodyText = String(bodyBytes, Charsets.UTF_8)
                if (isTooNested(bodyText)) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "JSON demasiado anidado"))
                    return
                }

                when {
                    method == "GET" && (path == "/" || path == "/index.html") -> {
                        writeResponse(out, 200, "text/html; charset=utf-8", PANEL_HTML.toByteArray(Charsets.UTF_8))
                    }
                    (method == "GET" || method == "HEAD") && path.startsWith("/rp/") -> {
                        handlePublicResourcePack(out, path, headOnly = (method == "HEAD"))
                    }
                    method == "POST" && path == "/api/login" -> handleLogin(out, bodyText, clientIp)
                    method == "POST" && path == "/api/logout" -> handleLogout(out, headers)
                    path.startsWith("/api/") -> {
                        if (!isAuthenticated(headers)) {
                            writeJson(out, 401, JSONObject().put("ok", false).put("error", "PIN requerido"))
                            return
                        }
                        routeAuthedApi(out, method, path, query, bodyText)
                    }
                    else -> writeResponse(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
                }
            } catch (_: Exception) {
            } catch (_: StackOverflowError) {
                // Un `Error` en un hilo cierra la app entera, y con ella el servidor de Minecraft.
            }
        }
    }

    /** `[[[[…` agota la pila del lector de JSON. Ninguna petición de este panel pasa de 3 niveles. */
    private fun isTooNested(body: String): Boolean {
        var depth = 0
        for (c in body) {
            if (c == '[' || c == '{') {
                if (++depth > 32) return true
            } else if (c == ']' || c == '}') {
                depth--
            }
        }
        return false
    }

    /**
     * Al rechazar una petición hay que leer lo que el navegador ya estaba mandando; si no, la conexión se
     * corta y él solo ve «Failed to fetch» en vez del motivo. Sin PIN, con límites cortos.
     */
    private fun drain(s: Socket, input: BufferedInputStream, maxMs: Long = 8000, maxBytes: Long = 256L * 1024 * 1024) {
        try {
            s.shutdownOutput()
            s.soTimeout = minOf(1500L, maxMs).toInt()
            val buf = ByteArray(64 * 1024)
            val end = System.currentTimeMillis() + maxMs
            var total = 0L
            while (System.currentTimeMillis() < end && total < maxBytes) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
            }
        } catch (_: Exception) {
        }
    }

    private fun handleLogin(out: OutputStream, bodyText: String, clientIp: String) {
        val now = System.currentTimeMillis()
        // Además del freno de cada aparato, uno para todos: cambiar de dirección no puede dar más intentos.
        val waitAll = synchronized(recentFails) {
            while (recentFails.isNotEmpty() && now - recentFails.first() > FAILS_WINDOW_MS) recentFails.removeFirst()
            if (recentFails.size < MAX_FAILS_ALL) 0L else (FAILS_WINDOW_MS - (now - recentFails.first())) / 60_000L + 1
        }
        if (waitAll > 0) {
            writeJson(out, 429, JSONObject().put("ok", false).put("error", "Demasiados intentos. Espera $waitAll min."))
            return
        }
        val fail = failTracker[clientIp]
        if (fail != null && fail.first >= 5 && (now - fail.second) < 30_000L) {
            val waitSec = ((30_000L - (now - fail.second)) / 1000L).coerceAtLeast(1)
            writeJson(out, 429, JSONObject().put("ok", false).put("error", "Demasiados intentos. Espera $waitSec s."))
            return
        }
        val pin = try {
            JSONObject(bodyText).optString("pin", "").trim()
        } catch (_: Exception) {
            ""
        }
        val expected = prefs.webPanelPin
        val ok = pin.isNotEmpty() && MessageDigest.isEqual(pin.toByteArray(), expected.toByteArray())
        if (!ok) {
            synchronized(recentFails) { recentFails.addLast(now) }
            if (failTracker.size >= MAX_FAIL_TRACKERS) {
                failTracker.entries.removeIf { (now - it.value.second) > 120_000L }
                if (failTracker.size >= MAX_FAIL_TRACKERS) failTracker.clear()
            }
            val count = if (fail != null && (now - fail.second) < 120_000L) fail.first + 1 else 1
            failTracker[clientIp] = count to now
            writeJson(out, 403, JSONObject().put("ok", false).put("error", "PIN incorrecto"))
            return
        }
        failTracker.remove(clientIp)
        if (sessions.size >= MAX_SESSIONS) {
            sessions.entries.removeIf { (now - it.value) >= SESSION_TTL_MS }
            while (sessions.size >= MAX_SESSIONS) {
                val oldest = sessions.entries.minByOrNull { it.value }?.key ?: break
                sessions.remove(oldest)
            }
        }
        val tokenBytes = ByteArray(16)
        random.nextBytes(tokenBytes)
        val token = tokenBytes.joinToString("") { "%02x".format(it) }
        sessions[token] = now
        val extraHeaders = listOf("Set-Cookie: jscraft_sess=$token; Path=/; HttpOnly; SameSite=Strict")
        writeJson(out, 200, JSONObject().put("ok", true).put("token", token), extraHeaders)
    }

    private fun handleLogout(out: OutputStream, headers: Map<String, String>) {
        extractToken(headers)?.let { sessions.remove(it) }
        val extraHeaders = listOf("Set-Cookie: jscraft_sess=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict")
        writeJson(out, 200, JSONObject().put("ok", true), extraHeaders)
    }

    private fun routeAuthedApi(
        out: OutputStream,
        method: String,
        path: String,
        query: Map<String, String>,
        bodyText: String
    ) {
        when {
            method == "GET" && path == "/api/overview" -> {
                val selectedId = query["serverId"] ?: ""
                writeJson(out, 200, buildOverviewJson(selectedId))
            }
            method == "GET" && path == "/api/radar" -> {
                val selectedId = query["serverId"] ?: ""
                writeJson(out, 200, buildRadarJson(selectedId))
            }
            method == "GET" && path == "/api/stats" -> {
                val selectedId = resolveServerId(query["serverId"] ?: "")
                writeJson(out, 200, buildStatsJson(selectedId))
            }
            method == "GET" && path == "/api/history" -> {
                val selectedId = query["serverId"] ?: ""
                val hours = if (query["range"] == "7d") 168 else 24
                writeJson(out, 200, buildHistoryJson(selectedId, hours))
            }
            method == "GET" && path == "/api/invite" -> {
                val id = resolveServerId(query["serverId"] ?: "")
                val cfg = if (id.isNotEmpty()) repository.loadServer(id) else null
                if (cfg == null) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "Servidor no encontrado"))
                } else {
                    val txt = repository.buildServerInviteText(cfg, serverManager.getState(id), serverManager.readDeviceTelemetry())
                    writeJson(out, 200, JSONObject().put("ok", true).put("text", txt))
                }
            }
            method == "POST" && path == "/api/waypoints" -> {
                handleWaypointsApi(out, bodyText)
            }
            method == "POST" && path == "/api/bossbar" -> {
                handleBossBarApi(out, bodyText)
            }
            method == "GET" && path == "/api/files/list" -> {
                val id = resolveServerId(query["serverId"] ?: "")
                writeJson(out, 200, buildFilesListJson(id))
            }
            method == "GET" && path == "/api/files/download" -> {
                handleFileDownload(out, query)
            }
            method == "POST" && path == "/api/server/start" -> {
                val id = parseJsonField(bodyText, "serverId")
                if (!ServerRepository.isValidServerId(id) || repository.loadServer(id) == null) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "Servidor no encontrado"))
                } else {
                    serverManager.startServer(id)
                    val st = serverManager.getState(id)
                    val started = repository.isServerActive(id)
                    writeJson(out, 200, JSONObject().put("ok", started).put("message", if (started) "Iniciando servidor…" else st.lastError ?: "No se pudo iniciar"))
                }
            }
            method == "POST" && path == "/api/server/stop" -> {
                val id = parseJsonField(bodyText, "serverId")
                if (!ServerRepository.isValidServerId(id) || repository.loadServer(id) == null) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "serverId inválido"))
                } else {
                    serverManager.stopServer(id)
                    writeJson(out, 200, JSONObject().put("ok", true).put("message", "Guardando y deteniendo…"))
                }
            }
            method == "POST" && path == "/api/server/save" -> {
                val id = parseJsonField(bodyText, "serverId")
                if (!ServerRepository.isValidServerId(id) || repository.loadServer(id) == null) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "serverId inválido"))
                    return
                }
                val latch = CountDownLatch(1)
                var resOk = false
                var resMsg = "Timeout"
                serverManager.saveWorld(id) { ok, msg ->
                    resOk = ok; resMsg = msg; latch.countDown()
                }
                if (!latch.await(125, TimeUnit.SECONDS)) resMsg = "El guardado sigue en curso"
                writeJson(out, 200, JSONObject().put("ok", resOk).put("message", resMsg))
            }
            method == "POST" && path == "/api/server/backup" -> {
                val id = parseJsonField(bodyText, "serverId")
                if (!ServerRepository.isValidServerId(id) || repository.loadServer(id) == null) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "serverId inválido"))
                    return
                }
                val latch = CountDownLatch(1)
                var resOk = false
                var resMsg = "Timeout"
                serverManager.createBackup(id) { ok, msg ->
                    resOk = ok; resMsg = msg; latch.countDown()
                }
                if (!latch.await(180, TimeUnit.SECONDS)) resMsg = "La copia sigue en curso: aparecerá en la lista al terminar"
                writeJson(out, 200, JSONObject().put("ok", resOk).put("message", resMsg))
            }
            method == "POST" && path == "/api/server/command" -> {
                val json = try { JSONObject(bodyText) } catch (_: Exception) { JSONObject() }
                val id = json.optString("serverId", "").trim()
                val cmd = json.optString("command", "").trim()
                if (!ServerRepository.isValidServerId(id) || cmd.isEmpty() || cmd.contains('\n') || cmd.contains('\r')) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "serverId o comando inválido"))
                    return
                }
                val (ok, msg, lines) = runCommandSync(id, cmd)
                writeJson(
                    out,
                    200,
                    JSONObject()
                        .put("ok", ok)
                        .put("message", msg)
                        .put("feedback", JSONArray(lines))
                )
            }
            method == "POST" && path == "/api/server/quick" -> {
                val json = try { JSONObject(bodyText) } catch (_: Exception) { JSONObject() }
                val id = json.optString("serverId", "").trim()
                val action = json.optString("action", "")
                val target = json.optString("target", "").trim()
                if (!ServerRepository.isValidServerId(id) || repository.loadServer(id) == null) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "serverId inválido"))
                    return
                }
                if (target.isNotEmpty() && !ServerManager.isValidCommandTarget(target)) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Objetivo inválido"))
                    return
                }
                when (action) {
                    "panic_on" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.activatePanicMode(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        if (!latch.await(180, TimeUnit.SECONDS)) msg = "Pánico activado; la copia sigue en curso"
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "panic_off" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.deactivatePanicMode(id, disableWhitelist = false) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(60, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "clean_items" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.cleanGroundItemsWithCountdown(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(20, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "clean_mobs" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.cleanHostileMobs(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(60, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "heal_all" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.healAllPlayers(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(20, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                }
                if (repository.loadServer(id)?.kind == ServerKind.MODS && (action == "restart60" || action == "lag15")) {
                    val ok = action == "restart60" && serverManager.restartServer(id, afterS = 60)
                    val message = if (action == "lag15") "El detector de lag no funciona en servidores con mods" else if (ok) "Se reinicia en 60 segundos" else "El servidor está detenido"
                    writeJson(out, 200, JSONObject().put("ok", ok).put("message", message))
                    return
                }
                val cmd = when (action) {
                    "day" -> "time set day"
                    "clear" -> "weather clear"
                    "restart60" -> "soulshale restart 60 Reinicio desde panel web"
                    "lag15" -> "soulshale lag 15"
                    "op" -> if (target.isNotEmpty()) "op $target" else ""
                    "deop" -> if (target.isNotEmpty()) "deop $target" else ""
                    "creative" -> if (target.isNotEmpty()) "gamemode creative $target" else ""
                    "survival" -> if (target.isNotEmpty()) "gamemode survival $target" else ""
                    "kick" -> if (target.isNotEmpty()) "kick $target Expulsado desde panel web" else ""
                    "ban_ip" -> if (target.isNotEmpty()) "ban-ip $target Baneado por IP desde panel web" else ""
                    else -> ""
                }
                if (cmd.isEmpty()) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Acción no válida"))
                    return
                }
                val (ok, msg, lines) = runCommandSync(id, cmd)
                writeJson(
                    out,
                    200,
                    JSONObject().put("ok", ok).put("message", msg).put("feedback", JSONArray(lines))
                )
            }
            else -> writeJson(out, 404, JSONObject().put("ok", false).put("error", "Ruta no encontrada"))
        }
    }

    private fun runCommandSync(serverId: String, cmd: String): Triple<Boolean, String, List<String>> {
        val latch = CountDownLatch(1)
        var feedback: List<String> = emptyList()
        serverManager.runCommand(serverId, cmd) { fb ->
            feedback = fb
            latch.countDown()
        }
        if (!latch.await(14, TimeUnit.SECONDS)) return Triple(false, "El motor no contesta todavía", emptyList())
        val (ok, msg) = ServerManager.translateCommandFeedback(cmd, feedback)
        return Triple(ok, msg, feedback)
    }

    private fun buildOverviewJson(requestedServerId: String): JSONObject {
        val servers = repository.listServers()
        val tel = serverManager.readDeviceTelemetry()
        val power = serverManager.estimateServerPowerCost()

        val activeId = when {
            requestedServerId.isNotEmpty() && servers.any { it.id == requestedServerId } -> requestedServerId
            serverManager.activeServerIds().isNotEmpty() -> serverManager.activeServerIds().first()
            servers.isNotEmpty() -> servers.first().id
            else -> ""
        }

        val serversArr = JSONArray()
        for (cfg in servers) {
            val st = serverManager.getState(cfg.id)
            serversArr.put(
                JSONObject()
                    .put("id", cfg.id)
                    .put("name", cfg.name)
                    .put("kind", cfg.kind.key)
                    .put("status", st.status.name)
                    .put("onlineCount", st.onlineCount)
                    .put("maxPlayers", st.maxPlayers)
                    .put("tps", st.tps)
                    .put("ramMb", st.serverRamMb)
                    .put("port", cfg.javaPort)
            )
        }

        val root = JSONObject()
            .put("ok", true)
            .put("selectedServerId", activeId)
            .put("servers", serversArr)
            .put(
                "device",
                JSONObject()
                    .put("localIp", tel.localIp)
                    .put("availRamMb", tel.availRamMb)
                    .put("totalRamMb", tel.totalRamMb)
                    .put("batteryPct", tel.batteryPct)
                    .put("batteryPlugged", tel.batteryPlugged)
                    .put("batteryTempC", tel.batteryTempC)
                    .put("batteryHeadline", tel.formatBatteryHeadline())
                    .put("batteryCurrentSummary", tel.formatCurrentSummary())
                    .put("monthlyEur", String.format(Locale.US, "%.2f", power.eurPerMonth))
                    .put("wallWatts", String.format(Locale.US, "%.1f", power.wallWatts))
            )

        if (activeId.isNotEmpty()) {
            val cfg = servers.firstOrNull { it.id == activeId }
            val st = serverManager.getState(activeId)
            val playersArr = JSONArray()
            if (st.status == ServerStatus.ONLINE) {
                val latch = CountDownLatch(1)
                var list = emptyList<dev.jowy05.jscraft.model.PlayerRecord>()
                serverManager.queryPlayersAndLists(activeId) { l ->
                    list = l
                    latch.countDown()
                }
                latch.await(2500, TimeUnit.MILLISECONDS)
                for (p in list.filter { it.isOnline }) {
                    playersArr.put(
                        JSONObject()
                            .put("name", p.name)
                            .put("isOp", p.isOp)
                            .put("pingMs", p.pingMs)
                            .put("since", p.onlineSince ?: "")
                            .put("dimension", p.dimension)
                    )
                }
            }
            val consoleArr = JSONArray()
            for (line in st.consoleLines.takeLast(80)) {
                consoleArr.put(JSONObject().put("time", line.time).put("text", line.text))
            }
            val eventsArr = JSONArray()
            for (ev in st.activityEvents.take(20)) {
                eventsArr.put(
                    JSONObject()
                        .put("time", ev.time)
                        .put("title", ev.title)
                        .put("subtitle", ev.subtitle ?: "")
                )
            }
            root.put(
                "detail",
                JSONObject()
                    .put("id", activeId)
                    .put("name", cfg?.name ?: activeId)
                    .put("status", st.status.name)
                    .put("tps", st.tps)
                    .put("msptMean", st.msptMean)
                    .put("msptP95", st.msptP95)
                    .put("silentSeconds", if (st.silentSinceMs > 0L) ((System.currentTimeMillis() - st.silentSinceMs) / 1000).coerceAtLeast(1) else 0)
                    .put("chunks", st.chunks)
                    .put("entities", st.entities)
                    .put("ramMb", st.serverRamMb)
                    .put("uptimeMinutes", st.uptimeMinutes)
                    .put("thermalThrottled", st.thermalThrottled)
                    .put("panicModeActive", st.panicModeActive)
                    .put("address", cfg?.let { repository.friendAddress(it, st, tel).text }.orEmpty().ifEmpty { "${tel.localIp}:${cfg?.javaPort ?: 25565}" })
                    .put("players", playersArr)
                    .put("console", consoleArr)
                    .put("events", eventsArr)
            )
        }
        return root
    }

    private fun resolveServerId(requestedServerId: String): String {
        val servers = repository.listServers()
        if (requestedServerId.isNotEmpty()) {
            if (!ServerRepository.isValidServerId(requestedServerId)) return ""
            return if (servers.any { it.id == requestedServerId }) requestedServerId else ""
        }
        return when {
            serverManager.activeServerIds().isNotEmpty() -> serverManager.activeServerIds().first()
            servers.isNotEmpty() -> servers.first().id
            else -> ""
        }
    }

    private fun buildRadarJson(requestedServerId: String): JSONObject {
        val activeId = resolveServerId(requestedServerId)
        val st = if (activeId.isNotEmpty()) serverManager.getState(activeId) else null
        val positions = if (activeId.isNotEmpty() && st?.status == ServerStatus.ONLINE) {
            serverManager.queryPlayerPositionsSync(activeId)
        } else {
            emptyList()
        }
        val arr = JSONArray()
        for (p in positions) {
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("x", p.x)
                    .put("y", p.y)
                    .put("z", p.z)
                    .put("dimension", p.dimension)
                    .put("pingMs", p.pingMs)
                    .put("isOp", p.isOp)
            )
        }
        val wpsArr = JSONArray()
        if (activeId.isNotEmpty()) {
            for (wp in repository.listWaypoints(activeId)) {
                wpsArr.put(
                    JSONObject()
                        .put("id", wp.id)
                        .put("name", wp.name)
                        .put("x", wp.x)
                        .put("y", wp.y)
                        .put("z", wp.z)
                        .put("dimension", wp.dimension)
                )
            }
        }
        return JSONObject()
            .put("ok", true)
            .put("serverId", activeId)
            .put("status", st?.status?.name ?: ServerStatus.STOPPED.name)
            .put("spawn", JSONObject().put("x", 0).put("z", 0))
            .put("players", arr)
            .put("waypoints", wpsArr)
    }

    private fun buildStatsJson(serverId: String): JSONObject {
        val entries = if (serverId.isNotEmpty()) {
            WorldStatsReader.loadHallOfFame(repository.serverDir(serverId), repository.loadKnownPlayerUuids(serverId))
        } else {
            emptyList()
        }
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("name", e.name)
                    .put("playTimeMinutes", e.playTimeMinutes)
                    .put("playTimeLabel", WorldStatsReader.formatPlayTime(e.playTimeMinutes))
                    .put("blocksMined", e.blocksMined)
                    .put("diamondsMined", e.diamondsMined)
                    .put("mobKills", e.mobKills)
                    .put("deaths", e.deaths)
                    .put("distanceMeters", e.distanceMeters)
                    .put("distanceLabel", WorldStatsReader.formatDistance(e.distanceMeters))
            )
        }
        return JSONObject().put("ok", true).put("serverId", serverId).put("players", arr)
    }

    private fun buildHistoryJson(serverId: String, hours: Int): JSONObject {
        val samples = historyStore.query(hours, serverIdFilter = serverId.ifEmpty { null })
        val summary = TelemetryHistoryStore.summarize(samples, prefs.electricityPriceEurKwh.toDouble())
        val arr = JSONArray()
        val step = (samples.size / 160).coerceAtLeast(1)
        var i = 0
        while (i < samples.size) {
            val s = samples[i]
            arr.put(
                JSONObject()
                    .put("t", s.timestampMs)
                    .put("tps", safeFinite(s.tps.toDouble()))
                    .put("ram", s.serverRamMb)
                    .put("players", s.players)
                    .put("temp", safeFinite(s.tempC.toDouble()))
                    .put("batt", s.batteryPct)
                    .put("plugged", s.batteryPlugged)
                    .put("ma", s.drawMa)
                    .put("w", safeFinite(s.wallWatts.toDouble()))
            )
            i += step
        }
        return JSONObject()
            .put("ok", true)
            .put("hours", hours)
            .put(
                "summary",
                JSONObject()
                    .put("sampleCount", summary.sampleCount)
                    .put("avgTps", String.format(Locale.US, "%.1f", summary.avgTps))
                    .put("minTps", String.format(Locale.US, "%.1f", summary.minTps))
                    .put("maxPlayers", summary.maxPlayers)
                    .put("lags", LagTracker.summary(summary.lags, summary.worstLagMs))
                    .put("avgRamMb", summary.avgRamMb)
                    .put("maxRamMb", summary.maxRamMb)
                    .put("avgTempC", String.format(Locale.US, "%.1f", summary.avgTempC))
                    .put("maxTempC", String.format(Locale.US, "%.1f", summary.maxTempC))
                    .put("avgBatteryPct", summary.avgBatteryPct)
                    .put("minBatteryPct", summary.minBatteryPct)
                    .put("avgDrawMa", summary.avgDrawMa)
                    .put("avgWallWatts", String.format(Locale.US, "%.2f", summary.avgWallWatts))
                    .put("estimatedWh", String.format(Locale.US, "%.2f", summary.estimatedWh))
                    .put("estimatedEur", String.format(Locale.US, "%.3f", summary.estimatedEur))
            )
            .put("samples", arr)
    }

    private fun handleWaypointsApi(out: OutputStream, bodyText: String) {
        val j = try { JSONObject(bodyText) } catch (_: Exception) { JSONObject() }
        val id = resolveServerId(j.optString("serverId", ""))
        val action = j.optString("action", "")
        if (id.isEmpty()) {
            writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta serverId"))
            return
        }
        when (action) {
            "add" -> {
                val name = ServerRepository.sanitizeSingleLine(j.optString("name", ""))
                if (name.isEmpty()) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta nombre del waypoint"))
                    return
                }
                if (repository.listWaypoints(id).size >= ServerRepository.MAX_WAYPOINTS_PER_SERVER) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Límite máximo de ${ServerRepository.MAX_WAYPOINTS_PER_SERVER} waypoints alcanzado"))
                    return
                }
                val wp = Waypoint(
                    id = UUID.randomUUID().toString().take(8),
                    name = name.take(36),
                    x = j.optInt("x", 0).coerceIn(-30_000_000, 30_000_000),
                    y = j.optInt("y", 64).coerceIn(-64, 320),
                    z = j.optInt("z", 0).coerceIn(-30_000_000, 30_000_000),
                    dimension = ServerManager.normalizeDimension(j.optString("dimension", "overworld"))
                )
                repository.saveWaypoint(id, wp)
                writeJson(out, 200, JSONObject().put("ok", true).put("message", "Waypoint «${wp.name}» guardado"))
            }
            "delete" -> {
                val wpId = j.optString("waypointId", "").trim()
                if (wpId.isEmpty()) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta waypointId"))
                    return
                }
                repository.deleteWaypoint(id, wpId)
                writeJson(out, 200, JSONObject().put("ok", true).put("message", "Waypoint eliminado"))
            }
            "tp" -> {
                val wpId = j.optString("waypointId", "").trim()
                val target = j.optString("target", "@a").trim().ifEmpty { "@a" }
                if (target !in setOf("@a", "@p", "@r", "@s") && !ServerManager.isValidCommandTarget(target)) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Objetivo de teletransporte inválido"))
                    return
                }
                val wp = repository.listWaypoints(id).firstOrNull { it.id == wpId }
                if (wp == null) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "Waypoint no encontrado"))
                    return
                }
                val latch = CountDownLatch(1)
                var ok = false; var msg = "Timeout"
                serverManager.teleportToWaypoint(id, target, wp) { o, m -> ok = o; msg = m; latch.countDown() }
                latch.await(14, TimeUnit.SECONDS)
                writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
            }
            else -> writeJson(out, 400, JSONObject().put("ok", false).put("error", "Acción no válida"))
        }
    }

    private fun buildFilesListJson(serverId: String): JSONObject {
        if (serverId.isEmpty()) return JSONObject().put("ok", true).put("backups", JSONArray()).put("datapacks", JSONArray())
        val dir = repository.serverDir(serverId)
        val latestLog = File(dir, "logs/latest.log")
        val backupsArr = JSONArray()
        for (b in repository.listBackups(serverId)) {
            val sz = repository.backupSizeBytes(b)
            backupsArr.put(JSONObject().put("name", b.name).put("sizeBytes", sz))
        }
        val dpArr = JSONArray()
        for (d in repository.listDatapacks(serverId)) {
            dpArr.put(JSONObject().put("name", d.name).put("sizeBytes", d.length()))
        }
        return JSONObject()
            .put("ok", true)
            .put("serverId", serverId)
            .put("hasLog", latestLog.exists())
            .put("logSizeBytes", if (latestLog.exists()) latestLog.length() else 0L)
            .put("worldSizeBytes", repository.worldSizeBytes(serverId))
            .put("backups", backupsArr)
            .put("datapacks", dpArr)
            .put("mods", JSONArray(if (repository.loadServer(serverId)?.kind != ServerKind.MODS) emptyList<String>() else
                repository.listMods(dir).filter { !it.file.name.endsWith(ServerRepository.MOD_OFF) }.map { "${it.title} ${it.version}".trim() }))
    }

    private fun handleFileDownload(out: OutputStream, query: Map<String, String>) {
        val id = resolveServerId(query["serverId"] ?: "")
        val kind = query["kind"] ?: ""
        if (id.isEmpty() || repository.loadServer(id) == null) {
            writeJson(out, 404, JSONObject().put("ok", false).put("error", "Servidor no encontrado"))
            return
        }
        val dir = repository.serverDir(id)
        when (kind) {
            "log" -> {
                val logFile = File(dir, "logs/latest.log")
                if (!logFile.exists()) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "No existe latest.log todavía"))
                    return
                }
                streamFileDownload(out, logFile, "text/plain; charset=utf-8", "$id-latest.log")
            }
            "backup" -> {
                val rawName = query["name"] ?: ""
                val safeName = File(rawName).name
                if (safeName.isEmpty() || safeName != rawName || safeName.contains("..")) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Nombre de copia inválido"))
                    return
                }
                val target = File(dir, "backups/$safeName")
                if (!target.exists()) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "Copia no encontrada"))
                    return
                }
                if (safeName.endsWith(".zip")) {
                    streamFileDownload(out, target, "application/zip", safeName)
                } else if (!safeName.endsWith(".manifest")) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "Copia no encontrada"))
                } else {
                    // Una copia incremental es solo un índice: el motor la reúne en un ZIP completo.
                    sendTempZip(out, dir, "${safeName.removeSuffix(".manifest")}.zip") { serverManager.exportBackupZip(id, target, it) }
                }
            }
            "world" -> {
                val worldDir = File(dir, "world")
                if (!worldDir.exists()) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "El mundo aún no existe"))
                    return
                }
                sendTempZip(out, dir, "$id-world.zip") { zip ->
                    if (repository.isServerActive(id)) {
                        // En marcha lo empaqueta el motor tras guardar: copiarlo a mano mezclaría momentos.
                        serverManager.exportLiveWorld(id, zip)
                    } else {
                        val blocked = repository.acquireStopped(id, "descargando el mundo")
                        if (blocked != null) {
                            false to blocked
                        } else {
                            try {
                                FileOutputStream(zip).use { repository.zipDirectoryToStream(worldDir, it, prefix = "world/") }
                                true to ""
                            } finally {
                                repository.release(id)
                            }
                        }
                    }
                }
            }
            "bundle" -> sendTempZip(out, dir, "$id-servidor-completo.zip") { repository.exportFullServerBundle(id, it) }
            else -> writeJson(out, 400, JSONObject().put("ok", false).put("error", "Tipo de descarga no válido"))
        }
    }

    /** Prepara un ZIP temporal, lo envía y lo borra. Si no se puede, responde con el motivo. */
    private fun sendTempZip(out: OutputStream, dir: File, downloadName: String, build: (File) -> Pair<Boolean, String>) {
        val tmp = File(dir, ".tmp_dl_${UUID.randomUUID().toString().take(8)}.zip")
        try {
            val (ok, msg) = build(tmp)
            if (ok && tmp.isFile) {
                streamFileDownload(out, tmp, "application/zip", downloadName)
            } else {
                writeJson(out, 409, JSONObject().put("ok", false).put("error", msg.ifBlank { "No se pudo preparar la descarga" }))
            }
        } catch (e: java.net.SocketException) {
            throw e
        } catch (e: Exception) {
            writeJson(out, 500, JSONObject().put("ok", false).put("error", "No se pudo preparar la descarga: ${e.message}"))
        } finally {
            tmp.delete()
        }
    }

    private fun handlePublicResourcePack(out: OutputStream, path: String, headOnly: Boolean = false) {
        // Strictly matches /rp/<serverId>/<exactConfiguredLocalFile> — zero path traversal
        val segments = path.removePrefix("/rp/").split("/")
        if (segments.size != 2) {
            writeResponse(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
            return
        }
        val serverId = segments[0]
        if (!ServerRepository.isValidServerId(serverId)) {
            writeResponse(out, 404, "text/plain; charset=utf-8", "Not found".toByteArray())
            return
        }
        val reqFile = try {
            java.net.URLDecoder.decode(segments[1], "UTF-8")
        } catch (_: Exception) {
            writeResponse(out, 400, "text/plain; charset=utf-8", "Bad request".toByteArray())
            return
        }
        val safeFile = File(reqFile).name
        if (safeFile != reqFile || safeFile.isEmpty() || safeFile.contains("..") || reqFile.contains('\u0000')) {
            writeResponse(out, 400, "text/plain; charset=utf-8", "Bad request".toByteArray())
            return
        }
        val cfg = repository.loadServer(serverId)
        if (cfg == null || cfg.resourcePackLocalFile != safeFile) {
            writeResponse(out, 404, "text/plain; charset=utf-8", "Pack not configured".toByteArray())
            return
        }
        val file = File(repository.resourcePacksDir(serverId), safeFile)
        if (!file.exists() || !file.isFile) {
            writeResponse(out, 404, "text/plain; charset=utf-8", "File not found".toByteArray())
            return
        }
        streamFileDownload(out, file, "application/zip", safeFile, headOnly = headOnly)
    }

    private fun handleBossBarApi(out: OutputStream, bodyText: String) {
        val j = try { JSONObject(bodyText) } catch (_: Exception) { JSONObject() }
        val id = resolveServerId(j.optString("serverId", ""))
        val action = j.optString("action", "show")
        if (id.isEmpty()) {
            writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta serverId"))
            return
        }
        val latch = CountDownLatch(1)
        var ok = false; var msg = "Timeout"
        if (action == "hide") {
            serverManager.hideAnnouncementBossBar(id) { o, m -> ok = o; msg = m; latch.countDown() }
        } else {
            serverManager.showAnnouncementBossBar(
                serverId = id,
                title = j.optString("title", ""),
                color = j.optString("color", "purple"),
                style = j.optString("style", "progress"),
                progressPct = j.optInt("progress", 100)
            ) { o, m -> ok = o; msg = m; latch.countDown() }
        }
        latch.await(30, TimeUnit.SECONDS)
        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
    }

    private fun handleBinaryUpload(
        out: OutputStream,
        input: BufferedInputStream,
        path: String,
        query: Map<String, String>,
        contentLen: Long
    ) {
        val id = resolveServerId(query["serverId"] ?: "")
        if (id.isEmpty() || repository.loadServer(id) == null) {
            writeJson(out, 404, JSONObject().put("ok", false).put("error", "Servidor no encontrado"))
            return
        }
        val maxAllowed = if (path.endsWith("upload-world")) MAX_WORLD_UPLOAD_BYTES else MAX_FILE_UPLOAD_BYTES
        if (contentLen <= 4L || contentLen > maxAllowed) {
            writeJson(out, 400, JSONObject().put("ok", false).put("error", "Tamaño inválido (máx. ${maxAllowed / (1024 * 1024)} MB)"))
            return
        }
        if (path.endsWith("upload-world")) {
            if (repository.isServerActive(id)) {
                writeJson(out, 409, JSONObject().put("ok", false).put("error", "Detén el servidor antes de subir un mundo"))
                return
            }
        }
        val dir = repository.serverDir(id)
        val tempFile = File(dir, ".web_upload_${UUID.randomUUID().toString().take(8)}.zip")
        try {
            var remaining = contentLen
            val buf = ByteArray(16 * 1024)
            FileOutputStream(tempFile).use { fos ->
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                    remaining -= n
                }
            }
            if (remaining > 0L) {
                writeJson(out, 400, JSONObject().put("ok", false).put("error", "Subida incompleta"))
                return
            }
            val magic = ByteArray(4)
            val mRead = FileInputStream(tempFile).use { it.read(magic) }
            val isZip = mRead == 4 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
                (magic[2] == 0x03.toByte() || magic[2] == 0x05.toByte())
            if (!isZip) {
                writeJson(out, 400, JSONObject().put("ok", false).put("error", "El archivo no es un .zip válido"))
                return
            }

            if (path.endsWith("upload-datapack")) {
                val name = query["filename"]?.ifBlank { null } ?: "archivo.zip"
                val withMods = repository.loadServer(id)?.kind == ServerKind.MODS
                val added = repository.addUserFiles(dir, listOf(android.net.Uri.fromFile(tempFile) to name), withMods) {}
                val live = serverManager.getState(id).status == ServerStatus.ONLINE && added.files.isNotEmpty()
                val onlyPacks = added.files.all { it.kind == UserFile.Kind.DATAPACK }
                if (live && onlyPacks) serverManager.runCommand(id, "reload") {}
                val what = if (added.files.size == 1) "${added.files.single().title} añadido" else "${added.files.size} añadidos"
                val message = what + if (!live) "" else if (onlyPacks) " y recargado" else ". Reinicia el servidor para que se note"
                // De un ZIP con muchos pueden entrar unos y otros no: se cuentan las dos cosas.
                val bad = added.rejected.take(10).joinToString("\n") { (file, why) -> if (file == name) "$file: $why" else "$name → $file: $why" } +
                    if (added.rejected.size > 10) "\n…y ${added.rejected.size - 10} más" else ""
                if (bad.isEmpty()) writeJson(out, 200, JSONObject().put("ok", true).put("message", message))
                else writeJson(out, 400, JSONObject().put("ok", false).put("error", if (added.files.isEmpty()) bad else "$message, pero no todos:\n$bad"))
            } else {
                val (ok, msg) = FileInputStream(tempFile).use { fis ->
                    repository.importWorldZipFromStream(id, fis)
                }
                writeJson(out, if (ok) 200 else 400, JSONObject().put("ok", ok).put("message", msg))
            }
        } catch (e: Exception) {
            writeJson(out, 500, JSONObject().put("ok", false).put("error", "Error al procesar subida: ${e.message}"))
        } finally {
            tempFile.delete()
        }
    }

    private fun streamFileDownload(
        out: OutputStream,
        file: File,
        contentType: String,
        downloadName: String,
        headOnly: Boolean = false
    ) {
        val safeDl = downloadName.replace("\"", "").replace("\r", "").replace("\n", "")
        val sb = StringBuilder()
        sb.append("HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(file.length()).append("\r\n")
        sb.append("Content-Disposition: attachment; filename=\"").append(safeDl).append("\"\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("X-Frame-Options: SAMEORIGIN\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (!headOnly) {
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { fis ->
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
            }
        }
        out.flush()
    }

    private fun isAuthenticated(headers: Map<String, String>): Boolean {
        val token = extractToken(headers) ?: return false
        val created = sessions[token] ?: return false
        val alive = (System.currentTimeMillis() - created) < SESSION_TTL_MS
        if (!alive) sessions.remove(token)
        return alive
    }

    private fun extractToken(headers: Map<String, String>): String? {
        headers["x-session-token"]?.takeIf { it.isNotBlank() }?.let { return it }
        val cookie = headers["cookie"] ?: return null
        for (part in cookie.split(";")) {
            val kv = part.trim().split("=", limit = 2)
            if (kv.size == 2 && kv[0].trim() == "jscraft_sess" && kv[1].isNotBlank()) {
                return kv[1].trim()
            }
        }
        return null
    }

    private fun parseJsonField(body: String, key: String): String {
        return try {
            JSONObject(body).optString(key, "").trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseQuery(qs: String): Map<String, String>? {
        if (qs.isEmpty()) return emptyMap()
        val map = HashMap<String, String>()
        return try {
            for (part in qs.split("&")) {
                val idx = part.indexOf('=')
                if (idx > 0) {
                    map[part.substring(0, idx)] = java.net.URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                }
            }
            map
        } catch (_: Exception) {
            null
        }
    }

    private sealed class HeaderReadResult {
        object Eof : HeaderReadResult()
        object TooLarge : HeaderReadResult()
        class Ok(val raw: String) : HeaderReadResult()
    }

    private fun readHeaders(input: BufferedInputStream): HeaderReadResult {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (buf.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return HeaderReadResult.Eof
            buf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return HeaderReadResult.Ok(String(buf.toByteArray(), Charsets.ISO_8859_1))
        }
        return HeaderReadResult.TooLarge
    }

    private fun isOriginAllowed(headers: Map<String, String>): Boolean {
        val origin = headers["origin"]?.trim() ?: return true
        if (origin.isEmpty() || origin.equals("null", true)) return false
        val hostHeader = headers["host"]?.trim()?.lowercase(Locale.ROOT) ?: return false
        return isOriginMatchingHost(origin, hostHeader)
    }

    private fun safeFinite(v: Double): Double = if (v.isFinite()) v else 0.0

    private fun readExact(input: BufferedInputStream, len: Int): ByteArray {
        val out = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(out, read, len - read)
            if (n <= 0) break
            read += n
        }
        return out
    }

    private fun writeJson(out: OutputStream, status: Int, json: JSONObject, extraHeaders: List<String> = emptyList()) {
        writeResponse(out, status, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8), extraHeaders)
    }

    private fun writeResponse(
        out: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: List<String> = emptyList()
    ) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        sb.append("X-Frame-Options: SAMEORIGIN\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        for (h in extraHeaders) sb.append(h).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_LOGIN_BYTES = 1024L
        private const val MAX_FILE_UPLOAD_BYTES = 256L * 1024L * 1024L
        private const val MAX_WORLD_UPLOAD_BYTES = 256L * 1024L * 1024L
        private const val SESSION_TTL_MS = 12 * 60 * 60 * 1000L
        private const val MAX_SESSIONS = 64
        private const val MAX_FAIL_TRACKERS = 256
        private const val MAX_FAILS_ALL = 20
        private const val FAILS_WINDOW_MS = 10 * 60 * 1000L

        /** Viene de este móvil o de una red privada. */
        internal fun isFromHome(from: InetAddress?): Boolean = from != null && (from.isLoopbackAddress || from.isSiteLocalAddress || from.isLinkLocalAddress)

        /** La cabecera `Host` de quien ha escrito la IP del móvil, y no el nombre de una página. */
        internal fun isIpHost(host: String?): Boolean {
            val name = host?.trim()?.lowercase(Locale.ROOT)?.substringBefore(':') ?: return true
            return name == "localhost" || OutsideWorld.IPV4.matches(name)
        }

        fun isOriginMatchingHost(origin: String, hostHeader: String): Boolean {
            return try {
                val uri = URI(origin)
                val originHost = uri.host?.lowercase(Locale.ROOT) ?: return false
                val originAuthority = if (uri.port > 0) "$originHost:${uri.port}" else originHost
                val cleanHost = hostHeader.trim().lowercase(Locale.ROOT)
                originAuthority == cleanHost || originHost == cleanHost.substringBefore(":")
            } catch (_: Exception) {
                false
            }
        }

        private val PANEL_HTML = """
<!doctype html>
<html lang="es">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>JS-Craft · Panel local</title>
<style>
:root{--bg:#131118;--card:#1c1924;--card2:#252130;--border:#312b40;--txt:#f3effa;--sub:#a79eb8;--acc:#c7b7ff;--ok:#62d98e;--warn:#f5c26b;--err:#ff7a8a}
*{box-sizing:border-box}
body{margin:0;background:var(--bg);color:var(--txt);font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;line-height:1.45}
.wrap{max-width:980px;margin:0 auto;padding:18px}
.top{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:16px;flex-wrap:wrap}
.brand{font-family:Georgia,serif;font-size:24px;letter-spacing:.3px}
.pill{background:var(--card);border:1px solid var(--border);border-radius:10px;padding:6px 12px;font-size:13px;color:var(--sub)}
.card{background:var(--card);border:1px solid var(--border);border-radius:14px;padding:16px;margin-bottom:14px;transition:opacity .2s ease-in-out}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(175px,1fr));gap:10px;margin-bottom:14px}
.stat{background:var(--card2);border:1px solid var(--border);border-radius:12px;padding:12px}
.stat .k{font-size:12px;color:var(--sub)}
.stat .v{font-size:20px;font-weight:700;font-family:ui-monospace,Consolas,monospace;margin-top:4px}
.row{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
button,select,input{font:inherit;border-radius:10px;border:1px solid var(--border);background:var(--card2);color:var(--txt);padding:9px 14px;transition:background .18s ease-in-out,opacity .18s ease-in-out}
button{cursor:pointer}
button:hover{background:#302a40}
button.primary{background:var(--acc);color:#171320;border-color:var(--acc);font-weight:700}
button.primary:hover{opacity:.9}
button.danger{color:var(--err)}
.dot{display:inline-block;width:9px;height:9px;border-radius:50%;margin-right:6px;background:var(--sub)}
.dot.ONLINE{background:var(--ok)}.dot.STARTING,.dot.STOPPING{background:var(--warn)}.dot.ERROR{background:var(--err)}
.console{background:#0d0b11;border:1px solid var(--border);border-radius:12px;padding:12px;height:280px;overflow-y:auto;font-family:ui-monospace,Consolas,monospace;font-size:12.5px}
.cline{display:flex;gap:10px;padding:2px 0;word-break:break-word}
.ctime{color:#6f6782;flex:0 0 auto}
.player{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:8px 10px;border-bottom:1px solid var(--border);flex-wrap:wrap}
.player:last-child{border-bottom:none}
.pinfo{display:flex;align-items:center;gap:10px}
.avatar{width:30px;height:30px;border-radius:6px;image-rendering:pixelated;background:var(--card2)}
.mono{font-family:ui-monospace,Consolas,monospace}
.sub{color:var(--sub);font-size:12.5px}
.login{max-width:360px;margin:90px auto}
.toast{position:fixed;bottom:18px;right:18px;background:#262133;border:1px solid var(--acc);padding:10px 14px;border-radius:10px;font-size:13px;display:none}
.radar-wrap{display:flex;flex-direction:column;gap:10px}
.radar-canvas{width:100%;height:300px;background:#0e0c14;border:1px solid var(--border);border-radius:12px;display:block}
.coord-list{display:flex;flex-wrap:wrap;gap:8px}
.coord-pill{background:var(--card2);border:1px solid var(--border);border-radius:9px;padding:6px 10px;font-size:12px;font-family:ui-monospace,Consolas,monospace;display:flex;align-items:center;gap:7px}
.dim-dot{width:8px;height:8px;border-radius:50%;display:inline-block}
button.panic-on{background:#4a1c26;border-color:var(--err);color:#ffd5db;font-weight:700}
@media(prefers-reduced-motion:reduce){*{transition:none!important}}
</style>
</head>
<body>
<div class="wrap">
  <div id="loginBox" class="card login" style="display:none">
    <div class="brand" style="margin-bottom:6px">JS-Craft</div>
    <div class="sub" style="margin-bottom:14px">Introduce el PIN mostrado en Ajustes &rarr; Panel web local.</div>
    <form id="loginForm" class="row">
      <input id="pinInput" type="password" inputmode="numeric" placeholder="PIN (6 dígitos)" style="flex:1" autocomplete="one-time-code">
      <button type="submit" class="primary">Entrar</button>
    </form>
    <div id="loginErr" class="sub" style="color:var(--err);margin-top:8px"></div>
  </div>

  <div id="app" style="display:none">
    <div class="top">
      <div class="row">
        <div class="brand">JS-Craft</div>
        <select id="serverSelect"></select>
        <span id="statusBadge" class="pill"><span class="dot"></span>...</span>
      </div>
      <div class="row">
        <span id="addrBadge" class="pill mono"></span>
        <button onclick="copyInvite()">Copiar invitación</button>
        <button id="btnLogout">Salir</button>
      </div>
    </div>

    <div class="grid" id="statsGrid"></div>

    <div class="card">
      <div class="row" style="justify-content:space-between">
        <div class="row">
          <button id="btnStart" class="primary">Iniciar</button>
          <button id="btnStop" class="danger">Detener</button>
          <button id="btnSave">Guardar</button>
          <button id="btnBackup">Copia</button>
        </div>
        <div class="row">
          <button onclick="quick('day')">Hacer de día</button>
          <button onclick="quick('clear')">Quitar lluvia</button>
          <button onclick="quick('clean_items')">Limpiar ítems</button>
          <button id="btnLag" onclick="quick('lag15')">Analizar lag 15 s</button>
          <button id="btnPanic" class="danger" onclick="togglePanic()">Modo Pánico</button>
          <button onclick="quick('restart60')">Reinicio 60 s</button>
        </div>
      </div>
    </div>

    <div class="card">
      <div class="row" style="justify-content:space-between;margin-bottom:10px">
        <div style="font-weight:600">Radar 2D en vivo (X / Z)</div>
        <div class="row">
          <select id="radarDim" style="padding:5px 10px;font-size:12.5px">
            <option value="all">Todas las dimensiones</option>
            <option value="overworld">Overworld</option>
            <option value="nether">Nether</option>
            <option value="end">The End</option>
          </select>
          <button style="padding:5px 10px" onclick="radarZoom(0.65)">+</button>
          <button style="padding:5px 10px" onclick="radarZoom(1.5)">-</button>
          <button style="padding:5px 10px" onclick="radarReset()">Auto</button>
        </div>
      </div>
      <div class="radar-wrap">
        <canvas id="radarCanvas" class="radar-canvas"></canvas>
        <div id="radarCoords" class="coord-list"><span class="sub">Sin jugadores conectados para mostrar en el radar.</span></div>
        <div id="waypointsBar" class="coord-list"></div>
      </div>
    </div>

    <div class="card">
      <div class="row" style="justify-content:space-between;margin-bottom:10px">
        <div style="font-weight:600">Histórico (TPS · Temp · RAM · Batería y Consumo)</div>
        <div class="row">
          <select id="histRange" style="padding:5px 10px;font-size:12.5px">
            <option value="24h">Últimas 24 h</option>
            <option value="7d">Últimos 7 días</option>
          </select>
          <select id="histMetric" style="padding:5px 10px;font-size:12.5px">
            <option value="tps">TPS</option>
            <option value="temp">Temperatura (°C)</option>
            <option value="ram">RAM server (MB)</option>
            <option value="batt">Batería (%)</option>
            <option value="ma">Consumo (mA)</option>
            <option value="w">Potencia enchufe (W)</option>
          </select>
        </div>
      </div>
      <canvas id="histCanvas" class="radar-canvas" style="height:210px"></canvas>
      <div id="histSummary" class="sub mono" style="margin-top:8px">Recogiendo muestras cada 5 min…</div>
    </div>

    <div class="card">
      <div style="font-weight:600;margin-bottom:8px">Salón de la Fama (Estadísticas del mundo)</div>
      <div id="hofBox" class="sub">Cargando estadísticas…</div>
    </div>

    <div class="card">
      <div class="row" style="justify-content:space-between;margin-bottom:10px">
        <div style="font-weight:600">Archivos y migración (sin cables)</div>
        <div class="row">
          <button onclick="dlFile('log','')">latest.log</button>
          <button onclick="dlFile('world','')">Mundo (.zip)</button>
          <button class="primary" onclick="dlFile('bundle','')">Servidor completo (.zip)</button>
        </div>
      </div>
      <div class="row" style="margin-bottom:10px">
        <label class="pill" style="cursor:pointer"><span id="upLabel">Subir datapacks (.zip)</span>: <input id="upDp" type="file" multiple accept=".zip" style="border:none;padding:2px"></label>
        <label class="pill" style="cursor:pointer">Subir mundo (.zip, detenido): <input id="upWorld" type="file" accept=".zip" style="border:none;padding:2px"></label>
      </div>
      <div id="filesBox" class="sub">Cargando archivos…</div>
    </div>

    <div class="card">
      <div style="font-weight:600;margin-bottom:8px">Barra superior en pantalla (BossBar)</div>
      <div class="row">
        <input id="bbTitle" placeholder="Ej. Evento dragón a las 22:00" style="flex:1">
        <select id="bbColor">
          <option value="purple">Morado</option>
          <option value="green">Verde</option>
          <option value="yellow">Dorado</option>
          <option value="red">Rojo</option>
          <option value="blue">Azul</option>
        </select>
        <button class="primary" onclick="sendBossBar('show')">Mostrar</button>
        <button class="danger" onclick="sendBossBar('hide')">Quitar</button>
      </div>
    </div>

    <div class="card">
      <div style="font-weight:600;margin-bottom:8px">Jugadores conectados</div>
      <div id="playersBox" class="sub">Ningún jugador conectado.</div>
    </div>

    <div class="card">
      <div style="font-weight:600;margin-bottom:8px">Consola en directo</div>
      <div id="consoleBox" class="console"></div>
      <form id="cmdForm" class="row" style="margin-top:10px">
        <input id="cmdInput" placeholder="Escribir comando (ej. op Nombre, gamemode creative Nombre, soulshale lag chunks)" style="flex:1" class="mono">
        <button type="submit" class="primary">Enviar</button>
      </form>
    </div>
  </div>
</div>
<div id="toast" class="toast"></div>
<script>
let selectedId = '';
let timer = null;
let panicActive = false;
let radarRange = 0; // 0 = auto-fit
let lastRadar = {players:[], waypoints:[], spawn:{x:0,z:0}};
let lastHistory = {samples:[], summary:{}};
let slowTick = 0;
let curStatus = '';
const avatarCache = {};
function getAvatar(name){
  if (!avatarCache[name]) {
    const img = new Image();
    img.src = 'https://mc-heads.net/avatar/'+encodeURIComponent(name)+'/32';
    img.onload = () => drawRadar();
    avatarCache[name] = img;
  }
  return avatarCache[name];
}
function dimColor(dim){
  const d = (dim||'overworld').toLowerCase();
  if (d.includes('nether')) return '#ff8b6b';
  if (d.includes('end')) return '#c7b7ff';
  return '#62d98e';
}
function radarZoom(factor){
  if (radarRange <= 0) radarRange = computeAutoRange();
  radarRange = Math.max(40, Math.min(20000, Math.round(radarRange * factor)));
  drawRadar();
}
function radarReset(){ radarRange = 0; drawRadar(); }
function computeAutoRange(){
  const pts = filteredRadarPlayers().concat(filteredRadarWaypoints());
  let maxDist = 120;
  for (const p of pts) maxDist = Math.max(maxDist, Math.abs(p.x), Math.abs(p.z));
  return Math.max(120, Math.ceil(maxDist * 1.35));
}
function filteredRadarWaypoints(){
  const f = document.getElementById('radarDim').value;
  return (lastRadar.waypoints||[]).filter(w => {
    const d = (w.dimension||'overworld').toLowerCase();
    if (f==='all') return true;
    if (f==='nether') return d.includes('nether');
    if (f==='end') return d.includes('end');
    return !d.includes('nether') && !d.includes('end');
  });
}
function filteredRadarPlayers(){
  const f = document.getElementById('radarDim').value;
  return (lastRadar.players||[]).filter(p => {
    const d = (p.dimension||'overworld').toLowerCase();
    if (f==='all') return true;
    if (f==='nether') return d.includes('nether');
    if (f==='end') return d.includes('end');
    return !d.includes('nether') && !d.includes('end');
  });
}
function drawRadar(){
  const canvas = document.getElementById('radarCanvas');
  if (!canvas) return;
  const dpr = window.devicePixelRatio || 1;
  const w = canvas.clientWidth || 600;
  const h = canvas.clientHeight || 300;
  if (canvas.width !== Math.round(w*dpr) || canvas.height !== Math.round(h*dpr)) {
    canvas.width = Math.round(w*dpr);
    canvas.height = Math.round(h*dpr);
  }
  const ctx = canvas.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.fillStyle = '#0e0c14';
  ctx.fillRect(0, 0, w, h);

  const range = radarRange > 0 ? radarRange : computeAutoRange();
  const cx = w / 2, cy = h / 2;
  const scale = (Math.min(w, h) * 0.43) / range;

  // Concentric rings & grid lines
  ctx.strokeStyle = '#241f31';
  ctx.lineWidth = 1;
  for (const frac of [0.25, 0.5, 0.75, 1.0]) {
    ctx.beginPath();
    ctx.arc(cx, cy, range * frac * scale, 0, Math.PI * 2);
    ctx.stroke();
  }
  ctx.beginPath();
  ctx.moveTo(0, cy); ctx.lineTo(w, cy);
  ctx.moveTo(cx, 0); ctx.lineTo(cx, h);
  ctx.stroke();

  // Cardinal labels + scale badge
  ctx.fillStyle = '#6f6782';
  ctx.font = '11px ui-monospace, Consolas, monospace';
  ctx.textAlign = 'center';
  ctx.fillText('N (-Z)', cx, 15);
  ctx.fillText('S (+Z)', cx, h - 7);
  ctx.textAlign = 'left';
  ctx.fillText('O (-X)', 8, cy - 6);
  ctx.textAlign = 'right';
  ctx.fillText('E (+X)', w - 8, cy - 6);
  ctx.fillStyle = '#8b829e';
  ctx.fillText('Radio: ±' + range + ' bloques', w - 10, 16);

  // Spawn (0,0) cross
  ctx.strokeStyle = '#c7b7ff';
  ctx.lineWidth = 1.6;
  ctx.beginPath();
  ctx.moveTo(cx - 5, cy); ctx.lineTo(cx + 5, cy);
  ctx.moveTo(cx, cy - 5); ctx.lineTo(cx, cy + 5);
  ctx.stroke();
  ctx.fillStyle = '#a79eb8';
  ctx.textAlign = 'left';
  ctx.fillText('Spawn (0, 0)', cx + 8, cy + 12);

  // Waypoints as diamond pins
  const wps = filteredRadarWaypoints();
  for (const wp of wps) {
    const wx = cx + wp.x * scale;
    const wy = cy + wp.z * scale;
    const col = dimColor(wp.dimension);
    ctx.save();
    ctx.translate(wx, wy);
    ctx.rotate(Math.PI / 4);
    ctx.fillStyle = col;
    ctx.fillRect(-5, -5, 10, 10);
    ctx.strokeStyle = '#131118';
    ctx.lineWidth = 1.5;
    ctx.strokeRect(-5, -5, 10, 10);
    ctx.restore();
    ctx.fillStyle = '#c7b7ff';
    ctx.font = '11px system-ui, sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('◆ ' + wp.name, wx, wy - 10);
  }

  // Players
  const players = filteredRadarPlayers();
  for (const p of players) {
    const px = cx + p.x * scale;
    const py = cy + p.z * scale;
    const col = dimColor(p.dimension);
    const img = getAvatar(p.name);
    ctx.save();
    ctx.beginPath();
    ctx.arc(px, py, 12, 0, Math.PI * 2);
    ctx.strokeStyle = col;
    ctx.lineWidth = 2.5;
    ctx.stroke();
    ctx.clip();
    if (img.complete && img.naturalWidth > 0) {
      ctx.imageSmoothingEnabled = false;
      ctx.drawImage(img, px - 11, py - 11, 22, 22);
    } else {
      ctx.fillStyle = '#252130';
      ctx.fillRect(px - 11, py - 11, 22, 22);
      ctx.fillStyle = col;
      ctx.textAlign = 'center';
      ctx.font = 'bold 11px sans-serif';
      ctx.fillText(p.name.charAt(0).toUpperCase(), px, py + 4);
    }
    ctx.restore();
    ctx.fillStyle = '#f3effa';
    ctx.font = 'bold 11.5px system-ui, sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText(p.name, px, py - 16);
  }

  const rc = document.getElementById('radarCoords');
  if (!players.length) {
    rc.innerHTML = '<span class="sub">Sin jugadores conectados en esta dimensión.</span>';
  } else {
    rc.innerHTML = players.map(p =>
      '<span class="coord-pill"><span class="dim-dot" style="background:'+dimColor(p.dimension)+'"></span><b>'+esc(p.name)+'</b> X:'+Math.round(p.x)+' Y:'+Math.round(p.y)+' Z:'+Math.round(p.z)+'</span>'
    ).join('');
  }
  const wb = document.getElementById('waypointsBar');
  if (wb) {
    if (!wps.length) wb.innerHTML = '';
    else wb.innerHTML = wps.map(w => '<span class="coord-pill"><span class="dim-dot" style="background:'+dimColor(w.dimension)+'"></span>◆ <b>'+esc(w.name)+'</b> ('+w.x+', '+w.y+', '+w.z+') <button style="padding:2px 7px;font-size:11px" onclick="tpWp(\''+escJs(w.id)+'\')">TP @a</button></span>').join('');
  }
}
async function tpWp(wpId){
  const r = await api('/api/waypoints', {serverId:selectedId, action:'tp', waypointId:wpId, target:'@a'});
  if (r) toast(r.message || r.error || 'Hecho');
}
async function sendBossBar(action){
  const title = document.getElementById('bbTitle').value.trim();
  const color = document.getElementById('bbColor').value;
  const r = await api('/api/bossbar', {serverId:selectedId, action, title, color, style:'progress', progress:100});
  if (r) { toast(r.message || r.error || 'Hecho'); refresh(); }
}
// Por http:// el navegador no da `navigator.clipboard`: se copia con una caja de texto.
async function copyText(text){
  try { if (navigator.clipboard) { await navigator.clipboard.writeText(text); return true; } } catch(_) {}
  const ta = document.createElement('textarea');
  ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
  document.body.appendChild(ta); ta.select();
  let ok = false; try { ok = document.execCommand('copy'); } catch(_) {}
  ta.remove();
  return ok;
}
async function copyInvite(){
  const r = await api('/api/invite?serverId='+encodeURIComponent(selectedId));
  if (!r || !r.ok) return;
  if (await copyText(r.text)) toast('Invitación copiada al portapapeles');
  else alert(r.text);
}
function dlFile(kind, name){
  let u = '/api/files/download?serverId='+encodeURIComponent(selectedId)+'&kind='+encodeURIComponent(kind);
  if (name) u += '&name='+encodeURIComponent(name);
  // En un marco oculto: si falla, el error sale como aviso y no sustituye el panel.
  toast(kind === 'log' ? 'Descargando…' : 'Preparando la descarga… puede tardar en mundos grandes');
  const f = document.createElement('iframe');
  f.style.display = 'none';
  f.onload = () => {
    try { const t = f.contentDocument.body.textContent; if (t) toast(JSON.parse(t).error || 'No se pudo descargar'); } catch(_) {}
    f.remove();
  };
  f.src = u;
  document.body.appendChild(f);
}
function fmtBytes(b){
  if (b >= 1073741824) return (b/1073741824).toFixed(2)+' GB';
  if (b >= 1048576) return (b/1048576).toFixed(1)+' MB';
  if (b >= 1024) return Math.round(b/1024)+' KB';
  return b+' B';
}
function drawHistory(){
  const canvas = document.getElementById('histCanvas');
  if (!canvas) return;
  const dpr = window.devicePixelRatio || 1;
  const w = canvas.clientWidth || 600, h = canvas.clientHeight || 210;
  if (canvas.width !== Math.round(w*dpr) || canvas.height !== Math.round(h*dpr)) {
    canvas.width = Math.round(w*dpr); canvas.height = Math.round(h*dpr);
  }
  const ctx = canvas.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.fillStyle = '#0e0c14'; ctx.fillRect(0, 0, w, h);
  const metric = document.getElementById('histMetric').value;
  const samples = lastHistory.samples || [];
  if (samples.length < 2) {
    ctx.fillStyle = '#8b829e'; ctx.font = '13px system-ui, sans-serif'; ctx.textAlign = 'center';
    ctx.fillText('Aún no hay suficientes muestras históricas (se guardan cada 5 min).', w/2, h/2);
    return;
  }
  const vals = samples.map(s => Number(s[metric] || 0));
  let minV = Math.min(...vals), maxV = Math.max(...vals);
  if (metric === 'tps') { minV = 0; maxV = 20; }
  else if (metric === 'batt') { minV = 0; maxV = 100; }
  else if (maxV - minV < 1) { maxV = minV + 1; }
  const padL = 44, padR = 14, padT = 16, padB = 22;
  const pw = w - padL - padR, ph = h - padT - padB;
  ctx.strokeStyle = '#241f31'; ctx.lineWidth = 1;
  for (let i=0;i<=4;i++){
    const y = padT + ph*(i/4);
    ctx.beginPath(); ctx.moveTo(padL, y); ctx.lineTo(w-padR, y); ctx.stroke();
    const lv = maxV - (maxV-minV)*(i/4);
    ctx.fillStyle = '#6f6782'; ctx.font = '10.5px ui-monospace, monospace'; ctx.textAlign = 'right';
    ctx.fillText(lv.toFixed(metric==='w'?1:0), padL-6, y+3);
  }
  const colMap = {tps:'#62d98e', temp:'#f5c26b', ram:'#c7b7ff', batt:'#5cd673', ma:'#ff8b6b', w:'#c7b7ff'};
  const col = colMap[metric] || '#c7b7ff';
  ctx.strokeStyle = col; ctx.lineWidth = 2; ctx.beginPath();
  for (let i=0;i<vals.length;i++){
    const x = padL + (i/(vals.length-1))*pw;
    const y = padT + (1 - (vals[i]-minV)/(maxV-minV))*ph;
    if (i===0) ctx.moveTo(x,y); else ctx.lineTo(x,y);
  }
  ctx.stroke();
}
async function refreshSecondary(){
  if (!selectedId) return;
  const forId = selectedId;
  const range = document.getElementById('histRange').value;
  const [st, hist, fl] = await Promise.all([
    api('/api/stats?serverId='+encodeURIComponent(selectedId)),
    api('/api/history?serverId='+encodeURIComponent(selectedId)+'&range='+range),
    api('/api/files/list?serverId='+encodeURIComponent(selectedId))
  ]);
  if (forId !== selectedId) return;
  if (st && st.ok) {
    const hb = document.getElementById('hofBox');
    if (!st.players.length) hb.innerHTML = '<span class="sub">Todavía no hay estadísticas guardadas en este mundo.</span>';
    else hb.innerHTML = st.players.map((p,idx)=>'<div class="player"><div class="pinfo"><span class="pill mono">#'+(idx+1)+'</span><img class="avatar" src="https://mc-heads.net/avatar/'+encodeURIComponent(p.name)+'/32" alt=""><div><b>'+esc(p.name)+'</b><div class="sub mono">'+esc(p.playTimeLabel)+' · '+p.blocksMined+' bloques · '+p.diamondsMined+' diamantes · '+p.mobKills+' mobs · '+p.deaths+' muertes · '+esc(p.distanceLabel)+'</div></div></div></div>').join('');
  }
  if (hist && hist.ok) {
    lastHistory = hist;
    const sm = hist.summary || {};
    document.getElementById('histSummary').textContent = sm.sampleCount > 0
      ? ('Muestras: '+sm.sampleCount+' · TPS med/mín: '+sm.avgTps+'/'+sm.minTps+' · Retrasos: '+sm.lags+' · Temp máx: '+sm.maxTempC+' °C · Batería med/mín: '+sm.avgBatteryPct+'%/'+sm.minBatteryPct+'% · Consumo: '+sm.avgDrawMa+' mA ('+sm.avgWallWatts+' W · '+sm.estimatedWh+' Wh ≈ '+sm.estimatedEur+' €)')
      : 'Sin muestras todavía en este rango.';
    drawHistory();
  }
  if (fl && fl.ok) {
    const fb = document.getElementById('filesBox');
    const bHtml = (fl.backups||[]).map(b=>'<div class="player"><span class="mono">'+esc(b.name)+' ('+fmtBytes(b.sizeBytes)+')</span><button onclick="dlFile(\'backup\',\''+escJs(b.name)+'\')">Descargar .zip</button></div>').join('');
    const mods = fl.mods||[];
    const mHtml = mods.map(m=>'<span class="coord-pill">'+esc(m)+'</span>').join('');
    const dHtml = mHtml + (fl.datapacks||[]).map(d=>'<span class="coord-pill">'+esc(d.name)+' ('+fmtBytes(d.sizeBytes)+')</span>').join('');
    fb.innerHTML = '<div class="sub" style="margin-bottom:6px">Mundo: '+fmtBytes(fl.worldSizeBytes||0)+(mods.length?' · Mods ('+mods.length+')':'')+' · Datapacks ('+(fl.datapacks||[]).length+')</div>'
      + (dHtml ? '<div class="coord-list" style="margin-bottom:10px">'+dHtml+'</div>' : '')
      + (bHtml || '<div class="sub">Sin copias guardadas todavía.</div>');
  }
}
function toast(m, keep){const t=document.getElementById('toast');t.textContent=m;t.style.display='block';clearTimeout(t._h);if(!keep)t._h=setTimeout(()=>t.style.display='none',3200);}
async function api(path, body){
  const opts = body ? {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)} : {};
  let r;
  try { r = await fetch(path, opts); } catch(_) { setOffline(true); if (body) toast('Sin conexión con el móvil'); return null; }
  setOffline(false);
  if (r.status === 401) { showLogin(); return null; }
  try { return await r.json(); } catch(_) { return null; }
}
function setOffline(off){
  if (!off) return;
  document.getElementById('statusBadge').innerHTML = '<span class="dot ERROR"></span>Sin conexión con el móvil';
}
function showLogin(){
  clearInterval(timer);
  document.getElementById('app').style.display='none';
  document.getElementById('loginBox').style.display='block';
  document.getElementById('pinInput').focus();
}
function showApp(){
  document.getElementById('loginBox').style.display='none';
  document.getElementById('app').style.display='block';
  refresh();
  clearInterval(timer);
  timer = setInterval(refresh, 2500);
}
function esc(s){return String(s).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));}
function escJs(s){return esc(String(s).replace(/\\/g,'\\\\').replace(/'/g,"\\'"));}
async function togglePanic(){
  const act = panicActive ? 'panic_off' : 'panic_on';
  toast(panicActive ? 'Desactivando modo pánico…' : 'Activando modo pánico y copia…');
  await quick(act);
}
let refreshing = false, refreshAgain = false;
async function refresh(){
  if (refreshing) { refreshAgain = true; return; }
  refreshing = true;
  try { await refreshNow(); } finally { refreshing = false; }
  if (refreshAgain) { refreshAgain = false; refresh(); }
}
async function refreshNow(){
  const asked = selectedId;
  const q = asked ? ('?serverId='+encodeURIComponent(asked)) : '';
  const data = await api('/api/overview'+q);
  if (!data || !data.ok) return;
  // Se cambió de servidor mientras llegaba esta respuesta: no volver al anterior.
  if (asked !== selectedId) { refreshAgain = true; return; }
  selectedId = data.selectedServerId || '';
  curStatus = data.detail ? data.detail.status : '';
  const sel = document.getElementById('serverSelect');
  const withMods = (data.servers.find(s=>s.id===selectedId)||{}).kind === 'mods';
  document.getElementById('btnLag').style.display = withMods ? 'none' : '';
  document.getElementById('upLabel').textContent = withMods ? 'Subir mods y datapacks (.jar, .zip, .mrpack)' : 'Subir datapacks (.zip)';
  document.getElementById('upDp').accept = withMods ? '.jar,.zip,.mrpack' : '.zip';
  sel.innerHTML = data.servers.map(s=>'<option value="'+esc(s.id)+'"'+(s.id===selectedId?' selected':'')+'>'+esc(s.name)+' ('+esc(s.status)+')</option>').join('');
  const d = data.detail;
  const dev = data.device;
  if (!d) return;
  panicActive = !!d.panicModeActive;
  const pbBtn = document.getElementById('btnPanic');
  if (pbBtn) {
    pbBtn.textContent = panicActive ? 'Quitar Pánico (ON)' : 'Modo Pánico';
    pbBtn.className = panicActive ? 'panic-on' : 'danger';
  }
  const labels = {ONLINE:'En línea',STARTING:'Iniciando',STOPPING:'Deteniendo',STOPPED:'Detenido',SLEEPING:'En reposo',ERROR:'Error'};
  document.getElementById('statusBadge').innerHTML = '<span class="dot '+esc(d.status)+'"></span>'+(labels[d.status]||d.status)+(d.thermalThrottled?' · Térmico':'')+(panicActive?' · PÁNICO':'');
  document.getElementById('addrBadge').textContent = d.address;
  document.getElementById('btnStart').style.display = (d.status==='STOPPED'||d.status==='ERROR')?'inline-block':'none';
  document.getElementById('btnStop').style.display = (d.status==='ONLINE'||d.status==='STARTING'||d.status==='SLEEPING')?'inline-block':'none';
  document.getElementById('statsGrid').innerHTML = [
    ['TPS / MSPT', d.status!=='ONLINE' ? '—' : d.silentSeconds>0 ? ('Sin respuesta · '+d.silentSeconds+' s') : (d.tps.toFixed(1)+' · '+d.msptMean.toFixed(1)+' ms')],
    ['RAM server / libre', d.ramMb+' MB / '+dev.availRamMb+' MB'],
    ['Chunks / Entidades', d.chunks+' / '+d.entities],
    ['Batería / Temp.', dev.batteryPct+' % · '+dev.batteryTempC.toFixed(1)+' °C'],
    ['Gasto 24/7', '~'+dev.monthlyEur+' €/mes ('+dev.wallWatts+' W)']
  ].map(([k,v])=>'<div class="stat"><div class="k">'+k+'</div><div class="v">'+esc(v)+'</div></div>').join('');
  const pb = document.getElementById('playersBox');
  if (!d.players || d.players.length===0) {
    pb.innerHTML = '<span class="sub">Ningún jugador conectado ahora mismo.</span>';
  } else {
    pb.innerHTML = d.players.map(p=>'<div class="player"><div class="pinfo"><img class="avatar" src="https://mc-heads.net/avatar/'+encodeURIComponent(p.name)+'/32" alt=""><div><div><b>'+esc(p.name)+'</b>'+(p.isOp?' <span class="pill" style="padding:2px 7px;color:var(--acc)">OP</span>':'')+'</div><div class="sub mono">'+(p.pingMs>=0?(p.pingMs+' ms · '):'')+esc(p.dimension||'overworld')+(p.since?(' · desde '+esc(p.since)):'')+'</div></div></div><div class="row"><button onclick="quick(\''+(p.isOp?'deop':'op')+'\',\''+escJs(p.name)+'\')">'+(p.isOp?'Quitar OP':'Hacer OP')+'</button><button onclick="quick(\'creative\',\''+escJs(p.name)+'\')">Creativo</button><button onclick="quick(\'survival\',\''+escJs(p.name)+'\')">Survival</button><button class="danger" onclick="quick(\'kick\',\''+escJs(p.name)+'\')">Expulsar</button><button class="danger" onclick="quick(\'ban_ip\',\''+escJs(p.name)+'\')">Ban IP</button></div></div>').join('');
  }
  const cb = document.getElementById('consoleBox');
  const nearBottom = (cb.scrollHeight - cb.scrollTop - cb.clientHeight) < 40;
  cb.innerHTML = (d.console||[]).map(c=>'<div class="cline"><span class="ctime">'+esc(c.time)+'</span><span>'+esc(c.text)+'</span></div>').join('');
  if (nearBottom) cb.scrollTop = cb.scrollHeight;
  const radarId = selectedId;
  const rData = await api('/api/radar?serverId='+encodeURIComponent(radarId));
  if (rData && rData.ok && radarId === selectedId) { lastRadar = rData; drawRadar(); }
  if (slowTick % 4 === 0) refreshSecondary();
  slowTick++;
}
document.getElementById('radarDim').onchange = () => drawRadar();
document.getElementById('histRange').onchange = () => refreshSecondary();
document.getElementById('histMetric').onchange = () => drawHistory();
document.getElementById('upDp').onchange = async e => {
  // Si a mitad se mira otro servidor, lo que falta sigue yendo al que se eligió.
  const files = [...e.target.files], id = selectedId, bad = []; e.target.value = '';
  let last = '';
  for (const [i, f] of files.entries()) {
    if (f.size > 256*1048576) { bad.push(f.name+' es demasiado grande (máx. 256 MB)'); continue; }
    toast('Subiendo '+f.name+(files.length > 1 ? ' ('+(i+1)+' de '+files.length+')' : '')+'…', true);
    const r = await upload('/api/files/upload-datapack?serverId='+encodeURIComponent(id)+'&filename='+encodeURIComponent(f.name), f);
    if (!r) return;
    if (r.ok) last = r.message; else bad.push(r.error || f.name);
  }
  if (bad.length) alert(bad.join('\n\n'));
  else toast(files.length > 1 ? files.length+' archivos añadidos'+(last.includes('Reinicia') ? '. Reinicia el servidor para que se note' : '') : last || 'Hecho');
};
document.getElementById('upWorld').onchange = async e => {
  const f = e.target.files[0]; if (!f) return; e.target.value = '';
  if (curStatus !== 'STOPPED' && curStatus !== 'ERROR') { toast('Detén el servidor antes de subir un mundo'); return; }
  toast('Subiendo mundo '+f.name+'…', true);
  const r = await upload('/api/files/upload-world?serverId='+encodeURIComponent(selectedId), f);
  if (r) toast(r.message || r.error || 'Hecho');
};
async function upload(url, file){
  let j;
  try {
    const r = await fetch(url, {method:'POST', body:file});
    if (r.status === 401) { showLogin(); return; }
    j = await r.json();
  } catch(_) { j = {ok:false, error:file.name+': se cortó la subida. Comprueba el Wi-Fi y el espacio libre del móvil.'}; }
  refreshSecondary();
  return j;
}
window.addEventListener('resize', () => { drawRadar(); drawHistory(); });
async function quick(action, target){
  const r = await api('/api/server/quick', {serverId:selectedId, action, target:target||''});
  if (r) { toast(r.message || (r.ok?'Hecho':r.error)); refresh(); }
}
document.getElementById('serverSelect').onchange = e => { selectedId = e.target.value; slowTick = 0; document.getElementById('filesBox').innerHTML = ''; refresh(); };
document.getElementById('btnStart').onclick = async ()=>{const r=await api('/api/server/start',{serverId:selectedId});if(r){toast(r.message||r.error||'Hecho');refresh();}};
document.getElementById('btnStop').onclick = async ()=>{const r=await api('/api/server/stop',{serverId:selectedId});if(r){toast(r.message||r.error||'Hecho');refresh();}};
document.getElementById('btnSave').onclick = async ()=>{const r=await api('/api/server/save',{serverId:selectedId});if(r){toast(r.message||r.error||'Hecho');refresh();}};
document.getElementById('btnBackup').onclick = async ()=>{toast('Creando copia…');const r=await api('/api/server/backup',{serverId:selectedId});if(r){toast(r.message||r.error||'Hecho');refresh();}};
document.getElementById('btnLogout').onclick = async ()=>{await api('/api/logout',{});showLogin();};
document.getElementById('loginForm').onsubmit = async e => {
  e.preventDefault();
  document.getElementById('loginErr').textContent='';
  const r = await fetch('/api/login',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({pin:document.getElementById('pinInput').value})});
  const j = await r.json();
  if (j.ok) { document.getElementById('pinInput').value=''; showApp(); }
  else document.getElementById('loginErr').textContent = j.error || 'Error';
};
document.getElementById('cmdForm').onsubmit = async e => {
  e.preventDefault();
  const inp = document.getElementById('cmdInput');
  const cmd = inp.value.trim();
  if (!cmd) return;
  inp.value='';
  const r = await api('/api/server/command', {serverId:selectedId, command:cmd});
  if (r) { toast(r.message || (r.ok?'Enviado':r.error)); refresh(); }
};
(async()=>{const r = await fetch('/api/overview'); if (r.status===200) showApp(); else showLogin();})();
</script>
</body>
</html>
""".trimIndent()
    }
}
