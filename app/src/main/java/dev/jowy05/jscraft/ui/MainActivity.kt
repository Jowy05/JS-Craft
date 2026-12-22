package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus

class MainActivity : BaseActivity(), ServerManager.Listener {
    private lateinit var listContainer: LinearLayout
    private val app get() = JsCraftApp.instance

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyEdgeToEdge(this)
        setContentView(R.layout.activity_main)

        listContainer = findViewById(R.id.serverListContainer)

        val btnSettings = findViewById<ImageButton>(R.id.btnAppSettings)
        (btnSettings.layoutParams as? android.widget.FrameLayout.LayoutParams)?.let { lp ->
            lp.topMargin = Ui.statusBarHeight(this) + Ui.dp(this, 8)
            btnSettings.layoutParams = lp
        }
        btnSettings.setOnClickListener {
            startActivity(Intent(this, AppSettingsActivity::class.java))
        }

        findViewById<View>(R.id.btnCreateServer).setOnClickListener {
            startActivity(Intent(this, CreateServerActivity::class.java))
        }

        if (savedInstanceState == null && intent.getBooleanExtra("auto_start_last", false)) {
            val targetId = intent.getStringExtra("auto_start_server_id") ?: app.prefs.lastActiveServerId
            if (!targetId.isNullOrEmpty() && app.repository.loadServer(targetId) != null) {
                openServer(targetId, autoStart = true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        app.serverManager.addListener(this)
        renderServers()
        // Si la app se cerró con la pantalla bloqueada y ya no hay servidor, no dejar atrapado a nadie.
        if (!app.serverManager.hasRunningServers() && app.kioskManager.isLocked()) app.kioskManager.exitKiosk(this)
    }

    override fun onPause() {
        app.serverManager.removeListener(this)
        super.onPause()
    }

    private var renderQueued = false
    private var touching = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touching = ev.actionMasked != MotionEvent.ACTION_UP && ev.actionMasked != MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(ev)
    }

    override fun onServerStateChanged(serverId: String, state: ServerRuntimeState) {
        // Mientras arranca llega un cambio por cada línea del log: se agrupan, y nunca se rehace la
        // lista con el dedo encima (el toque se perdía).
        if (renderQueued) return
        renderQueued = true
        listContainer.postDelayed(object : Runnable {
            override fun run() {
                if (touching) {
                    listContainer.postDelayed(this, 150)
                    return
                }
                renderQueued = false
                if (Ui.alive(this@MainActivity)) renderServers()
            }
        }, 300)
    }

    private fun renderServers() {
        listContainer.removeAllViews()
        val servers = app.repository.listServers()
        if (servers.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 44), Ui.dp(this@MainActivity, 12), Ui.dp(this@MainActivity, 24))
                addView(TextView(this@MainActivity).apply {
                    text = "Aún no tienes ningún servidor"
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 17f
                    typeface = android.graphics.Typeface.SERIF
                    gravity = Gravity.CENTER
                })
                addView(TextView(this@MainActivity).apply {
                    text = "Pulsa «Crear servidor» abajo para preparar tu primer mundo Soulshale 100 % Vanilla."
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    setPadding(0, Ui.dp(this@MainActivity, 8), 0, 0)
                })
            }
            listContainer.addView(empty)
            return
        }

        val inflater = LayoutInflater.from(this)
        for (srv in servers) {
            val row = inflater.inflate(R.layout.item_server_row, listContainer, false)
            bindRow(row, srv)
            listContainer.addView(row)
        }
    }

    private fun bindRow(row: View, srv: ServerConfig) {
        val state = app.serverManager.getState(srv.id)
        val tvName = row.findViewById<TextView>(R.id.tvServerName)
        val dot = row.findViewById<View>(R.id.vStatusDot)
        val tvStatus = row.findViewById<TextView>(R.id.tvServerStatus)
        val btnAction = row.findViewById<ImageButton>(R.id.btnRowAction)

        tvName.text = srv.name
        when (state.status) {
            ServerStatus.ONLINE -> {
                dot.setBackgroundResource(R.drawable.dot_online)
                tvStatus.text = "En línea · ${state.onlineCount}/${state.maxPlayers} jugadores"
                btnAction.setImageResource(R.drawable.ic_chevron_right)
                btnAction.setOnClickListener { openServer(srv.id, autoStart = false) }
            }
            ServerStatus.STARTING -> {
                dot.setBackgroundResource(R.drawable.dot_starting)
                tvStatus.text = "Iniciando · ${state.startPercent} %"
                btnAction.setImageResource(R.drawable.ic_chevron_right)
                btnAction.setOnClickListener { openServer(srv.id, autoStart = false) }
            }
            ServerStatus.SLEEPING -> {
                dot.setBackgroundResource(R.drawable.dot_stopped)
                tvStatus.text = "En reposo"
                btnAction.setImageResource(R.drawable.ic_moon)
                btnAction.setOnClickListener { openServer(srv.id, autoStart = false) }
            }
            ServerStatus.STOPPING -> {
                dot.setBackgroundResource(R.drawable.dot_starting)
                tvStatus.text = "Deteniendo…"
                btnAction.setImageResource(R.drawable.ic_chevron_right)
                btnAction.setOnClickListener { openServer(srv.id, autoStart = false) }
            }
            ServerStatus.ERROR -> {
                dot.setBackgroundResource(R.drawable.dot_starting)
                tvStatus.text = "Error · toca para ver consola"
                btnAction.setImageResource(R.drawable.ic_play)
                btnAction.setOnClickListener { startOrRotateServer(srv) }
            }
            ServerStatus.STOPPED -> {
                dot.setBackgroundResource(R.drawable.dot_stopped)
                tvStatus.text = "Detenido"
                btnAction.setImageResource(R.drawable.ic_play)
                btnAction.setOnClickListener { startOrRotateServer(srv) }
            }
        }

        row.findViewById<View>(R.id.rowRoot).setOnClickListener {
            openServer(srv.id, autoStart = false)
        }
    }

    private fun startOrRotateServer(target: ServerConfig) {
        val activeOthers = app.serverManager.activeServerIds().filter { it != target.id }
        if (activeOthers.isEmpty()) {
            openServer(target.id, autoStart = true)
            return
        }
        val activeName = app.repository.loadServer(activeOthers.first())?.name ?: activeOthers.first()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Rotar servidor")
            .setMessage("«$activeName» está encendido ahora mismo. ¿Guardarlo, detenerlo e iniciar «${target.name}» automáticamente?")
            .setNegativeButton("Cancelar", null)
            .setNeutralButton("Abrir ambos") { _, _ -> openServer(target.id, autoStart = true) }
            .setPositiveButton("Rotar ahora") { _, _ ->
                Toast.makeText(this, "Guardando «$activeName» y cambiando a «${target.name}»…", Toast.LENGTH_LONG).show()
                app.serverManager.switchToServer(target.id) {
                    if (Ui.alive(this)) openServer(target.id, autoStart = false)
                }
            }.show()
    }

    private fun openServer(serverId: String, autoStart: Boolean) {
        val intent = Intent(this, ServerDetailActivity::class.java).apply {
            putExtra(ServerDetailActivity.EXTRA_SERVER_ID, serverId)
            putExtra(ServerDetailActivity.EXTRA_AUTO_START, autoStart)
        }
        startActivity(intent)
    }
}
