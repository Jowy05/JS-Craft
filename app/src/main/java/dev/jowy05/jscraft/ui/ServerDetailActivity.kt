package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.ExternalBackups
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.UserFile
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.IpBanRecord
import dev.jowy05.jscraft.model.PlayerRecord
import dev.jowy05.jscraft.model.PregenProgress
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.ui.views.HoldToConfirmButton
import dev.jowy05.jscraft.ui.views.PlayerAvatarView
import dev.jowy05.jscraft.ui.views.TpsSparklineView
import java.util.Locale

class ServerDetailActivity : BaseActivity(), ServerManager.Listener {
    enum class SubPage(val title: String) {
        NONE(""),
        PLAYER_LIST("Jugadores"),
        PLAYER_DETAIL("Jugador"),
        WORLD("Mundo"),
        ACCESS("Acceso"),
        CONNECTION("Conexión"),
        TUNNEL_QR("Verificar túnel"),
        PERFORMANCE("Rendimiento"),
        POWER_COST("Gasto eléctrico"),
        LAG_DETECTOR("Detector de lag"),
        PREGEN("Pregenerar mundo"),
        SCHEDULES("Tareas programadas"),
        WEB_PANEL("Panel web local"),
        STORAGE("Almacenamiento"),
        MAINTENANCE("Mantenimiento y Pánico"),
        HEALTH_CHECK("Test de salud"),
        HALL_OF_FAME("Salón de la Fama"),
        WAYPOINTS("Waypoints"),
        HISTORY("Histórico 24h / 7d"),
        BOSSBAR("Barra superior"),
        RESOURCE_PACK("Pack de recursos"),
        ALERTS("Alertas del móvil"),
        RESOURCES("Recursos"),
        MEMORY("Memoria y reposo"),
        RULES("Reglas"),
        BACKUPS("Copias y migración"),
        DATAPACKS("Datapacks"),
        MODS("Mods"),
        KIOSK("Modo kiosco")
    }

    private val app get() = JsCraftApp.instance
    private lateinit var serverId: String
    private lateinit var config: ServerConfig
    private lateinit var panels: ServerSettingsPanels
    private lateinit var adminPanels: ServerAdminPanels

    private var currentTab = 0 // 0=Actividad, 1=Jugadores, 2=Ajustes
    private var showLiveConsole = false // false=Resumen timeline, true=En directo console
    private var currentSubPage = SubPage.NONE

    /** En la página abierta hay algo cambiado y sin guardar. La ponen las que deciden quién puede entrar: creer que se ha cerrado y que no sea así es lo peor. */
    var unsaved: () -> Boolean = { false }
    private var playerQuery = ""
    private var playerListTab = 1 // 0=Operadores, 1=Lista blanca, 2=Baneados
    private var playerDetailParent = SubPage.NONE
    private var selectedPlayer: PlayerRecord? = null
    private var cachedPlayers: List<PlayerRecord> = emptyList()
    private var cachedIpBans: List<IpBanRecord> = emptyList()
    private var lastRenderedOnlinePlayers: List<String> = emptyList()
    private var lastRenderedPregen: Pair<PregenProgress, Boolean>? = null
    private var lastTelemetry = DeviceTelemetry()
    private var kioskEngaged = false
    private var screenSaverOn = false
    private var autoDimmedByNightMode = false
    private var nightModeWasActive = false
    private var renderQueued = false
    private var touching = false
    private var lastRenderedPage: Any? = null
    private var lastRenderedStatus: ServerStatus? = null
    private var onSheetDismissed: (() -> Unit)? = null
    private var lastSaverTapMs = 0L
    private var shownCaptchaUrl: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var suggestRunnable: Runnable? = null

    private lateinit var tvTopTitle: TextView
    private lateinit var statusHeaderBox: View
    private lateinit var vHeaderDot: View
    private lateinit var tvHeaderStatus: TextView
    private lateinit var tvHeaderMetrics: TextView
    private lateinit var tvHeaderPlayers: TextView
    private lateinit var avatarRow: LinearLayout
    private lateinit var tpsSparkline: TpsSparklineView
    private lateinit var contentHost: FrameLayout
    private lateinit var consoleInputArea: View
    private lateinit var suggestScroll: View
    private lateinit var suggestContainer: LinearLayout
    private lateinit var etCommand: EditText
    private lateinit var runningActionBar: View
    private lateinit var stoppedActionBar: View
    private lateinit var bottomBarDivider: View
    private lateinit var sheetScrim: FrameLayout
    private lateinit var sheetContainer: LinearLayout
    private lateinit var screenSaverOverlay: FrameLayout
    private lateinit var screenSaverContent: LinearLayout
    private lateinit var tvSaverTitle: TextView
    private lateinit var tvSaverMetrics: TextView

