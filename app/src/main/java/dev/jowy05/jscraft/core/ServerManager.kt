package dev.jowy05.jscraft.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import dev.jowy05.jscraft.model.ActivityEvent
import dev.jowy05.jscraft.model.BossBarState
import dev.jowy05.jscraft.model.ConsoleLine
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.HealthCheckItem
import dev.jowy05.jscraft.model.HealthStatus
import dev.jowy05.jscraft.model.IpBanRecord
import dev.jowy05.jscraft.model.PlayerPosition
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.PowerCostEstimate
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.SuggestionResult
import dev.jowy05.jscraft.model.TelemetrySample
import dev.jowy05.jscraft.model.Waypoint
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class ServerManager(
    private val context: Context,
    private val repository: ServerRepository,
    private val prefs: AppPrefs,
    private val historyStore: TelemetryHistoryStore,
    private val adminAlerts: AdminAlertNotifier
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
        var pollTask: ScheduledFuture<*>? = null,
        var lastLowBatteryAlertMs: Long = 0L,
        @Volatile var manualStop: Boolean = false,
        @Volatile var emergencyStopping: Boolean = false,
        @Volatile var thermalThrottled: Boolean = false,
        @Volatile var nightModeActive: Boolean = false,
        @Volatile var shutdownAtMs: Long = 0L,
        @Volatile var idleShutdownMinutes: Int = 0,
        @Volatile var emptySinceMs: Long = 0L,
        @Volatile var warned15m: Boolean = false,
        @Volatile var warned5m: Boolean = false,
        @Volatile var warned1m: Boolean = false
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newCachedThreadPool()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val states = ConcurrentHashMap<String, ServerRuntimeState>()
    private val running = ConcurrentHashMap<String, RunningInstance>()
    private val crashHistory = ConcurrentHashMap<String, ArrayDeque<Long>>()
    private val dischargeSamplesMa = ArrayDeque<Int>()
    private var dischargeTrackStartMs = 0L
    private var dischargeTrackStartPct = -1
    private var lastMeasuredDischargeMa = prefs.measuredDischargeMaActive
    private var detectedMicroAmps = false
    private var chargeCounterIsFullCapacity = false
    private var lastChargeCounterMah = 0
    private var lastChargeCounterPct = -1
    private var wasPlugged = false
    private var unpluggedAtMs = 0L
    @Volatile
    private var lastAutoResumeAttemptMs = 0L
    @Volatile
    var screenSaverActive = false
    private val designCapacityMah: Int by lazy { readDesignCapacityMah() }

    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    private val captchaRegex = Regex("""https://[a-z0-9.-]*soulshale\.org/[^\s"']*captcha\?[^\s"']+""", RegexOption.IGNORE_CASE)
    private val tunnelHostRegex = Regex("""([a-z0-9][a-z0-9-]*\.tunnel\.soulshale\.org)""", RegexOption.IGNORE_CASE)
    private val joinedRegex = Regex("""^(?:([A-Za-z0-9_.]{1,32})\[[^\]]+\]\s+logged in|([A-Za-z0-9_.]{1,32})\s+joined the game$)""")
    private val leftRegex = Regex("""^(?:([A-Za-z0-9_.]{1,32})\s+lost connection:|([A-Za-z0-9_.]{1,32})\s+left the game$)""")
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
        prefs.wasServerRunningServerId = serverId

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
            val wasStopping = getState(serverId).status == ServerStatus.STOPPING || inst.manualStop || inst.emergencyStopping
            val nowMs = System.currentTimeMillis()
            val isScheduledRestart = code == SOULSHALE_RESTART_EXIT_CODE && !inst.manualStop && !inst.emergencyStopping
            val recentCrashes = recordAndCountCrashes(serverId, nowMs, !wasStopping && code != 0 && !isScheduledRestart)
            val willWatchdogRestart = !isScheduledRestart && shouldWatchdogRestart(
                exitCode = code,
                manualStop = wasStopping,
                emergencyStop = inst.emergencyStopping,
                watchdogEnabled = prefs.watchdogAutoRestart,
                recentCrashCount = recentCrashes
            )
            val t = nowTime()
            updateState(serverId) { st ->
                val msg = when {
                    isScheduledRestart -> "Reinicio de Soulshale en curso…"
                    inst.emergencyStopping -> "Apagado de emergencia por batería crítica"
                    wasStopping || code == 0 -> "Servidor detenido"
                    willWatchdogRestart -> "Cierre inesperado (código $code) · reiniciando en 5 s ($recentCrashes/$WATCHDOG_MAX_RESTARTS)"
                    else -> "Proceso cerrado (código $code)"
                }
                val newStatus = when {
                    isScheduledRestart || willWatchdogRestart -> ServerStatus.STARTING
                    wasStopping || code == 0 -> ServerStatus.STOPPED
                    else -> ServerStatus.ERROR
                }
                st.copy(
                    status = newStatus,
                    onlineCount = 0,
                    onlinePlayers = emptyList(),
                    serverRamMb = 0,
                    tunnelCaptchaUrl = null,
                    thermalThrottled = false,
                    nightModeActive = false,
                    shutdownAtMs = 0L,
                    idleShutdownMinutes = 0,
                    activeBossBar = BossBarState(),
                    crashRestartCount = if (willWatchdogRestart) recentCrashes else st.crashRestartCount,
                    lastError = if (wasStopping || code == 0 || isScheduledRestart) null else msg,
                    activityEvents = (listOf(ActivityEvent(t, msg, kind = "stop")) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, msg)).takeLast(250)
                )
            }
            if (isScheduledRestart) {
                scheduler.schedule({ startServer(serverId) }, 2, TimeUnit.SECONDS)
            } else if (willWatchdogRestart) {
                scheduler.schedule({ startServer(serverId) }, 5, TimeUnit.SECONDS)
            } else {
                stopServiceIfIdle()
            }
        }
    }

    private fun recordAndCountCrashes(serverId: String, nowMs: Long, isCrash: Boolean): Int {
        val q = crashHistory.getOrPut(serverId) { ArrayDeque() }
        synchronized(q) {
            while (q.isNotEmpty() && (nowMs - q.first()) > WATCHDOG_WINDOW_MS) {
                q.removeFirst()
            }
            if (isCrash) q.addLast(nowMs)
            return q.size
        }
    }

    private fun handleLogLine(serverId: String, raw: String) {
        val clean = raw.replace(logPrefixRegex, "").trim()
        if (clean.isEmpty()) return
        val t = nowTime()
        val isChat = isPlayerChatLogLine(clean)

        val captcha = if (!isChat) captchaRegex.find(clean)?.value else null
        val tunnelMatch = if (!isChat) tunnelHostRegex.find(clean)?.groupValues?.getOrNull(1) else null
        val joinedMatch = if (!isChat) joinedRegex.find(clean) else null
        val joined = joinedMatch?.groupValues?.getOrNull(1)?.ifEmpty { null }
            ?: joinedMatch?.groupValues?.getOrNull(2)?.ifEmpty { null }
        val leftMatch = if (!isChat) leftRegex.find(clean) else null
        val left = leftMatch?.groupValues?.getOrNull(1)?.ifEmpty { null }
            ?: leftMatch?.groupValues?.getOrNull(2)?.ifEmpty { null }
        val relayMs = if (!isChat && (clean.contains("relay", true) || clean.contains("tunnel", true))) {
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
                handlePlayerJoinedGreeting(serverId, joined)
                val srvName = running[serverId]?.config?.name ?: serverId
                adminAlerts.notifyPlayerEvent(serverId, srvName, joined, joined = true, players.size, next.maxPlayers)
                if (next.activeBossBar.active) {
                    scheduler.schedule({
                        running[serverId]?.controlClient?.request(
                            "run",
                            mapOf("line" to "bossbar set jscraft:announce players @a", "source" to "admin"),
                            timeoutMs = 3000
                        )
                    }, 1500, TimeUnit.MILLISECONDS)
                }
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
                val srvName = running[serverId]?.config?.name ?: serverId
                adminAlerts.notifyPlayerEvent(serverId, srvName, left, joined = false, players.size, next.maxPlayers)
            }
            val wlBlocked = if (!isChat) AdminAlertNotifier.extractWhitelistBlockedName(clean) else null
            if (wlBlocked != null) {
                val srvName = running[serverId]?.config?.name ?: serverId
                adminAlerts.notifyWhitelistBlocked(serverId, srvName, wlBlocked)
                next = next.copy(
                    activityEvents = (listOf(
                        ActivityEvent(t, "$wlBlocked bloqueado", "No está en la lista blanca", "stop")
                    ) + next.activityEvents).take(60)
                )
            }
            if (!isChat && (clean.contains("Done (", ignoreCase = true) || clean.contains("For help, type"))) {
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
                ioExec.execute {
                    val telNow = readDeviceTelemetry()
                    recordTelemetrySnapshot(serverId, 20.0, getState(serverId).serverRamMb, 0, telNow, force = true)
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
            if (!isChat && clean.contains("Saved the game", true)) {
                next = next.copy(
                    activityEvents = (listOf(
                        ActivityEvent(t, "Mundo guardado", kind = "save")
                    ) + next.activityEvents).take(60)
                )
            }
            if (!isChat && clean.contains("Backup", true) && (clean.contains("complete", true) || clean.contains("saved", true))) {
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
            maybeHandleLowBattery(serverId, inst, status, players, tel)
            maybeHandleThermalProtection(serverId, inst, status, players, tel)
            maybeHandleNightMode(serverId, inst, status, players)
            maybeHandleShutdownTimer(serverId, inst, status, players)
            if (status == ServerStatus.ONLINE) {
                adminAlerts.checkTpsAndTemp(
                    serverId = serverId,
                    serverName = inst.config.name,
                    tps = tps,
                    tempC = tel.batteryTempC,
                    uptimeMs = System.currentTimeMillis() - inst.startedAtMs
                )
            }
            recordTelemetrySnapshot(serverId, tps, rssMb, players, tel, force = false)
        } else if (rssMb > 0) {
            updateState(serverId) { st ->
                st.copy(serverRamMb = rssMb, uptimeMinutes = uptimeMin)
            }
        }

        mainHandler.post {
            for (l in listeners) l.onTelemetryUpdated(tel)
        }
    }

    private fun maybeHandleLowBattery(
        serverId: String,
        inst: RunningInstance,
        status: ServerStatus,
        onlinePlayersCount: Int,
        tel: DeviceTelemetry
    ) {
        if (tel.batteryPlugged || tel.batteryPct <= 0) {
            inst.lastLowBatteryAlertMs = 0L
            return
        }
        val critPct = prefs.criticalBatteryShutdownPct
        if (!inst.emergencyStopping && shouldTriggerCriticalShutdown(
                criticalThresholdPct = critPct,
                isOnline = status == ServerStatus.ONLINE,
                plugged = tel.batteryPlugged,
                pct = tel.batteryPct
            )
        ) {
            inst.emergencyStopping = true
            ioExec.execute {
                val msg = "[JS-Craft] ¡Batería crítica (${tel.batteryPct} %)! Guardando y apagando el servidor para proteger el mundo…"
                if (onlinePlayersCount > 0) {
                    sendChatBroadcast(inst, msg, "red", bold = true)
                }
                val t = nowTime()
                updateState(serverId) { st ->
                    st.copy(
                        activityEvents = (listOf(
                            ActivityEvent(t, "Apagado de emergencia (${tel.batteryPct} %)", "Guardando mundo antes de detener", "save")
                        ) + st.activityEvents).take(60),
                        consoleLines = (st.consoleLines + ConsoleLine(t, msg)).takeLast(250)
                    )
                }
                inst.controlClient?.request("save", timeoutMs = 10000)
                stopServer(serverId, clearResumeFlag = false)
            }
            return
        }

        if (!prefs.lowBatteryAutoSaveAlert) return
        if (tel.batteryPct >= LOW_BATTERY_THRESHOLD_PCT) {
            inst.lastLowBatteryAlertMs = 0L
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!shouldTriggerLowBatteryGuard(
                enabled = prefs.lowBatteryAutoSaveAlert,
                isOnline = status == ServerStatus.ONLINE,
                plugged = tel.batteryPlugged,
                pct = tel.batteryPct,
                nowMs = nowMs,
                lastAlertMs = inst.lastLowBatteryAlertMs
            )
        ) {
            return
        }
        inst.lastLowBatteryAlertMs = nowMs
        ioExec.execute {
            val savedOk = inst.controlClient?.request("save", timeoutMs = 10000)?.optBoolean("ok", false) == true
            if (!savedOk) {
                inst.controlClient?.request("run", mapOf("line" to "save-all", "source" to "admin"), timeoutMs = 5000)
            }
            val eta = if (tel.batteryRemainingMin > 0) " (${tel.formatRemainingTime()})" else ""
            val plainMsg = "[JS-Craft] Batería baja del servidor: ${tel.batteryPct} %$eta. Mundo guardado automáticamente."
            if (onlinePlayersCount > 0) {
                sendChatBroadcast(inst, plainMsg, "red", bold = true)
            }
            val t = nowTime()
            updateState(serverId) { st ->
                st.copy(
                    activityEvents = (listOf(
                        ActivityEvent(
                            t,
                            "Batería baja (${tel.batteryPct} %)",
                            if (onlinePlayersCount > 0) "Mundo guardado · aviso enviado al chat" else "Mundo guardado automáticamente",
                            "save"
                        )
                    ) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, plainMsg)).takeLast(250)
                )
            }
        }
    }

    private fun maybeHandleThermalProtection(
        serverId: String,
        inst: RunningInstance,
        status: ServerStatus,
        onlinePlayersCount: Int,
        tel: DeviceTelemetry
    ) {
        if (status != ServerStatus.ONLINE || tel.batteryTempC <= 0f) return
        val action = evaluateThermalAction(
            enabled = prefs.thermalProtectionEnabled,
            currentlyThrottled = inst.thermalThrottled,
            tempC = tel.batteryTempC,
            thresholdC = prefs.thermalThresholdC
        )
        if (action == "NONE") return
        val t = nowTime()
        if (action == "THROTTLE") {
            inst.thermalThrottled = true
            updateState(serverId) { st ->
                val msg = String.format(Locale.US, "Protección térmica (%.1f °C)", tel.batteryTempC)
                st.copy(
                    thermalThrottled = true,
                    activityEvents = (listOf(
                        ActivityEvent(t, msg, "Visión reducida a 4 chunks temporalmente", "stop")
                    ) + st.activityEvents).take(60)
                )
            }
            ioExec.execute {
                inst.controlClient?.request("run", mapOf("line" to "soulshale config set performance.distances.view-distance 4", "source" to "admin"), timeoutMs = 4000)
                inst.controlClient?.request("run", mapOf("line" to "soulshale config set performance.distances.simulation-distance 3", "source" to "admin"), timeoutMs = 4000)
                inst.controlClient?.request("run", mapOf("line" to "soulshale pregen pause", "source" to "admin"), timeoutMs = 3000)
                if (onlinePlayersCount > 0) {
                    val chat = String.format(Locale.US, "[JS-Craft] Temperatura alta (%.1f °C): reduciendo distancia de visión temporalmente.", tel.batteryTempC)
                    sendChatBroadcast(inst, chat, "gold", bold = false)
                }
            }
        } else if (action == "RESTORE") {
            inst.thermalThrottled = false
            updateState(serverId) { st ->
                val msg = String.format(Locale.US, "Temperatura normalizada (%.1f °C)", tel.batteryTempC)
                st.copy(
                    thermalThrottled = false,
                    activityEvents = (listOf(
                        ActivityEvent(t, msg, "Distancia de visión restaurada", "start")
                    ) + st.activityEvents).take(60)
                )
            }
            ioExec.execute {
                if (!inst.nightModeActive) {
                    inst.controlClient?.request("run", mapOf("line" to "soulshale config reset performance.distances.view-distance", "source" to "admin"), timeoutMs = 4000)
                    inst.controlClient?.request("run", mapOf("line" to "soulshale config reset performance.distances.simulation-distance", "source" to "admin"), timeoutMs = 4000)
                }
                if (onlinePlayersCount > 0) {
                    val chat = String.format(Locale.US, "[JS-Craft] Temperatura normal (%.1f °C): distancia de visión restaurada.", tel.batteryTempC)
                    sendChatBroadcast(inst, chat, "green", bold = false)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Welcome greeting on join (NO starter kit — greeting only)
    // -------------------------------------------------------------------------
    private fun handlePlayerJoinedGreeting(serverId: String, playerName: String) {
        scheduler.schedule({
            val inst = running[serverId] ?: return@schedule
            val cfg = repository.loadServer(serverId) ?: inst.config
            val alreadySeen = repository.hasSeenPlayer(serverId, playerName)
            repository.markPlayerSeen(serverId, playerName)
            if (!cfg.welcomeGreetingEnabled) return@schedule
            if (alreadySeen && !cfg.welcomeGreetingEveryJoin) return@schedule
            sendWelcomeGreetingInternal(inst, playerName, cfg.welcomeGreetingText)
        }, 1200, TimeUnit.MILLISECONDS)
    }

    fun sendWelcomeGreeting(serverId: String, target: String = "@a", callback: ((Boolean, String) -> Unit)? = null) {
        val inst = running[serverId]
        if (inst == null) {
            callback?.let { mainHandler.post { it(false, "Inicia el servidor primero") } }
            return
        }
        val cfg = repository.loadServer(serverId) ?: inst.config
        ioExec.execute {
            sendWelcomeGreetingInternal(inst, target, cfg.welcomeGreetingText)
            callback?.let { mainHandler.post { it(true, "Saludo enviado a $target") } }
        }
    }

    private fun sendWelcomeGreetingInternal(inst: RunningInstance, target: String, rawMessage: String) {
        val safeTarget = if (target == "@a" || isValidCommandTarget(target)) target else "@a"
        val msg = ServerRepository.sanitizeSingleLine(rawMessage).ifEmpty { ServerConfig.DEFAULT_WELCOME_GREETING }.take(160)
        val titleJson = JSONObject().put("text", "JS-Servers").put("color", "light_purple").put("bold", true).toString()
        val subJson = JSONObject().put("text", msg).put("color", "gold").toString()
        val chatJson = JSONObject().put("text", "[JS-Servers] $msg").put("color", "gold").put("bold", true).toString()
        inst.controlClient?.request("run", mapOf("line" to "title $safeTarget times 10 85 20", "source" to "admin"), timeoutMs = 3000)
        inst.controlClient?.request("run", mapOf("line" to "title $safeTarget subtitle $subJson", "source" to "admin"), timeoutMs = 3000)
        inst.controlClient?.request("run", mapOf("line" to "title $safeTarget title $titleJson", "source" to "admin"), timeoutMs = 3000)
        inst.controlClient?.request("run", mapOf("line" to "tellraw $safeTarget $chatJson", "source" to "admin"), timeoutMs = 3000)
        inst.controlClient?.request("run", mapOf("line" to "playsound minecraft:entity.player.levelup master $safeTarget ~ ~ ~ 0.8 1.0", "source" to "admin"), timeoutMs = 3000)
    }

    // -------------------------------------------------------------------------
    // Night Quiet Mode (active only when empty in window; immediately restores if anyone joins)
    // -------------------------------------------------------------------------
    private fun maybeHandleNightMode(
        serverId: String,
        inst: RunningInstance,
        status: ServerStatus,
        onlinePlayersCount: Int
    ) {
        if (status != ServerStatus.ONLINE) return
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val inWindow = isHourInNightWindow(hour, prefs.nightModeStartHour, prefs.nightModeEndHour)
        val action = evaluateNightModeAction(
            enabled = prefs.nightModeEnabled,
            inWindow = inWindow,
            onlineCount = onlinePlayersCount,
            currentlyActive = inst.nightModeActive
        )
        if (action == "NONE") return
        val t = nowTime()
        if (action == "ENTER") {
            inst.nightModeActive = true
            updateState(serverId) { st ->
                st.copy(
                    nightModeActive = true,
                    activityEvents = (listOf(
                        ActivityEvent(t, "Modo noche activado", "Sin jugadores · visión reducida para ahorrar calor y consumo", "info")
                    ) + st.activityEvents).take(60)
                )
            }
            ioExec.execute {
                inst.controlClient?.request("run", mapOf("line" to "soulshale config set performance.distances.view-distance 4", "source" to "admin"), timeoutMs = 4000)
                inst.controlClient?.request("run", mapOf("line" to "soulshale config set performance.distances.simulation-distance 3", "source" to "admin"), timeoutMs = 4000)
            }
        } else if (action == "EXIT") {
            inst.nightModeActive = false
            val reason = if (onlinePlayersCount > 0) "Jugador conectado · vuelto a la normalidad" else "Fin de franja nocturna"
            updateState(serverId) { st ->
                st.copy(
                    nightModeActive = false,
                    activityEvents = (listOf(
                        ActivityEvent(t, "Modo noche desactivado", reason, "start")
                    ) + st.activityEvents).take(60)
                )
            }
            ioExec.execute {
                if (!inst.thermalThrottled) {
                    inst.controlClient?.request("run", mapOf("line" to "soulshale config reset performance.distances.view-distance", "source" to "admin"), timeoutMs = 4000)
                    inst.controlClient?.request("run", mapOf("line" to "soulshale config reset performance.distances.simulation-distance", "source" to "admin"), timeoutMs = 4000)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Optional Shutdown Timer / Idle Shutdown (OFF by default unless activated)
    // -------------------------------------------------------------------------
    fun setShutdownTimer(serverId: String, minutesFromNow: Int) {
        val inst = running[serverId] ?: return
        val deadline = if (minutesFromNow > 0) System.currentTimeMillis() + minutesFromNow * 60_000L else 0L
        inst.shutdownAtMs = deadline
        inst.warned15m = false
        inst.warned5m = false
        inst.warned1m = false
        updateState(serverId) { it.copy(shutdownAtMs = deadline) }
        if (minutesFromNow > 0) {
            ioExec.execute {
                sendChatBroadcast(inst, "[JS-Craft] Apagado programado activado: el servidor cerrará en $minutesFromNow min.", "gold", bold = false)
            }
        }
    }

    fun setIdleShutdownTimer(serverId: String, minutesWhenEmpty: Int) {
        val inst = running[serverId] ?: return
        val mins = minutesWhenEmpty.coerceIn(0, 240)
        inst.idleShutdownMinutes = mins
        inst.emptySinceMs = if (mins > 0 && getState(serverId).onlineCount == 0) System.currentTimeMillis() else 0L
        updateState(serverId) { it.copy(idleShutdownMinutes = mins) }
    }

    private fun maybeHandleShutdownTimer(
        serverId: String,
        inst: RunningInstance,
        status: ServerStatus,
        onlinePlayersCount: Int
    ) {
        if (status != ServerStatus.ONLINE || inst.manualStop || inst.emergencyStopping) return
        val now = System.currentTimeMillis()
        if (onlinePlayersCount > 0) {
            inst.emptySinceMs = 0L
        } else if (inst.idleShutdownMinutes > 0 && inst.emptySinceMs == 0L) {
            inst.emptySinceMs = now
        }

        val fixedDeadline = inst.shutdownAtMs
        val idleDeadline = if (inst.idleShutdownMinutes > 0 && onlinePlayersCount == 0 && inst.emptySinceMs > 0L) {
            inst.emptySinceMs + inst.idleShutdownMinutes * 60_000L
        } else 0L

        val deadline = when {
            fixedDeadline > 0L && idleDeadline > 0L -> minOf(fixedDeadline, idleDeadline)
            fixedDeadline > 0L -> fixedDeadline
            else -> idleDeadline
        }
        if (deadline <= 0L) return

        val remainingMs = deadline - now
        if (fixedDeadline > 0L && onlinePlayersCount > 0) {
            if (remainingMs in 60_001L..900_000L && remainingMs <= 15 * 60_000L && !inst.warned15m && remainingMs > 5 * 60_000L) {
                inst.warned15m = true
                ioExec.execute { sendChatBroadcast(inst, "[JS-Craft] El servidor se guardará y apagará en 15 minutos.", "gold", bold = true) }
            } else if (remainingMs in 60_001L..300_000L && !inst.warned5m) {
                inst.warned5m = true
                ioExec.execute { sendChatBroadcast(inst, "[JS-Craft] El servidor se guardará y apagará en 5 minutos.", "gold", bold = true) }
            } else if (remainingMs in 1L..60_000L && !inst.warned1m) {
                inst.warned1m = true
                ioExec.execute { sendChatBroadcast(inst, "[JS-Craft] Último aviso: el servidor se apagará en 1 minuto.", "red", bold = true) }
            }
        }
        if (remainingMs <= 0L) {
            val isIdleStop = idleDeadline > 0L && (fixedDeadline == 0L || idleDeadline <= fixedDeadline)
            inst.shutdownAtMs = 0L
            inst.idleShutdownMinutes = 0
            ioExec.execute {
                val reason = if (isIdleStop) "Sin jugadores (temporizador de inactividad)" else "Temporizador de apagado cumplido"
                if (onlinePlayersCount > 0) {
                    sendChatBroadcast(inst, "[JS-Craft] Tiempo cumplido: guardando y apagando el servidor…", "red", bold = true)
                }
                val t = nowTime()
                updateState(serverId) { st ->
                    st.copy(
                        shutdownAtMs = 0L,
                        idleShutdownMinutes = 0,
                        activityEvents = (listOf(ActivityEvent(t, "Apagado programado", reason, "stop")) + st.activityEvents).take(60)
                    )
                }
                inst.controlClient?.request("save", timeoutMs = 10000)
                stopServer(serverId, clearResumeFlag = true)
            }
        }
    }

    // -------------------------------------------------------------------------
    // IP Bans (#4 — ban-ip / pardon-ip)
    // -------------------------------------------------------------------------
    fun queryBannedIps(serverId: String, callback: (List<IpBanRecord>) -> Unit) {
        ioExec.execute {
            val list = repository.loadBannedIps(serverId)
            mainHandler.post { callback(list) }
        }
    }

    fun banIp(serverId: String, targetIpOrPlayer: String, reason: String, callback: (Boolean, String) -> Unit) {
        val cleanTarget = targetIpOrPlayer.trim()
        if (cleanTarget.isEmpty() || !isValidCommandTarget(cleanTarget)) {
            mainHandler.post { callback(false, "IP o jugador inválido (sin espacios ni saltos de línea)") }
            return
        }
        val cleanReason = ServerRepository.sanitizeSingleLine(reason).take(160)
        val cmd = if (cleanReason.isEmpty()) "ban-ip $cleanTarget" else "ban-ip $cleanTarget $cleanReason"
        runCommand(serverId, cmd) { fb ->
            val (ok, msg) = translateCommandFeedback(cmd, fb)
            callback(ok, msg)
        }
    }

    fun pardonIp(serverId: String, ip: String, callback: (Boolean, String) -> Unit) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty() || !isValidCommandTarget(cleanIp)) {
            mainHandler.post { callback(false, "IP inválida") }
            return
        }
        val cmd = "pardon-ip $cleanIp"
        runCommand(serverId, cmd) { fb ->
            val (ok, msg) = translateCommandFeedback(cmd, fb)
            callback(ok, msg)
        }
    }

    // -------------------------------------------------------------------------
    // Announcement BossBar (#6 — /bossbar jscraft:announce)
    // -------------------------------------------------------------------------
    fun showAnnouncementBossBar(
        serverId: String,
        title: String,
        color: String,
        style: String,
        progressPct: Int,
        callback: (Boolean, String) -> Unit
    ) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        val cleanTitle = ServerRepository.sanitizeSingleLine(title).take(160)
        if (cleanTitle.isEmpty()) {
            mainHandler.post { callback(false, "Escribe un texto para la barra") }
            return
        }
        val safeColor = color.lowercase(Locale.ROOT).takeIf {
            it in setOf("blue", "green", "pink", "purple", "red", "white", "yellow")
        } ?: "purple"
        val safeStyle = style.lowercase(Locale.ROOT).takeIf {
            it in setOf("progress", "notched_6", "notched_10", "notched_12", "notched_20")
        } ?: "progress"
        val safePct = progressPct.coerceIn(0, 100)
        val textColor = when (safeColor) {
            "red" -> "red"
            "green" -> "green"
            "yellow" -> "gold"
            "blue" -> "aqua"
            "pink" -> "light_purple"
            "purple" -> "light_purple"
            else -> "white"
        }
        val nameJson = JSONObject().put("text", cleanTitle).put("color", textColor).put("bold", true).toString()

        ioExec.execute {
            val client = inst.controlClient
            client?.request("run", mapOf("line" to "bossbar add jscraft:announce $nameJson", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce name $nameJson", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce color $safeColor", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce style $safeStyle", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce max 100", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce value $safePct", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce players @a", "source" to "admin"), timeoutMs = 3000)
            client?.request("run", mapOf("line" to "bossbar set jscraft:announce visible true", "source" to "admin"), timeoutMs = 3000)

            val t = nowTime()
            updateState(serverId) { st ->
                st.copy(
                    activeBossBar = BossBarState(true, cleanTitle, safeColor, safeStyle, safePct),
                    activityEvents = (listOf(
                        ActivityEvent(t, "Barra superior activa", cleanTitle.take(48), "info")
                    ) + st.activityEvents).take(60)
                )
            }
            mainHandler.post { callback(true, "Barra superior mostrada: «$cleanTitle»") }
        }
    }

    fun hideAnnouncementBossBar(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            updateState(serverId) { it.copy(activeBossBar = BossBarState()) }
            mainHandler.post { callback(true, "Barra eliminada") }
            return
        }
        ioExec.execute {
            inst.controlClient?.request("run", mapOf("line" to "bossbar remove jscraft:announce", "source" to "admin"), timeoutMs = 3000)
            val t = nowTime()
            updateState(serverId) { st ->
                st.copy(
                    activeBossBar = BossBarState(),
                    activityEvents = (listOf(ActivityEvent(t, "Barra superior quitada", kind = "info")) + st.activityEvents).take(60)
                )
            }
            mainHandler.post { callback(true, "Barra superior retirada") }
        }
    }

    // -------------------------------------------------------------------------
    // Waypoints capture & teleportation
    // -------------------------------------------------------------------------
    fun capturePlayerWaypoint(
        serverId: String,
        playerName: String,
        waypointName: String,
        callback: (Boolean, String, Waypoint?) -> Unit
    ) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero", null) }
            return
        }
        ioExec.execute {
            val resp = inst.controlClient?.request(
                "run",
                mapOf("line" to "data get entity $playerName Pos", "source" to "admin"),
                timeoutMs = 2500
            )
            val lines = resp?.optJSONArray("feedback")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
            } ?: emptyList()
            val pos = parseEntityPosOutput(lines)
            if (pos == null) {
                mainHandler.post { callback(false, "No se pudo leer la posición de $playerName", null) }
                return@execute
            }
            val dim = fetchPlayerMeta(inst)[playerName.lowercase(Locale.ROOT)]?.third?.ifBlank { "overworld" } ?: "overworld"
            val wp = Waypoint(
                id = UUID.randomUUID().toString().take(8),
                name = waypointName.trim().ifEmpty { "Punto de $playerName" },
                x = kotlin.math.round(pos.first).toInt(),
                y = kotlin.math.round(pos.second).toInt(),
                z = kotlin.math.round(pos.third).toInt(),
                dimension = normalizeDimension(dim)
            )
            repository.saveWaypoint(serverId, wp)
            mainHandler.post { callback(true, "Waypoint «${wp.name}» guardado (${wp.x}, ${wp.y}, ${wp.z})", wp) }
        }
    }

    fun teleportToWaypoint(serverId: String, target: String, wp: Waypoint, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        val safeTarget = target.trim().takeIf { it in setOf("@a", "@p", "@r", "@s") || isValidCommandTarget(it) } ?: run {
            mainHandler.post { callback(false, "Objetivo de teletransporte inválido") }
            return
        }
        val dimId = when (normalizeDimension(wp.dimension)) {
            "the_nether" -> "minecraft:the_nether"
            "the_end" -> "minecraft:the_end"
            else -> "minecraft:overworld"
        }
        val cmd = "execute in $dimId run tp $safeTarget ${wp.x} ${wp.y} ${wp.z}"
        runCommand(serverId, cmd) { fb ->
            val (ok, msg) = translateCommandFeedback(cmd, fb)
            callback(ok, if (ok) "Teletransportado a «${wp.name}» (${wp.x}, ${wp.y}, ${wp.z})" else msg)
        }
    }

    // -------------------------------------------------------------------------
    // Telemetry History (24h / 7d including battery % & power draw mA / W)
    // -------------------------------------------------------------------------
    private fun recordTelemetrySnapshot(
        serverId: String,
        tps: Double,
        rssMb: Int,
        players: Int,
        tel: DeviceTelemetry,
        force: Boolean
    ) {
        val drawMa = when {
            !tel.batteryPlugged && tel.batteryCurrentMa in 25..4500 -> tel.batteryCurrentMa
            prefs.measuredDischargeMaActive in 30..4500 -> prefs.measuredDischargeMaActive
            else -> fallbackBaselineMa(true, screenSaverActive)
        }
        val wallW = computePowerCost(drawMa, prefs.electricityPriceEurKwh.toDouble(), 24, false).wallWatts.toFloat()
        val sample = TelemetrySample(
            timestampMs = System.currentTimeMillis(),
            serverId = serverId,
            tps = tps.toFloat(),
            serverRamMb = rssMb,
            availRamMb = tel.availRamMb,
            players = players,
            tempC = tel.batteryTempC,
            batteryPct = tel.batteryPct,
            batteryPlugged = tel.batteryPlugged,
            drawMa = drawMa,
            wallWatts = wallW
        )
        if (force) historyStore.recordNow(sample) else historyStore.recordIfDue(sample)
    }

    private fun sendChatBroadcast(inst: RunningInstance, plainMsg: String, color: String, bold: Boolean) {
        val payload = JSONObject().apply {
            put("text", plainMsg)
            put("color", color)
            if (bold) put("bold", true)
        }.toString()
        val resp = inst.controlClient?.request(
            "run",
            mapOf("line" to "tellraw @a $payload", "source" to "admin"),
            timeoutMs = 5000
        )
        val feedbackText = resp?.optJSONArray("feedback")?.let { arr ->
            (0 until arr.length()).joinToString(" ") { arr.optString(it) }
        } ?: ""
        val tellrawFailed = resp == null || !resp.optBoolean("ok", false) ||
            feedbackText.contains("unknown", true) || feedbackText.contains("expected", true) ||
            feedbackText.contains("invalid", true)
        if (tellrawFailed) {
            inst.controlClient?.request(
                "run",
                mapOf("line" to "say $plainMsg", "source" to "admin"),
                timeoutMs = 5000
            )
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

    fun stopServer(serverId: String, clearResumeFlag: Boolean = true, onDone: (() -> Unit)? = null) {
        if (clearResumeFlag && prefs.wasServerRunningServerId == serverId) {
            prefs.wasServerRunningServerId = null
        }
        val inst = running[serverId]
        if (inst == null) {
            onDone?.let { mainHandler.post(it) }
            return
        }
        inst.manualStop = true
        updateState(serverId) { it.copy(status = ServerStatus.STOPPING, panicModeActive = false) }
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

    /**
     * Auto-resumes the server that was ALREADY running before a power outage, battery emergency
     * shutdown, reboot, or Wi-Fi drop. Never starts a server if it was manually stopped beforehand.
     */
    fun tryAutoResumeIfPreviouslyRunning(reason: String): Boolean {
        val prevId = prefs.wasServerRunningServerId
        val exists = !prevId.isNullOrBlank() && repository.loadServer(prevId) != null
        if (!shouldAutoResumeAfterOutage(prefs.autoResumeOnPowerOrWifi, prevId, hasRunningServers(), exists)) {
            return false
        }
        val now = System.currentTimeMillis()
        if (now - lastAutoResumeAttemptMs < 15_000L) return false
        lastAutoResumeAttemptMs = now
        val targetId = prevId!!
        startServer(targetId)
        val t = nowTime()
        updateState(targetId) { st ->
            st.copy(
                activityEvents = (listOf(
                    ActivityEvent(t, "Reanudado automáticamente", reason, "start")
                ) + st.activityEvents).take(60)
            )
        }
        return true
    }

    /**
     * Cleanly saves & stops any currently active server(s) and starts [targetServerId] automatically.
     */
    fun switchToServer(targetServerId: String, onReady: () -> Unit) {
        val others = activeServerIds().filter { it != targetServerId }
        if (others.isEmpty()) {
            startServer(targetServerId)
            mainHandler.post(onReady)
            return
        }
        ioExec.execute {
            val latch = CountDownLatch(others.size)
            for (otherId in others) {
                stopServer(otherId, clearResumeFlag = true) { latch.countDown() }
            }
            latch.await(20, TimeUnit.SECONDS)
            try {
                Thread.sleep(450L)
            } catch (_: InterruptedException) {
            }
            startServer(targetServerId)
            mainHandler.post(onReady)
        }
    }

    fun activatePanicMode(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        ioExec.execute {
            // 1. Lock server with whitelist ON
            inst.controlClient?.request("run", mapOf("line" to "whitelist on", "source" to "admin"), timeoutMs = 4000)

            // 2. Put all non-OP online players into Adventure mode so they cannot break/place blocks
            val opsLower = HashSet<String>()
            inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let {
                        opsLower.add(it.lowercase(Locale.ROOT))
                    }
                }
            }
            val online = fetchOnlinePlayerNames(inst) ?: getState(serverId).onlinePlayers
            var frozenCount = 0
            for (p in online) {
                if (!opsLower.contains(p.lowercase(Locale.ROOT))) {
                    inst.controlClient?.request(
                        "run",
                        mapOf("line" to "gamemode adventure $p", "source" to "admin"),
                        timeoutMs = 3000
                    )
                    frozenCount++
                }
            }

            // 3. Broadcast bold red alert + save + instant emergency backup
            val alert = "[JS-Craft] MODO PÁNICO ACTIVADO: whitelist ON, no-OP en Aventura y copia de seguridad creada."
            sendChatBroadcast(inst, alert, "red", bold = true)
            inst.controlClient?.request("save", timeoutMs = 10000)
            val bName = "panic-${System.currentTimeMillis() / 1000}"
            val backupOk = inst.controlClient?.request("backup", mapOf("name" to bName), timeoutMs = 45000)
                ?.optBoolean("ok", false) == true

            val t = nowTime()
            val detail = "Whitelist ON · $frozenCount jugador(es) en Aventura · ${if (backupOk) "Copia OK" else "Guardado OK"}"
            updateState(serverId) { st ->
                st.copy(
                    panicModeActive = true,
                    activityEvents = (listOf(ActivityEvent(t, "Modo pánico activado", detail, "save")) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, alert)).takeLast(250)
                )
            }
            mainHandler.post { callback(true, "Modo pánico activo: $detail") }
        }
    }

    fun deactivatePanicMode(serverId: String, disableWhitelist: Boolean, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "El servidor está detenido") }
            return
        }
        ioExec.execute {
            val opsLower = HashSet<String>()
            inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let {
                        opsLower.add(it.lowercase(Locale.ROOT))
                    }
                }
            }
            val targetMode = inst.config.gamemode.ifBlank { "survival" }
            val online = fetchOnlinePlayerNames(inst) ?: getState(serverId).onlinePlayers
            for (p in online) {
                if (!opsLower.contains(p.lowercase(Locale.ROOT))) {
                    inst.controlClient?.request(
                        "run",
                        mapOf("line" to "gamemode $targetMode $p", "source" to "admin"),
                        timeoutMs = 3000
                    )
                }
            }
            if (disableWhitelist) {
                inst.controlClient?.request("run", mapOf("line" to "whitelist off", "source" to "admin"), timeoutMs = 4000)
            }
            val msg = "[JS-Craft] Modo pánico desactivado: modo $targetMode restaurado."
            sendChatBroadcast(inst, msg, "green", bold = false)
            val t = nowTime()
            val detail = if (disableWhitelist) "Modo $targetMode · whitelist OFF" else "Modo $targetMode · whitelist sigue ON"
            updateState(serverId) { st ->
                st.copy(
                    panicModeActive = false,
                    activityEvents = (listOf(ActivityEvent(t, "Modo pánico desactivado", detail, "start")) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, msg)).takeLast(250)
                )
            }
            mainHandler.post { callback(true, "Modo pánico desactivado ($detail)") }
        }
    }

    fun cleanGroundItemsWithCountdown(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        ioExec.execute {
            sendChatBroadcast(inst, "[JS-Craft] Limpieza de ítems del suelo en 10 segundos. ¡Recoge tus objetos!", "gold", bold = true)
            mainHandler.post { callback(true, "Aviso enviado: limpiando ítems en 10 s…") }
            scheduler.schedule({
                val current = running[serverId] ?: return@schedule
                val resp = current.controlClient?.request(
                    "run",
                    mapOf("line" to "kill @e[type=minecraft:item]", "source" to "admin"),
                    timeoutMs = 4000
                )
                val fb = resp?.optJSONArray("feedback")?.let { arr ->
                    (0 until arr.length()).joinToString(" · ") { arr.optString(it) }
                }.orEmpty()
                sendChatBroadcast(current, "[JS-Craft] Ítems del suelo limpiados.", "green", bold = false)
                val t = nowTime()
                updateState(serverId) { st ->
                    st.copy(
                        activityEvents = (listOf(
                            ActivityEvent(t, "Limpieza de ítems completada", fb.take(48).ifEmpty { "Ítems del suelo eliminados" }, "info")
                        ) + st.activityEvents).take(60)
                    )
                }
            }, 10, TimeUnit.SECONDS)
        }
    }

    fun cleanHostileMobs(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        ioExec.execute {
            val hostiles = listOf(
                "zombie", "skeleton", "creeper", "spider", "cave_spider", "enderman",
                "witch", "drowned", "husk", "stray", "phantom", "pillager", "slime",
                "zombified_piglin", "hoglin", "blaze", "ghast", "magma_cube", "wither_skeleton"
            )
            for (mob in hostiles) {
                inst.controlClient?.request(
                    "run",
                    mapOf("line" to "kill @e[type=minecraft:$mob]", "source" to "admin"),
                    timeoutMs = 2500
                )
            }
            sendChatBroadcast(inst, "[JS-Craft] Mobs hostiles despejados (aldeanos y mascotas intactos).", "gold", bold = false)
            val t = nowTime()
            updateState(serverId) { st ->
                st.copy(
                    activityEvents = (listOf(
                        ActivityEvent(t, "Mobs hostiles limpiados", "Aldeanos y mascotas intactos", "info")
                    ) + st.activityEvents).take(60)
                )
            }
            mainHandler.post { callback(true, "Mobs hostiles limpiados (aldeanos y mascotas intactos)") }
        }
    }

    fun healAllPlayers(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        ioExec.execute {
            inst.controlClient?.request("run", mapOf("line" to "effect give @a minecraft:instant_health 1 10", "source" to "admin"), timeoutMs = 3000)
            inst.controlClient?.request("run", mapOf("line" to "effect give @a minecraft:saturation 5 10", "source" to "admin"), timeoutMs = 3000)
            sendChatBroadcast(inst, "[JS-Craft] Vida y hambre restauradas para todos.", "green", bold = false)
            mainHandler.post { callback(true, "Todos los jugadores curados y alimentados") }
        }
    }

    /**
     * Queries live 3D coordinates (X, Y, Z), dimension, ping and OP status for every online player.
     * Uses standard Vanilla `data get entity <player> Pos` + `soulshale players`.
     */
    fun queryPlayerPositionsSync(serverId: String): List<PlayerPosition> {
        val inst = running[serverId] ?: return emptyList()
        if (getState(serverId).status != ServerStatus.ONLINE) return emptyList()
        val names = fetchOnlinePlayerNames(inst) ?: getState(serverId).onlinePlayers
        if (names.isEmpty()) return emptyList()

        val meta = fetchPlayerMeta(inst)
        val opsLower = HashSet<String>()
        inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let {
                    opsLower.add(it.lowercase(Locale.ROOT))
                }
            }
        }

        val out = ArrayList<PlayerPosition>(names.size)
        for (name in names) {
            val resp = inst.controlClient?.request(
                "run",
                mapOf("line" to "data get entity $name Pos", "source" to "admin"),
                timeoutMs = 2000
            )
            val lines = resp?.optJSONArray("feedback")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
            } ?: emptyList()
            val pos = parseEntityPosOutput(lines)
            val m = meta[name.lowercase(Locale.ROOT)]
            if (pos != null) {
                out.add(
                    PlayerPosition(
                        name = name,
                        x = pos.first,
                        y = pos.second,
                        z = pos.third,
                        dimension = m?.third?.ifBlank { "overworld" } ?: "overworld",
                        pingMs = m?.first ?: -1,
                        isOp = opsLower.contains(name.lowercase(Locale.ROOT))
                    )
                )
            }
        }
        return out
    }

    /**
     * Runs a comprehensive 1-tap health diagnostic for hosting Minecraft smoothly on this phone.
     */
    fun runHealthDiagnostics(serverId: String, callback: (List<HealthCheckItem>) -> Unit) {
        ioExec.execute {
            val items = mutableListOf<HealthCheckItem>()
            val cfg = repository.loadServer(serverId)
            val st = getState(serverId)
            val tel = readDeviceTelemetry()

            // 1. Wi-Fi signal & speed
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val caps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null
            val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val hasInternetCap = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val wifiInfo = try { wm?.connectionInfo } catch (_: Exception) { null }
            val rssi = wifiInfo?.rssi ?: -127
            val linkMbps = wifiInfo?.linkSpeed ?: -1
            val wifiStatus = when {
                !hasWifi && !hasInternetCap -> HealthStatus.ERROR
                !hasWifi -> HealthStatus.WARN
                rssi <= -120 -> HealthStatus.OK // emulator or unavailable RSSI but Wi-Fi connected
                rssi >= -67 -> HealthStatus.OK
                rssi >= -78 -> HealthStatus.WARN
                else -> HealthStatus.ERROR
            }
            val wifiDetail = when {
                hasWifi && rssi > -120 -> "Conectado (${tel.localIp}) · señal $rssi dBm · $linkMbps Mbps"
                hasWifi -> "Conectado (${tel.localIp})"
                hasInternetCap -> "Conectado sin Wi-Fi (datos móviles / Ethernet · ${tel.localIp})"
                else -> "Sin conexión Wi-Fi ni red activa"
            }
            items.add(HealthCheckItem("Conexión Wi-Fi", wifiDetail, wifiStatus))

            // 2. Internet TCP latency
            val pingMs = measureTcpLatencyMs("tunnel.soulshale.org", 443)
                .let { if (it < 0) measureTcpLatencyMs("1.1.1.1", 443) else it }
            val pingStatus = evaluateHealthSeverity(
                value = pingMs.toDouble(),
                okCheck = { it in 1.0..90.0 },
                warnCheck = { it in 90.0..220.0 }
            )
            val pingDetail = if (pingMs >= 0) {
                "Latencia a servidores externos: $pingMs ms"
            } else {
                "Sin respuesta de internet (revisa el Wi-Fi o el router)"
            }
            items.add(HealthCheckItem("Internet y latencia", pingDetail, pingStatus))

            // 3. External network (Tunnel / Port)
            val tunnelStatus = when {
                cfg == null -> HealthStatus.WARN
                st.tunnelAddress.isNotEmpty() -> HealthStatus.OK
                cfg.tunnelEnabled -> HealthStatus.OK
                else -> HealthStatus.WARN
            }
            val tunnelDetail = when {
                st.tunnelAddress.isNotEmpty() -> "Túnel activo: ${st.tunnelAddress}"
                cfg?.tunnelEnabled == true -> "Túnel activado (se conectará al iniciar · puerto local ${cfg.javaPort})"
                else -> "Túnel desactivado: solo accesible en Wi-Fi local (actívalo en Conexión)"
            }
            items.add(HealthCheckItem("Acceso externo (Túnel)", tunnelDetail, tunnelStatus))

            // 4. Free RAM
            val ramStatus = evaluateHealthSeverity(
                value = tel.availRamMb.toDouble(),
                okCheck = { it >= 850.0 },
                warnCheck = { it >= 450.0 }
            )
            items.add(
                HealthCheckItem(
                    "Memoria RAM disponible",
                    "${tel.availRamMb} MB libres de ${tel.totalRamMb} MB (server usa ${st.serverRamMb} MB)",
                    ramStatus
                )
            )

            // 5. Free storage
            val freeMb = try {
                StatFs(repository.serversRoot.absolutePath).availableBytes / (1024L * 1024L)
            } catch (_: Exception) {
                0L
            }
            val diskStatus = evaluateHealthSeverity(
                value = freeMb.toDouble(),
                okCheck = { it >= 4096.0 },
                warnCheck = { it >= 1024.0 }
            )
            val diskDetail = if (freeMb >= 1024) {
                String.format(Locale.US, "%.1f GB libres para mundos y copias", freeMb / 1024.0)
            } else {
                "$freeMb MB libres (poco espacio disponible)"
            }
            items.add(HealthCheckItem("Almacenamiento libre", diskDetail, diskStatus))

            // 6. Battery & thermal
            val battStatus = when {
                tel.batteryTempC >= prefs.thermalThresholdC -> HealthStatus.ERROR
                !tel.batteryPlugged && tel.batteryPct <= 10 -> HealthStatus.ERROR
                tel.batteryTempC >= 40.0f || (!tel.batteryPlugged && tel.batteryPct <= 20) -> HealthStatus.WARN
                else -> HealthStatus.OK
            }
            val battDetail = String.format(
                Locale.US,
                "%s · %.1f °C",
                tel.formatBatteryHeadline(),
                tel.batteryTempC
            )
            items.add(HealthCheckItem("Batería y temperatura", battDetail, battStatus))

            // 7. Battery optimization exemption (Android/MIUI stability)
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val battExcluded = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            items.add(
                HealthCheckItem(
                    "Estabilidad en segundo plano",
                    if (battExcluded) "Excluida del ahorro de batería (Android/MIUI no la cerrará)"
                    else "Ahorro de batería activo · excluye JS-Craft en Ajustes → Modo kiosco",
                    if (battExcluded) HealthStatus.OK else HealthStatus.WARN
                )
            )

            mainHandler.post { callback(items) }
        }
    }

    private fun measureTcpLatencyMs(host: String, port: Int): Int {
        return try {
            val start = System.nanoTime()
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 3000)
            }
            ((System.nanoTime() - start) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Exception) {
            -1
        }
    }

    fun runCommand(serverId: String, line: String, callback: (List<String>) -> Unit) {
        val clean = line.replace("\r", "\n").substringBefore("\n").trim().removePrefix("/")
        if (clean.isEmpty()) {
            mainHandler.post { callback(emptyList()) }
            return
        }
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(listOf("Error: El servidor está detenido")) }
            return
        }
        val t = nowTime()
        updateState(serverId) { st ->
            st.copy(consoleLines = (st.consoleLines + ConsoleLine(t, "> $clean")).takeLast(250))
        }
        ioExec.execute {
            if (inst.controlClient == null || inst.controlClient?.isConnected() != true) {
                val client = ControlSocketClient(
                    socketSpec = "@jscraft-$serverId",
                    onEvent = { ev -> handleSocketEvent(serverId, ev) },
                    onDisconnect = {}
                )
                if (client.connect()) {
                    inst.controlClient = client
                }
            }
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
                } catch (e: Exception) {
                    feedback.add("Error: No se pudo enviar el comando (${e.message})")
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
            val onlineMode = inst.config.onlineMode
            fun keyFor(name: String): String = if (onlineMode) name.lowercase(Locale.ROOT) else name

            val playerMeta = if (liveNames.isNotEmpty()) fetchPlayerMeta(inst) else emptyMap()
            val latestState = getState(serverId)
            val map = LinkedHashMap<String, PlayerRecord>()
            for (p in liveNames) {
                val meta = playerMeta[p.lowercase(Locale.ROOT)]
                map[keyFor(p)] = PlayerRecord(
                    name = p,
                    isOnline = true,
                    onlineSince = latestState.onlineSinceMap[p],
                    pingMs = meta?.first ?: -1,
                    clientVersion = meta?.second ?: "",
                    dimension = meta?.third ?: ""
                )
            }
            fun merge(name: String, transform: (PlayerRecord) -> PlayerRecord) {
                val key = keyFor(name)
                val cur = map[key] ?: PlayerRecord(name = name)
                map[key] = transform(cur)
            }

            inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val n = o.optString("name")
                    if (n.isEmpty()) continue
                    val lvl = o.optInt("level", 4)
                    if (!onlineMode) {
                        // In offline mode, UUID is MD5("OfflinePlayer:" + exactCaseName),
                        // so "jugador" in ops.json does NOT grant OP to online "JugaDor".
                        val exactOnline = liveNames.firstOrNull { it == n }
                        val wrongCaseOnline = if (exactOnline == null) {
                            liveNames.firstOrNull { it.equals(n, true) }
                        } else null
                        if (wrongCaseOnline != null) {
                            val onlineKey = keyFor(wrongCaseOnline)
                            val curOnline = map[onlineKey]
                            if (curOnline != null && !curOnline.isOp) {
                                map[onlineKey] = curOnline.copy(opCaseMismatch = true, opStoredName = n)
                            }
                        }
                    }
                    merge(n) { it.copy(isOp = true, opLevel = lvl, opCaseMismatch = false, opStoredName = null) }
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

    private fun fetchPlayerMeta(inst: RunningInstance): Map<String, Triple<Int, String, String>> {
        val resp = inst.controlClient?.request(
            "run",
            mapOf("line" to "soulshale players", "source" to "admin"),
            timeoutMs = 2000
        ) ?: return emptyMap()
        if (!resp.optBoolean("ok", false)) return emptyMap()
        val arr = resp.optJSONArray("feedback") ?: return emptyMap()
        val lines = (0 until arr.length()).map { arr.optString(it) }
        return parseSoulshalePlayersOutput(lines)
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
        val rawChargeMah = when {
            rawCharge > 50_000 -> rawCharge / 1000
            rawCharge in 100..50_000 -> rawCharge
            else -> 0
        }

        val rawNow = try { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Int.MIN_VALUE } catch (_: Exception) { Int.MIN_VALUE }
        val rawAvg = try { bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE) ?: Int.MIN_VALUE } catch (_: Exception) { Int.MIN_VALUE }

        var remainingMah: Int
        var fullMah: Int
        var currentMa: Int
        var remainingMin = -1
        var measuredLive = false
        var methodLabel: String

        synchronized(dischargeSamplesMa) {
            // Detect Xiaomi/Qualcomm fuel gauges (e.g. Redmi Note 8T pmi632) where
            // BATTERY_PROPERTY_CHARGE_COUNTER reports learned FULL capacity (~3963 mAh)
            // instead of remaining charge.
            if (rawChargeMah > 0 && pct in 1..100) {
                if (lastChargeCounterPct in 1..100 && lastChargeCounterPct != pct && rawChargeMah == lastChargeCounterMah) {
                    chargeCounterIsFullCapacity = true
                }
                val maxPlausibleRemaining = (designCapacityMah * (pct + 3)) / 100
                if (pct <= 98 && rawChargeMah > maxPlausibleRemaining &&
                    rawChargeMah in (designCapacityMah * 60 / 100)..(designCapacityMah * 125 / 100)
                ) {
                    chargeCounterIsFullCapacity = true
                }
                lastChargeCounterMah = rawChargeMah
                lastChargeCounterPct = pct
            }

            val capPair = resolveBatteryCapacityMah(
                pct = pct,
                rawChargeMah = rawChargeMah,
                designCapacityMah = designCapacityMah,
                chargeCounterIsFullCapacity = chargeCounterIsFullCapacity
            )
            remainingMah = capPair.first
            fullMah = capPair.second

            // Sticky µA vs mA normalization (prevents low trickle µA values like 5000 µA
            // from ever being misread as 5000 mA).
            if (isMicroAmpReading(rawNow) || isMicroAmpReading(rawAvg)) {
                detectedMicroAmps = true
            }
            val nowMa = normalizeCurrentToMa(rawNow, detectedMicroAmps)
            val avgSensorMa = normalizeCurrentToMa(rawAvg, detectedMicroAmps)
            currentMa = when {
                !plugged && avgSensorMa in 25..4500 -> avgSensorMa
                nowMa > 0 -> nowMa
                else -> avgSensorMa
            }

            val nowMs = System.currentTimeMillis()
            if (wasPlugged && !plugged) {
                unpluggedAtMs = nowMs
                dischargeSamplesMa.clear()
                dischargeTrackStartPct = pct
                dischargeTrackStartMs = nowMs
            }
            wasPlugged = plugged

            val serverActive = running.isNotEmpty()
            if (!plugged) {
                if (dischargeTrackStartPct < 0 || pct > dischargeTrackStartPct) {
                    dischargeTrackStartPct = pct
                    dischargeTrackStartMs = nowMs
                }
                val settled = (nowMs - unpluggedAtMs) >= 10_000L
                val sampleMa = when {
                    avgSensorMa in 25..4500 -> avgSensorMa
                    nowMa in 25..4500 -> nowMa
                    else -> 0
                }
                if (settled && sampleMa in 25..4500) {
                    dischargeSamplesMa.addLast(sampleMa)
                    while (dischargeSamplesMa.size > 60) dischargeSamplesMa.removeFirst()
                    val smoothed = trimmedMeanMa(dischargeSamplesMa)
                    if (smoothed >= 25) {
                        lastMeasuredDischargeMa = smoothed
                        if (dischargeSamplesMa.size >= 8) {
                            if (serverActive) prefs.measuredDischargeMaActive = smoothed
                            else prefs.measuredDischargeMaIdle = smoothed
                        }
                    }
                }

                val smoothedMa = if (dischargeSamplesMa.isNotEmpty()) trimmedMeanMa(dischargeSamplesMa) else 0
                val mahBasedMin = if (smoothedMa >= 25 && remainingMah > 0) {
                    ((remainingMah.toLong() * 60L) / smoothedMa).toInt().coerceAtLeast(1)
                } else -1

                val elapsedMin = (nowMs - dischargeTrackStartMs) / 60_000.0
                val dropped = dischargeTrackStartPct - pct
                val pctBasedMin = if (dropped >= 2 && elapsedMin >= 4.0) {
                    ((pct * elapsedMin) / dropped).toInt().coerceAtLeast(1)
                } else -1

                when {
                    mahBasedMin > 0 && pctBasedMin > 0 && dropped >= 3 && elapsedMin >= 8.0 -> {
                        remainingMin = (mahBasedMin + pctBasedMin) / 2
                        measuredLive = true
                        methodLabel = "Medido en vivo (mA + %)"
                    }
                    mahBasedMin > 0 -> {
                        remainingMin = mahBasedMin
                        measuredLive = true
                        methodLabel = "Medido en vivo"
                    }
                    pctBasedMin > 0 -> {
                        remainingMin = pctBasedMin
                        measuredLive = true
                        methodLabel = "Medido por caída de %"
                    }
                    else -> {
                        val calibratedMa = if (serverActive) prefs.measuredDischargeMaActive else prefs.measuredDischargeMaIdle
                        val refMa = if (calibratedMa in 30..4500) {
                            measuredLive = true
                            methodLabel = "Calibrado con este móvil"
                            calibratedMa
                        } else {
                            methodLabel = "Estimado (midiendo consumo…)"
                            fallbackBaselineMa(serverActive, screenSaverActive)
                        }
                        if (remainingMah > 0) {
                            remainingMin = ((remainingMah.toLong() * 60L) / refMa).toInt().coerceAtLeast(1)
                        }
                    }
                }
            } else {
                dischargeTrackStartPct = -1
                val calibratedMa = when {
                    serverActive && prefs.measuredDischargeMaActive in 30..4500 -> prefs.measuredDischargeMaActive
                    !serverActive && prefs.measuredDischargeMaIdle in 30..4500 -> prefs.measuredDischargeMaIdle
                    lastMeasuredDischargeMa in 30..4500 -> lastMeasuredDischargeMa
                    else -> 0
                }
                val refMa = if (calibratedMa > 0) {
                    measuredLive = true
                    methodLabel = "Calibrado con este móvil"
                    calibratedMa
                } else {
                    methodLabel = "Estimado (desenchufa para calibrar)"
                    fallbackBaselineMa(serverActive, screenSaverActive)
                }
                if (remainingMah > 0) {
                    remainingMin = ((remainingMah.toLong() * 60L) / refMa).toInt().coerceAtLeast(1)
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
            batteryChargeMah = remainingMah,
            batteryFullMah = fullMah,
            batteryRemainingMin = remainingMin,
            batteryMeasuredLive = measuredLive,
            batteryMethod = methodLabel,
            localIp = findLocalIp()
        )
    }

    fun estimateServerPowerCost(
        priceEurKwh: Double = prefs.electricityPriceEurKwh.toDouble(),
        hoursPerDay: Int = prefs.electricityHoursPerDay,
        assumeDimmed: Boolean = prefs.electricityAssumeDimmed
    ): PowerCostEstimate {
        val calibrated = prefs.measuredDischargeMaActive in 30..4500
        val drawMa = if (calibrated) {
            prefs.measuredDischargeMaActive
        } else {
            // Typical Redmi Note 8T + Soulshale 2-8 players (mixed idle/active):
            // ~320 mA with screen dimmed ("Pantalla"), ~500 mA with LCD screen on.
            if (assumeDimmed) 320 else 500
        }
        return computePowerCost(drawMa, priceEurKwh, hoursPerDay, calibrated)
    }

    private fun readDesignCapacityMah(): Int {
        return try {
            val cls = Class.forName("com.android.internal.os.PowerProfile")
            val ctor = cls.getConstructor(Context::class.java)
            val profile = ctor.newInstance(context)
            val m = cls.getMethod("getBatteryCapacity")
            val cap = (m.invoke(profile) as? Double)?.toInt() ?: 0
            if (cap in 1500..15000) cap else 4000
        } catch (_: Throwable) {
            4000
        }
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

    private fun nowTime(): String = timeFmt.get()?.format(Date()) ?: "--:--"

    companion object {
        const val LOW_BATTERY_THRESHOLD_PCT = 10
        const val LOW_BATTERY_ALERT_INTERVAL_MS = 10 * 60 * 1000L
        const val SOULSHALE_RESTART_EXIT_CODE = 75
        const val WATCHDOG_MAX_RESTARTS = 3
        const val WATCHDOG_WINDOW_MS = 10 * 60 * 1000L
        private val validTargetRegex = Regex("^[A-Za-z0-9_.:-]{1,45}$")
        private val chatLogRegex = Regex("""^(?:<[^>]+>\s|\[[^\]]+\]\s+<[^>]+>\s)""")

        fun isValidCommandTarget(target: String): Boolean = validTargetRegex.matches(target)

        fun isPlayerChatLogLine(cleanLine: String): Boolean = chatLogRegex.containsMatchIn(cleanLine.trim())

        fun shouldTriggerCriticalShutdown(
            criticalThresholdPct: Int,
            isOnline: Boolean,
            plugged: Boolean,
            pct: Int
        ): Boolean {
            if (criticalThresholdPct <= 0 || !isOnline || plugged) return false
            return pct in 1..criticalThresholdPct
        }

        fun evaluateThermalAction(
            enabled: Boolean,
            currentlyThrottled: Boolean,
            tempC: Float,
            thresholdC: Float
        ): String {
            if (!tempC.isFinite() || !thresholdC.isFinite()) return "NONE"
            if (!enabled) return if (currentlyThrottled) "RESTORE" else "NONE"
            return when {
                !currentlyThrottled && tempC >= thresholdC -> "THROTTLE"
                currentlyThrottled && tempC <= (thresholdC - 4.0f) -> "RESTORE"
                else -> "NONE"
            }
        }

        fun shouldWatchdogRestart(
            exitCode: Int,
            manualStop: Boolean,
            emergencyStop: Boolean,
            watchdogEnabled: Boolean,
            recentCrashCount: Int
        ): Boolean {
            if (!watchdogEnabled || manualStop || emergencyStop || exitCode == 0) return false
            return recentCrashCount in 1..WATCHDOG_MAX_RESTARTS
        }

        fun parseSoulshalePlayersOutput(lines: List<String>): Map<String, Triple<Int, String, String>> {
            val out = LinkedHashMap<String, Triple<Int, String, String>>()
            val pingRx = Regex("""(\d+)\s*ms""", RegexOption.IGNORE_CASE)
            for (raw in lines) {
                val clean = raw.trim().removePrefix("•").removePrefix("-").removePrefix("*").trim()
                if (clean.isEmpty() || clean.startsWith("Players online", true) || clean.startsWith("Nobody", true)) continue
                val parts = clean.split("·", "|").map { it.trim() }.filter { it.isNotEmpty() }
                if (parts.size >= 2) {
                    val name = parts[0].replace(Regex("""\s*(?:\[OP]|\(OP\))$""", RegexOption.IGNORE_CASE), "").trim()
                    if (!name.matches(Regex("^[A-Za-z0-9_.]{1,32}$"))) continue
                    val ping = pingRx.find(parts[1])?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
                    val ver = parts.getOrNull(2) ?: ""
                    val dim = parts.getOrNull(3) ?: ""
                    out[name.lowercase(Locale.ROOT)] = Triple(ping, ver, dim)
                }
            }
            return out
        }

        private val entityPosRegex = Regex(
            """\[\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)[dDfF]?\s*,\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)[dDfF]?\s*,\s*(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)[dDfF]?\s*]"""
        )

        fun parseEntityPosOutput(lines: List<String>): Triple<Double, Double, Double>? {
            for (line in lines) {
                val m = entityPosRegex.find(line) ?: continue
                val x = m.groupValues[1].toDoubleOrNull() ?: continue
                val y = m.groupValues[2].toDoubleOrNull() ?: continue
                val z = m.groupValues[3].toDoubleOrNull() ?: continue
                return Triple(x, y, z)
            }
            return null
        }

        fun shouldAutoResumeAfterOutage(
            enabled: Boolean,
            wasRunningServerId: String?,
            hasRunningServers: Boolean,
            serverExists: Boolean
        ): Boolean {
            return enabled && !wasRunningServerId.isNullOrBlank() && !hasRunningServers && serverExists
        }

        fun evaluateHealthSeverity(
            value: Double,
            okCheck: (Double) -> Boolean,
            warnCheck: (Double) -> Boolean
        ): HealthStatus {
            return when {
                okCheck(value) -> HealthStatus.OK
                warnCheck(value) -> HealthStatus.WARN
                else -> HealthStatus.ERROR
            }
        }

        fun isHourInNightWindow(hour: Int, startHour: Int, endHour: Int): Boolean {
            val h = hour.coerceIn(0, 23)
            val s = startHour.coerceIn(0, 23)
            val e = endHour.coerceIn(0, 23)
            if (s == e) return false
            return if (s < e) h in s until e else (h >= s || h < e)
        }

        fun evaluateNightModeAction(
            enabled: Boolean,
            inWindow: Boolean,
            onlineCount: Int,
            currentlyActive: Boolean
        ): String {
            if (!enabled) return if (currentlyActive) "EXIT" else "NONE"
            return when {
                currentlyActive && (onlineCount > 0 || !inWindow) -> "EXIT"
                !currentlyActive && inWindow && onlineCount == 0 -> "ENTER"
                else -> "NONE"
            }
        }

        fun normalizeDimension(dim: String): String {
            val lower = dim.lowercase(Locale.ROOT)
            return when {
                lower.contains("nether") -> "the_nether"
                lower.contains("end") -> "the_end"
                else -> "overworld"
            }
        }

        fun shouldTriggerLowBatteryGuard(
            enabled: Boolean,
            isOnline: Boolean,
            plugged: Boolean,
            pct: Int,
            nowMs: Long,
            lastAlertMs: Long
        ): Boolean {
            if (!enabled || !isOnline || plugged) return false
            if (pct !in 1 until LOW_BATTERY_THRESHOLD_PCT) return false
            return lastAlertMs == 0L || (nowMs - lastAlertMs) >= LOW_BATTERY_ALERT_INTERVAL_MS
        }

        fun isMicroAmpReading(raw: Int): Boolean {
            if (raw == Int.MIN_VALUE || raw == 0) return false
            return kotlin.math.abs(raw) >= 15_000
        }

        fun normalizeCurrentToMa(raw: Int, detectedMicroAmps: Boolean): Int {
            if (raw == Int.MIN_VALUE || raw == 0) return 0
            val absVal = kotlin.math.abs(raw)
            return when {
                detectedMicroAmps || absVal >= 15_000 -> absVal / 1000
                absVal in 1..4500 -> absVal
                else -> absVal / 1000
            }
        }

        fun resolveBatteryCapacityMah(
            pct: Int,
            rawChargeMah: Int,
            designCapacityMah: Int,
            chargeCounterIsFullCapacity: Boolean
        ): Pair<Int, Int> {
            val safePct = pct.coerceIn(0, 100)
            val safeDesign = designCapacityMah.coerceIn(1500, 15000)
            if (rawChargeMah <= 0) {
                return ((safeDesign.toLong() * safePct) / 100L).toInt() to safeDesign
            }
            if (chargeCounterIsFullCapacity) {
                val full = rawChargeMah.coerceIn(1500, 15000)
                return ((full.toLong() * safePct) / 100L).toInt() to full
            }
            val maxPlausibleRemaining = (safeDesign * (safePct + 3)) / 100
            return if (safePct <= 98 && rawChargeMah > maxPlausibleRemaining &&
                rawChargeMah in (safeDesign * 60 / 100)..(safeDesign * 125 / 100)
            ) {
                val full = rawChargeMah
                ((full.toLong() * safePct) / 100L).toInt() to full
            } else if (rawChargeMah <= (safeDesign * 125 / 100)) {
                val full = if (safePct >= 20) {
                    ((rawChargeMah.toLong() * 100L) / safePct).toInt()
                        .coerceIn(safeDesign * 60 / 100, safeDesign * 115 / 100)
                } else {
                    safeDesign
                }
                rawChargeMah to full
            } else {
                ((safeDesign.toLong() * safePct) / 100L).toInt() to safeDesign
            }
        }

        fun trimmedMeanMa(samples: Collection<Int>): Int {
            if (samples.isEmpty()) return 0
            val sorted = samples.sorted()
            if (sorted.size < 6) return sorted.average().toInt()
            val trim = (sorted.size / 10).coerceAtLeast(1)
            return sorted.subList(trim, sorted.size - trim).average().toInt()
        }

        fun fallbackBaselineMa(serverActive: Boolean, screenDimmed: Boolean): Int {
            return when {
                serverActive && screenDimmed -> 320
                serverActive -> 500
                else -> 140
            }
        }

        fun computePowerCost(
            drawMa: Int,
            priceEurKwh: Double,
            hoursPerDay: Int,
            isCalibrated: Boolean
        ): PowerCostEstimate {
            val safeMa = drawMa.coerceIn(50, 5000)
            val safeHours = hoursPerDay.coerceIn(1, 24)
            val safePrice = if (priceEurKwh.isFinite()) priceEurKwh.coerceIn(0.0, 5.0) else 0.0
            // Nominal Li-Po operating voltage (~4.0 V) and realistic light-load charger efficiency
            // (~80 % at 1.5–3 W on a 67 W GaN/SMPS adapter + ~0.20 W quiescent overhead).
            val phoneWatts = (safeMa / 1000.0) * 4.0
            val wallWatts = (phoneWatts / 0.80) + 0.20
            val kwhDay = (wallWatts * safeHours) / 1000.0
            val kwhMonth = kwhDay * 30.0
            val eurDay = kwhDay * safePrice
            val eurMonth = kwhMonth * safePrice
            val eurYear = kwhDay * 365.0 * safePrice
            return PowerCostEstimate(
                drawMa = safeMa,
                phoneWatts = phoneWatts,
                wallWatts = wallWatts,
                kwhPerDay = kwhDay,
                kwhPerMonth = kwhMonth,
                eurPerDay = eurDay,
                eurPerMonth = eurMonth,
                eurPerYear = eurYear,
                priceEurKwh = safePrice,
                hoursPerDay = safeHours,
                isCalibrated = isCalibrated
            )
        }

        fun translateCommandFeedback(cmd: String, feedback: List<String>): Pair<Boolean, String> {
            val raw = feedback.joinToString(" · ").trim()
            if (raw.isEmpty()) return true to "Comando aplicado: $cmd"
            val lower = raw.lowercase(Locale.ROOT)
            return when {
                lower.startsWith("error:") -> false to raw
                lower.contains("made ") && lower.contains("a server operator") -> {
                    val who = raw.substringAfter("Made ", "").substringBefore(" a server operator").trim()
                    true to if (who.isNotEmpty()) "$who ahora es operador (nivel 4)" else "Operador activado (nivel 4)"
                }
                lower.contains("no longer a server operator") -> {
                    val who = raw.substringAfter("Made ", "").substringBefore(" no longer").trim()
                    true to if (who.isNotEmpty()) "$who ya no es operador" else "Operador retirado"
                }
                lower.contains("already is an operator") || lower.contains("nothing changed") && cmd.startsWith("op ") -> {
                    true to "Ese jugador ya es operador"
                }
                lower.contains("not an operator") -> {
                    true to "Ese jugador no era operador"
                }
                lower.contains("added ") && lower.contains("to the whitelist") -> {
                    val who = raw.substringAfter("Added ", "").substringBefore(" to the whitelist").trim()
                    true to if (who.isNotEmpty()) "$who añadido a la lista blanca" else "Añadido a la lista blanca"
                }
                lower.contains("removed ") && lower.contains("from the whitelist") -> {
                    val who = raw.substringAfter("Removed ", "").substringBefore(" from the whitelist").trim()
                    true to if (who.isNotEmpty()) "$who quitado de la lista blanca" else "Quitado de la lista blanca"
                }
                lower.contains("already whitelisted") -> true to "Ya estaba en la lista blanca"
                lower.contains("unbanned ip ") || lower.contains("pardoned ip ") -> true to "IP desbaneada correctamente"
                lower.contains("banned ip ") -> true to "IP baneada correctamente"
                lower.contains("invalid ip address or unknown player") -> false to "IP inválida o jugador desconectado"
                lower.contains("that player does not exist") || lower.contains("no player was found") -> {
                    false to "Jugador no encontrado (revisa el nombre exacto o conéctate primero)"
                }
                lower.contains("unknown or incomplete command") || lower.contains("incorrect argument") -> {
                    false to "Error de comando: $raw"
                }
                else -> true to raw
            }
        }
    }
}
