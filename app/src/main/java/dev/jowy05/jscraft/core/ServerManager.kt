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
import dev.jowy05.jscraft.model.DirectState
import dev.jowy05.jscraft.model.HealthCheckItem
import dev.jowy05.jscraft.model.HealthStatus
import dev.jowy05.jscraft.model.IpBanRecord
import dev.jowy05.jscraft.model.LagInfo
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.PlayerPosition
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.PowerCostEstimate
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
        /** Por dónde se habla con él: `@nombre` en Soulshale y un archivo en los servidores con mods. */
        val socket: String,
        var pid: Int = -1,
        /** Sondeo y consultas rápidas. */
        @Volatile var controlClient: ControlSocketClient? = null,
        /** Órdenes del usuario: una lenta no debe congelar el sondeo. */
        @Volatile var commandClient: ControlSocketClient? = null,
        /** Guardar, copiar y exportar: pueden tardar minutos. */
        @Volatile var bulkClient: ControlSocketClient? = null,
        @Volatile var direct: DirectAccess? = null,
        /** Mira si se sigue llegando por un puerto que ya no debería estar abierto. */
        @Volatile var guard: DirectAccess? = null,
        /** Uno a uno: abrir y cerrar a los de fuera. */
        val outsideLock: Any = Any(),
        /** Los que están dentro y han entrado desde fuera de casa. */
        val outsiders: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        /** La última dirección que se le ha pedido al servicio del túnel. */
        @Volatile var askedName: String = TunnelNames.forEngine(config.tunnelName),
        /** La dirección del túnel que hoy no le han querido dar. */
        @Volatile var refusedName: String? = null,
        /** El túnel puede estar abierto, o intentándolo. El motor lo abre al arrancar, menos sin comprobar las cuentas y sin haberlo aceptado. */
        @Volatile var tunnelAsked: Boolean = config.tunnelEnabled && (config.onlineMode || config.tunnelConfirmOffline),
        /** Minecraft dice que ha terminado de arrancar un poco antes de dejar entrar a nadie. */
        @Volatile var doorOpen: Boolean = false,
        val knocking: AtomicBoolean = AtomicBoolean(false),
        /** Jugadores que se han anunciado y aún no están en el mundo. */
        val arriving: AtomicInteger = AtomicInteger(0),
        /** Se está parando para volver a encenderlo. */
        @Volatile var restarting: Boolean = false,
        /** Minecraft ha dicho que no puede arrancar, pero su proceso no se ha cerrado. */
        @Volatile var startFailed: Boolean = false,
        @Volatile var reachedOnline: Boolean = false,
        @Volatile var pregenPausedByHeat: Boolean = false,
        val lag: LagTracker = LagTracker(),
        /** Memoria que se le dio al arrancar: el tope del móvil es para todos los servidores juntos. */
        val budgetMb: Int = 0,
        /** La primera muestra del histórico se guarda con los TPS medidos, no con unos supuestos. */
        @Volatile var firstSampleDue: Boolean = true,
        @Volatile var panicWorking: Boolean = false,
        /** Nombres que solo ha visto el sondeo: el motor los lista antes de que estén en el mundo. */
        @Volatile var seenOnlyByPoll: Set<String> = emptySet(),
        var pollTask: ScheduledFuture<*>? = null,
        var lastLowBatteryAlertMs: Long = 0L,
        @Volatile var manualStop: Boolean = false,
        @Volatile var emergencyStopping: Boolean = false,
        /** Sondeos seguidos sin respuesta; con el proceso vivo significa que el motor se ha colgado. */
        @Volatile var silentPolls: Int = 0,
        @Volatile var killedAsHung: Boolean = false,
        @Volatile var thermalThrottled: Boolean = false,
        @Volatile var nightModeActive: Boolean = false,
        @Volatile var shutdownAtMs: Long = 0L,
        @Volatile var idleShutdownMinutes: Int = 0,
        @Volatile var emptySinceMs: Long = 0L,
        @Volatile var warned15m: Boolean = false,
        @Volatile var warned5m: Boolean = false,
        @Volatile var warned1m: Boolean = false
    ) {
        val hasMods: Boolean get() = config.kind == ServerKind.MODS
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    // Un error en una tarea auxiliar no puede cerrar la app: se llevaría por delante el servidor.
    private val ioExec = Executors.newCachedThreadPool { task ->
        Thread(task, "jscraft-io").apply {
            isDaemon = true
            setUncaughtExceptionHandler { _, e -> android.util.Log.e("JSCraft", "Tarea fallida", e) }
        }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val states = ConcurrentHashMap<String, ServerRuntimeState>()
    private val running = ConcurrentHashMap<String, RunningInstance>()
    /** Servidores reservados entre pulsar «Iniciar» y tener el proceso: evita dos motores a la vez. */
    private val starting = ConcurrentHashMap.newKeySet<String>()
    /** Se pulsó «Detener» mientras se descargaba lo que hace falta para los mods. */
    private val cancelledStarts = ConcurrentHashMap.newKeySet<String>()
    /** Los que ya se han encendido desde que se abrió la app. */
    private val startedHere = ConcurrentHashMap.newKeySet<String>()
    private val pendingRestarts = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private val stateLock = Any()
    /** Servidores cuyo último cambio está de camino a la pantalla. */
    private val telling = ConcurrentHashMap.newKeySet<String>()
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
    private var pluggedPeakPct = -1
    private var unpluggedAtMs = 0L
    @Volatile
    private var lastAutoResumeAttemptMs = 0L
    @Volatile
    var screenSaverActive = false
    private val designCapacityMah: Int by lazy { readDesignCapacityMah() }

    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    // Un jugador Bedrock puede llamarse «.Nombre-ab12»: vale cualquier ASCII visible salvo separadores.
    private val playerNameRegex = Regex(PLAYER_NAME)
    private val joinedRegex = Regex("""^(?:($PLAYER_NAME)\[[^\]]+\]\s+logged in|($PLAYER_NAME)\s+joined the game$)""")
    private val leftRegex = Regex("""^(?:($PLAYER_NAME)\s+lost connection:|($PLAYER_NAME)\s+left the game$)""")
    private val listUuidPairRegex = Regex("""($PLAYER_NAME)\s*\([0-9a-fA-F-]{32,36}\)""")

    init {
        // También durante «reiniciando en 5 s»: nadie debe reservar sus ficheros justo entonces.
        repository.isServerActive = { id -> running.containsKey(id) || starting.contains(id) || pendingRestarts.containsKey(id) }
    }

    fun addListener(l: Listener) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun getState(serverId: String): ServerRuntimeState {
        return states[serverId] ?: ServerRuntimeState(
            serverId = serverId,
            maxPlayers = repository.loadServer(serverId)?.maxPlayers ?: 8,
            panicModeActive = ServerRepository.isValidServerId(serverId) && repository.loadPanic(serverId).active
        )
    }

    /** Lo que hay que dejar listo en la carpeta de un servidor antes de encenderlo. */
    @Volatile
    var beforeStart: (ServerConfig) -> Unit = {}

    /** Su dirección del túnel va con otra clave, y el motor solo la lee al arrancar. */
    @Volatile
    var needsOtherKey: (ServerConfig) -> Boolean = { false }

    fun hasRunningServers(): Boolean = running.isNotEmpty() || starting.isNotEmpty() || pendingRestarts.isNotEmpty()

    /** Encendidos o a punto: con mods, la primera descarga dura minutos. */
    fun activeServerIds(): List<String> = (running.keys + starting + pendingRestarts.keys).distinct()

    /** Todos los parones desde que arrancó el servidor en marcha. */
    fun lagTotals(serverId: String): LagInfo = running[serverId]?.lag?.total ?: LagInfo()

    /** Configuración con la que arrancó el servidor en marcha (los cambios esperan al reinicio). */
    fun runningConfig(serverId: String): ServerConfig? = running[serverId]?.config

    fun binaryFile(): File = File(context.applicationInfo.nativeLibraryDir, "libsoulshale.so")

    /** Java, Minecraft y Fabric para los servidores con mods. */
    val modsRuntime: ModsRuntime by lazy { ModsRuntime(context.filesDir, File(context.applicationInfo.nativeLibraryDir)) }

    /** Un archivo de la APK que Java tiene que poder leer. Con cada arranque se pone el de esta versión. */
    @Synchronized
    private fun fromApk(name: String): File {
        val file = File(context.filesDir, "puente/$name")
        file.parentFile!!.mkdirs()
        val tmp = File(file.parentFile, "nuevo.tmp")
        context.assets.open(name).use { i -> tmp.outputStream().use { i.copyTo(it) } }
        SafeFiles.moveReplacing(tmp, file)
        return file
    }

    /** Memoria de Java para un servidor con mods; lo que ocupa el proceso es algo más. */
    fun modsHeapMb(config: ServerConfig): Int {
        if (!config.autoMemory) return config.manualMemoryMb
        val tel = readDeviceTelemetry()
        val given = running.filterKeys { it != config.id }.values.sumOf { it.budgetMb }
        return ModsRuntime.recommendedHeapMb(tel.totalRamMb, tel.availRamMb, repository.countMods(repository.serverDir(config.id)), given)
    }

    fun computeAutoMemoryBudgetMb(): Int {
        val tel = readDeviceTelemetry()
        return DeviceTuning.memoryBudgetMb(tel.totalRamMb, tel.availRamMb, givenMb = running.values.sumOf { it.budgetMb })
    }

    fun startServer(serverId: String, safeMode: Boolean = false) {
        // Si Android cerró la app con el servidor encendido, una lista blanca puesta desde el juego no llegó a guardarse aquí.
        // En un reinicio sí se guardó, y lo que diga ahora la configuración se ha podido cambiar después.
        if (!running.containsKey(serverId) && startedHere.add(serverId) && prefs.wasServerRunningServerId == serverId) repository.keepWhitelistOn(serverId)
        val config = repository.loadServer(serverId) ?: run {
            pendingRestarts.remove(serverId)?.cancel(false)
            stopServiceIfIdle()
            return
        }
        val blocked = synchronized(repository.lifecycleLock) {
            if (running.containsKey(serverId) || !starting.add(serverId)) return
            cancelledStarts.remove(serverId)
            pendingRestarts.remove(serverId)?.cancel(false)
            repository.busyReason(serverId).also { if (it != null) starting.remove(serverId) }
        }
        if (blocked != null) {
            failStart(serverId, "No se puede iniciar todavía: $blocked", ServerStatus.STOPPED)
            stopServiceIfIdle()
            return
        }
        val bin = binaryFile()
        if (!bin.exists()) {
            starting.remove(serverId)
            failStart(serverId, "Binario Soulshale no encontrado en ${bin.absolutePath}")
            stopServiceIfIdle()
            return
        }
        val dir = repository.serverDir(serverId)
        val mods = config.kind == ServerKind.MODS
        val panic = repository.loadPanic(serverId).active

        val heapMb = if (mods) modsHeapMb(config) else 0
        val budgetMb = when {
            mods -> heapMb + ModsRuntime.overheadMb(repository.countMods(dir))
            config.autoMemory -> computeAutoMemoryBudgetMb()
            else -> config.manualMemoryMb
        }
        val nowStr = nowTime()
        val engineName = if (mods) "Minecraft con Fabric" else "Soulshale (${config.profile.key})"
        updateState(serverId) {
            ServerRuntimeState(
                serverId = serverId,
                status = ServerStatus.STARTING,
                startPercent = 5,
                startStep = if (mods) "Preparando el servidor…" else "Iniciando Soulshale…",
                maxPlayers = config.maxPlayers,
                panicModeActive = panic,
                activityEvents = listOf(ActivityEvent(nowStr, "Iniciando servidor", if (mods) "$heapMb MB para Java" else "RAM máx. $budgetMb MiB", "start")),
                consoleLines = listOf(ConsoleLine(nowStr, "Lanzando $engineName con $budgetMb MiB…"))
            )
        }

        try {
            repository.ensureSharedCacheLink(dir)
            repository.writeEngineFiles(config)
            // Arranca cerrado a los de fuera, y solo lo abre la entrada directa cuando ya está en línea.
            repository.setHomeOnly(serverId, true)
            // Ensure foreground service is running
            context.startForegroundService(Intent(context, ServerService::class.java).apply {
                action = ServerService.ACTION_START
                putExtra(ServerService.EXTRA_SERVER_NAME, config.name)
            })
        } catch (e: Exception) {
            // Desde Android 12 no se puede abrir el servicio con la app en segundo plano si no está
            // excluida del ahorro de batería. Antes esto cerraba la app.
            starting.remove(serverId)
            val background = e is IllegalStateException
            val msg = if (background) {
                "Android no deja iniciar el servidor en segundo plano. Abre JS-Craft o quítale el ahorro de batería (Modo kiosco)."
            } else {
                "No se pudo preparar el servidor: ${e.message}"
            }
            failStart(serverId, msg)
            if (background) adminAlerts.notifyStartBlocked(serverId, config.name)
            stopServiceIfIdle()
            return
        }
        prefs.lastActiveServerId = serverId
        prefs.wasServerRunningServerId = serverId

        ioExec.execute {
            try {
                beforeStart(config)
                repository.trimLogs(serverId)
                val socketSpec = if (mods) File(dir, BRIDGE_SOCKET).absolutePath else "@jscraft-$serverId"
                val pb = if (mods) modsProcess(serverId, config, dir, heapMb, socketSpec) else soulshaleProcess(config, bin, dir, budgetMb, socketSpec, safeMode)
                pb.directory(dir)
                pb.redirectErrorStream(true)

                val proc = pb.start()
                val pid = extractPid(proc)
                val stdin = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
                val inst = RunningInstance(config, proc, stdin, System.currentTimeMillis(), socketSpec, pid, budgetMb = budgetMb)
                running[serverId] = inst
                starting.remove(serverId)

                // Start stdout/stderr reader
                Thread({
                    readProcessOutput(serverId, inst)
                }, "jscraft-out-$serverId").apply {
                    isDaemon = true
                    start()
                }
                // «Detener» ha llegado mientras se lanzaba el proceso.
                if (cancelledStarts.remove(serverId)) stopServer(serverId)

                // Schedule periodic state/control-socket polling
                inst.pollTask = scheduler.scheduleWithFixedDelay(
                    {
                        // Una excepción aquí cancelaría el sondeo para siempre.
                        try {
                            pollInstance(serverId, inst)
                        } catch (_: Exception) {
                        }
                    },
                    1000,
                    2500,
                    TimeUnit.MILLISECONDS
                )
            } catch (e: Exception) {
                starting.remove(serverId)
                if (cancelledStarts.remove(serverId)) {
                    failStart(serverId, "Inicio cancelado", ServerStatus.STOPPED)
                    updateState(serverId) { it.copy(lastError = null) }
                } else {
                    failStart(serverId, if (e is java.io.IOException && mods) e.message ?: "Error al iniciar" else "Error al iniciar: ${e.message}")
                }
                stopServiceIfIdle()
            }
        }
    }

    private fun soulshaleProcess(config: ServerConfig, bin: File, dir: File, budgetMb: Int, socketSpec: String, safeMode: Boolean): ProcessBuilder {
        val args = mutableListOf(bin.absolutePath, "run", "--dir", dir.absolutePath)
        if (safeMode) args.add("--safeMode")
        return ProcessBuilder(args).apply {
            val env = environment()
            env["SOULSHALE_EULA"] = "true"
            env["SOULSHALE_COLOR"] = "never"
            env["SOULSHALE_ADMIN__CONTROL_SOCKET"] = socketSpec
            env["SOULSHALE_PERFORMANCE__BUDGET__MEMORY"] = budgetMb.toString()
            env["SOULSHALE_PERFORMANCE__BUDGET__CPU"] = "${config.computeThreads}.0"
            env["SOULSHALE_UPDATES__CHECK"] = "false"
            env["SOULSHALE_UPDATES__AUTO_UPDATE"] = "false"
            // Un plugin es un programa, y la app no los usa. Manda más que lo que diga el fichero.
            env["SOULSHALE_PLUGINS__ENABLED"] = "false"
            env["JSCRAFT_HOME_ONLY"] = repository.homeOnlyFile(config.id).absolutePath
            env["HOME"] = dir.absolutePath
            env["TMPDIR"] = context.cacheDir.absolutePath
        }
    }

    /** La primera vez descarga Java y Minecraft, que son para todos los servidores con mods. Puede tardar minutos. */
    private fun modsProcess(serverId: String, config: ServerConfig, dir: File, heapMb: Int, socketSpec: String): ProcessBuilder {
        // Minecraft lo mira al final, después de minutos cargando mods.
        if (portTaken(config.javaPort)) throw java.io.IOException("El puerto ${config.javaPort} ya lo usa otra app o servidor. Cámbialo en Conexión.")
        val cancelled = { serverId in cancelledStarts }
        if (!modsRuntime.isReady()) {
            var last = 0L
            modsRuntime.install(cancelled) { p ->
                val now = System.currentTimeMillis()
                if (now - last < 400 && p.done != p.total) return@install
                last = now
                val pct = if (p.total > 0) (p.done * 100 / p.total).toInt().coerceIn(0, 100) else -1
                val text = if (pct >= 0) "${p.step} · $pct %" else p.step
                updateState(serverId) { it.copy(startPercent = if (pct >= 0) 5 + pct / 2 else it.startPercent, startStep = text) }
                ServerService.updateNotification(context, config.name, text)
            }
        }
        if (cancelled()) throw java.io.IOException("Inicio cancelado")
        File(socketSpec).delete()
        // El mod de la app que contesta desde dentro del servidor.
        val command = modsRuntime.command(dir, heapMb, fromApk("puente.jar")).toMutableList()
        // Después del programa y de la carpeta de Java van las opciones.
        command.addAll(
            2, listOf(
                "-Djsc.socket=$socketSpec",
                "-Djsc.home=${repository.homeOnlyFile(serverId).absolutePath}",
                "-Djsc.backup.minutes=${config.backupIntervalMin}",
                "-Djsc.backup.keep=${config.backupKeep}",
                // El Java que hay para Android es de agosto. Con esto, quien se meta en medio no puede hacerse pasar por Mojang: la lista de
                // autoridades de hoy, y sin la versión de TLS que tiene el fallo (CVE-2026-114940).
                "-Djavax.net.ssl.trustStore=${fromApk("java-cacerts").absolutePath}",
                "-Djdk.tls.client.protocols=TLSv1.3"
            )
        )
        return ProcessBuilder(command).apply { environment().putAll(modsRuntime.environment(dir, context.cacheDir)) }
    }

    private fun portTaken(port: Int): Boolean = try {
        java.net.ServerSocket().use {
            it.reuseAddress = true // las conexiones que se acaban de cerrar no cuentan
            it.bind(InetSocketAddress(port))
        }
        false
    } catch (_: java.io.IOException) {
        true
    }

    private fun failStart(serverId: String, message: String, status: ServerStatus = ServerStatus.ERROR) {
        val t = nowTime()
        updateState(serverId) {
            it.copy(
                status = status,
                lastError = message,
                consoleLines = (it.consoleLines + ConsoleLine(t, message)).takeLast(250)
            )
        }
    }

    /** Conexión propia para cada uso: el motor atiende en serie lo que llega por una misma conexión. */
    private fun commandClient(inst: RunningInstance): ControlSocketClient? = synchronized(inst) {
        inst.commandClient?.takeIf { it.isConnected() }
            ?: newClient(inst)?.also { inst.commandClient = it }
    }

    private fun bulkClient(inst: RunningInstance): ControlSocketClient? = synchronized(inst) {
        inst.bulkClient?.takeIf { it.isConnected() }
            ?: newClient(inst)?.also { inst.bulkClient = it }
    }

    private fun newClient(inst: RunningInstance): ControlSocketClient? =
        ControlSocketClient(inst.socket, onEvent = {}, onDisconnect = {}).takeIf { it.connect() }

    /** Ejecuta una orden sin mostrarla en la consola. Devuelve sus mensajes, o `null` si no contestó. */
    private fun quietCommand(inst: RunningInstance, line: String, timeoutMs: Long = 8000): List<String>? {
        val resp = commandClient(inst)
            ?.request("run", mapOf("line" to line, "source" to "admin"), timeoutMs) ?: return null
        if (!resp.optBoolean("ok", false)) return listOf("Error: ${resp.optString("error")}")
        val arr = resp.optJSONArray("feedback") ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it) }
    }

    /** Igual que [quietCommand], diciendo si la orden hizo efecto. */
    private fun quietOk(inst: RunningInstance, line: String): Pair<Boolean, String> {
        val fb = quietCommand(inst, line) ?: return false to "El motor no contesta (puede estar ocupado)"
        return translateCommandFeedback(line, fb)
    }

    private fun readProcessOutput(serverId: String, inst: RunningInstance) {
        try {
            val reader = BufferedReader(InputStreamReader(inst.process.inputStream, Charsets.UTF_8))
            while (true) {
                val raw = reader.readLine() ?: break
                handleLogLine(serverId, raw.take(MAX_LOG_LINE))
            }
        } catch (_: Exception) {
        } finally {
            val code = try {
                // Con mods, a uno colgado se le deja guardar antes: si lo consigue sale con un 0, y no es una parada querida.
                inst.process.waitFor().let { if (it == 0 && inst.killedAsHung) KILLED_EXIT_CODE else it }
            } catch (_: Exception) {
                -1
            }
            inst.pollTask?.cancel(false)
            inst.controlClient?.close()
            inst.commandClient?.close()
            inst.bulkClient?.close()
            // Antes de darlo por parado: si alguien lo enciende en ese momento, tiene que leer ya lo que cambió el motor.
            repository.syncWhitelistFromEngine(serverId, inst.config.whitelist)
            running.remove(serverId, inst)
            synchronized(inst) {
                inst.direct?.stop()
                inst.guard?.stop()
            }
            recordLastLags(serverId, inst)
            // El motor avisa «stopping» también cuando se cae: solo cuenta como parada la que se pidió.
            val wasStopping = inst.manualStop || inst.emergencyStopping
            val nowMs = System.currentTimeMillis()
            val isScheduledRestart = inst.restarting || code == SOULSHALE_RESTART_EXIT_CODE && !inst.manualStop && !inst.emergencyStopping
            // (De 128 en adelante lo mató una señal, casi siempre Android por falta de memoria: eso sí se reintenta.)
            // Si un mod revienta al arrancar, Minecraft termina con un 0, como si se hubiera apagado bien.
            val failedStart = !inst.reachedOnline && !wasStopping && !isScheduledRestart && (inst.startFailed || code in 1..127 || code == 0 && inst.hasMods)
            // `/stop` desde la consola o el juego también es una parada querida. Y si con esos mods no arranca, no se va a volver a
            // intentar cada vez que haya Wi-Fi: son minutos de procesador para acabar igual.
            if ((code == 0 || failedStart && inst.hasMods) && !isScheduledRestart && !inst.emergencyStopping && prefs.wasServerRunningServerId == serverId) {
                prefs.wasServerRunningServerId = null
            }
            val cleanStop = wasStopping || code == 0 && !failedStart
            val recentCrashes = recordAndCountCrashes(serverId, nowMs, !wasStopping && code != 0 && !isScheduledRestart)
            // Si nunca llegó a estar en línea es un ajuste o un puerto: reintentar no lo arregla.
            val willWatchdogRestart = !isScheduledRestart && !failedStart && shouldWatchdogRestart(
                exitCode = code,
                manualStop = wasStopping,
                emergencyStop = inst.emergencyStopping,
                watchdogEnabled = prefs.watchdogAutoRestart,
                recentCrashCount = recentCrashes
            )
            val t = nowTime()
            // Si lo ha matado Android, lo que diga el registro no es la causa.
            val modsFailure = if (inst.hasMods && !cleanStop && !inst.killedAsHung && (code < 128 || inst.startFailed)) modsFailure(serverId) else null
            updateState(serverId) { st ->
                val msg = when {
                    inst.restarting -> "Reiniciando…"
                    isScheduledRestart -> "Reinicio de Soulshale en curso…"
                    inst.emergencyStopping -> "Apagado de emergencia por batería crítica"
                    cleanStop -> "Servidor detenido"
                    failedStart && inst.hasMods -> "No ha podido arrancar: ${modsFailure ?: startFailureReason(st.consoleLines, code)}"
                    failedStart -> "El motor no pudo arrancar: ${startFailureReason(st.consoleLines, code)}"
                    willWatchdogRestart -> "${modsFailure ?: exitReason(code, inst.killedAsHung)} · reiniciando en 5 s ($recentCrashes/$WATCHDOG_MAX_RESTARTS)"
                    else -> modsFailure ?: exitReason(code, inst.killedAsHung)
                }
                val newStatus = when {
                    isScheduledRestart || willWatchdogRestart -> ServerStatus.STARTING
                    cleanStop -> ServerStatus.STOPPED
                    else -> ServerStatus.ERROR
                }
                st.copy(
                    status = newStatus,
                    onlineCount = 0,
                    onlinePlayers = emptyList(),
                    serverRamMb = 0,
                    tunnelAddress = "",
                    tunnelRelayMs = -1,
                    tunnelCaptchaUrl = null,
                    direct = null,
                    leftOpen = false,
                    thermalThrottled = false,
                    nightModeActive = false,
                    shutdownAtMs = 0L,
                    idleShutdownMinutes = 0,
                    activeBossBar = BossBarState(),
                    silentSinceMs = 0L,
                    pregen = null,
                    crashRestartCount = if (willWatchdogRestart) recentCrashes else st.crashRestartCount,
                    lastError = if (cleanStop || isScheduledRestart) null else msg,
                    activityEvents = (listOf(ActivityEvent(t, msg, kind = "stop")) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, msg)).takeLast(250)
                )
            }
            if (isScheduledRestart || willWatchdogRestart) {
                // Se puede cancelar con «Detener» mientras espera.
                pendingRestarts[serverId] = scheduler.schedule(
                    { if (pendingRestarts.containsKey(serverId)) startServer(serverId) },
                    if (isScheduledRestart) 2L else 5L,
                    TimeUnit.SECONDS
                )
            } else {
                stopServiceIfIdle()
            }
        }
    }

    /** Un mod que falla deja cientos de líneas detrás de la que importa: se busca en el registro entero, no en la consola. */
    private fun modsFailure(serverId: String): String? {
        val log = File(repository.serverDir(serverId), "logs/latest.log")
        val lines = try {
            log.useLines { it.take(20_000).toList() }
        } catch (_: Exception) {
            emptyList()
        }
        val titles = repository.listMods(repository.serverDir(serverId)).filter { !it.file.name.endsWith(ServerRepository.MOD_OFF) }.associate { it.id to it.title }
        // Lo que escriben los jugadores no puede explicar una caída.
        val own = (lines + getState(serverId).consoleLines.map { it.text }).filterNot { isPlayerChatLogLine(it.replace(EngineLog.PREFIX, "")) }
        return ModsLog.failure(own, titles)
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
        val clean = raw.replace(EngineLog.PREFIX, "").trim()
        if (clean.isEmpty()) return
        val t = nowTime()
        if (!EngineLog.isOwn(raw)) {
            updateState(serverId) { it.copy(consoleLines = (it.consoleLines + ConsoleLine(t, clean)).takeLast(250)) }
            return
        }
        val isChat = isPlayerChatLogLine(clean)

        // Del túnel solo se hace caso a lo que se ha pedido: con mods, un jugador puede colar en el registro una línea que lo parezca.
        val tunnel = running[serverId]?.tunnelAsked == true
        val captcha = if (tunnel) EngineLog.captchaUrl(clean) else null
        val tunnelMatch = if (tunnel) EngineLog.tunnelAddress(clean) else null
        val tunnelEnded = tunnel && EngineLog.tunnelEnded(clean)
        val joinedMatch = if (!isChat) joinedRegex.find(clean) else null
        val joined = joinedMatch?.groupValues?.getOrNull(1)?.ifEmpty { null }
            ?: joinedMatch?.groupValues?.getOrNull(2)?.ifEmpty { null }
        val leftMatch = if (!isChat) leftRegex.find(clean) else null
        val left = leftMatch?.groupValues?.getOrNull(1)?.ifEmpty { null }
            ?: leftMatch?.groupValues?.getOrNull(2)?.ifEmpty { null }
        running[serverId]?.let { inst ->
            if (left != null) inst.outsiders.remove(left)
            val (name, ip) = (if (isChat) null else EngineLog.cameFrom(clean)) ?: return@let
            // Sin cuentas, Minecraft admite cualquier signo en el nombre. Con algunos no se le vería en la app, ni se le podría echar desde ella.
            if (!playerNameRegex.matches(name)) ioExec.execute {
                repeat(ODD_NAME_ATTEMPTS) {
                    quietCommand(inst, "kick ${target(name)} Ese nombre no vale en este servidor")
                    Thread.sleep(AWAY_WAIT_MS)
                }
            }
            if (!OutsideWorld.isOutside(ip)) return@let
            inst.outsiders.add(name)
            // Ya estaba llamando cuando se ha cerrado.
            if (inst.direct == null && !inst.tunnelAsked) sendOutsidersAway(serverId, inst)
        }
        val relayMs = if (tunnel) EngineLog.tunnelRelayMs(clean) else null
        if (tunnelMatch != null) ioExec.execute { repository.keepGivenAddress(serverId, tunnelMatch) }
        // Hoy no se puede estrenar la suya: mejor con la que da el servicio que sin ninguna.
        if (tunnel && EngineLog.noMoreNamesToday(clean)) running[serverId]?.let { inst ->
            ioExec.execute {
                synchronized(inst.outsideLock) {
                    if (!inst.tunnelAsked) return@execute
                    inst.refusedName = inst.askedName
                    quietCommand(inst, "soulshale tunnel name")
                    quietCommand(inst, if (inst.config.onlineMode) "soulshale tunnel on" else "soulshale tunnel on confirm")
                }
            }
        }
        // Minecraft lo escribe y termina; pero si un mod había dejado un hilo abierto, se queda ahí para siempre.
        if (clean.startsWith("Failed to start the minecraft server")) running[serverId]?.takeIf { it.hasMods && !it.reachedOnline }?.let { inst ->
            scheduler.schedule({
                if (running[serverId] === inst) {
                    inst.startFailed = true
                    killEngine(inst)
                }
            }, FAILED_START_S, TimeUnit.SECONDS)
        }

        // Ha salido con otra dirección: el servicio la da a veces sin decir por qué no le da la suya. Volver a pedirla no sirve de nada.
        val refused = if (tunnelMatch == null) null else running[serverId]?.askedName?.takeIf { it.isNotEmpty() && TunnelNames.address(it) != tunnelMatch }
        if (refused != null) running[serverId]?.refusedName = refused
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
                    tunnelProblem = if (refused == null) null else st.tunnelProblem ?: "El servicio no le ha dado esa dirección. De momento sale con otra.",
                    activityEvents = (listOf(
                        ActivityEvent(t, "Túnel conectado", tunnelMatch, "tunnel", tunnelMatch)
                    ) + next.activityEvents).take(60)
                )
            }
            if (relayMs != null) {
                next = next.copy(tunnelRelayMs = relayMs)
            }
            if (tunnelEnded) {
                next = next.copy(
                    tunnelAddress = "",
                    tunnelRelayMs = -1,
                    tunnelCaptchaUrl = null,
                    tunnelProblem = EngineLog.tunnelStopReason(clean),
                    activityEvents = (listOf(
                        ActivityEvent(t, "Túnel desconectado", EngineLog.tunnelStopReason(clean), "tunnel")
                    ) + next.activityEvents).take(60)
                )
            }
            if (joined != null && next.onlinePlayers.none { it.equals(joined, true) }) {
                next = withJoinedPlayer(serverId, next, joined, t)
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
            if (EngineLog.isDone(clean) && next.status != ServerStatus.ONLINE) {
                val inst = running[serverId]
                if (inst?.hasMods == true && !inst.doorOpen) {
                    next = next.copy(startPercent = 98, startStep = "Abriendo la puerta a los jugadores…")
                    knock(serverId, inst)
                } else {
                    next = nowOnline(serverId, next, t)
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
                // Con mods salen cientos de líneas en inglés: solo se cuentan los pasos que dicen algo.
                next = if (running[serverId]?.hasMods == true) {
                    ModsLog.step(clean)?.let { (p, text) -> next.copy(startPercent = maxOf(p, next.startPercent), startStep = text) } ?: next
                } else {
                    next.copy(startPercent = pct, startStep = step)
                }
            }
            if (clean == "Saved the game") {
                next = next.copy(
                    activityEvents = (listOf(
                        ActivityEvent(t, "Mundo guardado", kind = "save")
                    ) + next.activityEvents).take(60)
                )
            }
            EngineLog.backupFile(clean)?.let { next = withBackup(next, t, it) }
            EngineLog.backupFailure(clean)?.let { next = withFailedBackup(serverId, next, t, it) }
            EngineLog.behindMs(clean)?.let { next = withLag(serverId, next, t, lateMs = it) }
            EngineLog.terrainWaitMs(clean)?.let { next = withLag(serverId, next, t, terrainMs = it) }
            EngineLog.pregenProgress(clean)?.let { next = next.copy(pregen = it.copy(atMs = System.currentTimeMillis())) }
            if (clean == "Stopping server" && next.status == ServerStatus.ONLINE) next = next.copy(status = ServerStatus.STOPPING, silentSinceMs = 0L)
            EngineLog.pregenEnded(clean)?.let { disk ->
                val event = if (disk.isEmpty()) ActivityEvent(t, "Pregeneración cancelada", kind = "save")
                // Al acabar, lo generado puede estar todavía sin pasar a los archivos del mundo, y el motor cuenta solo esos.
                else ActivityEvent(t, "Terreno generado", if (disk == "0 B") "" else "$disk en disco", "save")
                next = next.copy(pregen = null, activityEvents = (listOf(event) + next.activityEvents).take(60))
            }
            next
        }
    }

    private fun nowOnline(serverId: String, st: ServerRuntimeState, t: String): ServerRuntimeState {
        running[serverId]?.let { inst ->
            inst.reachedOnline = true
            ioExec.execute {
                applySaved(serverId, inst, justStarted = true)?.let { note(serverId, "Desde fuera todavía no se entra", it) }
                moveWaiting(serverId, inst)
                inviteGuests(serverId, inst)
                // El motor guarda la barra con el mundo; la app empieza sin ninguna.
                quietCommand(inst, "bossbar remove jscraft:announce")
            }
        }
        return st.copy(
            status = ServerStatus.ONLINE,
            startPercent = 100,
            startStep = "En línea",
            activityEvents = (listOf(ActivityEvent(t, "Servidor iniciado", kind = "start")) + st.activityEvents).take(60)
        )
    }

    private fun note(serverId: String, title: String, detail: String) =
        updateState(serverId) { it.copy(activityEvents = (listOf(ActivityEvent(nowTime(), title, detail, "tunnel")) + it.activityEvents).take(60)) }

    /** Si el servidor ha hecho caso a [line]. `null`: no ha contestado o se está parando, que no quiere decir que no valga. */
    private fun accepts(inst: RunningInstance, line: String): Boolean? =
        quietCommand(inst, line)?.takeIf { it.firstOrNull()?.startsWith("Error:") != true }?.let { translateCommandFeedback(line, it).first }

    /** Veta a los que lo estaban con el otro Modo Online, y después apunta a los de la lista blanca. Quien no tenga cuenta con ese nombre sigue esperando. */
    private fun moveWaiting(serverId: String, inst: RunningInstance) {
        val dir = repository.serverDir(serverId)
        val bans = PlayerIdentities.waiting(dir, PlayerIdentities.BANS)
        val banned = bans.filter { accepts(inst, "ban ${it.name} ${it.reason}".trim()) == true }.map { it.name }
        settle(dir, PlayerIdentities.BANS, banned)
        // En las dos listas: hasta que no esté vetado no se le apunta.
        val loose = bans.map { it.name }.filter { it !in banned }
        val people = PlayerIdentities.waiting(dir, PlayerIdentities.WHITELIST).map { it.name }.filter { name -> loose.none { it.equals(name, true) } }
        val listed = people.filter { accepts(inst, "whitelist add $it") == true }
        settle(dir, PlayerIdentities.WHITELIST, listed)
        val left = people - listed.toSet()
        if (left.isNotEmpty() && running[serverId] === inst && !inst.manualStop) {
            note(serverId, "No se encuentra la cuenta de ${ModsLog.listed(left)}", "Con el Modo Online encendido no pueden entrar. Se vuelve a mirar cada vez que se enciende el servidor.")
        }
    }

    /** Estaba vetado con el otro Modo Online y el servidor no sabía su cuenta. Ahora que ha entrado, sí. */
    private fun banIfWaiting(serverId: String, inst: RunningInstance, name: String): Boolean {
        val dir = repository.serverDir(serverId)
        val ban = PlayerIdentities.waiting(dir, PlayerIdentities.BANS).firstOrNull { it.name.equals(name, true) } ?: return false
        if (accepts(inst, "ban $name ${ban.reason}".trim()) != true) return false
        settle(dir, PlayerIdentities.BANS, listOf(name))
        return true
    }

    /** Sin sitio para apuntarlo no pasa nada: se le vuelve a apuntar la próxima vez. */
    private fun settle(dir: File, list: String, names: List<String>) = try {
        PlayerIdentities.settle(dir, list, names)
    } catch (_: java.io.IOException) {
    }

    /** El dueño quita a alguien de una lista. Quien espera a que se sepa su cuenta no está en las del servidor, que contesta que no hay nada que quitar. */
    private fun forgetRemoved(serverId: String, line: String) {
        val words = line.trim().removePrefix("minecraft:").split(Regex("\\s+"))
        val (list, name) = when {
            words.size > 1 && words[0] == "pardon" -> PlayerIdentities.BANS to words[1]
            words.size > 2 && words[0] == "whitelist" && words[1] == "remove" -> PlayerIdentities.WHITELIST to words[2]
            else -> return
        }
        try {
            PlayerIdentities.forget(repository.serverDir(serverId), list, name)
        } catch (_: java.io.IOException) {
        }
    }

    /** Apunta en la lista blanca a los que se escribieron al crear el servidor. Los que no se han podido mirar se quedan para el siguiente arranque. */
    private fun inviteGuests(serverId: String, inst: RunningInstance) {
        val names = repository.loadServer(serverId)?.guests.orEmpty()
        if (names.isEmpty()) return
        val answers = names.associateWith { accepts(inst, "whitelist add $it") }
        val done = answers.filterValues { it == true }.keys
        val refused = answers.filterValues { it == false }.keys
        // Parado a mitad: los que faltan no tienen la culpa.
        val stopped = running[serverId] !== inst || inst.manualStop
        // El motor dice lo mismo de un nombre que no existe que de uno que no ha podido mirar por falta de internet.
        val wrong = if (stopped || refused.isEmpty() || done.isEmpty() && outsideWorld.myIp() == null) emptySet() else refused
        rememberSetting(serverId) { it.copy(guests = it.guests - done - wrong) }
        if (stopped) return
        val left = names - done - wrong
        if (left.isNotEmpty()) note(serverId, "Falta por apuntar ${ModsLog.listed(left)}", "Se volverá a probar al encender el servidor.")
        if (wrong.isNotEmpty()) note(serverId, "No se ha podido apuntar a ${ModsLog.listed(wrong.toList())}", "Mira si está bien escrito y añádelo en Jugadores → Lista blanca.")
        if (done.isNotEmpty()) updateState(serverId) { it.copy(activityEvents = (listOf(ActivityEvent(nowTime(), "En la lista blanca", done.joinToString(", "), "join")) + it.activityEvents).take(60)) }
    }

    /** Llama a la puerta como lo haría un jugador, y hasta que no contesta no dice que está en línea. */
    private fun knock(serverId: String, inst: RunningInstance) {
        if (!inst.knocking.compareAndSet(false, true)) return
        ioExec.execute {
            val end = System.currentTimeMillis() + DOOR_WAIT_MS
            while (running[serverId] === inst && System.currentTimeMillis() < end && McPing.status("127.0.0.1", inst.config.javaPort) == null) Thread.sleep(400)
            updateState(serverId) { st ->
                if (running[serverId] !== inst || inst.manualStop) return@updateState st
                inst.doorOpen = true
                nowOnline(serverId, st, nowTime())
            }
        }
    }

    /** Se reintenta cada diez minutos: el aviso no se repite hasta que salga una. */
    private fun withFailedBackup(serverId: String, st: ServerRuntimeState, t: String, why: String): ServerRuntimeState {
        val last = st.activityEvents.firstOrNull { it.kind == "backup" || it.kind == "backup-failed" }
        // Al apagar a media copia también lo escribe, y eso no es un fallo.
        if (last?.kind == "backup-failed" || why.contains("stopping", true)) return st
        adminAlerts.notifyBackupFailed(serverId, running[serverId]?.config?.name ?: serverId, why)
        return st.copy(activityEvents = (listOf(ActivityEvent(t, "No se ha podido hacer la copia", why, "backup-failed")) + st.activityEvents).take(60))
    }

    /** De una copia avisan la respuesta a la orden y el registro del motor: se apunta una sola vez. */
    private fun withBackup(st: ServerRuntimeState, t: String, file: String): ServerRuntimeState =
        if (st.activityEvents.any { it.kind == "backup" && it.subtitle == file }) st
        else st.copy(activityEvents = (listOf(ActivityEvent(t, "Copia completada", file, "backup")) + st.activityEvents).take(60))

    /** El motor solo apunta un parón cada 15 s: los que se calla se cuentan por lo que tardó en contestar. */
    private fun noteLateAnswer(serverId: String, inst: RunningInstance, waitedMs: Long) {
        val askedAtMs = System.currentTimeMillis() - waitedMs
        // Si lo ha apuntado, esa línea llega a la vez que la respuesta y su cifra es mejor.
        scheduler.schedule({
            if (running[serverId] === inst && inst.reachedOnline && !inst.manualStop && !inst.lag.lateSince(askedAtMs)) {
                updateState(serverId) { st -> withLag(serverId, st, nowTime(), lateMs = waitedMs, guessed = true) }
            }
        }, 1500, TimeUnit.MILLISECONDS)
    }

    /** Apunta un parón. Los que van seguidos forman una racha y ocupan una sola línea en la actividad. */
    private fun withLag(
        serverId: String, st: ServerRuntimeState, t: String, lateMs: Long = 0L, terrainMs: Long = 0L, guessed: Boolean = false
    ): ServerRuntimeState {
        val inst = running[serverId] ?: return st
        val now = System.currentTimeMillis()
        val lag = inst.lag.add(lateMs, terrainMs, now, t, guessed)
        if (lag == st.lag) return st
        if (lateMs > 0 && inst.lag.alertDue(st.onlineCount, now)) adminAlerts.notifyLag(serverId, inst.config.name, lag)
        val same = if (lag.sinceMs == st.lag.sinceMs) st.activityEvents.firstOrNull { it.kind == "lag" } else null
        val events = st.activityEvents.filterNot { it === same }
        return st.copy(
            lag = lag,
            activityEvents = (listOf(ActivityEvent(t, LagTracker.title(lag), LagTracker.detail(lag), "lag")) + events).take(60)
        )
    }

    /** Apunta a quien acaba de entrar y lanza lo que toca: aviso, saludo, pánico y barra superior. */
    private fun withJoinedPlayer(serverId: String, st: ServerRuntimeState, name: String, t: String): ServerRuntimeState {
        val players = (st.onlinePlayers + name).distinct()
        val srvName = running[serverId]?.config?.name ?: serverId
        adminAlerts.notifyPlayerEvent(serverId, srvName, name, joined = true, players.size, st.maxPlayers)
        val refreshBar = st.activeBossBar.active
        ioExec.execute { receivePlayer(serverId, name, refreshBar) }
        return st.copy(
            onlinePlayers = players,
            onlineCount = players.size,
            onlineSinceMap = st.onlineSinceMap + (name to t),
            activityEvents = (listOf(ActivityEvent(t, "$name se ha conectado", kind = "join")) + st.activityEvents).take(60)
        )
    }

    /**
     * Espera a que [name] esté en el mundo. Se anuncia antes, en un móvil lento segundos antes, y lo que se le mande hasta entonces contesta que
     * sí y se pierde: el modo pánico, su modo de juego o el saludo.
     */
    private fun waitInWorld(serverId: String, inst: RunningInstance, name: String): Boolean {
        val end = System.currentTimeMillis() + IN_WORLD_WAIT_MS
        inst.arriving.incrementAndGet()
        try {
            while (running[serverId] === inst && !inst.manualStop && System.currentTimeMillis() < end) {
                // El motor contesta de una en una, unas veinte por segundo: si entran muchos a la vez, se pregunta menos por cada uno.
                Thread.sleep(IN_WORLD_STEP_MS + IN_WORLD_STEP_EACH_MS * inst.arriving.get())
                if (gameTypeOf(inst, name) != null) return true
                if (getState(serverId).onlinePlayers.none { it.equals(name, true) }) return false
            }
            return false
        } finally {
            inst.arriving.decrementAndGet()
        }
    }

    /** Lo que toca con quien acaba de llegar: el modo pánico, la barra de arriba y el saludo. */
    private fun receivePlayer(serverId: String, name: String, refreshBar: Boolean) {
        val inst = running[serverId] ?: return
        if (!waitInWorld(serverId, inst, name) || banIfWaiting(serverId, inst, name)) return
        applyPanicToJoined(serverId, inst, name)
        if (refreshBar) quietCommand(inst, "bossbar set jscraft:announce players @a")
        // Su pantalla tarda un momento más en quitar la de carga, y se perdería el saludo.
        Thread.sleep(GREETING_DELAY_MS)
        greetPlayer(serverId, inst, name)
    }

    /** Su modo de juego, o `null` si todavía no está en el mundo. */
    private fun gameTypeOf(inst: RunningInstance, name: String): String? = parseGameType(quietCommand(inst, "data get entity ${target(name)} playerGameType").orEmpty())

    /**
     * Pone la lista de conectados de acuerdo con la del motor. Un nombre nuevo no se apunta a la
     * primera: el motor lo lista un instante antes de que entre al mundo, y apuntarlo entonces se
     * saltaba el saludo, el aviso y el modo pánico (y las órdenes sobre él se perdían). Lo normal es
     * que lo anuncie el registro; si en la siguiente lectura no lo ha hecho, se apunta aquí.
     */
    private fun reconcilePlayers(serverId: String, inst: RunningInstance, live: List<String>) {
        updateState(serverId) { st ->
            if (running[serverId] !== inst) return@updateState st
            val known = live.filter { n -> st.onlinePlayers.any { it.equals(n, true) } }
            val fresh = live - known.toSet()
            val late = fresh.filter { it in inst.seenOnlyByPoll }
            inst.seenOnlyByPoll = (fresh - late.toSet()).toSet()
            var next = st.copy(
                onlinePlayers = known,
                onlineSinceMap = st.onlineSinceMap.filterKeys { k -> known.any { it == k } }
            )
            for (n in late) next = withJoinedPlayer(serverId, next, n, nowTime())
            next
        }
    }

    private fun pollInstance(serverId: String, inst: RunningInstance) {
        if (inst.controlClient?.isConnected() != true) {
            val client = ControlSocketClient(
                socketSpec = inst.socket,
                onEvent = { ev -> handleSocketEvent(serverId, inst, ev) },
                onDisconnect = {},
                onLateAnswer = { waited ->
                    inst.silentPolls = 0 // va muy lento, pero no está colgado
                    noteLateAnswer(serverId, inst, waited)
                }
            )
            if (client.connect()) {
                inst.controlClient = client
            }
        }

        val rssMb = readProcessRssMb(inst.pid)
        val tel = readDeviceTelemetry()
        val askedAtMs = System.currentTimeMillis()
        val uptimeMin = ((askedAtMs - inst.startedAtMs) / 60_000L).toInt()
        val resp = inst.controlClient?.request("state", timeoutMs = 2000)

        if (resp != null) inst.silentPolls = 0
        if (resp != null && resp.optBoolean("ok", false)) {
            val stateStr = resp.optString("state", "awake")
            val doorShut = inst.hasMods && !inst.doorOpen
            // Por si un mod cambia el registro y no se ve la línea de que ha terminado de arrancar.
            if (doorShut && stateStr == "awake") knock(serverId, inst)
            val status = if (inst.manualStop) ServerStatus.STOPPING else when (stateStr) {
                "starting" -> ServerStatus.STARTING
                "awake" -> if (doorShut) ServerStatus.STARTING else ServerStatus.ONLINE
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

            if (players != getState(serverId).onlinePlayers.size) {
                (if (players == 0) emptyList() else fetchOnlinePlayerNames(inst))?.let { reconcilePlayers(serverId, inst, it) }
            }

            if (status == ServerStatus.ONLINE) inst.reachedOnline = true
            updateState(serverId) { st ->
                // La respuesta puede llegar cuando el proceso ya ha terminado.
                if (running[serverId] !== inst) return@updateState st
                val hist = (st.tpsHistory + tps.toFloat()).takeLast(40)
                st.copy(
                    status = if (doorShut && inst.doorOpen) st.status else status, // se ha abierto mientras contestaba
                    tps = tps,
                    msptMean = mspt,
                    msptP95 = p95,
                    chunks = chunks,
                    entities = entities,
                    onlineCount = players,
                    maxPlayers = maxPlayers,
                    serverRamMb = if (rssMb > 0) rssMb else st.serverRamMb,
                    tpsHistory = hist,
                    uptimeMinutes = uptimeMin,
                    silentSinceMs = 0L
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
                    players = players,
                    uptimeMs = System.currentTimeMillis() - inst.startedAtMs
                )
            }
            if (status != ServerStatus.STARTING) {
                val first = inst.firstSampleDue && status == ServerStatus.ONLINE
                recordTelemetrySnapshot(serverId, tps, rssMb, players, tel, force = first)
                if (first) inst.firstSampleDue = false
            }
        } else if (rssMb > 0) {
            // Dos segundos sin respuesta: el ciclo en curso no ha terminado. Los TPS de antes ya no valen.
            val mute = resp == null && inst.controlClient?.isConnected() == true
            updateState(serverId) { st ->
                val frozen = mute && st.status == ServerStatus.ONLINE
                st.copy(
                    serverRamMb = rssMb,
                    uptimeMinutes = uptimeMin,
                    tps = if (frozen) 0.0 else st.tps,
                    tpsHistory = if (frozen) (st.tpsHistory + 0f).takeLast(40) else st.tpsHistory,
                    silentSinceMs = if (!frozen) 0L else if (st.silentSinceMs > 0L) st.silentSinceMs else askedAtMs
                )
            }
            getState(serverId).takeIf { it.silentSinceMs > 0L }?.let {
                ServerService.updateNotification(context, inst.config.name, "${silentText(it.silentSinceMs)} · ${it.onlineCount}/${it.maxPlayers} jugadores")
            }
            if (resp == null) handleSilentEngine(serverId, inst)
        }

        mainHandler.post {
            for (l in listeners) l.onTelemetryUpdated(tel)
        }
    }

    /**
     * En Android `destroyForcibly()` manda SIGTERM, igual que `destroy()`: un motor congelado no llega a
     * atenderlo y no muere nunca. SIGKILL no se puede ignorar.
     */
    private fun killEngine(inst: RunningInstance) {
        if (inst.pid > 0 && inst.process.isAlive) {
            android.os.Process.sendSignal(inst.pid, android.os.Process.SIGNAL_KILL)
        } else {
            inst.process.destroyForcibly()
        }
    }

    /** El proceso sigue vivo pero no contesta: sin esto el servidor se quedaba «en línea» y congelado. */
    private fun handleSilentEngine(serverId: String, inst: RunningInstance) {
        inst.silentPolls++
        if (!shouldKillHungEngine(
                silentPolls = inst.silentPolls,
                reachedOnline = inst.reachedOnline,
                stopping = inst.manualStop || inst.emergencyStopping,
                watchdogEnabled = prefs.watchdogAutoRestart
            )
        ) {
            return
        }
        inst.silentPolls = 0
        inst.killedAsHung = true
        // El cierre lo recoge readProcessOutput, que ya sabe reiniciarlo con su límite de intentos.
        if (!inst.hasMods) return killEngine(inst)
        // Con mods puede estar solo atascado: con esta señal, si reacciona, guarda el mundo.
        inst.process.destroy()
        scheduler.schedule({ if (running[serverId] === inst) killEngine(inst) }, HUNG_SAVE_S, TimeUnit.SECONDS)
    }

    private fun maybeHandleLowBattery(
        serverId: String,
        inst: RunningInstance,
        status: ServerStatus,
        onlinePlayersCount: Int,
        tel: DeviceTelemetry
    ) {
        val powered = tel.batteryPlugged && !tel.batteryDraining
        if (powered || tel.batteryPct <= 0) {
            inst.lastLowBatteryAlertMs = 0L
            return
        }
        val critPct = prefs.criticalBatteryShutdownPct
        if (!inst.emergencyStopping && shouldTriggerCriticalShutdown(
                criticalThresholdPct = critPct,
                isOnline = status == ServerStatus.ONLINE,
                plugged = powered,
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
                bulkClient(inst)?.request("save", timeoutMs = 60_000)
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
                plugged = powered,
                pct = tel.batteryPct,
                nowMs = nowMs,
                lastAlertMs = inst.lastLowBatteryAlertMs
            )
        ) {
            return
        }
        inst.lastLowBatteryAlertMs = nowMs
        ioExec.execute {
            val savedOk = bulkClient(inst)?.request("save", timeoutMs = 60_000)?.optBoolean("ok", false) == true
            if (!savedOk) quietCommand(inst, "save-all")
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
            thresholdC = prefs.thermalThresholdC,
            thermalStatus = tel.thermalStatus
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
                reduceDistances(inst)
                if (!inst.hasMods) inst.pregenPausedByHeat = quietCommand(inst, "soulshale pregen pause")
                    ?.any { it.startsWith("Paused", true) } == true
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
                if (!inst.nightModeActive) restoreDistances(inst)
                if (inst.pregenPausedByHeat) {
                    inst.pregenPausedByHeat = false
                    quietCommand(inst, "soulshale pregen continue")
                }
                if (onlinePlayersCount > 0) {
                    val chat = String.format(Locale.US, "[JS-Craft] Temperatura normal (%.1f °C): distancia de visión restaurada.", tel.batteryTempC)
                    sendChatBroadcast(inst, chat, "green", bold = false)
                }
            }
        }
    }

    private fun reduceDistances(inst: RunningInstance) {
        if (inst.hasMods) {
            commandClient(inst)?.request("distances", mapOf("view" to minOf(4, inst.config.viewDistance), "simulation" to minOf(3, inst.config.simulationDistance)))
            return
        }
        // Nunca subir una distancia que el usuario ya tenga más baja.
        if (inst.config.viewDistance > 4) quietCommand(inst, "soulshale config set performance.distances.view-distance 4")
        if (inst.config.simulationDistance > 3) quietCommand(inst, "soulshale config set performance.distances.simulation-distance 3")
    }

    private fun restoreDistances(inst: RunningInstance) {
        if (inst.hasMods) {
            commandClient(inst)?.request("distances")
            return
        }
        quietCommand(inst, "soulshale config reset performance.distances.view-distance")
        quietCommand(inst, "soulshale config reset performance.distances.simulation-distance")
    }

    // -------------------------------------------------------------------------
    // Welcome greeting on join (NO starter kit — greeting only)
    // -------------------------------------------------------------------------
    private fun greetPlayer(serverId: String, inst: RunningInstance, playerName: String) {
        val cfg = repository.loadServer(serverId) ?: inst.config
        val alreadySeen = repository.hasSeenPlayer(serverId, playerName)
        try {
            repository.markPlayerSeen(serverId, playerName)
        } catch (_: Exception) {
        }
        if (!cfg.welcomeGreetingEnabled || alreadySeen && !cfg.welcomeGreetingEveryJoin) return
        sendWelcomeGreetingInternal(inst, playerName, cfg.welcomeGreetingText)
    }

    fun sendWelcomeGreeting(serverId: String, target: String = "@a", callback: ((Boolean, String) -> Unit)? = null) {
        val inst = running[serverId]
        if (inst == null) {
            callback?.let { mainHandler.post { it(false, "Inicia el servidor primero") } }
            return
        }
        val cfg = repository.loadServer(serverId) ?: inst.config
        ioExec.execute {
            val (ok, msg) = sendWelcomeGreetingInternal(inst, target, cfg.welcomeGreetingText)
            callback?.let {
                mainHandler.post { it(ok, if (ok) "Saludo enviado" else msg) }
            }
        }
    }

    private fun sendWelcomeGreetingInternal(inst: RunningInstance, who: String, rawMessage: String): Pair<Boolean, String> {
        val safeTarget = if (who == "@a") who else target(who)
        val msg = ServerRepository.sanitizeSingleLine(rawMessage).ifEmpty { ServerConfig.DEFAULT_WELCOME_GREETING }.take(160)
        val titleJson = ServerRepository.mcJson(JSONObject().put("text", "JS-Servers").put("color", "light_purple").put("bold", true))
        val subJson = ServerRepository.mcJson(JSONObject().put("text", msg).put("color", "gold"))
        val chatJson = ServerRepository.mcJson(JSONObject().put("text", "[JS-Servers] $msg").put("color", "gold").put("bold", true))
        quietCommand(inst, "title $safeTarget times 10 85 20")
        quietCommand(inst, "title $safeTarget subtitle $subJson")
        quietCommand(inst, "title $safeTarget title $titleJson")
        val result = quietOk(inst, "tellraw $safeTarget $chatJson")
        // «at @s»: sin eso el sonido sale del spawn y solo lo oye quien esté al lado.
        quietCommand(inst, "execute as $safeTarget at @s run playsound minecraft:entity.player.levelup master @s ~ ~ ~ 0.8 1.0")
        return result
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
                reduceDistances(inst)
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
                if (!inst.thermalThrottled) restoreDistances(inst)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Optional Shutdown Timer / Idle Shutdown (OFF by default unless activated)
    // -------------------------------------------------------------------------
    /** `false` si el servidor ya no está en marcha y por tanto no se ha programado nada. */
    fun setShutdownTimer(serverId: String, minutesFromNow: Int): Boolean {
        val inst = running[serverId] ?: return false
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
        return true
    }

    fun setIdleShutdownTimer(serverId: String, minutesWhenEmpty: Int): Boolean {
        val inst = running[serverId] ?: return false
        val mins = minutesWhenEmpty.coerceIn(0, 240)
        inst.idleShutdownMinutes = mins
        inst.emptySinceMs = if (mins > 0 && getState(serverId).onlineCount == 0) System.currentTimeMillis() else 0L
        updateState(serverId) { it.copy(idleShutdownMinutes = mins) }
        return true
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
                bulkClient(inst)?.request("save", timeoutMs = 60_000)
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
        val nameJson = ServerRepository.mcJson(JSONObject().put("text", cleanTitle).put("color", textColor).put("bold", true))

        ioExec.execute {
            quietCommand(inst, "bossbar add jscraft:announce $nameJson")
            val (ok, detail) = quietOk(inst, "bossbar set jscraft:announce name $nameJson")
            if (!ok) {
                mainHandler.post { callback(false, "No se pudo mostrar la barra: $detail") }
                return@execute
            }
            quietCommand(inst, "bossbar set jscraft:announce color $safeColor")
            quietCommand(inst, "bossbar set jscraft:announce style $safeStyle")
            quietCommand(inst, "bossbar set jscraft:announce max 100")
            quietCommand(inst, "bossbar set jscraft:announce value $safePct")
            quietCommand(inst, "bossbar set jscraft:announce players @a")
            quietCommand(inst, "bossbar set jscraft:announce visible true")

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
            quietCommand(inst, "bossbar remove jscraft:announce")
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
            val pos = parseEntityPosOutput(quietCommand(inst, "data get entity ${target(playerName)} Pos").orEmpty())
            if (pos == null) {
                mainHandler.post { callback(false, "No se pudo leer la posición de $playerName", null) }
                return@execute
            }
            val dim = fetchPlayerMeta(inst)[playerName.lowercase(Locale.ROOT)]?.third?.ifBlank { "overworld" } ?: "overworld"
            val wp = Waypoint(
                id = UUID.randomUUID().toString().take(8),
                name = waypointName.trim().ifEmpty { "Punto de $playerName" },
                // El bloque que pisa: `/tp` a enteros ya centra en él (suma 0,5).
                x = kotlin.math.floor(pos.first).toInt(),
                y = kotlin.math.floor(pos.second).toInt(),
                z = kotlin.math.floor(pos.third).toInt(),
                dimension = normalizeDimension(dim)
            )
            try {
                repository.saveWaypoint(serverId, wp)
            } catch (e: Exception) {
                mainHandler.post { callback(false, "No se pudo guardar el waypoint: ${e.message}", null) }
                return@execute
            }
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
    /** Al cerrarse el motor: los parones desde la última muestra, incluido el silencio en el que se haya quedado. */
    private fun recordLastLags(serverId: String, inst: RunningInstance) {
        val st = getState(serverId)
        val now = System.currentTimeMillis()
        val mute = if (st.silentSinceMs > 0L) now - st.silentSinceMs else 0L
        if (mute >= 2_000L) inst.lag.add(mute, 0L, now, nowTime(), guessed = true)
        if (inst.reachedOnline && inst.lag.hasPending()) {
            recordTelemetrySnapshot(serverId, st.tps, st.serverRamMb, st.onlineCount, readDeviceTelemetry(), force = true, lag = inst.lag)
        }
    }

    private fun recordTelemetrySnapshot(
        serverId: String,
        tps: Double,
        rssMb: Int,
        players: Int,
        tel: DeviceTelemetry,
        force: Boolean,
        lag: LagTracker? = null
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
        if (!force && !historyStore.isDue(serverId, sample.timestampMs)) return
        val (lags, worst) = (lag ?: running[serverId]?.lag)?.takeSample() ?: (0 to 0L)
        historyStore.recordNow(sample.copy(lags = lags, worstLagMs = worst))
    }

    private fun sendChatBroadcast(inst: RunningInstance, plainMsg: String, color: String, bold: Boolean) {
        val payload = ServerRepository.mcJson(JSONObject().apply {
            put("text", plainMsg)
            put("color", color)
            if (bold) put("bold", true)
        })
        quietCommand(inst, "tellraw @a $payload")
    }

    private fun handleSocketEvent(serverId: String, inst: RunningInstance, ev: JSONObject) {
        if (running[serverId] !== inst) return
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

    fun stopServer(serverId: String, clearResumeFlag: Boolean = true, forRestart: Boolean = false, onDone: (() -> Unit)? = null) {
        if (clearResumeFlag && prefs.wasServerRunningServerId == serverId) {
            prefs.wasServerRunningServerId = null
        }
        // «Detener» durante «reiniciando en 5 s» cancela ese reinicio.
        val cancelled = pendingRestarts.remove(serverId)?.cancel(false) == true
        val inst = running[serverId]
        if (inst == null) {
            // Todavía se está descargando lo de los mods, o lanzando el proceso: no llega a arrancar.
            if (starting.contains(serverId)) {
                cancelledStarts.add(serverId)
                updateState(serverId) { it.copy(startStep = "Cancelando…") }
            }
            if (cancelled) {
                val t = nowTime()
                updateState(serverId) {
                    it.copy(
                        status = ServerStatus.STOPPED,
                        lastError = null,
                        activityEvents = (listOf(ActivityEvent(t, "Reinicio cancelado", kind = "stop")) + it.activityEvents).take(60)
                    )
                }
                stopServiceIfIdle()
            }
            onDone?.let { mainHandler.post(it) }
            return
        }
        inst.manualStop = true
        inst.restarting = forRestart
        updateState(serverId) { it.copy(status = ServerStatus.STOPPING) }
        ioExec.execute {
            try {
                val stoppedViaSock = commandClient(inst)?.request("stop", timeoutMs = 5000)?.optBoolean("ok") == true
                if (!stoppedViaSock) {
                    try {
                        synchronized(inst.stdin) {
                            inst.stdin.write("stop\n")
                            inst.stdin.flush()
                        }
                    } catch (_: Exception) {
                    }
                }
                // Un mundo grande puede tardar en guardarse: cortarlo antes lo dañaría.
                if (!inst.process.waitFor(STOP_GRACE_S, TimeUnit.SECONDS)) {
                    inst.process.destroy()
                    if (!inst.process.waitFor(15, TimeUnit.SECONDS)) {
                        killEngine(inst)
                    }
                }
            } catch (_: Exception) {
                try {
                    killEngine(inst)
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
        // Tras un apagado por batería, volver al Wi-Fi sin cargador lo encendía otra vez hasta agotarla.
        val tel = readDeviceTelemetry()
        if (!hasBatteryToResume(tel.batteryPlugged, tel.batteryPct, prefs.criticalBatteryShutdownPct)) return false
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
     * Guarda, para y vuelve a encender. Con [afterS] avisa antes a los que estén dentro. Vuelve por `pendingRestarts`, igual que tras una
     * caída: así el servicio no se cierra entre medias, que con la app en segundo plano Android no deja abrirlo otra vez.
     * Devuelve si había algo que reiniciar.
     */
    fun restartServer(serverId: String, afterS: Long = 0L): Boolean {
        val inst = running[serverId] ?: return false
        ioExec.execute {
            if (afterS > 0) sendChatBroadcast(inst, "[JS-Craft] El servidor se reinicia en $afterS segundos.", "gold", bold = false)
            scheduler.schedule({
                if (running[serverId] === inst && !inst.manualStop) stopServer(serverId, clearResumeFlag = false, forRestart = true)
            }, afterS, TimeUnit.SECONDS)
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
            latch.await(STOP_GRACE_S + 20, TimeUnit.SECONDS)
            try {
                Thread.sleep(450L)
            } catch (_: InterruptedException) {
            }
            startServer(targetServerId)
            mainHandler.post(onReady)
        }
    }

    /**
     * Modo pánico: lista blanca ON y jugadores sin OP en Aventura. Se guarda en disco, así que un
     * reinicio o una caída no lo levantan, y se recuerda el modo de juego que tenía cada uno.
     */
    fun activatePanicMode(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            mainHandler.post { callback(false, "Inicia el servidor primero") }
            return
        }
        synchronized(inst) {
            if (inst.panicWorking) {
                mainHandler.post { callback(false, "El modo pánico ya se está aplicando…") }
                return
            }
            inst.panicWorking = true
        }
        ioExec.execute {
            try {
                // 1. Lock server with whitelist ON
                val (wlOk, wlMsg) = quietOk(inst, "whitelist on")
                if (!wlOk) {
                    mainHandler.post { callback(false, "No se pudo activar la lista blanca: $wlMsg") }
                    return@execute
                }
                rememberSetting(serverId) { it.copy(whitelist = true) }
                val saved = repository.updatePanic(serverId) { it.copy(active = true) }

                // 2. Put all non-OP online players into Adventure mode so they cannot break/place blocks
                fun freezeOnline(): Int {
                    val ops = fetchOps(inst)
                    val online = fetchOnlinePlayerNames(inst) ?: getState(serverId).onlinePlayers
                    return online.count { it.lowercase(Locale.ROOT) !in ops && freezePlayer(serverId, inst, it) }
                }
                freezeOnline()

                sendChatBroadcast(inst, "[JS-Craft] MODO PÁNICO ACTIVADO: lista blanca ON y jugadores sin OP en Aventura.", "red", bold = true)
                val t = nowTime()
                updateState(serverId) { it.copy(panicModeActive = true) }

                // 3. Save + emergency backup
                val bName = "panic-${System.currentTimeMillis() / 1000}"
                val backupOk = bulkClient(inst)?.request("backup", mapOf("name" to bName), timeoutMs = BULK_TIMEOUT_MS)
                    ?.optBoolean("ok", false) == true
                // Con el servidor muy cargado, a quien estaba entrando puede no haberle llegado: se repasa.
                val frozenCount = freezeOnline()
                val detail = "Whitelist ON · $frozenCount jugador(es) en Aventura · ${if (backupOk) "Copia OK" else "SIN copia (falló)"}" +
                    if (saved) "" else " · disco lleno: no sobrevivirá a un cierre"
                updateState(serverId) { st ->
                    st.copy(
                        activityEvents = (listOf(ActivityEvent(t, "Modo pánico activado", detail, "save")) + st.activityEvents).take(60),
                        consoleLines = (st.consoleLines + ConsoleLine(t, "[JS-Craft] Modo pánico activo: $detail")).takeLast(250)
                    )
                }
                mainHandler.post { callback(true, "Modo pánico activo: $detail") }
            } finally {
                inst.panicWorking = false
            }
        }
    }

    fun deactivatePanicMode(serverId: String, disableWhitelist: Boolean, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId]
        if (inst == null) {
            // Detenido también se puede levantar: a cada jugador se le devuelve su modo cuando entre.
            repository.updatePanic(serverId) { it.copy(active = false) }
            if (disableWhitelist) rememberSetting(serverId) { it.copy(whitelist = false) }
            updateState(serverId) { it.copy(panicModeActive = false) }
            mainHandler.post { callback(true, "Modo pánico desactivado (se aplicará al iniciar)") }
            return
        }
        ioExec.execute {
            repository.updatePanic(serverId) { it.copy(active = false) }
            val online = fetchOnlinePlayerNames(inst) ?: getState(serverId).onlinePlayers
            val restored = online.count { thawPlayer(serverId, inst, it) }
            val pending = repository.loadPanic(serverId).frozen.size
            if (disableWhitelist) {
                val (ok, _) = quietOk(inst, "whitelist off")
                if (ok) rememberSetting(serverId) { it.copy(whitelist = false) }
            }
            sendChatBroadcast(inst, "[JS-Craft] Modo pánico desactivado: cada jugador vuelve a su modo de juego.", "green", bold = false)
            val t = nowTime()
            val detail = "$restored restaurado(s)" + (if (pending > 0) " · $pending al volver a entrar" else "") +
                if (disableWhitelist) " · whitelist OFF" else " · whitelist sigue ON"
            updateState(serverId) { st ->
                st.copy(
                    panicModeActive = false,
                    activityEvents = (listOf(ActivityEvent(t, "Modo pánico desactivado", detail, "start")) + st.activityEvents).take(60),
                    consoleLines = (st.consoleLines + ConsoleLine(t, "[JS-Craft] Modo pánico desactivado: $detail")).takeLast(250)
                )
            }
            mainHandler.post { callback(true, "Modo pánico desactivado ($detail)") }
        }
    }

    private fun fetchOps(inst: RunningInstance): Set<String> {
        val out = HashSet<String>()
        inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotEmpty() }?.let { out.add(it.lowercase(Locale.ROOT)) }
            }
        }
        return out
    }

    private fun freezePlayer(serverId: String, inst: RunningInstance, name: String): Boolean {
        val key = name.lowercase(Locale.ROOT)
        val answer = quietCommand(inst, "data get entity ${target(name)} playerGameType")
        val current = parseGameType(answer.orEmpty())
        // Si aún no está en el mundo se hará en cuanto llegue: ahora se perdería, y se apuntaría un modo que no es el suyo.
        if (current == null && answer != null) return false
        if (current == "adventure" && key in repository.loadPanic(serverId).frozen) return true
        val (ok, _) = quietOk(inst, "gamemode adventure ${target(name)}")
        if (ok) {
            // Si ya estaba congelado se conserva el modo original, no «adventure».
            repository.updatePanic(serverId) { st ->
                if (key in st.frozen) st else st.copy(frozen = st.frozen + (key to (current ?: inst.config.gamemode)))
            }
        }
        return ok
    }

    private fun thawPlayer(serverId: String, inst: RunningInstance, name: String): Boolean {
        val key = name.lowercase(Locale.ROOT)
        val mode = repository.loadPanic(serverId).frozen[key] ?: return false
        val answer = quietCommand(inst, "data get entity ${target(name)} playerGameType")
        if (answer != null && parseGameType(answer) == null) return false
        val (ok, _) = quietOk(inst, "gamemode $mode ${target(name)}")
        if (ok) repository.updatePanic(serverId) { it.copy(frozen = it.frozen - key) }
        return ok
    }

    /** Quien entra durante el pánico queda en Aventura; quien vuelve después recupera su modo. */
    private fun applyPanicToJoined(serverId: String, inst: RunningInstance, name: String) {
        val st = repository.loadPanic(serverId)
        when {
            st.active && name.lowercase(Locale.ROOT) !in fetchOps(inst) -> freezePlayer(serverId, inst, name)
            !st.active && name.lowercase(Locale.ROOT) in st.frozen -> thawPlayer(serverId, inst, name)
        }
    }

    /** Un ajuste cambiado en vivo se guarda también para el próximo arranque. */
    private fun rememberSetting(serverId: String, change: (ServerConfig) -> ServerConfig) {
        try {
            repository.edit(serverId, change)
        } catch (_: Exception) {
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
                ioExec.execute {
                    val fb = quietCommand(current, "kill @e[type=minecraft:item]").orEmpty().joinToString(" · ")
                    sendChatBroadcast(current, "[JS-Craft] Ítems del suelo limpiados.", "green", bold = false)
                    val t = nowTime()
                    val detail = if (fb.contains("no entity", true)) "No había ítems en el suelo" else fb.take(48).ifEmpty { "Ítems del suelo eliminados" }
                    updateState(serverId) { st ->
                        st.copy(
                            activityEvents = (listOf(
                                ActivityEvent(t, "Limpieza de ítems completada", detail, "info")
                            ) + st.activityEvents).take(60)
                        )
                    }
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
                quietCommand(inst, "kill @e[type=minecraft:$mob]")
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
            val (ok, _) = quietOk(inst, "effect give @a minecraft:instant_health 1 10")
            if (!ok) {
                mainHandler.post { callback(false, "No hay jugadores conectados") }
                return@execute
            }
            quietCommand(inst, "effect give @a minecraft:saturation 5 10")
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
        if (inst.hasMods) return modsPlayers(inst).map { p ->
            PlayerPosition(
                p.optString("name"), p.optDouble("x"), p.optDouble("y"), p.optDouble("z"),
                normalizeDimension(p.optString("dimension")), p.optInt("ping", -1), p.optBoolean("op")
            )
        }
        val names = fetchOnlinePlayerNames(inst) ?: getState(serverId).onlinePlayers
        if (names.isEmpty()) return emptyList()

        val meta = fetchPlayerMeta(inst)
        val opsLower = fetchOps(inst)

        val out = ArrayList<PlayerPosition>(names.size)
        for (name in names) {
            val resp = inst.controlClient?.request(
                "run",
                mapOf("line" to "data get entity ${target(name)} Pos", "source" to "admin"),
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
            val pingMs = measureTcpLatencyMs("1.1.1.1", 443)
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
                cfg == null || st.leftOpen -> HealthStatus.WARN
                st.direct != null -> if (st.direct.reachable == true) HealthStatus.OK else HealthStatus.WARN
                st.tunnelAddress.isNotEmpty() || st.status != ServerStatus.ONLINE || cfg.outside == OutsideAccess.HOME -> HealthStatus.OK
                else -> HealthStatus.WARN
            }
            val tunnelDetail = when {
                cfg != null && st.leftOpen -> "Desde fuera se entra, aunque no lo hayas elegido: el puerto ${cfg.javaPort} sigue abierto en tu router. Borra allí esa regla."
                st.direct != null -> if (st.tunnelAddress.isEmpty()) st.direct.note else "Entrada directa: ${st.tunnelAddress}. ${st.direct.note}"
                cfg?.directEnabled == true -> "Entrada directa: se comprueba al encender el servidor (puerto ${cfg.javaPort})"
                st.tunnelAddress.isNotEmpty() -> "Túnel activo: ${st.tunnelAddress}"
                cfg?.tunnelEnabled == true && st.tunnelCaptchaUrl != null -> "Túnel pendiente de verificar: escanea el QR en Conexión"
                cfg?.tunnelEnabled == true && st.status == ServerStatus.ONLINE -> "Túnel activado pero sin conectar todavía"
                cfg?.tunnelEnabled == true -> "Túnel activado (se conectará al iniciar · puerto local ${cfg.javaPort})"
                else -> "Solo en casa (se cambia en Conexión)"
            }
            items.add(HealthCheckItem("Entrar desde fuera", tunnelDetail, tunnelStatus))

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

            // 7. Battery optimization exemption (background stability)
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val battExcluded = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            items.add(
                HealthCheckItem(
                    "Estabilidad en segundo plano",
                    if (battExcluded) "Excluida del ahorro de batería (Android no la cerrará)"
                    else "Ahorro de batería activo · excluye JS-Craft en Ajustes → Modo kiosco",
                    if (battExcluded) HealthStatus.OK else HealthStatus.WARN
                )
            )
            if (tel.powerSave) {
                items.add(HealthCheckItem("Ahorro de energía del móvil", "Activado: el servidor va más lento. Quítalo en los ajustes de batería.", HealthStatus.WARN))
            }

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
        echo(serverId, listOf("> $clean"))
        ioExec.execute {
            val feedback = send(serverId, inst, clean)
            mainHandler.post { callback(feedback) }
        }
    }

    private fun echo(serverId: String, lines: List<String>) {
        val t = nowTime()
        updateState(serverId) { st -> st.copy(consoleLines = (st.consoleLines + lines.map { ConsoleLine(t, it) }).takeLast(250)) }
    }

    /** Manda una orden, espera a que conteste y enseña en la consola lo que ha dicho. */
    private fun send(serverId: String, inst: RunningInstance, line: String): List<String> {
        val reply = commandClient(inst)?.send("run", mapOf("line" to line, "source" to "admin"), COMMAND_TIMEOUT_MS)
            ?: ControlSocketClient.Reply.NotSent
        val feedback = mutableListOf<String>()
        when (reply) {
            is ControlSocketClient.Reply.Answer -> {
                if (reply.json.optBoolean("ok", false)) {
                    reply.json.optJSONArray("feedback")?.let { arr ->
                        for (i in 0 until arr.length()) feedback.add(arr.optString(i))
                    }
                    followSetting(serverId, line, feedback)
                } else {
                    feedback.add("Error: ${reply.json.optString("error")}")
                }
            }
            // El motor ya la tiene: repetirla por otra vía la ejecutaría dos veces.
            ControlSocketClient.Reply.TimedOut -> feedback.add("Enviado: el motor está ocupado y lo hará en cuanto pueda")
            ControlSocketClient.Reply.NotSent -> try {
                synchronized(inst.stdin) {
                    inst.stdin.write("$line\n")
                    inst.stdin.flush()
                }
            } catch (e: Exception) {
                feedback.add("Error: No se pudo enviar el comando (${e.message})")
            }
        }
        if (feedback.isNotEmpty()) echo(serverId, feedback)
        return feedback
    }

    /** `whitelist on` o `difficulty hard` por consola cuentan como ajuste: valen tras reiniciar. */
    private fun followSetting(serverId: String, line: String, feedback: List<String>) {
        forgetRemoved(serverId, line)
        if (!translateCommandFeedback(line, feedback).first) return
        val words = line.lowercase(Locale.ROOT).removePrefix("minecraft:").split(Regex("\\s+"))
        if (words.size != 2) return
        when (words[0]) {
            "whitelist" -> if (words[1] == "on" || words[1] == "off") rememberSetting(serverId) { it.copy(whitelist = words[1] == "on") }
            "difficulty" -> if (words[1] in setOf("peaceful", "easy", "normal", "hard")) rememberSetting(serverId) { it.copy(difficulty = words[1]) }
        }
    }

    fun suggestCommand(serverId: String, line: String, callback: (SuggestionResult) -> Unit) {
        val clean = line.removePrefix("/")
        val slash = line.length - clean.length // el motor cuenta desde después de la barra
        val inst = running[serverId]
        if (inst == null) {
            callback(SuggestionResult(0, emptyList()))
            return
        }
        ioExec.execute {
            val resp = commandClient(inst)?.request(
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
                SuggestionResult(start + slash, list)
            } else {
                SuggestionResult(0, emptyList())
            }
            mainHandler.post { callback(result) }
        }
    }

    fun saveWorld(serverId: String, callback: (Boolean, String) -> Unit) {
        val inst = running[serverId] ?: return callback(false, "Servidor detenido")
        ioExec.execute {
            val resp = bulkClient(inst)?.request("save", timeoutMs = 120_000)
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
            val extras = if (!name.isNullOrBlank()) mapOf("name" to name.trim()) else if (inst.hasMods) mapOf("keep" to inst.config.backupKeep) else emptyMap()
            val resp = bulkClient(inst)?.request("backup", extras, timeoutMs = BULK_TIMEOUT_MS)
            val ok = resp?.optBoolean("ok", false) == true
            val path = resp?.optString("path", "") ?: ""
            val msg = if (ok) "Copia completada" else (resp?.optString("error") ?: "Error al crear copia")
            if (ok) {
                val t = nowTime()
                val fileName = File(path).name
                updateState(serverId) { st -> withBackup(st, t, fileName) }
            }
            mainHandler.post { callback(ok, msg) }
        }
    }

    /** Exporta el mundo como ZIP que Minecraft de PC abre tal cual (formato Anvil). */
    fun exportWorldZip(serverId: String, destFile: File, callback: (Boolean, String) -> Unit) {
        ioExec.execute {
            val (ok, msg) = exportVanillaZipSync(serverId, destFile)
            mainHandler.post { callback(ok, msg) }
        }
    }

    fun exportVanillaZipSync(serverId: String, destFile: File): Pair<Boolean, String> {
        val dir = repository.serverDir(serverId)
        val world = File(dir, "world")
        if (!world.isDirectory) return false to "El mundo aún no existe: inicia el servidor una vez"
        // Encendido, el motor solo exporta en su propio formato, que Vanilla no abre.
        repository.acquireStopped(serverId, "exportando el mundo")?.let { return false to "$it para exportar a Vanilla" }
        val stage = File(dir, ".export_${UUID.randomUUID().toString().take(8)}")
        return try {
            destFile.parentFile?.mkdirs()
            val isAnvil = SafeFiles.walkFiles(world).none { it.name.endsWith(".vwr", true) }
            val source = if (isAnvil) {
                world
            } else {
                val (ok, output) = runCliOneShot(dir, listOf("export", stage.absolutePath, "--to", "anvil"))
                if (!ok) return false to "Error al exportar mundo: $output"
                stage.walkTopDown().maxDepth(3).firstOrNull { it.name == "level.dat" }?.parentFile
                    ?: return false to "Error al exportar mundo: el motor no generó level.dat"
            }
            java.io.FileOutputStream(destFile).use { repository.zipDirectoryToStream(source, it, prefix = "world/") }
            true to "Exportado en ${destFile.name} (${destFile.length() / (1024 * 1024)} MB)"
        } catch (e: Exception) {
            destFile.delete()
            false to "Error al exportar mundo: ${e.message}"
        } finally {
            SafeFiles.deleteTree(stage)
            repository.release(serverId)
        }
    }

    /** ZIP completo de una copia (una incremental es solo un índice: sus datos están repartidos). */
    fun exportBackupZip(serverId: String, backup: File, dest: File): Pair<Boolean, String> {
        if (backup.name.endsWith(".zip")) return false to "Ya es un ZIP"
        return runCliOneShot(repository.serverDir(serverId), listOf("backup", "export", backup.name, "--to", dest.absolutePath))
    }

    /** ZIP del mundo con el servidor en marcha, coherente (lo hace el motor tras guardar). */
    fun exportLiveWorld(serverId: String, dest: File): Pair<Boolean, String> {
        val inst = running[serverId] ?: return false to "Servidor detenido"
        val resp = bulkClient(inst)?.request("export", mapOf("path" to dest.absolutePath), BULK_TIMEOUT_MS)
        return (resp?.optBoolean("ok", false) == true) to (resp?.optString("error") ?: "El motor no contesta")
    }

    fun restoreBackupOffline(serverId: String, backupName: String, callback: (Boolean, String) -> Unit) {
        val blocked = repository.acquireStopped(serverId, "restaurando una copia")
        if (blocked != null) {
            callback(false, blocked)
            return
        }
        ioExec.execute {
            val (ok, output) = try {
                if (repository.loadServer(serverId)?.kind == ServerKind.MODS) repository.restoreZipBackup(serverId, backupName)
                else runCliOneShot(repository.serverDir(serverId), listOf("backup", "restore", backupName))
            } finally {
                repository.release(serverId)
            }
            mainHandler.post {
                callback(ok, if (ok) "Copia restaurada" else "Error al restaurar copia: $output")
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

            val opsData = inst.controlClient?.request("query", mapOf("what" to "ops"))?.optJSONArray("data")
            if (opsData == null) {
                // El motor aún arranca o está ocupado: mejor lo guardado en disco que una lista vacía.
                for (r in repository.loadOfflineLists(serverId)) {
                    merge(r.name) { it.copy(isOp = r.isOp, opLevel = r.opLevel, isWhitelisted = r.isWhitelisted, isBanned = r.isBanned) }
                }
                val offline = map.values.sortedWith(
                    compareByDescending<PlayerRecord> { it.isOnline }.thenBy { it.name.lowercase(Locale.ROOT) }
                )
                mainHandler.post { callback(offline) }
                return@execute
            }
            opsData.let { arr ->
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

    /** Los conectados a un servidor con mods, en una sola pregunta. */
    private fun modsPlayers(inst: RunningInstance): List<JSONObject> {
        val arr = inst.controlClient?.request("query", mapOf("what" to "players"))?.optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun fetchPlayerMeta(inst: RunningInstance): Map<String, Triple<Int, String, String>> {
        val out = LinkedHashMap<String, Triple<Int, String, String>>()
        if (inst.hasMods) {
            for (p in modsPlayers(inst)) out[p.optString("name").lowercase(Locale.ROOT)] = Triple(p.optInt("ping", -1), "", normalizeDimension(p.optString("dimension")))
            return out
        }
        // El motor los da en páginas de 10.
        for (page in 1..10) {
            val fb = quietCommand(inst, if (page == 1) "soulshale players" else "soulshale players $page", 3000) ?: break
            val entries = parseSoulshalePlayersOutput(fb)
            out.putAll(entries)
            if (entries.size < 10) break
        }
        return out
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
            .filter { playerNameRegex.matches(it) }
            .distinct()
    }

    private fun openTunnel(cfg: ServerConfig, inst: RunningInstance, justStarted: Boolean): String? {
        // Si ya está abierto, es que se aceptó: encender el Modo Online vale al reiniciar.
        if (!inst.config.onlineMode && !cfg.tunnelConfirmOffline && !inst.tunnelAsked) return uncheckedAccounts(cfg)
        // Al arrancar lo abre el motor.
        if (justStarted && inst.tunnelAsked && inst.config.tunnelName == cfg.tunnelName) return null
        // Guardar sin cambiar nada no puede echar a los que han entrado por él; ni volver a pedir la que hoy no le dan.
        val now = getState(cfg.id).tunnelAddress
        if (now.isNotEmpty() && (cfg.tunnelName.isEmpty() || now == TunnelNames.address(cfg.tunnelName) || cfg.tunnelName == inst.refusedName)) return null
        if (needsOtherKey(cfg)) return "Esa dirección se estrena al reiniciar el servidor."
        inst.tunnelAsked = true
        // La de antes deja de valer en cuanto se pide otra.
        updateState(cfg.id) { it.copy(tunnelAddress = "", tunnelRelayMs = -1) }
        if (cfg.tunnelName.isNotEmpty()) {
            inst.askedName = cfg.tunnelName
            order(cfg.id, inst, "soulshale tunnel name ${cfg.tunnelName}")
        }
        order(cfg.id, inst, if (inst.config.onlineMode) "soulshale tunnel on" else "soulshale tunnel on confirm")
        return null
    }

    private fun order(serverId: String, inst: RunningInstance, line: String) {
        echo(serverId, listOf("> $line"))
        send(serverId, inst, line)
    }

    private fun uncheckedAccounts(cfg: ServerConfig) =
        if (cfg.onlineMode) "El servidor encendido todavía no comprueba las cuentas. Reinícialo y se podrá entrar desde fuera."
        else "Con el Modo Online apagado, cualquiera podría entrar con el nombre de otro. Acéptalo en Conexión o enciéndelo en Acceso."

    /** Lo que hace falta preguntar fuera de casa. Las pruebas ponen el suyo. */
    @Volatile
    internal var outsideWorld = OutsideWorld()

    /**
     * Pone en marcha en el servidor encendido la forma de entrar desde fuera que esté guardada, y para la otra. A [done] le llega, en el hilo
     * de la pantalla, por qué no puede hasta que se reinicie, o `null` si está hecho.
     */
    fun applyOutside(serverId: String, done: (String?) -> Unit = {}) {
        val inst = running[serverId]
        // Si está arrancando, él mismo mira lo guardado en cuanto está en línea.
        if (inst == null || !inst.reachedOnline || inst.manualStop) return
        ioExec.execute {
            val problem = applySaved(serverId, inst)
            mainHandler.post { done(problem) }
        }
    }

    /** De uno en uno y con lo que haya guardado en ese momento: abrir lo que se eligió antes podía llegar después de cerrar. */
    private fun applySaved(serverId: String, inst: RunningInstance, justStarted: Boolean = false): String? {
        synchronized(inst.outsideLock) {
            val cfg = repository.loadServer(serverId) ?: return null
            // Primero cerrar la puerta y después abrir el servidor a internet.
            val listed = cfg.outside == OutsideAccess.HOME || !cfg.whitelist || repository.engineWhitelist(serverId) == true || quietOk(inst, "whitelist on").first
            val way = if (listed) cfg.outside else OutsideAccess.HOME
            if (way != OutsideAccess.DIRECT) {
                try {
                    repository.setHomeOnly(serverId, true)
                } catch (_: java.io.IOException) {
                    return "No se ha podido cerrar a los de fuera, porque no queda sitio en el móvil. Detén el servidor."
                }
                closeDirect(serverId, inst)
                guardPort(serverId, inst)
            }
            // Aunque no haya llegado a abrirse: puede estar reintentándolo.
            if (way != OutsideAccess.TUNNEL && inst.tunnelAsked) {
                inst.tunnelAsked = false
                order(serverId, inst, "soulshale tunnel off")
                updateState(serverId) { it.copy(tunnelAddress = "", tunnelRelayMs = -1, tunnelCaptchaUrl = null, tunnelProblem = null) }
            }
            return when {
                !listed -> "La lista blanca no se ha podido poner. Reinicia el servidor y arrancará con ella."
                way == OutsideAccess.TUNNEL -> openTunnel(cfg, inst, justStarted)
                way == OutsideAccess.DIRECT -> openDirect(cfg, inst)
                else -> null
            }
        }
    }

    private fun openDirect(cfg: ServerConfig, inst: RunningInstance): String? {
        if (!inst.config.onlineMode && !cfg.tunnelConfirmOffline && inst.direct == null) return uncheckedAccounts(cfg)
        synchronized(inst) {
            if (inst.direct?.name == cfg.directName || running[cfg.id] !== inst) return null
            repository.setHomeOnly(cfg.id, false)
            inst.direct?.stop()
            inst.guard?.stop()
            inst.guard = null
            updateState(cfg.id) { it.copy(direct = null, leftOpen = false, tunnelAddress = "", tunnelRelayMs = -1, tunnelCaptchaUrl = null, tunnelProblem = null) }
            inst.direct = DirectAccess(cfg.directName, inst.config.javaPort, outsideWorld, ::homeNetwork) { onDirect(cfg.id, inst, it) }.also { it.start() }
        }
        return null
    }

    /**
     * El servidor ya cierra él mismo a los de fuera, pero hay routers que ponen su propia dirección a lo que reenvían, y entonces no los
     * distingue. Si el puerto pudo quedar abierto, se mira desde fuera; si aún se entra, quien ha elegido «Solo en casa» tiene que saberlo.
     */
    private fun guardPort(serverId: String, inst: RunningInstance) {
        val port = inst.config.javaPort
        if (!prefs.mayBeOpen(port)) return
        synchronized(inst) {
            if (running[serverId] !== inst || inst.guard != null || inst.direct != null) return
            inst.guard = DirectAccess("", port, outsideWorld, ::homeNetwork, guarding = true) { onGuard(serverId, inst, it) }.also { it.start() }
        }
    }

    private fun onGuard(serverId: String, inst: RunningInstance, seen: DirectState) {
        // Sin red no se sabe nada.
        val open = if (seen.ip.isEmpty()) return else seen.reachable ?: return
        val port = inst.config.javaPort
        synchronized(inst) {
            if (running[serverId] !== inst || inst.guard == null) return
            // Quien ha colgado puede ser el propio servidor: que la regla ya no está en el router lo dice la persona, en Conexión.
            if (!open) {
                inst.guard?.stop()
                inst.guard = null
            } else {
                prefs.notePort(port, open = true)
            }
        }
        val before = getState(serverId).leftOpen
        updateState(serverId) { it.copy(leftOpen = open) }
        if (open && !before) {
            note(serverId, "Desde fuera todavía se entra", "El puerto $port sigue abierto en tu router. Borra allí esa regla.")
            adminAlerts.notifyStillOpen(serverId, inst.config.name, port)
        }
        if (!open && before) note(serverId, "Desde fuera ya no se entra", "El puerto $port ya no llega a este servidor.")
    }

    /** ¿Se está mirando ahora mismo si se llega desde fuera? */
    fun isDirectOpen(serverId: String): Boolean = running[serverId]?.direct != null

    private fun closeDirect(serverId: String, inst: RunningInstance) = synchronized(inst) {
        inst.direct?.stop() ?: return@synchronized
        inst.direct = null
        updateState(serverId) { it.copy(direct = null, tunnelAddress = "") }
        sendOutsidersAway(serverId, inst)
    }

    /** La puerta cerrada solo para a los que llegan: a los de fuera que ya habían entrado hay que echarlos. */
    private fun sendOutsidersAway(serverId: String, inst: RunningInstance) = ioExec.execute {
        val inside = inst.outsiders.toList()
        // El motor puede estar ocupado, o el jugador entrando todavía.
        for (attempt in 1..AWAY_ATTEMPTS) {
            val left = inside.filter { it in inst.outsiders }
            if (left.isEmpty() || running[serverId] !== inst || inst.direct != null) break
            for (name in left) quietCommand(inst, "kick ${target(name)} Ahora solo se puede entrar desde casa")
            Thread.sleep(AWAY_WAIT_MS)
        }
    }

    /** Mira otra vez si se llega desde fuera, sin esperar a que le toque. `false` si ahora no hay nada que mirar. */
    fun checkDirect(serverId: String): Boolean {
        val inst = running[serverId] ?: return false
        val watching = inst.direct ?: inst.guard
        if (watching != null) {
            watching.checkNow()
            return true
        }
        // Quien vigilaba se fue al ver que no se llegaba: si se pide otra vez, se mira de verdad.
        if (!inst.reachedOnline || repository.loadServer(serverId)?.directEnabled != false) return false
        guardPort(serverId, inst)
        return inst.guard != null
    }

    private fun onDirect(serverId: String, inst: RunningInstance, direct: DirectState) {
        val t = nowTime()
        val address = if (direct.reachable == false) "" else direct.address
        val moved = synchronized(inst) {
            if (running[serverId] !== inst || inst.direct == null) return
            if (direct.reachable != false) prefs.notePort(inst.config.javaPort, open = true)
            // Guardada, porque la IP suele cambiar con un corte de luz o de internet, y entonces en pantalla ya no queda la de antes.
            direct.reachable == true && repository.notePublicIp(serverId, direct.ip)
        }
        updateState(serverId) { st ->
            if (running[serverId] !== inst || inst.direct == null) return@updateState st
            val event = when {
                moved -> ActivityEvent(t, "Tu dirección ha cambiado", address, "tunnel", address)
                st.direct != null && st.direct.reachable == direct.reachable -> null
                direct.reachable == true -> ActivityEvent(t, "Se puede entrar desde fuera", address, "tunnel", address)
                direct.reachable == null -> ActivityEvent(t, "No se ha podido comprobar si se llega desde fuera", address, "tunnel", address)
                else -> ActivityEvent(t, "No se llega desde fuera", direct.note, "tunnel")
            }
            st.copy(direct = direct, tunnelAddress = address, activityEvents = if (event == null) st.activityEvents else (listOf(event) + st.activityEvents).take(60))
        }
        if (moved) adminAlerts.notifyNewAddress(serverId, inst.config.name, address)
    }

    /** `null` si el móvil sale por datos móviles: ahí no hay router en el que abrir nada. */
    fun homeNetwork(): HomeNetwork? = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork
        val caps = cm.getNetworkCapabilities(net)
        val vpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val home = caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        val router = cm.getLinkProperties(net)?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        if (home) HomeNetwork(findLocalIp(), if (vpn || router == null) "192.168.1.1" else router, vpn) else null
    } catch (_: Exception) {
        null
    }

    /** Se ha elegido otra dirección: lo que se dijo de la de antes ya no cuenta. */
    fun clearTunnelProblem(serverId: String) = updateState(serverId) { it.copy(tunnelProblem = null) }

    /** Ejecuta una orden suelta del motor. Devuelve si fue bien y, si no, su último mensaje. */
    private fun runCliOneShot(dir: File, subArgs: List<String>): Pair<Boolean, String> {
        val bin = binaryFile()
        if (!bin.exists()) return false to "falta el motor"
        return try {
            val pb = ProcessBuilder(listOf(bin.absolutePath) + subArgs + listOf("--dir", dir.absolutePath))
            pb.directory(dir)
            pb.redirectErrorStream(true)
            pb.environment()["SOULSHALE_EULA"] = "true"
            pb.environment()["SOULSHALE_COLOR"] = "never"
            pb.environment()["SOULSHALE_PLUGINS__ENABLED"] = "false"
            pb.environment()["HOME"] = dir.absolutePath
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val proc = pb.start()
            proc.outputStream.close()
            // Hay que leer la salida: si se llena la tubería, el motor se queda parado para siempre.
            val tail = java.util.concurrent.atomic.AtomicReference("")
            val reader = Thread {
                try {
                    proc.inputStream.bufferedReader().forEachLine { l ->
                        if (l.isNotBlank()) tail.set(l.replace(EngineLog.PREFIX, "").trim())
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }
            if (!proc.waitFor(30, TimeUnit.MINUTES)) {
                proc.destroyForcibly()
                proc.waitFor(5, TimeUnit.SECONDS)
                return false to "tardó demasiado"
            }
            reader.join(2000)
            (proc.exitValue() == 0) to tail.get().take(200)
        } catch (e: Exception) {
            false to (e.message ?: "error desconocido")
        }
    }

    /** Olvida el consumo medido para volver a calibrar desde cero. */
    fun resetPowerCalibration() {
        synchronized(dischargeSamplesMa) {
            dischargeSamplesMa.clear()
            lastMeasuredDischargeMa = 0
            prefs.measuredDischargeMaActive = 0
            prefs.measuredDischargeMaIdle = 0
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
            // Some fuel gauges report the learned FULL capacity in
            // BATTERY_PROPERTY_CHARGE_COUNTER instead of the remaining charge.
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
            pluggedPeakPct = if (plugged) maxOf(pluggedPeakPct, pct) else -1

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
            localIp = findLocalIp(),
            thermalStatus = readThermalStatus(),
            batteryDraining = isDrainingWhilePlugged(plugged, pluggedPeakPct, pct),
            powerSave = isPowerSaving()
        )
    }

    private fun isPowerSaving(): Boolean = try {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isPowerSaveMode ||
            // El interruptor propio de Xiaomi, que no siempre enciende el de Android.
            android.provider.Settings.System.getInt(context.contentResolver, "POWER_SAVE_MODE_OPEN", 0) == 1
    } catch (_: Exception) {
        false
    }

    private fun readThermalStatus(): Int = try {
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
    } catch (_: Exception) {
        0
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
            // Starting point until this phone is measured on battery (2-8 players, mixed idle/active):
            // ~320 mA with screen dimmed ("Pantalla"), ~500 mA with the screen on.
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
            val found = ArrayList<Pair<String, String>>()
            for (iface in NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1") {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) addr.hostAddress?.let { found.add(iface.name to it) }
                }
            }
            pickLocalIp(found)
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
        // Android cierra la app si se detiene un servicio antes de que llegue a mostrarse: si todavía no
        // lo ha hecho, el propio servicio se para solo al ver que no hay nada en marcha.
        mainHandler.post {
            if (hasRunningServers() || !ServerService.inForeground) return@post
            try {
                context.stopService(Intent(context, ServerService::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private fun updateState(serverId: String, updater: (ServerRuntimeState) -> ServerRuntimeState) {
        // Lo tocan el lector del log, el sondeo y las órdenes: sin candado se perdían cambios.
        synchronized(stateLock) { states[serverId] = updater(getState(serverId)) }
        // Con un aviso en camino basta: cuando llegue, cuenta lo último. Una avalancha de líneas atascaría la pantalla.
        if (!telling.add(serverId)) return
        mainHandler.post {
            telling.remove(serverId)
            val state = getState(serverId)
            for (l in listeners) l.onServerStateChanged(serverId, state)
        }
    }

    private fun nowTime(): String = timeFmt.get()?.format(Date()) ?: "--:--"

    companion object {
        /** Lo que se guarda de una línea del registro. Con mods, un jugador puede hacer que una ocupe megas. */
        private const val MAX_LOG_LINE = 16_000
        const val LOW_BATTERY_THRESHOLD_PCT = 10
        const val RESUME_MIN_BATTERY_PCT = 15
        const val HUNG_ENGINE_POLLS = 30
        const val LOW_BATTERY_ALERT_INTERVAL_MS = 10 * 60 * 1000L
        const val SOULSHALE_RESTART_EXIT_CODE = 75
        const val WATCHDOG_MAX_RESTARTS = 3
        const val WATCHDOG_WINDOW_MS = 10 * 60 * 1000L
        private const val STOP_GRACE_S = 90L
        private const val DOOR_WAIT_MS = 90_000L
        private const val HUNG_SAVE_S = 30L
        private const val FAILED_START_S = 20L
        private const val KILLED_EXIT_CODE = 137
        private const val IN_WORLD_WAIT_MS = 60_000L
        private const val IN_WORLD_STEP_MS = 300L
        private const val IN_WORLD_STEP_EACH_MS = 50L
        private const val GREETING_DELAY_MS = 1200L
        private const val COMMAND_TIMEOUT_MS = 12_000L // el motor contesta como mucho a los 5 s
        private const val BULK_TIMEOUT_MS = 30 * 60 * 1000L
        private const val ODD_NAME_ATTEMPTS = 3
        private const val AWAY_ATTEMPTS = 10
        private const val AWAY_WAIT_MS = 1500L
        private const val PLAYER_NAME = """[^\s\[\]()<>,"/\\]{1,32}"""
        const val BRIDGE_SOCKET = "puente.sock"
        private val validTargetRegex = Regex("^[A-Za-z0-9_.:+-]{1,45}$")
        /** Los que se pueden escribir tal cual en cualquier orden, sin comillas. */
        private val plainNameRegex = Regex("^[A-Za-z0-9_.+-]{1,16}$")
        /** Los de Bedrock llevan un símbolo delante, y sin Modo Online cualquiera se puede poner alguno. */
        private val playerNameRegex = Regex("^[A-Za-z0-9_.+*~!-]{1,16}$")
        // `<jugador> …`, `* jugador …` (/me) y `jugador issued server command: …`
        private val chatLogRegex = Regex("""^(?:\[[^\]]+\]\s+)?(?:<[^>]+>\s|\*\s)|^\S+ issued server command: """)

        /** Nombre suelto que se puede poner en una orden: sin espacios, selectores ni comillas. */
        fun isValidPlayerName(name: String): Boolean = playerNameRegex.matches(name)

        /** Alguien que está dentro, en una orden (`kick`, `gamemode`, `tp`…). Sin Modo Online, uno se puede llamar «@a», y suelto querría decir «todos». */
        fun target(name: String): String =
            if (plainNameRegex.matches(name)) name else "@a[limit=1,name=\"${name.replace("\\", "\\\\").replace("\"", "\\\"")}\"]"

        /** Alguien en una orden de listas (`op`, `ban`, `whitelist`…). Esas leen el nombre tal cual hasta el espacio, y valen con él fuera. */
        fun profile(name: String): String = if (name.isNotEmpty() && name[0] != '@' && name.none { it.isWhitespace() }) name else target(name)

        /**
         * «120 72 -45», «120.5 72 -45.3», «120, 72, -45» o con coma decimal («120,5 72 -45,5»).
         * Devuelve el bloque que ocupa ese punto, o `null` si no son exactamente tres números.
         */
        fun parseCoordinates(text: String): Triple<Int, Int, Int>? {
            val clean = text.trim().trim('(', ')', '[', ']')
            // Con tres trozos separados por espacios, las comas pegadas a un número son decimales.
            val bySpace = clean.split(Regex("[\\s;/]+")).map { it.trim(',') }.filter { it.isNotEmpty() }
            val parts = if (bySpace.size == 3) bySpace else clean.split(Regex("[\\s,;/]+")).filter { it.isNotEmpty() }
            if (parts.size != 3) return null
            val n = parts.map { it.replace(',', '.').toDoubleOrNull()?.takeIf { d -> d.isFinite() && kotlin.math.abs(d) <= 3.0e7 } ?: return null }
            return Triple(kotlin.math.floor(n[0]).toInt(), kotlin.math.floor(n[1]).toInt(), kotlin.math.floor(n[2]).toInt())
        }

        fun parseGameType(lines: List<String>): String? = when (lines.joinToString(" ").trim().takeLast(1)) {
            "0" -> "survival"
            "1" -> "creative"
            "2" -> "adventure"
            "3" -> "spectator"
            else -> null
        }

        /** Entre las IPs del móvil, la de la Wi-Fi (o cable): nunca la de los datos móviles si hay otra. */
        fun pickLocalIp(ifaces: List<Pair<String, String>>): String {
            fun rank(name: String) = when {
                name.startsWith("wlan") -> 0
                name.startsWith("eth") -> 1
                name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("softap") -> 2
                name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("bt-pan") -> 3
                name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("tailscale") -> 5
                name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("radio") || name.startsWith("clat") || name.startsWith("v4-") -> 6
                else -> 4
            }
            return ifaces.minByOrNull { rank(it.first) }?.second ?: "127.0.0.1"
        }

        /** Última línea con pinta de error de un arranque fallido. */
        fun startFailureReason(lines: List<ConsoleLine>, code: Int): String {
            val texts = lines.map { it.text }.filter { !it.startsWith(">") && !it.startsWith("Lanzando") }
            val hit = texts.lastOrNull { l -> listOf("cannot", "error", "failed", "invalid", "unsupported", "in use", "must be").any { l.contains(it, true) } }
            hit?.let { EngineLog.brokenDatapack(it) }?.let { return "un datapack no es compatible con este motor ($it). Quítalo o actualízalo en Datapacks." }
            return (hit ?: texts.lastOrNull() ?: "código $code").take(220)
        }

        fun isValidCommandTarget(target: String): Boolean = validTargetRegex.matches(target)

        fun isPlayerChatLogLine(cleanLine: String): Boolean = chatLogRegex.containsMatchIn(cleanLine.trim())

        /** El motor contesta al empezar cada ciclo: mientras uno se alarga, no contesta. */
        fun silentText(sinceMs: Long, nowMs: Long = System.currentTimeMillis()): String =
            "Sin respuesta desde hace ${((nowMs - sinceMs) / 1000).coerceAtLeast(1)} s"

        fun shouldTriggerCriticalShutdown(
            criticalThresholdPct: Int,
            isOnline: Boolean,
            plugged: Boolean,
            pct: Int
        ): Boolean {
            if (criticalThresholdPct <= 0 || !isOnline || plugged) return false
            return pct in 1..criticalThresholdPct
        }

        /** Enchufado y bajando de verdad: un solo punto de diferencia puede ser ruido del medidor. */
        fun isDrainingWhilePlugged(plugged: Boolean, peakPct: Int, pct: Int): Boolean =
            plugged && pct > 0 && peakPct - pct >= 2

        fun hasBatteryToResume(plugged: Boolean, pct: Int, criticalThresholdPct: Int): Boolean =
            plugged || pct <= 0 || pct >= maxOf(RESUME_MIN_BATTERY_PCT, criticalThresholdPct + 5)

        /** Cada sondeo mudo dura entre 2,5 y 4,5 s: 30 seguidos es más de un minuto sin dar señales. */
        fun shouldKillHungEngine(silentPolls: Int, reachedOnline: Boolean, stopping: Boolean, watchdogEnabled: Boolean): Boolean =
            watchdogEnabled && reachedOnline && !stopping && silentPolls >= HUNG_ENGINE_POLLS

        fun exitReason(code: Int, killedAsHung: Boolean): String = when {
            killedAsHung -> "El motor dejó de responder"
            code == 137 -> "Android cerró el motor (memoria o límite de procesos)"
            else -> "Cierre inesperado (código $code)"
        }

        fun evaluateThermalAction(
            enabled: Boolean,
            currentlyThrottled: Boolean,
            tempC: Float,
            thresholdC: Float,
            thermalStatus: Int = PowerManager.THERMAL_STATUS_NONE
        ): String {
            if (!tempC.isFinite() || !thresholdC.isFinite()) return "NONE"
            if (!enabled) return if (currentlyThrottled) "RESTORE" else "NONE"
            // El chip se calienta mucho antes que la batería: si Android ya frena el móvil, no se espera a los 44 °C.
            val chipHot = thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
            val chipCool = thermalStatus <= PowerManager.THERMAL_STATUS_LIGHT
            return when {
                !currentlyThrottled && (tempC >= thresholdC || chipHot) -> "THROTTLE"
                currentlyThrottled && chipCool && tempC <= (thresholdC - 4.0f) -> "RESTORE"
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
                    if (!name.matches(Regex("^$PLAYER_NAME$"))) continue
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
                lower.startsWith("enviado: el motor está ocupado") -> true to raw
                // Antes que la rama de dar OP: «Made X no longer a server operator» también la cumple.
                lower.contains("no longer a server operator") -> {
                    val who = raw.substringAfter("Made ", "").substringBefore(" no longer").trim()
                    true to if (who.isNotEmpty()) "$who ya no es operador" else "Operador retirado"
                }
                lower.contains("made ") && lower.contains("a server operator") -> {
                    val who = raw.substringAfter("Made ", "").substringBefore(" a server operator").trim()
                    true to if (who.isNotEmpty()) "$who ahora es operador (nivel 4)" else "Operador activado (nivel 4)"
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
                lower.contains("invalid ip address") -> false to "IP inválida o jugador desconectado"
                lower.contains("no entity was found") -> false to "No está conectado (o no hay nadie que cumpla eso)"
                lower.contains("that player does not exist") || lower.contains("no player was found") -> {
                    false to "Jugador no encontrado (revisa el nombre exacto o conéctate primero)"
                }
                lower.contains("unknown or incomplete command") || lower.contains("incorrect argument") ||
                    lower.contains("<--[here]") || lower.startsWith("unknown ") || lower.startsWith("expected ") ||
                    lower.startsWith("invalid ") || lower.startsWith("could not ") || lower.startsWith("unable to ") -> {
                    false to "Error de comando: $raw"
                }
                else -> true to raw
            }
        }
    }
}