    private lateinit var tvTabActivity: TextView
    private lateinit var tvTabPlayers: TextView
    private lateinit var tvTabSettings: TextView
    private lateinit var indTabActivity: View
    private lateinit var indTabPlayers: View
    private lateinit var indTabSettings: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_server_detail)

        serverId = intent.getStringExtra(EXTRA_SERVER_ID) ?: run { finish(); return }
        config = app.repository.loadServer(serverId) ?: run { finish(); return }
        panels = ServerSettingsPanels(this)
        adminPanels = ServerAdminPanels(this)
        lastTelemetry = app.serverManager.readDeviceTelemetry()

        bindViews()
        setupListeners()

        // Solo la primera vez: si Android recrea la pantalla horas después, el servidor pudo haberse
        // apagado a propósito.
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_AUTO_START, false)) {
            // En la lista ya se ha preguntado qué hacer si hay otro encendido.
            if (!intent.getBooleanExtra(EXTRA_JUST_CREATED, false)) startThisServer()
            else Ui.askToSwitch(this, config, onBoth = { startThisServer() }) { app.serverManager.switchToServer(serverId) { } }
        }
        intent.removeExtra(EXTRA_AUTO_START)

        renderHeaderAndBars(app.serverManager.getState(serverId))
        renderContent()
    }

    private fun bindViews() {
        tvTopTitle = findViewById(R.id.tvTopTitle)
        statusHeaderBox = findViewById(R.id.statusHeaderBox)
        vHeaderDot = findViewById(R.id.vHeaderDot)
        tvHeaderStatus = findViewById(R.id.tvHeaderStatus)
        tvHeaderMetrics = findViewById(R.id.tvHeaderMetrics)
        tvHeaderPlayers = findViewById(R.id.tvHeaderPlayers)
        avatarRow = findViewById(R.id.avatarRow)
        tpsSparkline = findViewById(R.id.tpsSparkline)
        contentHost = findViewById(R.id.contentHost)
        consoleInputArea = findViewById(R.id.consoleInputArea)
        suggestScroll = findViewById(R.id.suggestScroll)
        suggestContainer = findViewById(R.id.suggestContainer)
        etCommand = findViewById(R.id.etCommand)
        runningActionBar = findViewById(R.id.runningActionBar)
        stoppedActionBar = findViewById(R.id.stoppedActionBar)
        bottomBarDivider = findViewById(R.id.bottomBarDivider)
        sheetScrim = findViewById(R.id.sheetScrim)
        sheetContainer = findViewById(R.id.sheetContainer)
        screenSaverOverlay = findViewById(R.id.screenSaverOverlay)
        screenSaverContent = findViewById(R.id.screenSaverContent)
        tvSaverTitle = findViewById(R.id.tvSaverTitle)
        tvSaverMetrics = findViewById(R.id.tvSaverMetrics)

        tvTabActivity = findViewById(R.id.tvTabActivity)
        tvTabPlayers = findViewById(R.id.tvTabPlayers)
        tvTabSettings = findViewById(R.id.tvTabSettings)
        indTabActivity = findViewById(R.id.indTabActivity)
        indTabPlayers = findViewById(R.id.indTabPlayers)
        indTabSettings = findViewById(R.id.indTabSettings)
    }

    private fun setupListeners() {
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { handleBackAction() }
        findViewById<ImageButton>(R.id.btnTopGear).setOnClickListener {
            if (currentSubPage == SubPage.NONE && currentTab == 2) {
                openSubPage(SubPage.KIOSK)
            } else {
                popToRootTab(2)
            }
        }

        findViewById<View>(R.id.tabActivity).setOnClickListener { selectMainTab(0) }
        findViewById<View>(R.id.tabPlayers).setOnClickListener {
            selectMainTab(1)
            refreshPlayersList()
        }
        findViewById<View>(R.id.tabSettings).setOnClickListener { selectMainTab(2) }

        findViewById<View>(R.id.btnActionSave).setOnClickListener {
            app.serverManager.saveWorld(serverId) { _, msg ->
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btnActionScreen).setOnClickListener { toggleScreenSaver(true) }
        findViewById<View>(R.id.btnActionStop).setOnClickListener { showStopKioskSheet() }
        findViewById<View>(R.id.btnStartServer).setOnClickListener {
            startThisServer()
        }

        findViewById<View>(R.id.btnSendCommand).setOnClickListener { sendCurrentCommand() }
        etCommand.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                sendCurrentCommand()
                true
            } else false
        }
        etCommand.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString() ?: ""
                suggestRunnable?.let { mainHandler.removeCallbacks(it) }
                if (text.isBlank()) {
                    suggestScroll.visibility = View.GONE
                    return
                }
                val r = Runnable {
                    app.serverManager.suggestCommand(serverId, text) { res ->
                        // Puede llegar tarde, cuando ya se ha enviado o seguido escribiendo.
                        if (Ui.alive(this@ServerDetailActivity) && etCommand.text.toString() == text) renderSuggestions(text, res.start, res.suggestions)
                    }
                }
                suggestRunnable = r
                mainHandler.postDelayed(r, 140L)
            }
        })

        sheetScrim.setOnClickListener { hideBottomSheet(cancelled = true) }
        screenSaverOverlay.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastSaverTapMs < 450L) {
                toggleScreenSaver(false)
            }
            lastSaverTapMs = now
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val nextId = intent?.getStringExtra(EXTRA_SERVER_ID) ?: return
        if (!::serverId.isInitialized || nextId == serverId) return
        val nextCfg = app.repository.loadServer(nextId) ?: return
        setIntent(intent)
        intent.removeExtra(EXTRA_AUTO_START)
        serverId = nextId
        config = nextCfg
        currentSubPage = SubPage.NONE
        currentTab = 0
        // Nada del servidor anterior: ni borradores, ni listas, ni la hoja «Detener» (pararía este).
        hideBottomSheet()
        if (screenSaverOn) toggleScreenSaver(false)
        panels = ServerSettingsPanels(this)
        adminPanels = ServerAdminPanels(this)
        cachedPlayers = emptyList()
        cachedIpBans = emptyList()
        lastRenderedOnlinePlayers = emptyList()
        selectedPlayer = null
        shownCaptchaUrl = null
        nightModeWasActive = false
        etCommand.setText("")
        renderHeaderAndBars(app.serverManager.getState(serverId))
        renderContent(animate = false)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing || isDestroyed || !::serverId.isInitialized || !::config.isInitialized) return
        val reloaded = app.repository.loadServer(serverId)
        if (reloaded == null) {
            finish()
            return
        }
        config = reloaded
        app.serverManager.addListener(this)
        lastTelemetry = app.serverManager.readDeviceTelemetry()
        val st = app.serverManager.getState(serverId)
        renderHeaderAndBars(st)
        // Un formulario a medias no se rehace: al volver de copiar una URL se perdía lo escrito.
        if (contentHost.childCount == 0 || currentSubPage !in EDITABLE_PAGES) renderContent(animate = false)
        maybeEngageKiosk(st)
        if (currentTab == 1 || currentSubPage == SubPage.PLAYER_LIST) {
            refreshPlayersList()
        }
    }

    override fun onPause() {
        app.serverManager.removeListener(this)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBackAction()
    }

    private fun handleBackAction() {
        if (screenSaverOn) {
            toggleScreenSaver(false)
            return
        }
        if (sheetScrim.visibility == View.VISIBLE) {
            hideBottomSheet(cancelled = true)
            return
        }
        if (currentSubPage != SubPage.NONE) {
            if (!unsaved()) return popSubPage()
            Ui.confirm(this, "Hay cambios sin guardar", "Si sales ahora, se queda como estaba. Para guardarlos, dale a «Guardar», abajo del todo.", "Salir sin guardar") { popSubPage() }
            return
        }
        // Con la pantalla fijada solo se sale apagando. Sin kiosco se vuelve a la lista y el servidor sigue encendido.
        val st = app.serverManager.getState(serverId)
        val active = st.status == ServerStatus.ONLINE || st.status == ServerStatus.STARTING || st.status == ServerStatus.SLEEPING
        if (active && (kioskEngaged || app.kioskManager.isLocked())) {
            showStopKioskSheet()
            return
        }
        finish()
    }

    private fun maybeEngageKiosk(state: ServerRuntimeState) {
        val active = state.status == ServerStatus.ONLINE || state.status == ServerStatus.STARTING || state.status == ServerStatus.SLEEPING
        if (active && app.prefs.kioskAutoLock && !kioskEngaged) {
            kioskEngaged = app.kioskManager.enterKiosk(this)
        }
        if (!active && (kioskEngaged || app.kioskManager.isLocked())) {
            app.kioskManager.exitKiosk(this)
            kioskEngaged = false
        }
    }

    override fun onServerStateChanged(serverId: String, state: ServerRuntimeState) {
        if (isFinishing || isDestroyed || !::serverId.isInitialized || serverId != this.serverId) return
        renderHeaderAndBars(state)
        maybeEngageKiosk(state)

        // Night quiet mode screen dimming (auto-restores immediately when a player joins!)
        // Solo al entrar en modo noche: si el usuario despierta la pantalla, se queda despierta.
        val nightModeStarts = state.nightModeActive && !nightModeWasActive
        nightModeWasActive = state.nightModeActive
        if (nightModeStarts && app.prefs.nightModeDimScreen && !screenSaverOn) {
            autoDimmedByNightMode = true
            toggleScreenSaver(true)
        } else if (!state.nightModeActive && autoDimmedByNightMode && screenSaverOn) {
            autoDimmedByNightMode = false
            toggleScreenSaver(false)
        }

        // Auto-open QR verification screen if Soulshale emitted a new captcha URL
        val cap = state.tunnelCaptchaUrl
        if (cap != null && cap != shownCaptchaUrl) {
            shownCaptchaUrl = cap
            openSubPage(SubPage.TUNNEL_QR)
            return
        }

        if (currentSubPage == SubPage.NONE && currentTab == 1 && state.onlinePlayers != lastRenderedOnlinePlayers) {
            lastRenderedOnlinePlayers = state.onlinePlayers
            refreshPlayersList()
            queueRender()
        } else if (currentSubPage == SubPage.PREGEN && pregenView(state) != lastRenderedPregen) {
            lastRenderedPregen = pregenView(state)
            queueRender()
        } else if (currentSubPage in LIVE_PAGES || (currentSubPage == SubPage.NONE && currentTab == 0)) {
            queueRender()
        } else if (state.status != lastRenderedStatus) {
            // Paneles que dependen de si el servidor está en línea («Inicia el servidor primero»…).
            if (state.status == ServerStatus.ONLINE && (currentTab == 1 || currentSubPage == SubPage.PLAYER_LIST)) refreshPlayersList()
            if (currentSubPage !in EDITABLE_PAGES) queueRender()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touching = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(ev)
    }

    /** Agrupa los refrescos (llega uno por línea de log) y espera a que se levante el dedo. */
    private fun pregenView(state: ServerRuntimeState) = state.pregen?.let { it to it.isPaused(System.currentTimeMillis()) }

    private fun queueRender() {
        if (renderQueued) return
        renderQueued = true
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (touching) {
                    mainHandler.postDelayed(this, 150)
                    return
                }
                renderQueued = false
                if (Ui.alive(this@ServerDetailActivity)) renderContent(animate = false)
            }
        }, 350)
    }

    private fun startThisServer() {
        Ui.askNotifications(this)
        app.serverManager.startServer(serverId)
    }

    override fun onTelemetryUpdated(telemetry: DeviceTelemetry) {
        if (isFinishing || isDestroyed || !::serverId.isInitialized) return
        lastTelemetry = telemetry
        updateSaverTelemetry(app.serverManager.getState(serverId))
        if (currentSubPage == SubPage.PERFORMANCE || currentSubPage == SubPage.POWER_COST || (currentSubPage == SubPage.NONE && currentTab == 0 && !showLiveConsole)) {
            queueRender()
        }
    }

    private fun renderHeaderAndBars(state: ServerRuntimeState) {
        val showHeader = currentSubPage == SubPage.NONE || currentSubPage == SubPage.PLAYER_LIST || currentSubPage == SubPage.PLAYER_DETAIL
        tvTopTitle.text = if (showHeader) config.name else currentSubPage.title
        statusHeaderBox.visibility = if (showHeader) View.VISIBLE else View.GONE

        // Update dot & status text
        when (state.status) {
            ServerStatus.ONLINE -> {
                vHeaderDot.setBackgroundResource(R.drawable.dot_online)
                tvHeaderStatus.text = "En línea"
            }
            ServerStatus.STARTING -> {
                vHeaderDot.setBackgroundResource(R.drawable.dot_starting)
                tvHeaderStatus.text = "Iniciando · ${state.startPercent} %"
            }
            ServerStatus.SLEEPING -> {
                vHeaderDot.setBackgroundResource(R.drawable.dot_stopped)
                tvHeaderStatus.text = "En reposo"
            }
            ServerStatus.STOPPING -> {
                vHeaderDot.setBackgroundResource(R.drawable.dot_starting)
                tvHeaderStatus.text = "Deteniendo…"
            }
            ServerStatus.ERROR -> {
                vHeaderDot.setBackgroundResource(R.drawable.dot_starting)
                tvHeaderStatus.text = "Error"
            }
            ServerStatus.STOPPED -> {
                vHeaderDot.setBackgroundResource(R.drawable.dot_stopped)
                tvHeaderStatus.text = "Detenido"
            }
        }

        val ramText = if (state.serverRamMb >= 1024) {
            String.format(Locale.US, "%.1f GB RAM", state.serverRamMb / 1024.0)
        } else {
            "${state.serverRamMb} MB RAM"
        }
        tvHeaderMetrics.text = if (state.status == ServerStatus.ONLINE && state.silentSinceMs > 0L) {
            ServerManager.silentText(state.silentSinceMs)
        } else if (state.status == ServerStatus.ONLINE) {
            String.format(Locale.US, "%.1f TPS · %.1f ms · %s", state.tps, state.msptMean, ramText)
        } else if (state.status == ServerStatus.STARTING) {
            state.startStep.ifEmpty { "Cargando mundo…" }
        } else {
            "— TPS · — ms · $ramText"
        }

        tvHeaderPlayers.text = "${state.onlineCount}/${state.maxPlayers} jugadores"
        avatarRow.removeAllViews()
        for (p in state.onlinePlayers.take(4)) {
            avatarRow.addView(PlayerAvatarView(this).apply {
                setPlayerName(p)
                val sz = Ui.dp(this@ServerDetailActivity, 24)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                    marginStart = Ui.dp(this@ServerDetailActivity, 5)
                }
            })
        }

        tpsSparkline.setSamples(state.tpsHistory)

        updateSaverTelemetry(state)

        // Bottom console & action bar visibility
        val running = state.status == ServerStatus.ONLINE || state.status == ServerStatus.STARTING || state.status == ServerStatus.SLEEPING
        val isRootView = currentSubPage == SubPage.NONE || currentSubPage == SubPage.PLAYER_LIST || currentSubPage == SubPage.PLAYER_DETAIL
        consoleInputArea.visibility = if (running && isRootView) View.VISIBLE else View.GONE
        bottomBarDivider.visibility = if (isRootView) View.VISIBLE else View.GONE
        runningActionBar.visibility = if (running && isRootView) View.VISIBLE else View.GONE
        val canStart = !running && state.status != ServerStatus.STOPPING
        stoppedActionBar.visibility = if (canStart && isRootView) View.VISIBLE else View.GONE

        // Update tab bar styles
        val mainTabsBar = findViewById<View>(R.id.mainTabsBar)
        mainTabsBar.visibility = if (currentSubPage == SubPage.NONE) View.VISIBLE else View.GONE
        updateTabStyle(tvTabActivity, indTabActivity, currentTab == 0)
        updateTabStyle(tvTabPlayers, indTabPlayers, currentTab == 1)
        updateTabStyle(tvTabSettings, indTabSettings, currentTab == 2)
    }

    private fun updateTabStyle(tv: TextView, ind: View, active: Boolean) {
        tv.setTextColor(getColor(if (active) R.color.text_primary else R.color.text_secondary))
        ind.visibility = if (active) View.VISIBLE else View.INVISIBLE
    }

    private fun selectMainTab(tab: Int) {
        currentSubPage = SubPage.NONE
        currentTab = tab
        renderHeaderAndBars(app.serverManager.getState(serverId))
        renderContent(animate = true)
    }

    fun openSubPage(page: SubPage) {
        // Puede haber cambiado mientras: la dirección que da el servicio, por ejemplo, se guarda sola.
        config = app.repository.loadServer(serverId) ?: config
        unsaved = { false }
        currentSubPage = page
        renderHeaderAndBars(app.serverManager.getState(serverId))
        renderContent(animate = true)
    }

    fun popSubPage() {
        unsaved = { false }
        currentSubPage = when (currentSubPage) {
            SubPage.MEMORY -> SubPage.RESOURCES
            SubPage.RESOURCES -> SubPage.PERFORMANCE
            SubPage.TUNNEL_QR -> SubPage.CONNECTION
            SubPage.PLAYER_DETAIL -> playerDetailParent
            else -> SubPage.NONE
        }
        renderHeaderAndBars(app.serverManager.getState(serverId))
        renderContent(animate = true)
    }

    /** Sale de la ficha solo si sigue abierta: la respuesta puede llegar tras pulsar Atrás. */
    private fun leavePlayerDetail() {
        if (currentSubPage == SubPage.PLAYER_DETAIL) popSubPage()
    }

    fun popToRootTab(tab: Int) {
        selectMainTab(tab)
    }

    fun refreshIfOn(page: SubPage) {
        if (currentSubPage == page) renderContent(animate = false)
    }

    /** Para respuestas que llegan tarde: si mientras tanto se abrió un formulario, no se toca. */
    fun refreshCurrentView() {
        if (currentSubPage !in EDITABLE_PAGES) renderContent(animate = false)
    }

    /**
     * Guarda los cambios de un formulario abierto con [base] y devuelve la configuración resultante,
     * que pasa a ser la nueva base. `null` si no se ha podido (ya avisa): el borrador sigue en pantalla.
     */
    fun updateServerConfig(updated: ServerConfig, base: ServerConfig = config): ServerConfig? {
        config = try {
            app.repository.applyChanges(base, updated)
        } catch (e: Exception) {
            Ui.toast(this, "No se pudo guardar: ${e.message}", long = true)
            return null
        }
        renderHeaderAndBars(app.serverManager.getState(serverId))
        return config
    }

    /** «Guardado», avisando de que el motor solo lee estos ajustes al arrancar. */
    fun toastSaved(what: String) {
        val active = app.repository.isServerActive(serverId)
        Ui.toast(this, if (active) "$what · reinicia el servidor para aplicarlo" else what, long = active)
    }

    private fun renderContent(animate: Boolean = false) {
        val state = app.serverManager.getState(serverId)
        val view: View = when (currentSubPage) {
            SubPage.NONE -> when (currentTab) {
                0 -> buildActivityTab(state)
                1 -> buildPlayersTab(state)
                else -> buildSettingsTab()
            }
            SubPage.PLAYER_LIST -> buildPlayerListSubPage()
            SubPage.PLAYER_DETAIL -> buildPlayerDetailSubPage()
            SubPage.WORLD -> panels.buildWorld(config, state)
            SubPage.ACCESS -> panels.buildAccess(config, state)
            SubPage.CONNECTION -> panels.buildConnection(config, state, lastTelemetry)
            SubPage.TUNNEL_QR -> panels.buildTunnelQr(state)
            SubPage.PERFORMANCE -> panels.buildPerformance(config, state, lastTelemetry)
            SubPage.POWER_COST -> panels.buildPowerCost(config, state, lastTelemetry)
            SubPage.LAG_DETECTOR -> adminPanels.buildLagDetector(config, state)
            SubPage.PREGEN -> adminPanels.buildPregen(config, state)
            SubPage.SCHEDULES -> adminPanels.buildSchedules(config, state)
            SubPage.WEB_PANEL -> adminPanels.buildWebPanel(lastTelemetry)
            SubPage.STORAGE -> adminPanels.buildStorage(config, state)
            SubPage.MAINTENANCE -> adminPanels.buildMaintenance(config, state)
            SubPage.HEALTH_CHECK -> adminPanels.buildHealthCheck(config, state, lastTelemetry)
            SubPage.HALL_OF_FAME -> adminPanels.buildHallOfFame(config)
            SubPage.WAYPOINTS -> adminPanels.buildWaypoints(config, state)
            SubPage.HISTORY -> adminPanels.buildHistory(config)
            SubPage.BOSSBAR -> adminPanels.buildBossBar(config, state)
            SubPage.RESOURCE_PACK -> panels.buildResourcePack(config, state, lastTelemetry)
            SubPage.ALERTS -> adminPanels.buildAlerts(config)
            SubPage.RESOURCES -> panels.buildResources(config)
            SubPage.MEMORY -> panels.buildMemory(config)
            SubPage.RULES -> panels.buildRules(config, state)
            SubPage.BACKUPS -> panels.buildBackups(config, state)
            SubPage.DATAPACKS -> panels.buildDatapacks(config, state)
            SubPage.MODS -> panels.buildMods(config, state)
            SubPage.KIOSK -> panels.buildKiosk()
        }
        val page = listOf(serverId, currentSubPage, currentTab, showLiveConsole)
        val samePage = page == lastRenderedPage
        val old = contentHost.getChildAt(0)
        val oldV = old?.let { findScroll(it, ScrollView::class.java) }
        val oldH = old?.let { findScroll(it, HorizontalScrollView::class.java) }
        val y = oldV?.scrollY ?: 0
        val x = oldH?.scrollX ?: 0
        val isConsole = currentSubPage == SubPage.NONE && currentTab == 0 && showLiveConsole
        val atBottom = oldV == null || oldV.childCount == 0 || oldV.getChildAt(0).height - oldV.height - y < Ui.dp(this, 48)
        contentHost.removeAllViews()
        contentHost.addView(view)
        lastRenderedPage = page
        lastRenderedStatus = state.status
        // Un refresco no mueve al usuario de donde estaba leyendo.
        if ((samePage && (y > 0 || x > 0)) || isConsole) {
            view.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(this)
                    findScroll(view, ScrollView::class.java)?.let { sv ->
                        val bottom = if (sv.childCount > 0) (sv.getChildAt(0).height - sv.height).coerceAtLeast(0) else 0
                        sv.scrollTo(0, if (isConsole && (!samePage || atBottom)) bottom else y)
                    }
                    if (samePage) findScroll(view, HorizontalScrollView::class.java)?.scrollTo(x, 0)
                    return true
                }
            })
        }
        if (animate) Ui.fadeSwap(view, this)
    }

    private fun <T : View> findScroll(v: View, type: Class<T>): T? {
        if (type.isInstance(v)) return type.cast(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i), type)?.let { return it }
        return null
    }

    private fun buildActivityTab(state: ServerRuntimeState): View {
        val container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Mode toggle strip: Resumen vs En directo (consola)
        val toggleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 6))

            val liveDot = View(this@ServerDetailActivity).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 7), Ui.dp(this@ServerDetailActivity, 7)).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 7)
                }
                setBackgroundResource(if (state.status == ServerStatus.ONLINE) R.drawable.dot_online else R.drawable.dot_stopped)
            }
            addView(liveDot)
            addView(TextView(this@ServerDetailActivity).apply {
                text = if (showLiveConsole) "En directo" else "Actividad reciente"
                setTextColor(getColor(R.color.text_primary))
                textSize = 13.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@ServerDetailActivity).apply {
                text = if (showLiveConsole) "Ver resumen" else "Ver consola"
                setTextColor(getColor(R.color.accent))
                textSize = 12.5f
                setPadding(Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 4), Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 4))
                setBackgroundResource(R.drawable.bg_btn_secondary)
                setOnClickListener {
                    showLiveConsole = !showLiveConsole
                    renderContent(animate = true)
                }
            })
        }
        container.addView(toggleBar)

        if (state.lastError != null) {
            container.addView(TextView(this).apply {
                text = state.lastError
                setTextColor(getColor(R.color.status_danger))
                textSize = 12.5f
                typeface = Typeface.MONOSPACE
                setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 4), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 8))
            })
        }

        val feed = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 4), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 12))
        }

        if (showLiveConsole) {
            if (state.consoleLines.isEmpty()) {
                feed.addView(emptyHint("La consola aparecerá aquí al iniciar el servidor."))
            } else {
                for (line in state.consoleLines.takeLast(80)) {
                    feed.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, Ui.dp(this@ServerDetailActivity, 3), 0, Ui.dp(this@ServerDetailActivity, 3))
                        addView(TextView(this@ServerDetailActivity).apply {
                            text = line.time
                            setTextColor(getColor(R.color.text_tertiary))
                            textSize = 12f
                            typeface = Typeface.MONOSPACE
                            setPadding(0, 0, Ui.dp(this@ServerDetailActivity, 10), 0)
                        })
                        addView(TextView(this@ServerDetailActivity).apply {
                            text = line.text
                            setTextColor(getColor(R.color.text_primary))
                            textSize = 12.5f
                            typeface = Typeface.MONOSPACE
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                    })
                }
            }
        } else {
            // Battery + estimated unplugged runtime card
            feed.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_btn_secondary)
                setPadding(Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 9), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 9))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                }
                addView(ImageView(this@ServerDetailActivity).apply {
                    setImageResource(R.drawable.ic_battery)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18)).apply {
                        marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                    }
                })
                addView(TextView(this@ServerDetailActivity).apply {
                    text = lastTelemetry.formatBatteryHeadline()
                    setTextColor(getColor(if (!lastTelemetry.batteryPlugged && lastTelemetry.batteryPct <= 20) R.color.status_danger else R.color.text_primary))
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(TextView(this@ServerDetailActivity).apply {
                    text = String.format(Locale.US, "%.1f °C", lastTelemetry.batteryTempC)
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                })
                setOnClickListener { openSubPage(SubPage.PERFORMANCE) }
            })

            // Panic mode active alert banner
            if (state.panicModeActive) {
                feed.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_btn_secondary)
                    setPadding(Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                    }
                    addView(ImageView(this@ServerDetailActivity).apply {
                        setImageResource(R.drawable.ic_shield)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18)).apply {
                            marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                        }
                    })
                    addView(TextView(this@ServerDetailActivity).apply {
                        text = "MODO PÁNICO ACTIVO · Toca para desactivar"
                        setTextColor(getColor(R.color.status_danger))
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                    })
                    setOnClickListener { openSubPage(SubPage.MAINTENANCE) }
                })
            }

            // Night quiet mode active indicator
            if (state.nightModeActive) {
                feed.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_btn_secondary)
                    setPadding(Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 9), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 9))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                    }
                    addView(ImageView(this@ServerDetailActivity).apply {
                        setImageResource(R.drawable.ic_moon)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18)).apply {
                            marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                        }
                    })
                    addView(TextView(this@ServerDetailActivity).apply {
                        text = "Modo noche activo · volverá a la normalidad al entrar alguien"
                        setTextColor(getColor(R.color.accent))
                        textSize = 12.5f
                    })
                })
            }

            // Lo que tiene el móvil a medio gas: protección térmica y ahorro de energía
            val slowdowns = ArrayList<Pair<Int, String>>()
            if (state.thermalThrottled) slowdowns.add(R.drawable.ic_thermometer to String.format(Locale.US, "Protección térmica activa (%.1f °C) · visión a 4 chunks", lastTelemetry.batteryTempC))
            if (lastTelemetry.powerSave && state.status == ServerStatus.ONLINE) slowdowns.add(R.drawable.ic_battery to "Ahorro de energía activado · el servidor va más lento")
            for ((icon, label) in slowdowns) {
                feed.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_btn_secondary)
                    setPadding(Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 9), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 9))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                    }
                    addView(ImageView(this@ServerDetailActivity).apply {
                        setImageResource(icon)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18)).apply {
                            marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                        }
                    })
                    addView(TextView(this@ServerDetailActivity).apply {
                        text = label
                        setTextColor(getColor(R.color.status_starting))
                        textSize = 12.5f
                    })
                })
            }

            // Connection summary pill & quick admin actions when online
            if (state.status == ServerStatus.ONLINE) {
                val friend = app.repository.friendAddress(config, state, lastTelemetry)
                val addr = friend.text.ifEmpty { "${lastTelemetry.localIp}:${config.javaPort}" }
                // La dirección es la buena, pero con ella no entra nadie: falta abrir el puerto, no hay Wi-Fi, hay una VPN…
                val why = when {
                    state.direct?.reachable == false -> state.direct.note.substringBefore(". ")
                    config.directEnabled && !app.serverManager.isDirectOpen(serverId) -> "Desde fuera todavía no se entra"
                    else -> null
                }
                val closed = why != null
                feed.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_btn_secondary)
                    setPadding(Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                    }
                    addView(ImageView(this@ServerDetailActivity).apply {
                        setImageResource(R.drawable.ic_link)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18)).apply {
                            marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                        }
                    })
                    addView(TextView(this@ServerDetailActivity).apply {
                        text = if (closed) "$why. Toca para ver qué hacer." else Ui.breakable(addr)
                        setTextColor(getColor(if (closed) R.color.status_starting else R.color.text_primary))
                        textSize = 13f
                        if (!closed) typeface = Typeface.MONOSPACE
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(ImageView(this@ServerDetailActivity).apply {
                        setImageResource(if (closed) R.drawable.ic_warning else R.drawable.ic_copy)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 17), Ui.dp(this@ServerDetailActivity, 17))
                    })
                    setOnClickListener { if (closed) openSubPage(SubPage.CONNECTION) else Ui.copyToClipboard(this@ServerDetailActivity, "Dirección", addr) }
                })

                // Quick admin bar
                val quickBar = HorizontalScrollView(this).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                    }
                }
                val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                fun quickChip(label: String, onClick: () -> Unit) {
                    quickRow.addView(TextView(this@ServerDetailActivity).apply {
                        text = label
                        setTextColor(getColor(R.color.text_primary))
                        textSize = 12.5f
                        setBackgroundResource(R.drawable.bg_btn_secondary)
                        setPadding(Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 7), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 7))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = Ui.dp(this@ServerDetailActivity, 8)
                        }
                        setOnClickListener { onClick() }
                    })
                }
                quickChip("Invitar") { shareServerInvite() }
                quickChip("Día") {
                    quickCommand("time set day", "Hora ajustada a día")
                }
                quickChip("Despejar") {
                    quickCommand("weather clear", "Clima despejado")
                }
                quickChip(if (state.panicModeActive) "Pánico ON" else "Pánico") { openSubPage(SubPage.MAINTENANCE) }
                quickChip("Limpiar") {
                    app.serverManager.cleanGroundItemsWithCountdown(serverId) { _, msg ->
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    }
                }
                quickChip("Waypoints") { openSubPage(SubPage.WAYPOINTS) }
                quickChip("BossBar") { openSubPage(SubPage.BOSSBAR) }
                quickChip("Fama") { openSubPage(SubPage.HALL_OF_FAME) }
                quickChip("Histórico") { openSubPage(SubPage.HISTORY) }
                quickChip("Anuncio") { promptBroadcastTitle() }
                quickChip("Salud") { openSubPage(SubPage.HEALTH_CHECK) }
                if (config.kind != ServerKind.MODS) {
                    quickChip("Lag") { openSubPage(SubPage.LAG_DETECTOR) }
                    quickChip("Pregen") { openSubPage(SubPage.PREGEN) }
                }
                quickChip(if (app.webPanel.isRunning()) "Web ON" else "Panel Web") { openSubPage(SubPage.WEB_PANEL) }
                if (app.repository.listServers().size > 1) {
                    quickChip("Rotar") { promptSwitchServer() }
                }
                quickBar.addView(quickRow)
                feed.addView(quickBar)
            }

            if (state.activityEvents.isEmpty()) {
                feed.addView(emptyHint(if (config.kind == ServerKind.MODS) "Pulsa «Iniciar servidor». La primera vez descarga Java y Minecraft: tarda unos minutos." else "Pulsa «Iniciar servidor» para arrancar Soulshale en este móvil."))
            } else {
                for (ev in state.activityEvents.take(25)) {
                    val iconRes = when (ev.kind) {
                        "join", "leave" -> R.drawable.ic_users
                        "backup", "save" -> R.drawable.ic_database
                        "tunnel" -> R.drawable.ic_link
                        "lag", "backup-failed" -> R.drawable.ic_warning
                        else -> R.drawable.ic_server_stack
                    }
                    feed.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, Ui.dp(this@ServerDetailActivity, 9), 0, Ui.dp(this@ServerDetailActivity, 9))
                        if (ev.copyText != null) {
                            setBackgroundResource(R.drawable.bg_row_ripple)
                            setOnClickListener { Ui.copyToClipboard(this@ServerDetailActivity, "Dirección", ev.copyText) }
                        }
                        addView(ImageView(this@ServerDetailActivity).apply {
                            setImageResource(iconRes)
                            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 19), Ui.dp(this@ServerDetailActivity, 19)).apply {
                                marginEnd = Ui.dp(this@ServerDetailActivity, 12)
                            }
                        })
                        addView(LinearLayout(this@ServerDetailActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            addView(TextView(this@ServerDetailActivity).apply {
                                text = ev.title
                                setTextColor(getColor(R.color.text_primary))
                                textSize = 14f
                            })
                            if (!ev.subtitle.isNullOrEmpty()) {
                                addView(TextView(this@ServerDetailActivity).apply {
                                    text = ev.subtitle
                                    setTextColor(getColor(R.color.text_secondary))
                                    textSize = 12f
                                    typeface = Typeface.MONOSPACE
                                })
                            }
                        })
                        addView(TextView(this@ServerDetailActivity).apply {
                            text = ev.time
                            setTextColor(getColor(R.color.text_secondary))
                            textSize = 12.5f
                            typeface = Typeface.MONOSPACE
                        })
                    })
                }
            }
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(feed)
        }
        container.addView(scroll)
        return container
    }

    /** Ejecuta una orden y dice [okText] solo si el motor la ha aceptado. */
    private fun quickCommand(cmd: String, okText: String) {
        app.serverManager.runCommand(serverId, cmd) { fb ->
            val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
            Ui.toast(this, if (ok) okText else msg)
        }
    }

    private fun buildPlayersTab(state: ServerRuntimeState): View {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lastRenderedOnlinePlayers = state.onlinePlayers
        val onlineList = state.onlinePlayers.map { name ->
            val matched = if (config.onlineMode) {
                cachedPlayers.firstOrNull { it.name.equals(name, true) }
            } else {
                cachedPlayers.firstOrNull { it.name == name }
            }
            matched?.copy(
                isOnline = true,
                onlineSince = state.onlineSinceMap[name]
            ) ?: PlayerRecord(name, isOnline = true, onlineSince = state.onlineSinceMap[name])
        }

        if (onlineList.isEmpty()) {
            list.addView(emptyHint("No hay jugadores conectados ahora mismo.").apply {
                setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 18))
            })
        } else {
            for (p in onlineList) {
                list.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_row_ripple)
                    setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 12))
                    addView(PlayerAvatarView(this@ServerDetailActivity).apply {
                        setPlayerName(p.name)
                        val sz = Ui.dp(this@ServerDetailActivity, 36)
                        layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = Ui.dp(this@ServerDetailActivity, 14) }
                    })
                    addView(LinearLayout(this@ServerDetailActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        addView(TextView(this@ServerDetailActivity).apply {
                            text = p.name
                            setTextColor(getColor(R.color.text_primary))
                            textSize = 15.5f
                        })
                        val pingPart = if (p.pingMs >= 0) "${p.pingMs} ms · " else ""
                        val sub = when {
                            p.opCaseMismatch -> "${pingPart}OP con mayúsculas distintas (${p.opStoredName}) · pulsa"
                            p.isOp && !p.onlineSince.isNullOrEmpty() -> "${pingPart}Operador (Nivel ${p.opLevel}) · desde ${p.onlineSince}"
                            p.isOp -> "${pingPart}Operador (Nivel ${p.opLevel})"
                            !p.onlineSince.isNullOrEmpty() -> "${pingPart}En línea desde las ${p.onlineSince}"
                            else -> "${pingPart}En línea"
                        }
                        addView(TextView(this@ServerDetailActivity).apply {
                            text = sub
                            setTextColor(getColor(if (p.opCaseMismatch) R.color.status_starting else R.color.text_secondary))
                            textSize = 12f
                        })
                    })
                    addView(ImageView(this@ServerDetailActivity).apply {
                        setImageResource(R.drawable.ic_chevron_right)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18))
                    })
                    setOnClickListener {
                        playerDetailParent = SubPage.NONE
                        selectedPlayer = p
                        openSubPage(SubPage.PLAYER_DETAIL)
                    }
                })
            }
        }

        list.addView(Ui.divider(this))
        list.addView(Ui.navRow(this, R.drawable.ic_users, "Operadores") {
            playerQuery = ""; playerListTab = 0; openSubPage(SubPage.PLAYER_LIST); refreshPlayersList()
        })
        list.addView(Ui.divider(this))
        list.addView(Ui.navRow(this, R.drawable.ic_shield, "Lista blanca") {
            playerQuery = ""; playerListTab = 1; openSubPage(SubPage.PLAYER_LIST); refreshPlayersList()
        })
        list.addView(Ui.divider(this))
        list.addView(Ui.navRow(this, R.drawable.ic_ban, "Baneados") {
            playerQuery = ""; playerListTab = 2; openSubPage(SubPage.PLAYER_LIST); refreshPlayersList()
        })
        list.addView(Ui.divider(this))

        return ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
    }

    private fun buildPlayerListSubPage(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 3 sub-tabs: Operadores | Lista blanca | Baneados (matching mockup 1!)
        val subTabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 44))
        }
        val names = listOf("Operadores", "Lista blanca", "Baneados")
        for (i in 0..2) {
            val active = playerListTab == i
            subTabs.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setBackgroundResource(R.drawable.bg_row_ripple)
                addView(TextView(this@ServerDetailActivity).apply {
                    text = names[i]
                    setTextColor(getColor(if (active) R.color.text_primary else R.color.text_secondary))
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f)
                })
                addView(View(this@ServerDetailActivity).apply {
                    setBackgroundColor(getColor(R.color.accent_strong))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 2)).apply {
                        setMargins(Ui.dp(this@ServerDetailActivity, 8), 0, Ui.dp(this@ServerDetailActivity, 8), 0)
                    }
                    visibility = if (active) View.VISIBLE else View.INVISIBLE
                })
                setOnClickListener { playerListTab = i; renderContent(animate = false) }
            })
        }
        root.addView(subTabs)
        root.addView(Ui.divider(this))

        // Search box
        var query = playerQuery
        val itemsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun fillItems() {
            itemsBox.removeAllViews()
            val filtered = cachedPlayers.filter { p ->
                val matchesTab = when (playerListTab) {
                    0 -> p.isOp
                    1 -> p.isWhitelisted
                    else -> p.isBanned
                }
                matchesTab && (query.isEmpty() || p.name.contains(query, true))
            }
            for (p in filtered) {
                itemsBox.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_row_ripple)
                    setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 11), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 11))
                    addView(PlayerAvatarView(this@ServerDetailActivity).apply {
                        setPlayerName(p.name)
                        val sz = Ui.dp(this@ServerDetailActivity, 32)
                        layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = Ui.dp(this@ServerDetailActivity, 14) }
                    })
                    addView(TextView(this@ServerDetailActivity).apply {
                        text = p.name
                        setTextColor(getColor(R.color.text_primary))
                        textSize = 15.5f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(ImageButton(this@ServerDetailActivity).apply {
                        setImageResource(R.drawable.ic_close)
                        setBackgroundResource(R.drawable.bg_row_ripple)
                        val pad = Ui.dp(this@ServerDetailActivity, 8)
                        setPadding(pad, pad, pad, pad)
                        setOnClickListener {
                            if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                                Toast.makeText(this@ServerDetailActivity, "Inicia el servidor para modificar jugadores", Toast.LENGTH_SHORT).show()
                                return@setOnClickListener
                            }
                            val namesake = app.serverManager.getState(serverId).onlinePlayers.firstOrNull { it.equals(p.name, true) }
                            if (!config.onlineMode && namesake != null && namesake != p.name) {
                                // El servidor entendería que es el conectado, y se lo quitaría a él.
                                Ui.toast(this@ServerDetailActivity, "«$namesake» está conectado y se escribe igual: espera a que salga para quitar a «${p.name}»", long = true)
                                return@setOnClickListener
                            }
                            val cmd = when (playerListTab) {
                                0 -> "deop ${ServerManager.profile(p.name)}"
                                1 -> "whitelist remove ${ServerManager.profile(p.name)}"
                                else -> "pardon ${ServerManager.profile(p.name)}"
                            }
                            app.serverManager.runCommand(serverId, cmd) { fb ->
                                val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                                Toast.makeText(this@ServerDetailActivity, msg, Toast.LENGTH_SHORT).show()
                                refreshPlayersList()
                            }
                        }
                    })
                    setOnClickListener {
                        playerDetailParent = SubPage.PLAYER_LIST
                        selectedPlayer = p
                        openSubPage(SubPage.PLAYER_DETAIL)
                    }
                })
            }

            // + Añadir jugador
            itemsBox.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_row_ripple)
                setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 15), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 15))
                addView(TextView(this@ServerDetailActivity).apply {
                    text = if (playerListTab == 2) "+   Banear jugador" else "+   Añadir jugador"
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 15f
                })
                setOnClickListener { promptAddPlayer() }
            })

            // #4: IP Bans section inside Baneados tab
            if (playerListTab == 2) {
                itemsBox.addView(Ui.divider(this))
                val filteredIps = cachedIpBans.filter { query.isEmpty() || it.ip.contains(query, true) || it.reason.contains(query, true) }
                itemsBox.addView(TextView(this).apply {
                    text = "IPs baneadas (${filteredIps.size})"
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 13f
                    setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 14), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 6))
                })
                for (ipRec in filteredIps) {
                    itemsBox.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 10))
                        addView(ImageView(this@ServerDetailActivity).apply {
                            setImageResource(R.drawable.ic_ban)
                            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 20)).apply {
                                marginEnd = Ui.dp(this@ServerDetailActivity, 12)
                            }
                        })
                        addView(LinearLayout(this@ServerDetailActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            addView(TextView(this@ServerDetailActivity).apply {
                                text = ipRec.ip
                                setTextColor(getColor(R.color.text_primary))
                                textSize = 14.5f
                                typeface = Typeface.MONOSPACE
                            })
                            if (ipRec.reason.isNotBlank()) {
                                addView(TextView(this@ServerDetailActivity).apply {
                                    text = ipRec.reason
                                    setTextColor(getColor(R.color.text_secondary))
                                    textSize = 12f
                                })
                            }
                        })
                        addView(ImageButton(this@ServerDetailActivity).apply {
                            setImageResource(R.drawable.ic_close)
                            setBackgroundResource(R.drawable.bg_row_ripple)
                            val pad = Ui.dp(this@ServerDetailActivity, 8)
                            setPadding(pad, pad, pad, pad)
                            setOnClickListener {
                                if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                                    Toast.makeText(this@ServerDetailActivity, "Inicia el servidor para desbanear IPs", Toast.LENGTH_SHORT).show()
                                    return@setOnClickListener
                                }
                                app.serverManager.pardonIp(serverId, ipRec.ip) { _, msg ->
                                    Toast.makeText(this@ServerDetailActivity, msg, Toast.LENGTH_SHORT).show()
                                    refreshPlayersList()
                                }
                            }
                        })
                    })
                }
                itemsBox.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_row_ripple)
                    setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 14), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 16))
                    addView(TextView(this@ServerDetailActivity).apply {
                        text = "+   Banear IP (o jugador conectado)"
                        setTextColor(getColor(R.color.status_danger))
                        textSize = 14.5f
                    })
                    setOnClickListener { promptBanIp() }
                })
            }
        }

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_input)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 42)).apply {
                val m = Ui.dp(this@ServerDetailActivity, 14)
                setMargins(m, m, m, Ui.dp(this@ServerDetailActivity, 8))
            }
            setPadding(Ui.dp(this@ServerDetailActivity, 12), 0, Ui.dp(this@ServerDetailActivity, 12), 0)
            addView(ImageView(this@ServerDetailActivity).apply {
                setImageResource(R.drawable.ic_search)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 18), Ui.dp(this@ServerDetailActivity, 18)).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                }
            })
            addView(EditText(this@ServerDetailActivity).apply {
                hint = "Buscar jugador"
                setText(playerQuery)
                setSelection(text.length)
                background = null
                setTextColor(getColor(R.color.text_primary))
                setHintTextColor(getColor(R.color.text_tertiary))
                textSize = 14.5f
                isSingleLine = true
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        query = s?.toString()?.trim() ?: ""
                        playerQuery = query
                        fillItems()
                    }
                })
            })
        }
        root.addView(searchRow)
        fillItems()
        root.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(itemsBox)
        })
        return root
    }

    private fun buildPlayerDetailSubPage(): View {
        val initialPlayer = selectedPlayer ?: return emptyHint("Sin jugador seleccionado")
        var currentPlayer = initialPlayer
        var opVal = currentPlayer.isOp
        var wlVal = currentPlayer.isWhitelisted

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 16), Ui.dp(this@ServerDetailActivity, 16))
        }

        // Player header (matching mockup 1 center!)
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@ServerDetailActivity, 14))
            addView(PlayerAvatarView(this@ServerDetailActivity).apply {
                setPlayerName(currentPlayer.name)
                val sz = Ui.dp(this@ServerDetailActivity, 44)
                layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = Ui.dp(this@ServerDetailActivity, 14) }
            })
            addView(LinearLayout(this@ServerDetailActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@ServerDetailActivity).apply {
                    text = currentPlayer.name
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 18f
                })
                addView(TextView(this@ServerDetailActivity).apply {
                    text = if (currentPlayer.isOnline) {
                        val parts = mutableListOf("En línea desde las ${currentPlayer.onlineSince ?: "--:--"}")
                        if (currentPlayer.pingMs >= 0) parts.add("${currentPlayer.pingMs} ms")
                        if (currentPlayer.dimension.isNotEmpty()) parts.add(currentPlayer.dimension)
                        parts.joinToString(" · ")
                    } else {
                        "Desconectado"
                    }
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                })
            })
        })

        if (currentPlayer.opCaseMismatch && !currentPlayer.opStoredName.isNullOrEmpty()) {
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val pad = Ui.dp(this@ServerDetailActivity, 12)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(this@ServerDetailActivity, 10)
                }
                addView(ImageView(this@ServerDetailActivity).apply {
                    setImageResource(R.drawable.ic_warning)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 20)).apply {
                        marginEnd = Ui.dp(this@ServerDetailActivity, 10)
                    }
                })
                addView(TextView(this@ServerDetailActivity).apply {
                    text = "En modo sin verificar, «${currentPlayer.opStoredName}» y «${currentPlayer.name}» tienen distinto UUID. Activa Operador abajo para corregir los permisos."
                    setTextColor(getColor(R.color.status_starting))
                    textSize = 12.5f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
            })
        }

        fun applyOp(enable: Boolean, onDone: (Boolean) -> Unit = {}) {
            if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                Toast.makeText(this@ServerDetailActivity, "Inicia el servidor primero para cambiar permisos", Toast.LENGTH_SHORT).show()
                onDone(false)
                return
            }
            val mismatchOld = currentPlayer.opStoredName
            if (enable && currentPlayer.opCaseMismatch && !mismatchOld.isNullOrEmpty() && mismatchOld != currentPlayer.name) {
                app.serverManager.runCommand(serverId, "deop $mismatchOld") {}
            }
            val cmd = if (enable) "op ${ServerManager.profile(currentPlayer.name)}" else "deop ${ServerManager.profile(currentPlayer.name)}"
            app.serverManager.runCommand(serverId, cmd) { fb ->
                val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                Toast.makeText(this@ServerDetailActivity, msg, Toast.LENGTH_SHORT).show()
                if (ok) {
                    currentPlayer = currentPlayer.copy(
                        isOp = enable,
                        opLevel = 4,
                        opCaseMismatch = false,
                        opStoredName = null
                    )
                    selectedPlayer = currentPlayer
                }
                refreshPlayersList()
                onDone(ok)
            }
        }

        fun applyWhitelist(enable: Boolean, onDone: (Boolean) -> Unit = {}) {
            if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                Toast.makeText(this@ServerDetailActivity, "Inicia el servidor primero para editar la lista blanca", Toast.LENGTH_SHORT).show()
                onDone(false)
                return
            }
            val cmd = if (enable) "whitelist add ${ServerManager.profile(currentPlayer.name)}" else "whitelist remove ${ServerManager.profile(currentPlayer.name)}"
            app.serverManager.runCommand(serverId, cmd) { fb ->
                val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                val stillIn = ok && !enable && currentPlayer.isOp
                Ui.toast(this@ServerDetailActivity, if (stillIn) "$msg Pero es operador, y a esos la lista no los para: quítale también eso." else msg, long = stillIn)
                if (ok) {
                    currentPlayer = currentPlayer.copy(isWhitelisted = enable)
                    selectedPlayer = currentPlayer
                }
                refreshPlayersList()
                onDone(ok)
            }
        }

        box.addView(
            Ui.switchRow(
                this,
                R.drawable.ic_shield,
                "Operador",
                "Nivel 4 · Permite /gamemode, /tp, /give… en el chat",
                "Jugador normal (sin comandos)",
                opVal
            ) { checked ->
                opVal = checked
                applyOp(checked) { ok ->
                    if (!ok && currentSubPage == SubPage.PLAYER_DETAIL) {
                        renderContent(animate = false)
                    }
                }
            }
        )
        box.addView(
            Ui.switchRow(
                this,
                R.drawable.ic_users,
                "Lista blanca",
                "Autorizado",
                "No incluido",
                wlVal
            ) { checked ->
                wlVal = checked
                applyWhitelist(checked) { ok ->
                    if (!ok && currentSubPage == SubPage.PLAYER_DETAIL) {
                        renderContent(animate = false)
                    }
                }
            }
        )

        box.addView(TextView(this).apply {
            text = "Motivo opcional"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 13.5f
            setPadding(Ui.dp(this@ServerDetailActivity, 4), Ui.dp(this@ServerDetailActivity, 12), 0, Ui.dp(this@ServerDetailActivity, 6))
        })
        val etReason = EditText(this).apply {
            hint = "Motivo opcional"
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_tertiary))
            textSize = 14f
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            setBackgroundResource(R.drawable.bg_input)
            val pad = Ui.dp(this@ServerDetailActivity, 12)
            setPadding(pad, pad, pad, pad)
        }
        box.addView(etReason)

        // Quick player actions: gamemode + TP + give
        box.addView(TextView(this).apply {
            text = "Acciones rápidas"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 13.5f
            setPadding(Ui.dp(this@ServerDetailActivity, 4), Ui.dp(this@ServerDetailActivity, 10), 0, Ui.dp(this@ServerDetailActivity, 6))
        })
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 40))
            val modes = listOf("Creativo" to "creative", "Survival" to "survival", "Espectador" to "spectator")
            for ((idx, m) in modes.withIndex()) {
                addView(TextView(this@ServerDetailActivity).apply {
                    text = m.first
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.bg_btn_secondary)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (idx > 0) marginStart = Ui.dp(this@ServerDetailActivity, 6)
                    }
                    setOnClickListener {
                        if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                            Toast.makeText(this@ServerDetailActivity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                            return@setOnClickListener
                        }
                        val cmd = "gamemode ${m.second} ${ServerManager.target(currentPlayer.name)}"
                        app.serverManager.runCommand(serverId, cmd) { fb ->
                            val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                            Toast.makeText(this@ServerDetailActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                })
            }
        })
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 40)).apply {
                topMargin = Ui.dp(this@ServerDetailActivity, 8)
            }
            addView(TextView(this@ServerDetailActivity).apply {
                text = "TP a jugador…"
                setTextColor(getColor(R.color.text_primary))
                textSize = 13f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_secondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 6)
                }
                setOnClickListener { promptTeleportPlayer(currentPlayer.name) }
            })
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Dar objeto…"
                setTextColor(getColor(R.color.text_primary))
                textSize = 13f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_secondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginStart = Ui.dp(this@ServerDetailActivity, 6)
                }
                setOnClickListener { promptGiveItem(currentPlayer.name) }
            })
        })

        // Expulsar | Banear | Ban IP
        box.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 44)).apply {
                topMargin = Ui.dp(this@ServerDetailActivity, 14)
            }
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Expulsar"
                setTextColor(getColor(R.color.text_primary))
                textSize = 13.5f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_secondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 6)
                }
                setOnClickListener {
                    val reason = etReason.text.toString().trim()
                    val cmd = if (reason.isEmpty()) "kick ${ServerManager.target(currentPlayer.name)}" else "kick ${ServerManager.target(currentPlayer.name)} $reason"
                    app.serverManager.runCommand(serverId, cmd) { fb ->
                        val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                        Toast.makeText(this@ServerDetailActivity, msg, Toast.LENGTH_SHORT).show()
                        refreshPlayersList()
                    }
                }
            })
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Banear"
                setTextColor(getColor(R.color.text_primary))
                textSize = 13.5f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_secondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 6)
                }
                setOnClickListener {
                    val reason = etReason.text.toString().trim()
                    val cmd = if (reason.isEmpty()) "ban ${ServerManager.profile(currentPlayer.name)}" else "ban ${ServerManager.profile(currentPlayer.name)} $reason"
                    Ui.confirm(this@ServerDetailActivity, "Banear a ${currentPlayer.name}", "No podrá volver a entrar hasta que lo quites de Baneados.", "Banear") {
                        app.serverManager.runCommand(serverId, cmd) { fb ->
                            val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                            Ui.toast(this@ServerDetailActivity, msg)
                            refreshPlayersList()
                            if (ok) leavePlayerDetail()
                        }
                    }
                }
            })
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Ban IP"
                setTextColor(getColor(R.color.status_danger))
                textSize = 13.5f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_secondary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                        Toast.makeText(this@ServerDetailActivity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    val reason = etReason.text.toString().trim()
                    Ui.confirm(this@ServerDetailActivity, "Banear la IP de ${currentPlayer.name}", "Tampoco podrá entrar nadie más que comparta su conexión (su casa, su residencia…).", "Banear IP") {
                        app.serverManager.banIp(serverId, currentPlayer.name, reason) { ok, msg ->
                            Ui.toast(this@ServerDetailActivity, msg, long = true)
                            refreshPlayersList()
                            if (ok) leavePlayerDetail()
                        }
                    }
                }
            })
        })

        // Guardar cambios primary lavender button
        box.addView(LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 48)).apply {
                topMargin = Ui.dp(this@ServerDetailActivity, 12)
            }
            setBackgroundResource(R.drawable.bg_btn_primary)
            gravity = Gravity.CENTER
            isClickable = true
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Guardar cambios"
                setTextColor(getColor(R.color.text_on_accent))
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
            })
            setOnClickListener {
                if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
                    Toast.makeText(this@ServerDetailActivity, "Inicia el servidor para guardar cambios de jugador", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (opVal != currentPlayer.isOp || currentPlayer.opCaseMismatch) {
                    applyOp(opVal) {
                        if (wlVal != currentPlayer.isWhitelisted) {
                            applyWhitelist(wlVal) { ok -> if (ok) leavePlayerDetail() }
                        } else if (it) {
                            leavePlayerDetail()
                        }
                    }
                } else if (wlVal != currentPlayer.isWhitelisted) {
                    applyWhitelist(wlVal) { ok -> if (ok) leavePlayerDetail() }
                } else {
                    Toast.makeText(this@ServerDetailActivity, "Permisos de ${currentPlayer.name} actualizados", Toast.LENGTH_SHORT).show()
                    refreshPlayersList()
                    popSubPage()
                }
            }
        })

        return ScrollView(this).apply { addView(box) }
    }

    private fun buildSettingsTab(): View {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val power = app.serverManager.estimateServerPowerCost()
        val powerSub = String.format(
            Locale.getDefault(),
            "~%.2f €/mes · %.1f W enchufado (%.3f €/kWh)",
            power.eurPerMonth, power.wallWatts, power.priceEurKwh
        )
        val webSub = if (app.webPanel.isRunning()) {
            "Activo · http://${lastTelemetry.localIp}:${app.webPanel.currentPort()} · PIN ${app.prefs.webPanelPin}"
        } else {
            "Controla el server desde el PC en tu Wi-Fi"
        }
        val rows = listOf(
            Triple(R.drawable.ic_world, "Mundo", SubPage.WORLD),
            Triple(R.drawable.ic_lock, "Acceso", SubPage.ACCESS),
            Triple(R.drawable.ic_wifi, "Conexión", SubPage.CONNECTION),
            Triple(R.drawable.ic_users, "Salón de la Fama", SubPage.HALL_OF_FAME),
            Triple(R.drawable.ic_globe, "Waypoints", SubPage.WAYPOINTS),
            Triple(R.drawable.ic_terminal, "Barra superior (BossBar)", SubPage.BOSSBAR),
            Triple(R.drawable.ic_clock, "Histórico 24h / 7d", SubPage.HISTORY),
            Triple(R.drawable.ic_shield, "Mantenimiento y Pánico", SubPage.MAINTENANCE),
            Triple(R.drawable.ic_cpu, "Test de salud", SubPage.HEALTH_CHECK),
            Triple(R.drawable.ic_warning, "Alertas del móvil", SubPage.ALERTS),
            Triple(R.drawable.ic_monitor, "Panel web local", SubPage.WEB_PANEL),
            Triple(R.drawable.ic_cpu, "Rendimiento", SubPage.PERFORMANCE),
            Triple(R.drawable.ic_sliders, "Detector de lag", SubPage.LAG_DETECTOR),
            Triple(R.drawable.ic_battery, "Gasto eléctrico", SubPage.POWER_COST),
            Triple(R.drawable.ic_globe, "Pregenerar mundo", SubPage.PREGEN),
            Triple(R.drawable.ic_clock, "Tareas programadas", SubPage.SCHEDULES),
            Triple(R.drawable.ic_sliders, "Reglas", SubPage.RULES),
            Triple(R.drawable.ic_database, "Copias y migración", SubPage.BACKUPS),
            Triple(R.drawable.ic_database, "Almacenamiento", SubPage.STORAGE),
            Triple(R.drawable.ic_puzzle, "Mods", SubPage.MODS),
            Triple(R.drawable.ic_puzzle, "Datapacks", SubPage.DATAPACKS),
            Triple(R.drawable.ic_puzzle, "Pack de recursos", SubPage.RESOURCE_PACK),
            Triple(R.drawable.ic_monitor, "Modo kiosco", SubPage.KIOSK)
        ).filter { (_, _, page) -> page !in if (config.kind == ServerKind.MODS) SOULSHALE_ONLY else MODS_ONLY }
        for ((icon, title, page) in rows) {
            val sub = when (page) {
                SubPage.POWER_COST -> powerSub
                SubPage.WEB_PANEL -> webSub
                SubPage.HALL_OF_FAME -> "Ranking de horas, bloques, diamantes y mobs"
                SubPage.WAYPOINTS -> "Puntos de interés con TP rápido y pines en Radar 2D"
                SubPage.BOSSBAR -> "Anuncio fijo arriba en pantalla para todos (/bossbar)"
                SubPage.HISTORY -> "Gráficas de TPS, temp, RAM, batería y consumo"
                SubPage.MAINTENANCE -> "Pánico, limpieza, WorldBorder y temporizador"
                SubPage.HEALTH_CHECK -> "Semáforo de Wi-Fi, ping, túnel, RAM y batería"
                SubPage.ALERTS -> "Notificaciones de jugadores, TPS bajos y calor"
                SubPage.RESOURCE_PACK -> if (config.resourcePackUrl.isNotBlank()) "Configurado · ${config.resourcePackLocalFile.ifBlank { "URL externa" }}" else "Texturas automáticas al entrar (URL o .zip local)"
                else -> null
            }
            list.addView(Ui.navRow(this, icon, title, subtitle = sub) { openSubPage(page) })
            list.addView(Ui.divider(this))
        }
        if (app.repository.listServers().size > 1) {
            list.addView(Ui.navRow(
                this,
                R.drawable.ic_server_stack,
                "Cambiar de servidor (Rotar)",
                "Detiene este mundo guardando y arranca otro en 1 toque"
            ) { promptSwitchServer() })
            list.addView(Ui.divider(this))
        }
        return ScrollView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
    }

    private fun showStopKioskSheet() {
        sheetContainer.removeAllViews()
        sheetContainer.addView(sheetHandle())
        sheetContainer.addView(TextView(this).apply {
            text = "Detener y salir"
            setTextColor(getColor(R.color.text_primary))
            textSize = 19f
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@ServerDetailActivity, 10), 0, Ui.dp(this@ServerDetailActivity, 6))
        })
        sheetContainer.addView(TextView(this).apply {
            text = if (kioskEngaged) "Se guardará el mundo antes de salir del modo kiosco." else "Se guardará el mundo antes de apagar el servidor."
            setTextColor(getColor(R.color.text_secondary))
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, Ui.dp(this@ServerDetailActivity, 18))
        })
        sheetContainer.addView(HoldToConfirmButton(this).apply {
            holdDurationMs = 3000L
            label = "Mantén pulsado 3 s"
            onConfirmed = {
                hideBottomSheet()
                Toast.makeText(this@ServerDetailActivity, "Guardando y deteniendo servidor…", Toast.LENGTH_SHORT).show()
                app.serverManager.stopServer(serverId) {
                    if (!Ui.alive(this@ServerDetailActivity)) return@stopServer
                    app.kioskManager.exitKiosk(this@ServerDetailActivity)
                    kioskEngaged = false
                    finish()
                }
            }
        })
        sheetContainer.addView(TextView(this).apply {
            text = "Cancelar"
            setTextColor(getColor(R.color.text_primary))
            textSize = 15f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_secondary)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 46)).apply {
                topMargin = Ui.dp(this@ServerDetailActivity, 12)
            }
            setOnClickListener { hideBottomSheet() }
        })
        showBottomSheet()
    }

    fun showOfflineTunnelSheet(
        initialWhitelist: Boolean,
        onConfirm: (enableWhitelist: Boolean) -> Unit,
        onCancel: () -> Unit
    ) {
        var wl = initialWhitelist
        var riskAccepted = false

        sheetContainer.removeAllViews()
        sheetContainer.addView(sheetHandle())
        sheetContainer.addView(TextView(this).apply {
            text = "Abierto sin Modo Online"
            setTextColor(getColor(R.color.text_primary))
            textSize = 18.5f
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@ServerDetailActivity, 10), 0, Ui.dp(this@ServerDetailActivity, 8))
        })
        sheetContainer.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, Ui.dp(this@ServerDetailActivity, 12))
            addView(ImageView(this@ServerDetailActivity).apply {
                setImageResource(R.drawable.ic_warning)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 22), Ui.dp(this@ServerDetailActivity, 22)).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 12)
                }
            })
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Cualquiera puede entrar con el nombre de otro, también de un operador. La lista blanca ayuda, pero no lo evita si se saben un nombre."
                setTextColor(getColor(R.color.text_secondary))
                textSize = 13.5f
            })
        })
        sheetContainer.addView(Ui.divider(this))
        sheetContainer.addView(Ui.switchRow(this, R.drawable.ic_users, "Activar lista blanca", "Recomendado", "Desactivada", wl) { wl = it })
        sheetContainer.addView(Ui.divider(this))

        val btnConfirm = TextView(this).apply {
            text = "Confirmar"
            setTextColor(getColor(R.color.text_tertiary))
            textSize = 14.5f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_secondary)
            alpha = 0.55f
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 46)).apply {
                topMargin = Ui.dp(this@ServerDetailActivity, 10)
            }
            setOnClickListener {
                if (!riskAccepted) {
                    Toast.makeText(this@ServerDetailActivity, "Marca «Entiendo el riesgo» para continuar", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                hideBottomSheet()
                onConfirm(wl)
            }
        }

        sheetContainer.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@ServerDetailActivity, 10), 0, Ui.dp(this@ServerDetailActivity, 10))
            addView(CheckBox(this@ServerDetailActivity).apply {
                setOnCheckedChangeListener { _, checked ->
                    riskAccepted = checked
                    btnConfirm.alpha = if (checked) 1f else 0.55f
                    btnConfirm.setTextColor(getColor(if (checked) R.color.text_primary else R.color.text_tertiary))
                }
            })
            addView(TextView(this@ServerDetailActivity).apply {
                text = "Entiendo el riesgo"
                setTextColor(getColor(R.color.text_primary))
                textSize = 14.5f
                setPadding(Ui.dp(this@ServerDetailActivity, 6), 0, 0, 0)
            })
        })

        sheetContainer.addView(TextView(this).apply {
            text = "Volver a ajustes"
            setTextColor(getColor(R.color.text_primary))
            textSize = 14.5f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_secondary)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@ServerDetailActivity, 44))
            setOnClickListener {
                hideBottomSheet()
                onCancel()
            }
        })
        sheetContainer.addView(btnConfirm)
        showBottomSheet()
        // Cerrar tocando fuera o con Atrás equivale a «Volver a ajustes».
        onSheetDismissed = onCancel
    }

    private fun sheetHandle(): View = View(this).apply {
        setBackgroundColor(0xFF6B627E.toInt())
        layoutParams = LinearLayout.LayoutParams(Ui.dp(this@ServerDetailActivity, 38), Ui.dp(this@ServerDetailActivity, 4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = Ui.dp(this@ServerDetailActivity, 6)
        }
    }

    private fun showBottomSheet() {
        onSheetDismissed = null
        sheetScrim.visibility = View.VISIBLE
        Ui.fadeSwap(sheetScrim, this)
    }

    private fun hideBottomSheet(cancelled: Boolean = false) {
        sheetScrim.visibility = View.GONE
        val dismissed = onSheetDismissed
        onSheetDismissed = null
        if (cancelled) dismissed?.invoke()
    }

    private fun updateSaverTelemetry(state: ServerRuntimeState) {
        tvSaverTitle.text = config.name
        val battPart = if (lastTelemetry.batteryPlugged) {
            "${lastTelemetry.batteryPct}% enchufado"
        } else {
            "${lastTelemetry.batteryPct}% (${lastTelemetry.formatRemainingTime()})"
        }
        tvSaverMetrics.text = if (state.status == ServerStatus.ONLINE) {
            val pace = if (state.silentSinceMs > 0L) ServerManager.silentText(state.silentSinceMs) else String.format(Locale.US, "%.1f TPS", state.tps)
            String.format(
                Locale.US,
                "%s · %d/%d jugadores · %d MB\n%s · %.1f °C",
                pace, state.onlineCount, state.maxPlayers, state.serverRamMb,
                battPart, lastTelemetry.batteryTempC
            )
        } else {
            "${tvHeaderStatus.text}\n$battPart"
        }
    }

    private fun toggleScreenSaver(enable: Boolean) {
        screenSaverOn = enable
        app.serverManager.screenSaverActive = enable
        lastTelemetry = app.serverManager.readDeviceTelemetry()
        updateSaverTelemetry(app.serverManager.getState(serverId))
        screenSaverOverlay.visibility = if (enable) View.VISIBLE else View.GONE
        val lp = window.attributes
        lp.screenBrightness = if (enable) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        if (enable) {
            // Slight offset to prevent burn-in on AMOLED screens
            val shift = ((System.currentTimeMillis() / 1000) % 24 - 12).toFloat()
            screenSaverContent.translationY = shift * resources.displayMetrics.density
            Ui.fadeSwap(screenSaverOverlay, this)
        }
    }

    private fun sendCurrentCommand() {
        val text = etCommand.text.toString().trim()
        if (text.isEmpty()) return
        etCommand.setText("")
        suggestScroll.visibility = View.GONE
        showLiveConsole = true
        if (currentSubPage != SubPage.NONE || currentTab != 0) {
            currentSubPage = SubPage.NONE
            currentTab = 0
            renderHeaderAndBars(app.serverManager.getState(serverId))
        }
        app.serverManager.runCommand(serverId, text) {
            refreshCurrentView()
        }
    }

    private fun renderSuggestions(currentText: String, start: Int, suggestions: List<String>) {
        suggestContainer.removeAllViews()
        if (suggestions.isEmpty()) {
            suggestScroll.visibility = View.GONE
            return
        }
        suggestScroll.visibility = View.VISIBLE
        for (s in suggestions) {
            suggestContainer.addView(TextView(this).apply {
                text = s
                setTextColor(getColor(R.color.text_primary))
                textSize = 12.5f
                typeface = Typeface.MONOSPACE
                setBackgroundResource(R.drawable.bg_btn_secondary)
                setPadding(Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 6), Ui.dp(this@ServerDetailActivity, 10), Ui.dp(this@ServerDetailActivity, 6))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = Ui.dp(this@ServerDetailActivity, 8)
                }
                setOnClickListener {
                    val safeStart = start.coerceIn(0, currentText.length)
                    val replaced = currentText.substring(0, safeStart) + s + " "
                    etCommand.setText(replaced)
                    etCommand.setSelection(replaced.length)
                }
            })
        }
    }

    private fun refreshPlayersList() {
        val id = serverId
        app.serverManager.queryPlayersAndLists(id) { list ->
            if (id != serverId || !Ui.alive(this)) return@queryPlayersAndLists
            cachedPlayers = list
            app.serverManager.queryBannedIps(id) { ips ->
                if (id != serverId || !Ui.alive(this)) return@queryBannedIps
                cachedIpBans = ips
                if ((currentTab == 1 && currentSubPage == SubPage.NONE) || currentSubPage == SubPage.PLAYER_LIST) {
                    renderContent(animate = false)
                }
            }
        }
    }

    private fun promptBanIp() {
        if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
            Toast.makeText(this, "Inicia el servidor primero para banear IPs", Toast.LENGTH_SHORT).show()
            return
        }
        val etTarget = EditText(this).apply {
            hint = "IP (ej. 192.168.1.45) o jugador conectado"
            setTextColor(getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(this@ServerDetailActivity, 12); setPadding(p, p, p, p)
        }
        val etReason = EditText(this).apply {
            hint = "Motivo (opcional)"
            setTextColor(getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(this@ServerDetailActivity, 12); setPadding(p, p, p, p)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 20), 0)
            addView(etTarget)
            addView(etReason.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(this@ServerDetailActivity, 10)
                }
            })
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Banear por IP")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Banear IP") { _, _ ->
                app.serverManager.banIp(serverId, etTarget.text.toString(), etReason.text.toString()) { _, msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    refreshPlayersList()
                }
            }.show()
    }

    private fun promptAddPlayer() {
        val state = app.serverManager.getState(serverId)
        if (state.status != ServerStatus.ONLINE) {
            Toast.makeText(this, "Inicia el servidor primero para modificar esta lista", Toast.LENGTH_SHORT).show()
            return
        }
        val title = when (playerListTab) {
            0 -> "Añadir operador"
            1 -> "Añadir a la lista blanca"
            else -> "Banear jugador"
        }
        val input = EditText(this).apply {
            hint = "Nombre exacto del jugador"
            setTextColor(getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(this@ServerDetailActivity, 12)
            setPadding(p, p, p, p)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 20), 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (!config.onlineMode) {
                addView(TextView(this@ServerDetailActivity).apply {
                    text = "En modo sin verificar, respeta mayúsculas y minúsculas exactas (o añádelo mientras esté conectado)."
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 12f
                    setPadding(0, Ui.dp(this@ServerDetailActivity, 8), 0, 0)
                })
            }
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton(if (playerListTab == 2) "Banear" else "Añadir") { _, _ ->
                val rawName = input.text.toString().trim()
                if (rawName.isEmpty()) return@setPositiveButton
                if (!ServerManager.isValidPlayerName(rawName)) {
                    Ui.toast(this, "Nombre no válido: escribe un solo jugador, sin espacios ni @", long = true)
                    return@setPositiveButton
                }
                val exactOnline = app.serverManager.getState(serverId).onlinePlayers
                    .firstOrNull { it.equals(rawName, true) }
                val targetName = exactOnline ?: rawName
                val cmd = when (playerListTab) {
                    0 -> "op $targetName"
                    1 -> "whitelist add $targetName"
                    else -> "ban $targetName"
                }
                app.serverManager.runCommand(serverId, cmd) { fb ->
                    val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    refreshPlayersList()
                }
            }.show()
    }

    private fun promptBroadcastTitle() {
        val input = EditText(this).apply {
            hint = "Mensaje en pantalla (/title)"
            setTextColor(getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(this@ServerDetailActivity, 12); setPadding(p, p, p, p)
        }
        val box = LinearLayout(this).apply {
            setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 20), 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Enviar anuncio a todos")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Enviar") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) return@setPositiveButton
                val json = ServerRepository.mcJson(org.json.JSONObject().put("text", text).put("color", "gold"))
                quickCommand("title @a title $json", "Anuncio enviado en pantalla")
            }.show()
    }

    private fun promptTeleportPlayer(playerName: String) {
        val st = app.serverManager.getState(serverId)
        if (st.status != ServerStatus.ONLINE) {
            Toast.makeText(this, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
            return
        }
        val others = st.onlinePlayers.filterNot { it.equals(playerName, true) }
        if (others.isEmpty()) {
            val input = EditText(this).apply {
                hint = "Coordenadas (ej. 0 80 0) o jugador"
                setTextColor(getColor(R.color.text_primary))
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(this@ServerDetailActivity, 12); setPadding(p, p, p, p)
            }
            val box = LinearLayout(this).apply {
                setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 20), 0)
                addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Teletransportar a $playerName")
                .setView(box)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("TP") { _, _ ->
                    val dest = input.text.toString().trim()
                    if (dest.isNotEmpty()) {
                        val cmd = "tp ${ServerManager.target(playerName)} $dest"
                        app.serverManager.runCommand(serverId, cmd) { fb ->
                            val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }.show()
            return
        }
        val arr = others.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Teletransportar $playerName hacia…")
            .setItems(arr) { _, i ->
                val cmd = "tp ${ServerManager.target(playerName)} ${ServerManager.target(arr[i])}"
                app.serverManager.runCommand(serverId, cmd) { fb ->
                    val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    private fun promptGiveItem(playerName: String) {
        if (app.serverManager.getState(serverId).status != ServerStatus.ONLINE) {
            Toast.makeText(this, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
            return
        }
        val presets = arrayOf(
            "64 Antorchas (torch)",
            "16 Filetes cocinados (cooked_beef)",
            "16 Perlas de Ender (ender_pearl)",
            "1 Cama blanca (white_bed)",
            "1 Bloque de comandos (command_block)",
            "Objeto personalizado…"
        )
        val cmds = arrayOf(
            "minecraft:torch 64",
            "minecraft:cooked_beef 16",
            "minecraft:ender_pearl 16",
            "minecraft:white_bed 1",
            "minecraft:command_block 1",
            ""
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Dar objeto a $playerName")
            .setItems(presets) { _, i ->
                if (cmds[i].isNotEmpty()) {
                    val cmd = "give ${ServerManager.target(playerName)} ${cmds[i]}"
                    app.serverManager.runCommand(serverId, cmd) { fb ->
                        val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val input = EditText(this).apply {
                        hint = "ej. diamond 16"
                        setTextColor(getColor(R.color.text_primary))
                        setBackgroundResource(R.drawable.bg_input)
                        val p = Ui.dp(this@ServerDetailActivity, 12); setPadding(p, p, p, p)
                    }
                    val box = LinearLayout(this).apply {
                        setPadding(Ui.dp(this@ServerDetailActivity, 20), Ui.dp(this@ServerDetailActivity, 12), Ui.dp(this@ServerDetailActivity, 20), 0)
                        addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                    AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Dar objeto personalizado")
                        .setView(box)
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Dar") { _, _ ->
                            val item = input.text.toString().trim()
                            if (item.isNotEmpty()) {
                                val cmd = "give ${ServerManager.target(playerName)} $item"
                                app.serverManager.runCommand(serverId, cmd) { fb ->
                                    val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }.show()
                }
            }.show()
    }

    fun shareServerInvite() {
        val make = { app.repository.buildServerInviteText(config, app.serverManager.getState(serverId), lastTelemetry) }
        // Lleva los nombres de los mods, y la primera vez hay que abrirlos.
        if (config.kind != ServerKind.MODS || app.repository.modsSeen(app.repository.serverDir(serverId))) showInvite(make())
        else Ui.work(this, "Preparando la invitación", make) { showInvite(it) }
    }

    private fun showInvite(text: String) {
        // Lo de arriba es para quien la manda: no se copia ni se comparte.
        val friend = app.repository.friendAddress(config, app.serverManager.getState(serverId), lastTelemetry)
        val heads = listOfNotNull(friend.note.takeIf { it.isNotEmpty() }, "Lleva la IP de tu casa: mándala solo a tus amigos.".takeIf { config.directEnabled && friend.text.isNotEmpty() })
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Invitación de «${config.name}»")
            .setMessage(if (heads.isEmpty()) text else heads.joinToString("\n") + "\n\n———\n\n" + text)
            .setNegativeButton("Cerrar", null)
            .setNeutralButton("Copiar texto") { _, _ ->
                Ui.copyToClipboard(this, "Invitación ${config.name}", text)
            }
            .setPositiveButton("Compartir…") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                openExternal(Intent.createChooser(send, "Compartir invitación"))
            }.show()
    }

    /** Con la pantalla bloqueada (kiosco) Android no deja abrir otra app: se suelta y se retoma al volver. */
    private fun openExternal(intent: Intent, requestCode: Int = 0) {
        if (app.kioskManager.isLocked()) {
            app.kioskManager.exitKiosk(this)
            kioskEngaged = false
        }
        try {
            @Suppress("DEPRECATION")
            if (requestCode == 0) startActivity(intent) else startActivityForResult(intent, requestCode)
        } catch (_: android.content.ActivityNotFoundException) {
            Ui.toast(this, "Este móvil no tiene ninguna app para abrir eso", long = true)
        }
    }

    fun promptSwitchServer() {
        val others = app.repository.listServers().filter { it.id != serverId }
        if (others.isEmpty()) {
            Toast.makeText(this, "Crea otro servidor primero para poder rotar entre mundos", Toast.LENGTH_SHORT).show()
            return
        }
        val names = others.map { "${it.name} (puerto ${it.javaPort})" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Rotar a otro servidor")
            .setItems(names) { _, idx ->
                val target = others[idx]
                Toast.makeText(this, "Guardando «${config.name}» y cambiando a «${target.name}»…", Toast.LENGTH_LONG).show()
                app.serverManager.switchToServer(target.id) {
                    if (!Ui.alive(this)) return@switchToServer
                    // Esta misma pantalla recibe el cambio en onNewIntent: cerrarla echaba a la lista.
                    val i = Intent(this, ServerDetailActivity::class.java).apply {
                        putExtra(EXTRA_SERVER_ID, target.id)
                        putExtra(EXTRA_AUTO_START, false)
                    }
                    startActivity(i)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    fun launchUserFilesPicker(mods: Boolean) {
        UserFilesUi.warnAboutMods(this, mods) { openExternal(UserFilesUi.pickIntent(), if (mods) REQ_PICK_MODS else REQ_PICK_DATAPACK) }
    }

    fun launchWorldZipImport() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        openExternal(i, REQ_IMPORT_WORLD_ZIP)
    }

    fun launchBackupFolderPicker() {
        openExternal(ExternalBackups(app, app.repository).pickFolderIntent(), REQ_PICK_BACKUP_FOLDER)
    }

    fun launchServerIconPicker() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        openExternal(i, REQ_PICK_SERVER_ICON)
    }

    fun launchResourcePackPicker() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
        }
        openExternal(i, REQ_PICK_RESOURCE_PACK)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        if (requestCode == REQ_PICK_DATAPACK || requestCode == REQ_PICK_MODS) return addUserFiles(UserFilesUi.picked(this, data), requestCode == REQ_PICK_MODS)
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_IMPORT_WORLD_ZIP -> {
                val id = serverId
                Ui.work(this, "Importando mundo", { app.repository.importWorldZip(id, uri) }) { (_, msg) ->
                    if (id == serverId) config = app.repository.loadServer(serverId) ?: config
                    Ui.toast(this, msg, long = true)
                    renderContent(animate = false)
                }
            }
            REQ_PICK_SERVER_ICON -> {
                val id = serverId
                Ui.work(this, "Guardando icono", { app.repository.saveServerIcon(id, uri) }) { ok ->
                    if (ok) toastSaved("Icono 64×64 guardado") else Ui.toast(this, "No se pudo procesar la imagen", long = true)
                    // No se rehace «Mundo»: se perdería lo que se esté editando.
                    if (currentSubPage != SubPage.WORLD) renderContent(animate = false) else panels.refreshIcon?.invoke()
                }
            }
            REQ_PICK_BACKUP_FOLDER -> {
                val ok = ExternalBackups(app, app.repository).setFolder(uri)
                Ui.toast(this, if (ok) "Carpeta elegida. Pulsa «Guardar copia fuera de la app»" else "Android no ha dado permiso para esa carpeta", long = true)
                renderContent(animate = false)
            }
            REQ_PICK_RESOURCE_PACK -> {
                val id = serverId
                Ui.work(this, "Preparando pack de recursos", { app.repository.importResourcePackZip(id, uri, displayName(uri, "resourcepack.zip")) }) { res ->
                    if (res == null) {
                        Ui.toast(this, "Archivo inválido (debe ser un .zip de hasta 150 MB)", long = true)
                        return@work
                    }
                    if (id != serverId) return@work
                    val (file, sha1) = res
                    val serving = panels.ensurePackServer()
                    val url = "http://${lastTelemetry.localIp}:${app.webPanel.currentPort()}/rp/$id/${file.name}"
                    val ok = updateServerConfig(config.copy(resourcePackUrl = url, resourcePackSha1 = sha1, resourcePackLocalFile = file.name)) != null
                    if (ok && serving) toastSaved("Resource Pack listo (SHA-1 calculado)")
                    renderContent(animate = false)
                }
            }
        }
    }

    private fun addUserFiles(picked: List<Pair<android.net.Uri, String>>, mods: Boolean) {
        if (picked.isEmpty()) return
        val id = serverId
        val wantMods = config.kind == ServerKind.MODS
        val cancelled = java.util.concurrent.atomic.AtomicBoolean()
        Ui.workStep(this, if (mods) "Añadiendo mods" else "Añadiendo datapacks", { step ->
            app.repository.addUserFiles(app.repository.serverDir(id), picked, wantMods, cancelled::get, step)
        }, onCancel = { cancelled.set(true) }) { added ->
            if (!cancelled.get()) UserFilesUi.report(this, added)
            val live = app.serverManager.getState(id).status == ServerStatus.ONLINE
            if (added.files.isNotEmpty()) {
                val gotMods = added.files.any { it.kind != UserFile.Kind.DATAPACK }
                Ui.toast(
                    this,
                    when {
                        live && gotMods -> "Añadido. Reinicia el servidor para que se note."
                        live -> "Añadido. Pulsa «Recargar datapacks»."
                        else -> "Añadido."
                    }
                )
            }
            if (id == serverId) refreshCurrentView()
        }
    }

    private fun displayName(uri: android.net.Uri, fallback: String): String = try {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    } ?: fallback

    private fun emptyHint(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(getColor(R.color.text_tertiary))
        textSize = 13.5f
    }

    companion object {
        const val EXTRA_SERVER_ID = "server_id"
        const val EXTRA_AUTO_START = "auto_start"
        const val EXTRA_JUST_CREATED = "just_created"
        /** Con campos a medio rellenar: no se rehacen solas. */
        private val EDITABLE_PAGES = setOf(
            SubPage.WORLD, SubPage.ACCESS, SubPage.CONNECTION, SubPage.RESOURCES, SubPage.MEMORY,
            SubPage.RESOURCE_PACK, SubPage.BOSSBAR, SubPage.PLAYER_DETAIL, SubPage.PLAYER_LIST
        )
        private val MODS_ONLY = setOf(SubPage.MODS)
        /** Herramientas del motor Soulshale: el servidor original de Minecraft no las tiene. */
        private val SOULSHALE_ONLY = setOf(SubPage.LAG_DETECTOR, SubPage.PREGEN, SubPage.SCHEDULES)
        private val LIVE_PAGES = setOf(SubPage.PERFORMANCE, SubPage.POWER_COST, SubPage.TUNNEL_QR)
        private const val REQ_PICK_DATAPACK = 401
        private const val REQ_IMPORT_WORLD_ZIP = 402
        private const val REQ_PICK_SERVER_ICON = 403
        private const val REQ_PICK_RESOURCE_PACK = 404
        private const val REQ_PICK_BACKUP_FOLDER = 405
        private const val REQ_PICK_MODS = 406
    }
}
