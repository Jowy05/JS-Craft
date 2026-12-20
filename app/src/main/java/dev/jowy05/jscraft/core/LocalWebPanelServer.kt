package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.ServerStatus
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ultra-lightweight local Wi-Fi web panel (pure java.net.ServerSocket, zero external libraries).
 * Protected by a configurable PIN with constant-time comparison and brute-force backoff.
 */
class LocalWebPanelServer(
    private val repository: ServerRepository,
    private val serverManager: ServerManager,
    private val prefs: AppPrefs
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var boundPort: Int = 0
    @Volatile
    var lastError: String? = null
        private set

    private val workerPool = Executors.newFixedThreadPool(4)
    private val sessions = ConcurrentHashMap<String, Long>()
    private val failTracker = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val random = SecureRandom()

    fun isRunning(): Boolean = running.get()

    fun currentPort(): Int = if (running.get()) boundPort else prefs.webPanelPort

    fun start(port: Int = prefs.webPanelPort): Boolean {
        if (running.get() && boundPort == port) return true
        stop()
        return try {
            val ss = ServerSocket(port, 16, InetAddress.getByName("0.0.0.0"))
            ss.reuseAddress = true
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
        while (running.get()) {
            val client = try {
                ss.accept()
            } catch (_: Exception) {
                if (!running.get()) break
                continue
            }
            workerPool.execute { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 5000
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()

                val headerBlock = readHeaders(input) ?: return
                val lines = headerBlock.split("\r\n")
                if (lines.isEmpty()) return
                val reqParts = lines[0].split(" ")
                if (reqParts.size < 2) return
                val method = reqParts[0].uppercase(Locale.ROOT)
                val fullPath = reqParts[1]
                val path = fullPath.substringBefore("?")
                val query = parseQuery(fullPath.substringAfter("?", ""))

                val headers = HashMap<String, String>()
                for (i in 1 until lines.size) {
                    val idx = lines[i].indexOf(':')
                    if (idx > 0) {
                        headers[lines[i].substring(0, idx).trim().lowercase(Locale.ROOT)] =
                            lines[i].substring(idx + 1).trim()
                    }
                }

                val contentLen = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
                val bodyBytes = if (contentLen > 0) readExact(input, contentLen) else ByteArray(0)
                val bodyText = String(bodyBytes, Charsets.UTF_8)
                val clientIp = s.inetAddress?.hostAddress ?: "unknown"

                when {
                    method == "GET" && (path == "/" || path == "/index.html") -> {
                        writeResponse(out, 200, "text/html; charset=utf-8", PANEL_HTML.toByteArray(Charsets.UTF_8))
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
            }
        }
    }

    private fun handleLogin(out: OutputStream, bodyText: String, clientIp: String) {
        val now = System.currentTimeMillis()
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
            val count = if (fail != null && (now - fail.second) < 120_000L) fail.first + 1 else 1
            failTracker[clientIp] = count to now
            writeJson(out, 403, JSONObject().put("ok", false).put("error", "PIN incorrecto"))
            return
        }
        failTracker.remove(clientIp)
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
            method == "POST" && path == "/api/server/start" -> {
                val id = parseJsonField(bodyText, "serverId")
                if (id.isEmpty() || repository.loadServer(id) == null) {
                    writeJson(out, 404, JSONObject().put("ok", false).put("error", "Servidor no encontrado"))
                } else {
                    serverManager.startServer(id)
                    writeJson(out, 200, JSONObject().put("ok", true).put("message", "Iniciando servidor…"))
                }
            }
            method == "POST" && path == "/api/server/stop" -> {
                val id = parseJsonField(bodyText, "serverId")
                if (id.isEmpty()) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta serverId"))
                } else {
                    serverManager.stopServer(id)
                    writeJson(out, 200, JSONObject().put("ok", true).put("message", "Guardando y deteniendo…"))
                }
            }
            method == "POST" && path == "/api/server/save" -> {
                val id = parseJsonField(bodyText, "serverId")
                val latch = CountDownLatch(1)
                var resOk = false
                var resMsg = "Timeout"
                serverManager.saveWorld(id) { ok, msg ->
                    resOk = ok; resMsg = msg; latch.countDown()
                }
                latch.await(12, TimeUnit.SECONDS)
                writeJson(out, 200, JSONObject().put("ok", resOk).put("message", resMsg))
            }
            method == "POST" && path == "/api/server/backup" -> {
                val id = parseJsonField(bodyText, "serverId")
                val latch = CountDownLatch(1)
                var resOk = false
                var resMsg = "Timeout"
                serverManager.createBackup(id) { ok, msg ->
                    resOk = ok; resMsg = msg; latch.countDown()
                }
                latch.await(30, TimeUnit.SECONDS)
                writeJson(out, 200, JSONObject().put("ok", resOk).put("message", resMsg))
            }
            method == "POST" && path == "/api/server/command" -> {
                val json = try { JSONObject(bodyText) } catch (_: Exception) { JSONObject() }
                val id = json.optString("serverId", "")
                val cmd = json.optString("command", "").trim()
                if (id.isEmpty() || cmd.isEmpty()) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta serverId o comando"))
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
                val id = json.optString("serverId", "")
                val action = json.optString("action", "")
                val target = json.optString("target", "").trim()
                if (id.isEmpty()) {
                    writeJson(out, 400, JSONObject().put("ok", false).put("error", "Falta serverId"))
                    return
                }
                when (action) {
                    "panic_on" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.activatePanicMode(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(30, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "panic_off" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.deactivatePanicMode(id, disableWhitelist = false) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(10, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "clean_items" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.cleanGroundItemsWithCountdown(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(5, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "clean_mobs" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.cleanHostileMobs(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(10, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
                    "heal_all" -> {
                        val latch = CountDownLatch(1)
                        var ok = false; var msg = "Timeout"
                        serverManager.healAllPlayers(id) { o, m -> ok = o; msg = m; latch.countDown() }
                        latch.await(5, TimeUnit.SECONDS)
                        writeJson(out, 200, JSONObject().put("ok", ok).put("message", msg))
                        return
                    }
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
        latch.await(6, TimeUnit.SECONDS)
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
                    .put("chunks", st.chunks)
                    .put("entities", st.entities)
                    .put("ramMb", st.serverRamMb)
                    .put("uptimeMinutes", st.uptimeMinutes)
                    .put("thermalThrottled", st.thermalThrottled)
                    .put("panicModeActive", st.panicModeActive)
                    .put("address", st.tunnelAddress.ifEmpty { "${tel.localIp}:${cfg?.javaPort ?: 25565}" })
                    .put("players", playersArr)
                    .put("console", consoleArr)
                    .put("events", eventsArr)
            )
        }
        return root
    }

    private fun buildRadarJson(requestedServerId: String): JSONObject {
        val servers = repository.listServers()
        val activeId = when {
            requestedServerId.isNotEmpty() && servers.any { it.id == requestedServerId } -> requestedServerId
            serverManager.activeServerIds().isNotEmpty() -> serverManager.activeServerIds().first()
            servers.isNotEmpty() -> servers.first().id
            else -> ""
        }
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
        return JSONObject()
            .put("ok", true)
            .put("serverId", activeId)
            .put("status", st?.status?.name ?: ServerStatus.STOPPED.name)
            .put("spawn", JSONObject().put("x", 0).put("z", 0))
            .put("players", arr)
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

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isEmpty()) return emptyMap()
        val map = HashMap<String, String>()
        for (part in qs.split("&")) {
            val idx = part.indexOf('=')
            if (idx > 0) {
                map[part.substring(0, idx)] = java.net.URLDecoder.decode(part.substring(idx + 1), "UTF-8")
            }
        }
        return map
    }

    private fun readHeaders(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (buf.size() < 16_384) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        return String(buf.toByteArray(), Charsets.ISO_8859_1)
    }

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
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(statusText).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Connection: close\r\n")
        for (h in extraHeaders) sb.append(h).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    companion object {
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val SESSION_TTL_MS = 12 * 60 * 60 * 1000L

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
          <button onclick="quick('lag15')">Analizar lag 15 s</button>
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
let lastRadar = {players:[], spawn:{x:0,z:0}};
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
  const pts = filteredRadarPlayers();
  let maxDist = 120;
  for (const p of pts) maxDist = Math.max(maxDist, Math.abs(p.x), Math.abs(p.z));
  return Math.max(120, Math.ceil(maxDist * 1.35));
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
}
function toast(m){const t=document.getElementById('toast');t.textContent=m;t.style.display='block';clearTimeout(t._h);t._h=setTimeout(()=>t.style.display='none',3200);}
async function api(path, body){
  const opts = body ? {method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)} : {};
  const r = await fetch(path, opts);
  if (r.status === 401) { showLogin(); return null; }
  return await r.json();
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
function esc(s){return String(s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));}
async function togglePanic(){
  const act = panicActive ? 'panic_off' : 'panic_on';
  toast(panicActive ? 'Desactivando modo pánico…' : 'Activando modo pánico y copia…');
  await quick(act);
}
async function refresh(){
  const q = selectedId ? ('?serverId='+encodeURIComponent(selectedId)) : '';
  const data = await api('/api/overview'+q);
  if (!data || !data.ok) return;
  selectedId = data.selectedServerId || '';
  const sel = document.getElementById('serverSelect');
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
    ['TPS / MSPT', d.status==='ONLINE' ? (d.tps.toFixed(1)+' · '+d.msptMean.toFixed(1)+' ms') : '—'],
    ['RAM server / libre', d.ramMb+' MB / '+dev.availRamMb+' MB'],
    ['Chunks / Entidades', d.chunks+' / '+d.entities],
    ['Batería / Temp.', dev.batteryPct+' % · '+dev.batteryTempC.toFixed(1)+' °C'],
    ['Gasto 24/7', '~'+dev.monthlyEur+' €/mes ('+dev.wallWatts+' W)']
  ].map(([k,v])=>'<div class="stat"><div class="k">'+k+'</div><div class="v">'+esc(v)+'</div></div>').join('');
  const pb = document.getElementById('playersBox');
  if (!d.players || d.players.length===0) {
    pb.innerHTML = '<span class="sub">Ningún jugador conectado ahora mismo.</span>';
  } else {
    pb.innerHTML = d.players.map(p=>'<div class="player"><div class="pinfo"><img class="avatar" src="https://mc-heads.net/avatar/'+encodeURIComponent(p.name)+'/32" alt=""><div><div><b>'+esc(p.name)+'</b>'+(p.isOp?' <span class="pill" style="padding:2px 7px;color:var(--acc)">OP</span>':'')+'</div><div class="sub mono">'+(p.pingMs>=0?(p.pingMs+' ms · '):'')+(p.dimension||'overworld')+(p.since?(' · desde '+p.since):'')+'</div></div></div><div class="row"><button onclick="quick(\''+(p.isOp?'deop':'op')+'\',\''+esc(p.name)+'\')">'+(p.isOp?'Quitar OP':'Hacer OP')+'</button><button onclick="quick(\'creative\',\''+esc(p.name)+'\')">Creativo</button><button onclick="quick(\'survival\',\''+esc(p.name)+'\')">Survival</button><button class="danger" onclick="quick(\'kick\',\''+esc(p.name)+'\')">Expulsar</button></div></div>').join('');
  }
  const cb = document.getElementById('consoleBox');
  const nearBottom = (cb.scrollHeight - cb.scrollTop - cb.clientHeight) < 40;
  cb.innerHTML = (d.console||[]).map(c=>'<div class="cline"><span class="ctime">'+esc(c.time)+'</span><span>'+esc(c.text)+'</span></div>').join('');
  if (nearBottom) cb.scrollTop = cb.scrollHeight;
  const rData = await api('/api/radar?serverId='+encodeURIComponent(selectedId));
  if (rData && rData.ok) { lastRadar = rData; drawRadar(); }
}
document.getElementById('radarDim').onchange = () => drawRadar();
window.addEventListener('resize', drawRadar);
async function quick(action, target){
  const r = await api('/api/server/quick', {serverId:selectedId, action, target:target||''});
  if (r) { toast(r.message || (r.ok?'Hecho':r.error)); refresh(); }
}
document.getElementById('serverSelect').onchange = e => { selectedId = e.target.value; refresh(); };
document.getElementById('btnStart').onclick = async ()=>{const r=await api('/api/server/start',{serverId:selectedId});if(r){toast(r.message);refresh();}};
document.getElementById('btnStop').onclick = async ()=>{const r=await api('/api/server/stop',{serverId:selectedId});if(r){toast(r.message);refresh();}};
document.getElementById('btnSave').onclick = async ()=>{const r=await api('/api/server/save',{serverId:selectedId});if(r){toast(r.message);refresh();}};
document.getElementById('btnBackup').onclick = async ()=>{toast('Creando copia…');const r=await api('/api/server/backup',{serverId:selectedId});if(r){toast(r.message);refresh();}};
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
