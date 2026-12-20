package dev.jowy05.jscraft.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.jowy05.jscraft.model.ActivityEvent
import dev.jowy05.jscraft.model.ConsoleLine
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.SuggestionResult
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class ServerManager(
    private val context: Context,
    private val repository: ServerRepository,
    private val prefs: AppPrefs
) {
    interface Listener {
        fun onServerStateChanged(serverId: String, state: ServerRuntimeState)
        fun onTelemetryUpdated(telemetry: DeviceTelemetry) {}
    }

    private class RunningInstance(
        val config: ServerConfig,
        val process: Process,
        val stdin: BufferedWriter,
        val startedAtMs: Long,
        var pid: Int = -1,
        var controlClient: ControlSocketClient? = null,
        var pollTask: ScheduledFuture<*>? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newCachedThreadPool()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val states = ConcurrentHashMap<String, ServerRuntimeState>()
    private val running = ConcurrentHashMap<String, RunningInstance>()
    private val dischargeSamplesMa = ArrayDeque<Int>()
    private var dischargeTrackStartMs = 0L
    private var dischargeTrackStartPct = -1
    private var lastMeasuredDischargeMa = 0

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val captchaRegex = Regex("""https://[^\s"']+captcha\?[^\s"']+""")
    private val tunnelHostRegex = Regex("""([a-z0-9][a-z0-9-]*\.tunnel\.[a-z0-9.-]+)""")
    private val joinedRegex = Regex("""(?:^([A-Za-z0-9_.]{1,32})\[[^\]]+\]\s+logged in|([A-Za-z0-9_.]{1,32})\s+joined the game)""")
    private val leftRegex = Regex("""(?:^([A-Za-z0-9_.]{1,32})\s+lost connection:|([A-Za-z0-9_.]{1,32})\s+left the game)""")
    private val listUuidPairRegex = Regex("""([A-Za-z0-9_.]{1,32})\s*\([0-9a-fA-F-]{32,36}\)""")
    private val relayMsRegex = Regex("""(\d+)\s*ms""")
    private val logPrefixRegex = Regex("""^\[\d{2}:\d{2}:\d{2}\]\s*\[[^\]]+\]:\s*""")

    fun addListener(l: Listener) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun getState(serverId: String): ServerRuntimeState {
        return states[serverId] ?: ServerRuntimeState(
            serverId = serverId,
            maxPlayers = repository.loadServer(serverId)?.maxPlayers ?: 8
        )
    }

    fun hasRunningServers(): Boolean = running.isNotEmpty()

    fun activeServerIds(): List<String> = running.keys().toList()

    fun binaryFile(): File = File(context.applicationInfo.nativeLibraryDir, "libsoulshale.so")

    fun computeAutoMemoryBudgetMb(): Int {
        val tel = readDeviceTelemetry()
        val reserve = if (tel.totalRamMb >= 5500) 1200 else 650
        val usable = (tel.availRamMb - reserve).coerceAtLeast(256)
        val count = (running.size + 1).coerceAtLeast(1)
        return ((usable * 0.65) / count).toInt().coerceIn(256, 3072)
    }

    fun startServer(serverId: String, safeMode: Boolean = false) {
        if (running.containsKey(serverId)) return
        val config = repository.loadServer(serverId) ?: return
        val bin = binaryFile()
        if (!bin.exists()) {
            updateState(serverId) {
                it.copy(
                    status = ServerStatus.ERROR,
                    lastError = "Binario Soulshale no encontrado en ${bin.absolutePath}"
                )
            }
            return
        }

        repository.saveServer(config)
        val dir = repository.serverDir(serverId)
        val socketSpec = "@jscraft-$serverId"

        val budgetMb = if (config.autoMemory) computeAutoMemoryBudgetMb() else config.manualMemoryMb
        val nowStr = nowTime()
        updateState(serverId) {
            ServerRuntimeState(
                serverId = serverId,
                status = ServerStatus.STARTING,
                startPercent = 5,
                startStep = "Iniciando Soulshale…",
                maxPlayers = config.maxPlayers,
                activityEvents = listOf(ActivityEvent(nowStr, "Iniciando servidor", "RAM máx. $budgetMb MiB", "start")),
                consoleLines = listOf(ConsoleLine(nowStr, "Lanzando Soulshale (${config.profile.key}, $budgetMb MiB)…"))
            )
        }
        prefs.lastActiveServerId = serverId

        // Ensure foreground service is running
        val svcIntent = Intent(context, ServerService::class.java).apply {
            action = ServerService.ACTION_START
            putExtra(ServerService.EXTRA_SERVER_NAME, config.name)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(svcIntent)
        } else {
            context.startService(svcIntent)
        }

        ioExec.execute {
            try {
                val args = mutableListOf(bin.absolutePath, "run", "--dir", dir.absolutePath)
                if (safeMode) args.add("--safeMode")

                val pb = ProcessBuilder(args)
                pb.directory(dir)
                pb.redirectErrorStream(true)
                val env = pb.environment()
                env["SOULSHALE_EULA"] = "true"
                env["SOULSHALE_COLOR"] = "never"
                env["SOULSHALE_ADMIN__CONTROL_SOCKET"] = socketSpec
                env["SOULSHALE_PERFORMANCE__BUDGET__MEMORY"] = budgetMb.toString()
                env["SOULSHALE_PERFORMANCE__BUDGET__CPU"] = "${config.computeThreads}.0"
                env["SOULSHALE_UPDATES__CHECK"] = "false"
                env["SOULSHALE_UPDATES__AUTO_UPDATE"] = "false"
                env["HOME"] = dir.absolutePath
                env["TMPDIR"] = context.cacheDir.absolutePath

                val proc = pb.start()
                val pid = extractPid(proc)
                val stdin = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
                val inst = RunningInstance(config, proc, stdin, System.currentTimeMillis(), pid)
                running[serverId] = inst

                // Start stdout/stderr reader
                Thread({
                    readProcessOutput(serverId, inst)
                }, "jscraft-out-$serverId").apply {
                    isDaemon = true
                    start()
                }

                // Schedule periodic state/control-socket polling
                inst.pollTask = scheduler.scheduleAtFixedRate(
                    { pollInstance(serverId, inst) },
                    1000,
                    2500,
                    TimeUnit.MILLISECONDS
                )
            } catch (e: Exception) {
                running.remove(serverId)
                updateState(serverId) {
                    it.copy(
                        status = ServerStatus.ERROR,
                        lastError = "Error al iniciar: ${e.message}"
                    )
                }
                stopServiceIfIdle()
            }
        }
    }

    private fun readProcessOutput(serverId: String, inst: RunningInstance) {
        try {
            val reader = BufferedReader(InputStreamReader(inst.process.inputStream, Charsets.UTF_8))
            while (true) {
                val raw = reader.readLine() ?: break
                handleLogLine(serverId, raw)
            }
        } catch (_: Exception) {
        } finally {
            val code = try {
                inst.process.waitFor()
            } catch (_: Exception) {
                -1
            }
            inst.pollTask?.cancel(false)
            inst.controlClient?.close()
            running.remove(serverId)
            val wasStopping = getState(serverId).status == ServerStatus.STOPPING
            val t = nowTime()
            updateState(serverId) { st ->
                val msg = if (wasStopping || code == 0) "Servidor detenido" else "Proceso cerrado (código $code)"
                st.copy(
                    status = if (wasStopping || code == 0) ServerStatus.STOPPED else ServerStatus.ERROR,
                    onlineCount = 0,
                    onlinePlayers = emptyList(),
                    serverRamMb = 0,
                    tunnelCaptchaUrl = null,
                    lastError = if (wasStopping || code == 0) null else msg,
                    activityEvents = (listOf(ActivityEvent(t, msg, kind = "stop")) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, msg)).takeLast(250)
                )
            }
            stopServiceIfIdle()
        }
    }

    private fun handleLogLine(serverId: String, raw: String) {
        val clean = raw.replace(logPrefixRegex, "").trim()
        if (clean.isEmpty()) return
        val t = nowTime()

        val captcha = captchaRegex.find(clean)?.value
        val tunnelMatch = tunnelHostRegex.find(clean)?.groupValues?.getOrNull(1)
        val joinedMatch = joinedRegex.find(clean)
        val joined = joinedMatch?.groupValues?.getOrNull(1)?.ifEmpty { null }
            ?: joinedMatch?.groupValues?.getOrNull(2)?.ifEmpty { null }
        val leftMatch = leftRegex.find(clean)
        val left = leftMatch?.groupValues?.getOrNull(1)?.ifEmpty { null }
            ?: leftMatch?.groupValues?.getOrNull(2)?.ifEmpty { null }
        val relayMs = if (clean.contains("relay", true) || clean.contains("tunnel", true)) {
            relayMsRegex.find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()
        } else null

        updateState(serverId) { st ->
            var next = st.copy(
                consoleLines = (st.consoleLines + ConsoleLine(t, clean)).takeLast(250)
            )
            if (captcha != null) {
                next = next.copy(tunnelCaptchaUrl = captcha)
            }
            if (tunnelMatch != null && tunnelMatch != st.tunnelAddress) {
                next = next.copy(
                    tunnelAddress = tunnelMatch,
                    tunnelCaptchaUrl = null,
                    activityEvents = (listOf(
                        ActivityEvent(t, "Túnel conectado", tunnelMatch, "tunnel", tunnelMatch)
                    ) + next.activityEvents).take(60)
                )
            }
            if (relayMs != null) {
                next = next.copy(tunnelRelayMs = relayMs)
            }
            if (joined != null && next.onlinePlayers.none { it.equals(joined, true) }) {
                val players = (next.onlinePlayers + joined).distinct()
                val since = next.onlineSinceMap + (joined to t)
                next = next.copy(
                    onlinePlayers = players,
                    onlineCount = players.size,
                    onlineSinceMap = since,
                    activityEvents = (listOf(
                        ActivityEvent(t, "$joined se ha conectado", kind = "join")
                    ) + next.activityEvents).take(60)
                )
            }
            if (left != null && next.onlinePlayers.any { it.equals(left, true) }) {
                val players = next.onlinePlayers.filterNot { it.equals(left, true) }
                val since = next.onlineSinceMap - left
                next = next.copy(
                    onlinePlayers = players,
                    onlineCount = players.size,
                    onlineSinceMap = since,
                    activityEvents = (listOf(
                        ActivityEvent(t, "$left ha salido", kind = "leave")
                    ) + next.activityEvents).take(60)
                )
            }
            if (clean.contains("Done (", ignoreCase = true) || clean.contains("For help, type")) {
                next = next.copy(
                    status = ServerStatus.ONLINE,
                    startPercent = 100,
                    startStep = "En línea",
                    activityEvents = (listOf(
                        ActivityEvent(t, "Servidor iniciado", kind = "start")
                    ) + next.activityEvents).take(60)
                )
                // If tunnel enabled in offline mode and user confirmed, send confirm automatically
                val cfg = running[serverId]?.config
                if (cfg != null && cfg.tunnelEnabled && !cfg.onlineMode && cfg.tunnelConfirmOffline) {
                    ioExec.execute {
                        runCommand(serverId, "soulshale tunnel on confirm") {}
                    }
                }
            } else if (next.status == ServerStatus.STARTING) {
                val noNet = clean.contains("failed to lookup address information", true) ||
                    clean.contains("Downloading the Minecraft server jar failed", true)
                val pct = when {
                    noNet -> 18
                    clean.contains("Unpacking the Vanilla data", true) || clean.contains("Downloading", true) -> 25
                    clean.contains("Vanilla data ready", true) -> 45
                    clean.contains("Preparing level", true) -> 60
                    clean.contains("Loaded world", true) -> 82
                    else -> (next.startPercent + 4).coerceAtMost(92)
                }
                val step = if (noNet) {
                    "Sin internet: conecta el Wi-Fi para descargar Vanilla 26.4.1 (1.ª vez)"
                } else {
                    clean.take(64)
                }
                next = next.copy(startPercent = pct, startStep = step)
            }
            if (clean.contains("Saved the game", true)) {
                next = next.copy(
                    activityEvents = (listOf(
                        ActivityEvent(t, "Mundo guardado", kind = "save")
                    ) + next.activityEvents).take(60)
                )
            }
            if (clean.contains("Backup", true) && (clean.contains("complete", true) || clean.contains("saved", true))) {
                next = next.copy(
                    activityEvents = (listOf(
                        ActivityEvent(t, "Copia completada", clean.take(48), "backup")
                    ) + next.activityEvents).take(60)
                )
            }
            next
        }
    }

    private fun pollInstance(serverId: String, inst: RunningInstance) {
        val socketSpec = "@jscraft-$serverId"
        if (inst.controlClient == null || inst.controlClient?.isConnected() != true) {
            val client = ControlSocketClient(
                socketSpec = socketSpec,
                onEvent = { ev -> handleSocketEvent(serverId, ev) },
                onDisconnect = {}
            )
            if (client.connect()) {
                inst.controlClient = client
            }
        }

        val rssMb = readProcessRssMb(inst.pid)
        val tel = readDeviceTelemetry()
        val uptimeMin = ((System.currentTimeMillis() - inst.startedAtMs) / 60_000L).toInt()
        val resp = inst.controlClient?.request("state", timeoutMs = 2000)

        if (resp != null && resp.optBoolean("ok", false)) {
            val stateStr = resp.optString("state", "awake")
            val status = when (stateStr) {
                "starting" -> ServerStatus.STARTING
                "awake" -> ServerStatus.ONLINE
                "asleep" -> ServerStatus.SLEEPING
                "stopping" -> ServerStatus.STOPPING
                else -> getState(serverId).status
            }
            val rawTps = resp.optDouble("tps", 20.0)
            val mspt = resp.optDouble("mspt_ms", 0.0)
            val tps = (if (rawTps <= 0.0 && mspt <= 0.0 && status == ServerStatus.ONLINE) 20.0 else rawTps).coerceIn(0.0, 20.0)
            val p95 = resp.optDouble("tick_p95_ms", mspt)
            val chunks = resp.optInt("chunks", 0)
            val entities = resp.optInt("entities", 0)
            val players = resp.optInt("players", getState(serverId).onlineCount)
            val maxPlayers = resp.optInt("max_players", inst.config.maxPlayers)

            val prevPlayers = getState(serverId).onlinePlayers
            val syncedPlayers: List<String> = if (players == 0) {
                emptyList()
            } else if (players != prevPlayers.size) {
                fetchOnlinePlayerNames(inst) ?: prevPlayers
            } else {
                prevPlayers
            }

            updateState(serverId) { st ->
                val hist = (st.tpsHistory + tps.toFloat()).takeLast(40)
                val nowStr = nowTime()
                val updatedSince = LinkedHashMap<String, String>()
                for (p in syncedPlayers) {
                    updatedSince[p] = st.onlineSinceMap[p] ?: nowStr
                }
                st.copy(
                    status = status,
                    tps = tps,
                    msptMean = mspt,
                    msptP95 = p95,
                    chunks = chunks,
                    entities = entities,
                    onlineCount = players,
                    onlinePlayers = syncedPlayers,
                    onlineSinceMap = updatedSince,
                    maxPlayers = maxPlayers,
                    serverRamMb = if (rssMb > 0) rssMb else st.serverRamMb,
                    tpsHistory = hist,
                    uptimeMinutes = uptimeMin
                )
            }
            ServerService.updateNotification(
                context,
                inst.config.name,
                String.format(Locale.US, "%.1f TPS · %d/%d jugadores · %d MB", tps, players, maxPlayers, rssMb)
            )
        } else if (rssMb > 0) {
            updateState(serverId) { st ->
                st.copy(serverRamMb = rssMb, uptimeMinutes = uptimeMin)
            }
        }

        mainHandler.post {
            for (l in listeners) l.onTelemetryUpdated(tel)
        }
    }

    private fun handleSocketEvent(serverId: String, ev: JSONObject) {
        when (ev.optString("event")) {
            "players" -> {
                val count = ev.optInt("count", 0)
                updateState(serverId) { it.copy(onlineCount = count) }
            }
            "sleep" -> updateState(serverId) { it.copy(status = ServerStatus.SLEEPING) }
            "wake" -> updateState(serverId) { it.copy(status = ServerStatus.ONLINE) }
            "stopping" -> updateState(serverId) { it.copy(status = ServerStatus.STOPPING) }
        }
    }

    fun stopServer(serverId: String, onDone: (() -> Unit)? = null) {
        val inst = running[serverId]
        if (inst == null) {
            onDone?.let { mainHandler.post(it) }
            return
        }
        updateState(serverId) { it.copy(status = ServerStatus.STOPPING) }
        ioExec.execute {
            try {
                val stoppedViaSock = inst.controlClient?.request("stop", timeoutMs = 3000)?.optBoolean("ok") == true
                if (!stoppedViaSock) {
                    try {
                        inst.stdin.write("stop\n")
                        inst.stdin.flush()
                    } catch (_: Exception) {
                    }
                }
                val exited = inst.process.waitFor(15, TimeUnit.SECONDS)
                if (!exited) {
                    inst.process.destroy()
                    if (!inst.process.waitFor(4, TimeUnit.SECONDS)) {
                        inst.process.destroyForcibly()
                    }
                }
            } catch (_: Exception) {
                try {
                    inst.process.destroyForcibly()
                } catch (_: Exception) {
                }
            } finally {
                onDone?.let { mainHandler.post(it) }
            }
        }
    }

    fun runCommand(serverId: String, line: String, callback: (List<String>) -> Unit) {
        val clean = line.trim().removePrefix("/")
        if (clean.isEmpty()) return
        val inst = running[serverId] ?: return
        val t = nowTime()
        updateState(serverId) { st ->
            st.copy(consoleLines = (st.consoleLines + ConsoleLine(t, "> $clean")).takeLast(250))
        }
        ioExec.execute {
            val resp = inst.controlClient?.request(
                "run",
                mapOf("line" to clean, "source" to "admin"),
                timeoutMs = 5000
            )
            val feedback = mutableListOf<String>()
            if (resp != null && resp.optBoolean("ok", false)) {
                val arr = resp.optJSONArray("feedback")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        feedback.add(arr.optString(i))
                    }
                }
            } else if (resp != null && resp.has("error")) {
                feedback.add("Error: ${resp.optString("error")}")
            } else {
                try {
                    inst.stdin.write("$clean\n")
                    inst.stdin.flush()
                } catch (_: Exception) {
                }
            }
            if (feedback.isNotEmpty()) {
                val ft = nowTime()
                updateState(serverId) { st ->
                    val newLines = feedback.map { ConsoleLine(ft, it) }
                    st.copy(consoleLines = (st.consoleLines + newLines).takeLast(250))
                }
            }
            mainHandler.post { callback(feedback) }
        }
    }

    fun suggestCommand(serverId: String, line: String, callback: (SuggestionResult) -> Unit) {
        val clean = line.removePrefix("/")
        val inst = running[serverId]
        if (inst == null) {
            callback(SuggestionResult(0, emptyList()))
            return
        }
        ioExec.execute {
            val resp = inst.controlClient?.request(
                "suggest",
                mapOf("line" to clean, "source" to "admin"),
                timeoutMs = 1500
            )
            val result = if (resp != null && resp.optBoolean("ok", false)) {
                val start = resp.optInt("start", 0)
                val arr = resp.optJSONArray("suggestions")
                val list = mutableListOf<String>()
                if (arr != null) {
                    for (i in 0 until minOf(arr.length(), 10)) {
                        list.add(arr.optString(i))
                    }
                }
                SuggestionResult(start, list)
            } else {
                SuggestionResult(0, emptyList())
            }
            mainHandler.post { callback(result) }
        }
    }

    fun saveWorld(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId] ?: return callback(false, "Servidor detenido")
        ioExec.execute {
            val resp = inst.controlClient?.request("save", timeoutMs = 10000)
            val ok = resp?.optBoolean("ok", false) == true
            val msg = if (ok) "Mundo guardado" else (resp?.optString("error") ?: "No se pudo guardar")
            if (ok) {
                val t = nowTime()
                updateState(serverId) { st ->
                    st.copy(activityEvents = (listOf(ActivityEvent(t, "Mundo guardado", kind = "save")) + st.activityEvents).take(60))
                }
            }
            mainHandler.post { callback(ok, msg) }
        }
    }

    fun createBackup(serverId: String, name: String? = null, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId] ?: return callback(false, "Inicia el servidor para crear copia")
        ioExec.execute {
            val extras = if (!name.isNullOrBlank()) mapOf("name" to name.trim()) else emptyMap()
            val resp = inst.controlClient?.request("backup", extras, timeoutMs = 60000)
            val ok = resp?.optBoolean("ok", false) == true
            val path = resp?.optString("path", "") ?: ""
            val msg = if (ok) "Copia completada" else (resp?.optString("error") ?: "Error al crear copia")
            if (ok) {
                val t = nowTime()
                val fileName = File(path).name
                updateState(serverId) { st ->
                    st.copy(activityEvents = (listOf(ActivityEvent(t, "Copia completada", fileName, "backup")) + st.activityEvents).take(60))
                }
            }
            mainHandler.post { callback(ok, msg) }
        }
    }

    fun exportWorldZip(serverId: String, destFile: File, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        ioExec.execute {
            if (inst != null) {
                val resp = inst.controlClient?.request(
                    "export",
                    mapOf("path" to destFile.absolutePath),
                    timeoutMs = 120000
                )
                val ok = resp?.optBoolean("ok", false) == true
                val msg = if (ok) "Exportado en ${destFile.name}" else (resp?.optString("error") ?: "Error al exportar")
                mainHandler.post { callback(ok, msg) }
            } else {
                val dir = repository.serverDir(serverId)
                val ok = runCliOneShot(dir, listOf("export", destFile.absolutePath, "--to", "anvil"))
                mainHandler.post {
                    callback(ok, if (ok) "Exportado en ${destFile.name}" else "Error al exportar mundo")
                }
            }
        }
    }

    fun restoreBackupOffline(serverId: String, backupName: String, callback: (Boolean, String) -> Unit) {
        if (running.containsKey(serverId)) {
            callback(false, "Detén el servidor antes de restaurar")
            return
        }
        ioExec.execute {
            val dir = repository.serverDir(serverId)
            val ok = runCliOneShot(dir, listOf("backup", "restore", backupName))
            mainHandler.post {
                callback(ok, if (ok) "Copia restaurada" else "Error al restaurar copia")
            }
        }
    }

    fun queryPlayersAndLists(serverId: String, callback: (List<PlayerRecord>) -> Unit) {
        val inst = running[serverId]
        val state = getState(serverId)
        if (inst == null) {
            callback(repository.loadOfflineLists(serverId))
            return
        }
        ioExec.execute {
            val liveNames = fetchOnlinePlayerNames(inst) ?: state.onlinePlayers
            if (liveNames != state.onlinePlayers) {
                val nowStr = nowTime()
                updateState(serverId) { st ->
                    val since = LinkedHashMap<String, String>()
                    for (p in liveNames) since[p] = st.onlineSinceMap[p] ?: nowStr
                    st.copy(onlinePlayers = liveNames, onlineCount = liveNames.size, onlineSinceMap = since)
                }
            }
            val latestState = getState(serverId)
            val map = LinkedHashMap<String, PlayerRecord>()
            for (p in liveNames) {
                map[p.lowercase(Locale.ROOT)] = PlayerRecord(
                    name = p,
                    isOnline = true,
                    onlineSince = latestState.onlineSinceMap[p]
                )
            }
            fun merge(name: String, transform: (PlayerRecord) -> PlayerRecord) {
                val key = name.lowercase(Locale.ROOT)
                val cur = map[key] ?: PlayerRecord(name = name)
                map[key] = transform(cur)
            }

            inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val n = o.optString("name")
                    if (n.isNotEmpty()) merge(n) { it.copy(isOp = true, opLevel = o.optInt("level", 4)) }
                }
            }
            inst.controlClient?.request("query", mapOf("what" to "whitelist"))?.optJSONObject("data")?.optJSONArray("names")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val n = arr.optString(i)
                    if (n.isNotEmpty()) merge(n) { it.copy(isWhitelisted = true) }
                }
            }
            inst.controlClient?.request("query", mapOf("what" to "bans"))?.optJSONArray("data")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val n = arr.optString(i)
                    if (n.isNotEmpty()) merge(n) { it.copy(isBanned = true) }
                }
            }

            val list = map.values.sortedWith(
                compareByDescending<PlayerRecord> { it.isOnline }.thenBy { it.name.lowercase(Locale.ROOT) }
            )
            mainHandler.post { callback(list) }
        }
    }

    fun queryGamerules(serverId: String, callback: (Map<String, String>) -> Unit) {
        val inst = running[serverId] ?: return callback(emptyMap())
        ioExec.execute {
            val out = LinkedHashMap<String, String>()
            val data = inst.controlClient?.request("query", mapOf("what" to "gamerules"))?.optJSONObject("data")
            if (data != null) {
                val keys = data.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = data.opt(k)?.toString() ?: ""
                }
            }
            mainHandler.post { callback(out) }
        }
    }

    private fun fetchOnlinePlayerNames(inst: RunningInstance): List<String>? {
        val resp = inst.controlClient?.request(
            "run",
            mapOf("line" to "list uuids", "source" to "admin"),
            timeoutMs = 2000
        ) ?: return null
        if (!resp.optBoolean("ok", false)) return null
        val arr = resp.optJSONArray("feedback") ?: return null
        val joined = StringBuilder()
        for (i in 0 until arr.length()) {
            if (i > 0) joined.append(" ")
            joined.append(arr.optString(i))
        }
        val text = joined.toString()
        val afterColon = text.substringAfter(":", "").trim()
        if (afterColon.isEmpty()) return emptyList()
        val withUuids = listUuidPairRegex.findAll(afterColon).map { it.groupValues[1] }.toList()
        if (withUuids.isNotEmpty()) return withUuids.distinct()
        return afterColon.split(",")
            .map { it.trim().substringBefore(" ") }
            .filter { it.matches(Regex("^[A-Za-z0-9_.]{1,32}$")) }
            .distinct()
    }

    private fun runCliOneShot(dir: File, subArgs: List<String>): Boolean {
        val bin = binaryFile()
        if (!bin.exists()) return false
        return try {
            val args = mutableListOf(bin.absolutePath) + subArgs + listOf("--dir", dir.absolutePath)
            val pb = ProcessBuilder(args)
            pb.directory(dir)
            pb.environment()["SOULSHALE_EULA"] = "true"
            val proc = pb.start()
            proc.waitFor(120, TimeUnit.SECONDS) && proc.exitValue() == 0
        } catch (_: Exception) {
            false
        }
    }

    fun readDeviceTelemetry(): DeviceTelemetry {
        var totalKb = 0L
        var availKb = 0L
        try {
            File("/proc/meminfo").forEachLine { line ->
                when {
                    line.startsWith("MemTotal:") -> totalKb = parseKb(line)
                    line.startsWith("MemAvailable:") -> availKb = parseKb(line)
                }
            }
        } catch (_: Exception) {
        }

        val battIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else 0
        val tempTenths = battIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = tempTenths / 10f
        val plugged = (battIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val bStatus = battIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = plugged || bStatus == BatteryManager.BATTERY_STATUS_CHARGING || bStatus == BatteryManager.BATTERY_STATUS_FULL

        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val rawCharge = try { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0 } catch (_: Exception) { 0 }
        val chargeMah = when {
            rawCharge > 50_000 -> rawCharge / 1000
            rawCharge in 100..50_000 -> rawCharge
            else -> pct * 40 // ~4000 mAh fallback (Redmi Note 8T)
        }

        val rawNow = try { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE } catch (_: Exception) { Int.MIN_VALUE }
        val rawAvg = try { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE) ?: Int.MIN_VALUE } catch (_: Exception) { Int.MIN_VALUE }
        fun toMa(v: Int): Int {
            if (v == Int.MIN_VALUE || v == 0) return 0
            val a = kotlin.math.abs(v)
            return if (a > 10_000) a / 1000 else a
        }
        val currentMa = toMa(rawNow).let { if (it > 0) it else toMa(rawAvg) }

        var remainingMin = -1
        var measuredLive = false
        synchronized(dischargeSamplesMa) {
            if (!plugged) {
                if (dischargeTrackStartPct < 0 || pct > dischargeTrackStartPct) {
                    dischargeTrackStartPct = pct
                    dischargeTrackStartMs = System.currentTimeMillis()
                }
                if (currentMa in 25..6000) {
                    dischargeSamplesMa.addLast(currentMa)
                    while (dischargeSamplesMa.size > 16) dischargeSamplesMa.removeFirst()
                    lastMeasuredDischargeMa = dischargeSamplesMa.average().toInt().coerceAtLeast(25)
                }
                val avgMa = if (dischargeSamplesMa.isNotEmpty()) {
                    dischargeSamplesMa.average().toInt().coerceAtLeast(25)
                } else 0

                if (avgMa > 0 && chargeMah > 0) {
                    remainingMin = (chargeMah * 60) / avgMa
                    measuredLive = true
                } else {
                    val elapsedMin = (System.currentTimeMillis() - dischargeTrackStartMs) / 60_000.0
                    val dropped = dischargeTrackStartPct - pct
                    if (dropped >= 2 && elapsedMin >= 3.0) {
                        val ratePerMin = dropped / elapsedMin
                        remainingMin = (pct / ratePerMin).toInt().coerceAtLeast(1)
                        measuredLive = true
                    } else if (chargeMah > 0) {
                        val estMa = if (running.isNotEmpty()) 420 else 180
                        remainingMin = (chargeMah * 60) / estMa
                    }
                }
            } else {
                dischargeTrackStartPct = -1
                val refMa = when {
                    lastMeasuredDischargeMa >= 40 -> {
                        measuredLive = true
                        lastMeasuredDischargeMa
                    }
                    running.isNotEmpty() -> 420
                    else -> 180
                }
                if (chargeMah > 0) {
                    remainingMin = (chargeMah * 60) / refMa
                }
            }
        }

        return DeviceTelemetry(
            availRamMb = (availKb / 1024L).toInt(),
            totalRamMb = (totalKb / 1024L).toInt(),
            batteryPct = pct,
            batteryTempC = tempC,
            batteryPlugged = plugged,
            batteryCharging = charging,
            batteryCurrentMa = currentMa,
            batteryChargeMah = chargeMah,
            batteryRemainingMin = remainingMin,
            batteryMeasuredLive = measuredLive,
            localIp = findLocalIp()
        )
    }

    private fun findLocalIp(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "127.0.0.1"
                    }
                }
            }
            "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }

    private fun readProcessRssMb(pid: Int): Int {
        if (pid <= 0) return 0
        return try {
            var rssKb = 0L
            File("/proc/$pid/status").forEachLine { line ->
                if (line.startsWith("VmRSS:")) rssKb = parseKb(line)
            }
            (rssKb / 1024L).toInt()
        } catch (_: Exception) {
            0
        }
    }

    private fun parseKb(line: String): Long {
        val parts = line.trim().split(Regex("\\s+"))
        return parts.getOrNull(1)?.toLongOrNull() ?: 0L
    }

    private fun extractPid(proc: Process): Int {
        return try {
            val field = proc.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            field.getInt(proc)
        } catch (_: Exception) {
            -1
        }
    }

    private fun stopServiceIfIdle() {
        if (running.isEmpty()) {
            try {
                context.stopService(Intent(context, ServerService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private fun updateState(serverId: String, updater: (ServerRuntimeState) -> ServerRuntimeState) {
        val current = getState(serverId)
        val updated = updater(current)
        states[serverId] = updated
        mainHandler.post {
            for (l in listeners) {
                l.onServerStateChanged(serverId, updated)
            }
        }
    }

    private fun nowTime(): String = timeFmt.format(Date())
}
