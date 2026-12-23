package dev.jowy05.jscraft.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.HomeNetwork
import dev.jowy05.jscraft.core.ExternalBackups
import dev.jowy05.jscraft.core.LagTracker
import dev.jowy05.jscraft.core.SafeFiles
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.DirectAccess
import dev.jowy05.jscraft.core.TunnelKeys
import dev.jowy05.jscraft.core.TunnelNames
import dev.jowy05.jscraft.core.UserFiles
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
import dev.jowy05.jscraft.model.ServerProfile
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.WorldFormat
import dev.jowy05.jscraft.ui.views.QrCodeView
import dev.jowy05.jscraft.ui.views.TpsSparklineView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ServerSettingsPanels(
    private val activity: ServerDetailActivity
) {
    private val app get() = JsCraftApp.instance

    /** Repinta solo la miniatura del icono si «Mundo» está abierto. */
    var refreshIcon: (() -> Unit)? = null

    /** El pack local lo sirve el panel web: lo enciende y avisa si no se puede. */
    fun ensurePackServer(): Boolean {
        if (app.webPanel.isRunning()) return true
        app.prefs.webPanelEnabled = true
        if (app.webPanel.start(app.prefs.webPanelPort)) return true
        app.prefs.webPanelEnabled = false
        Ui.toast(activity, "El pack no se podrá descargar: no se pudo abrir el puerto ${app.prefs.webPanelPort} (${app.webPanel.lastError}). Cámbialo en Panel web local.", long = true)
        return false
    }

    private fun wrapScroll(content: LinearLayout): View {
        return ScrollView(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(content)
        }
    }

    private fun bottomSaveButton(label: String = "Guardar", onClick: () -> Unit): View {
        return LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(activity, 46)
            ).apply {
                val m = Ui.dp(activity, 16)
                setMargins(m, Ui.dp(activity, 18), m, Ui.dp(activity, 20))
            }
            setBackgroundResource(R.drawable.bg_btn_secondary)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            addView(TextView(activity).apply {
                text = label
                setTextColor(activity.getColor(R.color.text_primary))
                textSize = 15f
            })
            setOnClickListener { onClick() }
        }
    }

    private fun editTextDialog(
        title: String,
        initial: String,
        numeric: Boolean = false,
        decimal: Boolean = false,
        onOk: (String) -> Unit
    ) {
        val input = EditText(activity).apply {
            setText(initial)
            setSelection(initial.length)
            if (decimal) {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            } else if (numeric) {
                inputType = InputType.TYPE_CLASS_NUMBER
            }
            setTextColor(activity.getColor(R.color.text_primary))
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(activity, 12)
            setPadding(p, p, p, p)
        }
        val box = LinearLayout(activity).apply {
            setPadding(Ui.dp(activity, 20), Ui.dp(activity, 12), Ui.dp(activity, 20), 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aceptar") { _, _ -> onOk(input.text.toString().trim()) }
            .show()
    }

    fun buildConnection(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): View {
        var draft = cfg
        var base = cfg
        activity.unsaved = { draft != base }
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        var address: AddressField? = null
        var directAddress: AddressField? = null
        /** La red en la que está el móvil y la IP con la que se ve la casa desde fuera, cuando se averigüe. */
        var home: HomeNetwork? = null
        var publicIp = ""
        val dir = app.repository.serverDir(cfg.id)
        lateinit var rebuild: () -> Unit
        fun port() = app.serverManager.runningConfig(cfg.id)?.javaPort ?: draft.javaPort

        var ipAskedAtMs = 0L
        fun lookAtHome(): HomeNetwork? {
            val now = app.serverManager.homeNetwork()
            if (now != home) {
                home = now
                publicIp = ""
                ipAskedAtMs = 0L
                directAddress?.showFull()
            }
            // Con datos móviles saldría la de la operadora, por la que no se entra. Si no contesta nadie, se vuelve a probar al rato.
            if (now == null || publicIp.isNotEmpty() || ipAskedAtMs != 0L && System.currentTimeMillis() - ipAskedAtMs < IP_RETRY_MS) return now
            ipAskedAtMs = System.currentTimeMillis()
            DirectUi.findIp(activity) {
                if (home != now) return@findIp
                publicIp = it
                directAddress?.showFull()
            }
            return now
        }

        /** Se abre a internet sin comprobar las cuentas, y en este móvil nadie ha dicho que lo acepta. */
        fun riskPending() = draft.outside != OutsideAccess.HOME && !draft.onlineMode && !draft.tunnelConfirmOffline

        fun choose(way: OutsideAccess) {
            fun set(whitelist: Boolean, riskAccepted: Boolean) {
                draft = draft.withOutside(way).copy(whitelist = whitelist, tunnelConfirmOffline = riskAccepted)
                rebuild()
            }
            when {
                way == draft.outside && !riskPending() -> {}
                way != OutsideAccess.HOME && !draft.onlineMode && !draft.tunnelConfirmOffline ->
                    activity.showOfflineTunnelSheet(initialWhitelist = true, onConfirm = { wl -> set(wl, true) }, onCancel = { rebuild() })
                way != OutsideAccess.HOME && !draft.whitelist -> AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("¿Ponemos la lista blanca?")
                    .setMessage(
                        "Hay programas que recorren internet buscando servidores de Minecraft abiertos. Con la lista blanca solo entra quien apuntes en «Jugadores». Apúntate tú también." +
                            if (draft.onlineMode) "" else "\n\nCon el Modo Online apagado ayuda menos: basta con saberse uno de esos nombres."
                    )
                    .setPositiveButton("Ponerla") { _, _ -> set(true, draft.tunnelConfirmOffline) }
                    .setNegativeButton("Sin ella") { _, _ -> set(false, draft.tunnelConfirmOffline) }
                    .setOnCancelListener { rebuild() }
                    .show()
                else -> set(draft.whitelist, draft.tunnelConfirmOffline)
            }
        }

        fun text(value: String, color: Int = R.color.text_secondary) = TextView(activity).apply {
            text = value
            setTextColor(activity.getColor(color))
            textSize = 12.5f
            setPadding(Ui.dp(activity, 16), Ui.dp(activity, 2), Ui.dp(activity, 16), Ui.dp(activity, 12))
        }

        /** La dirección que hay que dar, al día mientras se ve, con su botón de copiar. */
        fun addressRow() {
            fun now(): String {
                val state = app.serverManager.getState(cfg.id)
                // Con el servidor apagado, la IP de ahora vale más que la de la última vez.
                if (base.directEnabled && state.direct == null && publicIp.isNotEmpty()) return DirectAccess.address(base.directName, publicIp, port())
                return app.repository.friendAddress(base, state, tel).text
            }
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 14))
                setBackgroundResource(R.drawable.bg_row_ripple)
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_link)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 20), Ui.dp(activity, 20)).apply { marginEnd = Ui.dp(activity, 14) }
                })
                addView(DirectUi.live(activity) { now().let { if (it.isEmpty()) "Se sabrá al encender el servidor" to R.color.text_secondary else Ui.breakable(it) to R.color.text_primary } }.apply {
                    textSize = 13.5f
                    typeface = Typeface.MONOSPACE
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_copy)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18))
                })
                setOnClickListener { now().takeIf { it.isNotEmpty() }?.let { Ui.copyToClipboard(activity, "Dirección", it) } }
            })
            list.addView(Ui.divider(activity))
        }

        fun nameField(field: AddressField) {
            (field.parent as? ViewGroup)?.removeView(field)
            list.addView(field.apply { setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), Ui.dp(activity, 14)) })
            list.addView(Ui.divider(activity))
        }

        fun checkRow() {
            list.addView(Ui.navRow(activity, R.drawable.ic_wifi, "Comprobar otra vez", "Mira si se llega desde fuera de casa", showChevron = false) {
                val said = when {
                    app.serverManager.checkDirect(cfg.id) -> "Comprobando… Si acabas de tocar el router, puede tardar un minuto en notarse."
                    app.serverManager.getState(cfg.id).status != ServerStatus.ONLINE -> "Se comprobará solo cuando el servidor esté en línea."
                    base.directEnabled -> "Todavía no está abierto a los de fuera. Dale a «Guardar»."
                    else -> "Ya está mirado: por el puerto ${port()} no se entra."
                }
                Ui.toast(activity, said, long = true)
            })
            list.addView(Ui.divider(activity))
        }

        fun tunnelSection() {
            val live = app.serverManager.getState(cfg.id)
            val problem = live.tunnelProblem?.replace(" en Conexión", "")
            val hasKey = java.io.File(dir, TunnelKeys.KEY_FILE).isFile
            nameField(address ?: AddressField(
                activity, R.id.input_address, current = base.tunnelName, full = TunnelNames::address, freeText = "Libre. Dale a «Guardar» para quedártela.",
                mine = { app.repository.ownerOfAddress(it, except = cfg.id) },
                notYet = when {
                    problem != null -> problem to R.color.status_danger
                    base.tunnelName.isEmpty() -> if (hasKey) "Sigue con la de siempre, que se ve al encenderlo. Escribe otra solo si la quieres cambiar." to R.color.text_secondary else null
                    TunnelKeys.nameOfKey(dir) != base.tunnelName -> "Será la suya al encender el servidor." to R.color.text_secondary
                    else -> null
                },
                look = { app.tunnelKeys.look(it, dir) }
            ).also { address = it })
            // Una que ya era suya lleva otra clave, y el motor la lee al arrancar.
            if (app.tunnelKeys.isKept(base.tunnelName) && app.repository.isServerActive(cfg.id)) {
                list.addView(Ui.navRow(activity, R.drawable.ic_play, "Reiniciar ahora", "${TunnelNames.address(base.tunnelName)} se estrena al reiniciar el servidor") {
                    val restart = {
                        app.serverManager.restartServer(cfg.id)
                        activity.popToRootTab(0)
                    }
                    if (live.onlineCount == 0) restart() else Ui.confirm(activity, "Reiniciar el servidor", "Hay ${live.onlineCount} dentro y se les cortará un momento.", "Reiniciar") { restart() }
                })
                list.addView(Ui.divider(activity))
            }
            if (base.tunnelEnabled) addressRow()
            if (live.tunnelCaptchaUrl != null) {
                list.addView(Ui.navRow(activity, R.drawable.ic_shield, "Verificar túnel (QR)", "Se requiere verificación Turnstile") {
                    activity.openSubPage(ServerDetailActivity.SubPage.TUNNEL_QR)
                })
                list.addView(Ui.divider(activity))
            }
        }

        fun directSection() {
            nameField(directAddress?.also { it.showFull() } ?: AddressField(
                activity, R.id.input_direct_name, current = base.directName, full = { DirectAccess.address(it, publicIp.ifEmpty { "tu-ip" }, port()) }, refuse = Ui::refuseDirectName
            ).also { directAddress = it })
            if (base.directEnabled && base.directName.isNotEmpty()) addressRow()
            list.addView(padded(DirectUi.statusView(activity, cfg.id).apply { setPadding(0, Ui.dp(activity, 12), 0, Ui.dp(activity, 12)) }))
            val rule = DirectUi.live(activity, everyMs = 3000L) { DirectUi.rule(port(), lookAtHome()) to R.color.text_secondary }
            list.addView(Ui.navRow(activity, R.drawable.ic_settings, "Qué abrir en tu router", liveSubtitle = rule) { DirectUi.showSteps(activity, port(), lookAtHome()) })
            list.addView(Ui.divider(activity))
            if (base.directEnabled && app.repository.isServerActive(cfg.id)) checkRow()
        }

        rebuild = {
            list.removeAllViews()
            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Puerto Java", "TCP ${draft.javaPort}", monoSubtitle = true) {
                editTextDialog("Puerto Java (TCP)", draft.javaPort.toString(), numeric = true) { v ->
                    checkPort(cfg.id, v, except = draft.bedrockPort.takeIf { draft.bedrockEnabled })?.let { draft = draft.copy(javaPort = it); rebuild() }
                }
            })
            list.addView(Ui.divider(activity))
            list.addView(filesTitle("Cómo entran tus amigos"))
            list.addView(padded(Ui.chips(activity, OutsideAccess.of(cfg.kind).map { it.name to it.label }, draft.outside.name) { choose(OutsideAccess.valueOf(it)) }))
            list.addView(text(draft.outside.desc).apply { setPadding(paddingLeft, Ui.dp(activity, 8), paddingRight, paddingBottom) })
            when (draft.outside) {
                OutsideAccess.TUNNEL -> tunnelSection()
                OutsideAccess.DIRECT -> directSection()
                OutsideAccess.HOME -> list.addView(Ui.divider(activity))
            }
            if (base.outside != OutsideAccess.DIRECT && draft.outside == base.outside && app.prefs.mayBeOpen(port())) {
                list.addView(padded(DirectUi.leftOpenView(activity, cfg.id, port()).apply { setPadding(0, Ui.dp(activity, 12), 0, Ui.dp(activity, 12)) }))
                list.addView(Ui.divider(activity))
                if (app.repository.isServerActive(cfg.id)) checkRow()
                list.addView(Ui.navRow(activity, R.drawable.ic_shield, "Ya la he borrado", "Para que deje de recordártelo", showChevron = false) {
                    if (app.serverManager.getState(cfg.id).leftOpen) {
                        app.serverManager.checkDirect(cfg.id)
                        Ui.toast(activity, "La última vez que se miró todavía se entraba. Se está mirando otra vez.", long = true)
                    } else {
                        app.prefs.notePort(port(), open = false)
                        rebuild()
                    }
                })
                list.addView(Ui.divider(activity))
            }

            // Con el servidor en marcha vale el puerto con el que arrancó, no el que se está editando.
            val localAddr = "${tel.localIp}:${app.serverManager.runningConfig(cfg.id)?.javaPort ?: draft.javaPort}"
            list.addView(Ui.navRow(activity, R.drawable.ic_monitor, "IP local", localAddr, showChevron = false, monoSubtitle = true) {
                Ui.copyToClipboard(activity, "IP local", localAddr)
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_users,
                "Compartir invitación (WhatsApp / Discord)",
                "Envía tarjeta lista con dirección, versión y packs instalados"
            ) {
                activity.shareServerInvite()
            })
            list.addView(Ui.divider(activity))

            if (cfg.kind != ServerKind.MODS) {
                list.addView(Ui.switchRow(activity, R.drawable.ic_gamepad, "Bedrock", "Activado", "Desactivado", draft.bedrockEnabled) {
                    val taken = it && draft.bedrockPort in app.repository.usedPorts(exceptId = cfg.id)
                    draft = draft.copy(bedrockEnabled = it, bedrockPort = if (taken) app.repository.nextFreeBedrockPort(cfg.id) else draft.bedrockPort)
                    rebuild()
                })
                list.addView(Ui.divider(activity))

                list.addView(Ui.navRow(activity, R.drawable.ic_database, "Puerto UDP/TCP", draft.bedrockPort.toString(), monoSubtitle = true) {
                    editTextDialog("Puerto Bedrock (UDP/TCP)", draft.bedrockPort.toString(), numeric = true) { v ->
                        checkPort(cfg.id, v, except = draft.javaPort)?.let { draft = draft.copy(bedrockPort = it); rebuild() }
                    }
                })
                list.addView(Ui.divider(activity))

                list.addView(Ui.switchRow(activity, R.drawable.ic_globe, "Xbox Live", "Activado", "Sin verificar: cualquiera puede decir que es otro", draft.bedrockOnlineMode) {
                    draft = draft.copy(bedrockOnlineMode = it); rebuild()
                })
                list.addView(Ui.divider(activity))

                list.addView(Ui.navRow(activity, R.drawable.ic_sliders, "Prefijo", draft.bedrockPrefix.ifEmpty { "(ninguno)" }) {
                    editTextDialog("Prefijo de nombres Bedrock", draft.bedrockPrefix) { v ->
                        if (ServerRepository.isValidBedrockPrefix(v)) {
                            draft = draft.copy(bedrockPrefix = v); rebuild()
                        } else {
                            Ui.toast(activity, "De 1 a 8 letras o números y al menos un punto, un «+» o un guion: evita que un jugador Bedrock se llame igual que uno de Java", long = true)
                        }
                    }
                })
                list.addView(Ui.divider(activity))

                // Info banner matching mockup 3
                list.addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 4))
                    addView(ImageView(activity).apply {
                        setImageResource(R.drawable.ic_warning)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18)).apply {
                            marginEnd = Ui.dp(activity, 12)
                        }
                    })
                    addView(TextView(activity).apply {
                        text = when (draft.outside) {
                            OutsideAccess.DIRECT -> "Para que entren con Bedrock desde fuera, abre además su puerto en el router, en UDP y en TCP. Es la misma dirección, con ese puerto."
                            OutsideAccess.HOME -> "Los de Bedrock, igual: solo desde tu Wi-Fi."
                            OutsideAccess.TUNNEL -> "Por el túnel solo se entra con Java. Con Bedrock, solo desde tu Wi-Fi."
                        }
                        setTextColor(activity.getColor(R.color.text_secondary))
                        textSize = 12.5f
                    })
                })
            }

            fun saveAll() {
                val before = base
                fun save() {
                    if (!saveDraft()) return
                    if (draft.tunnelName != before.tunnelName) app.serverManager.clearTunnelProblem(cfg.id)
                    app.serverManager.applyOutside(cfg.id) { problem -> if (problem != null) Ui.toast(activity, problem, long = true) }
                    // La forma de entrar se cambia en marcha; los puertos y Bedrock, no. La dirección del túnel tiene su propio aviso.
                    val live = draft == before.withOutside(draft.outside).copy(
                        tunnelName = draft.tunnelName, directName = draft.directName, tunnelConfirmOffline = draft.tunnelConfirmOffline, whitelist = draft.whitelist
                    )
                    if (live) Ui.toast(activity, "Conexión guardada") else activity.toastSaved("Conexión guardada")
                    if (before.directEnabled && !draft.directEnabled && app.prefs.mayBeOpen(port())) DirectUi.showClose(activity, port(), draft.outside)
                    address = null
                    directAddress = null
                    rebuild()
                }
                val tunnel = address
                val direct = directAddress
                // Mientras se mira si la dirección está libre se puede haber cambiado otra cosa, y para eso ya no vale lo que se confirmó.
                val asked = draft
                // El botón está abajo del todo, y lo que le pasa a la dirección se dice arriba.
                fun missed(field: AddressField) {
                    field.requestRectangleOnScreen(android.graphics.Rect(0, 0, field.width, field.height))
                    Ui.toast(activity, "No se ha guardado: mira la dirección.", long = true)
                }
                fun named(change: (ServerConfig) -> ServerConfig) {
                    // Ni si se ha salido sin guardar mientras tanto.
                    if (draft != asked || !list.isAttachedToWindow) return
                    draft = change(draft)
                    save()
                }
                when {
                    // La que ya estaba guardada no se vuelve a mirar: aún puede no ser suya, y no por eso se deja de guardar lo demás.
                    before.tunnelEnabled && draft.outside == OutsideAccess.TUNNEL && tunnel?.name == before.tunnelName -> save()
                    // Con el campo vacío se queda la que genera el servicio.
                    draft.outside == OutsideAccess.TUNNEL && tunnel != null && (tunnel.name.isNotEmpty() || before.tunnelName.isNotEmpty()) -> tunnel.require(onFail = { missed(tunnel) }) { name ->
                        val had = java.io.File(dir, TunnelKeys.KEY_FILE).isFile && TunnelKeys.nameOfKey(dir) != name
                        if (!had) named { it.copy(tunnelName = name) }
                        else Ui.confirm(activity, "Cambiar de dirección", "Tus amigos tendrán que entrar con la nueva: la de ahora dejará de funcionar.", "Cambiarla") { named { it.copy(tunnelName = name) } }
                    }
                    draft.outside == OutsideAccess.DIRECT && direct != null -> direct.require(onFail = { missed(direct) }) { name -> named { it.copy(directName = name) } }
                    else -> save()
                }
            }
            list.addView(bottomSaveButton("Guardar") {
                // Pasa con uno traído de otro móvil: allí se aceptó, aquí no.
                if (!riskPending()) return@bottomSaveButton saveAll()
                activity.showOfflineTunnelSheet(initialWhitelist = true, onConfirm = { wl ->
                    draft = draft.copy(whitelist = wl, tunnelConfirmOffline = true)
                    saveAll()
                }, onCancel = {})
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    /** Puerto válido y libre, o `null` tras explicar qué pasa. */
    private fun checkPort(serverId: String, raw: String, except: Int?): Int? {
        val port = raw.trim().toIntOrNull()
        val problem = when {
            port == null || port !in 1024..65535 -> "El puerto debe estar entre 1024 y 65535"
            port == except -> "Ese puerto ya lo usa este mismo servidor"
            port in app.repository.usedPorts(exceptId = serverId) -> "El puerto $port ya lo usa otro servidor"
            app.webPanel.isRunning() && port == app.webPanel.currentPort() -> "El puerto $port lo usa el panel web"
            else -> return port
        }
        Ui.toast(activity, problem, long = true)
        return null
    }

    fun buildTunnelQr(state: ServerRuntimeState): View {
        val url = state.tunnelCaptchaUrl ?: "https://tunnel.soulshale.org"
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(Ui.dp(activity, 24), Ui.dp(activity, 28), Ui.dp(activity, 24), Ui.dp(activity, 24))

            val qrSize = Ui.dp(activity, 236)
            addView(QrCodeView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(qrSize, qrSize)
                setContent(url)
            })

            addView(TextView(activity).apply {
                text = "Escanea el código con otro dispositivo\no abre el enlace en un navegador."
                setTextColor(activity.getColor(R.color.text_primary))
                textSize = 14.5f
                gravity = Gravity.CENTER
                setPadding(0, Ui.dp(activity, 26), 0, Ui.dp(activity, 22))
            })

            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(ProgressBar(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 22), Ui.dp(activity, 22)).apply {
                        marginEnd = Ui.dp(activity, 12)
                    }
                })
                addView(TextView(activity).apply {
                    text = if (state.tunnelCaptchaUrl != null) "Esperando verificación…" else "Sin captcha pendiente"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 14f
                })
            })

            addView(View(activity).apply {
                layoutParams = LinearLayout.LayoutParams(1, Ui.dp(activity, 28))
            })

            addView(bottomSaveButton("Copiar enlace") {
                Ui.copyToClipboard(activity, "Verificación túnel", url)
            })
            addView(bottomSaveButton("Volver") {
                activity.popSubPage()
            }.apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(activity, 4)
            })
        }
        return wrapScroll(box)
    }

    fun buildPerformance(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        // Top TPS + Uptime + Sparkline matching mockup 4
        list.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 8))
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 8), Ui.dp(activity, 8)).apply {
                            marginEnd = Ui.dp(activity, 7)
                        }
                        setBackgroundResource(
                            if (state.status == ServerStatus.ONLINE) R.drawable.dot_online else R.drawable.dot_stopped
                        )
                    })
                    addView(TextView(activity).apply {
                        text = if (state.status == ServerStatus.ONLINE) "En línea" else "Detenido"
                        setTextColor(activity.getColor(R.color.text_primary))
                        textSize = 14.5f
                    })
                })
                addView(TextView(activity).apply {
                    text = if (state.status == ServerStatus.ONLINE && state.silentSinceMs == 0L) String.format(Locale.US, "%.1f TPS", state.tps) else "— TPS"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13f
                    typeface = Typeface.MONOSPACE
                    setPadding(0, Ui.dp(activity, 3), 0, 0)
                })
            })
            addView(TextView(activity).apply {
                text = if (state.status == ServerStatus.ONLINE) "${state.uptimeMinutes} min" else "—"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                typeface = Typeface.MONOSPACE
            })
        })

        list.addView(TpsSparklineView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 56)).apply {
                setMargins(Ui.dp(activity, 12), 0, Ui.dp(activity, 12), Ui.dp(activity, 8))
            }
            setSamples(state.tpsHistory)
        })
        list.addView(Ui.divider(activity))

        fun metricRow(icon: Int, label: String, value: String) {
            list.addView(Ui.navRow(activity, icon, label, trailingText = value, showChevron = false) {})
            list.addView(Ui.divider(activity))
        }

        // Mientras no contesta, lo último que dijo ya no vale.
        val online = state.status == ServerStatus.ONLINE && state.silentSinceMs == 0L
        metricRow(R.drawable.ic_clock, "MSPT medio", if (online) String.format(Locale.US, "%.1f ms", state.msptMean) else "—")
        metricRow(R.drawable.ic_sliders, "P95", if (online) String.format(Locale.US, "%.1f ms", state.msptP95) else "—")
        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_warning,
            "Último retraso",
            if (state.lag.terrainMs >= LagTracker.MIN_TERRAIN_MS) "${LagTracker.seconds(state.lag.terrainMs)} esperando terreno nuevo" else null,
            trailingText = if (state.lag.lastTime.isEmpty()) "Ninguno" else "${LagTracker.seconds(state.lag.lastMs)} · ${state.lag.lastTime}",
            showChevron = false
        ) {})
        list.addView(Ui.divider(activity))
        metricRow(R.drawable.ic_world, "Chunks", if (online) state.chunks.toString() else "0")
        metricRow(R.drawable.ic_users, "Entidades", if (online) state.entities.toString() else "0")
        metricRow(R.drawable.ic_cpu, "RAM usada", "${state.serverRamMb} MB")
        metricRow(R.drawable.ic_cpu, "RAM libre", "${tel.availRamMb} MB")
        metricRow(
            R.drawable.ic_battery,
            "Batería",
            if (tel.batteryPlugged) "${tel.batteryPct} % (Cargando)" else "${tel.batteryPct} % (Sin enchufar)"
        )
        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_clock,
            "Autonomía sin enchufar",
            subtitle = tel.batteryMethod.ifEmpty { null },
            trailingText = tel.formatRemainingTime(includeTag = true),
            showChevron = false
        ) {})
        list.addView(Ui.divider(activity))
        val currSummary = tel.formatCurrentSummary()
        if (currSummary.isNotEmpty()) {
            val shortTrailing = when {
                tel.batteryPlugged && tel.batteryCurrentMa >= 35 -> "+${tel.batteryCurrentMa} mA"
                !tel.batteryPlugged && tel.batteryCurrentMa >= 20 -> "${tel.batteryCurrentMa} mA"
                else -> ""
            }
            val subCap = buildString {
                append(if (tel.batteryPlugged) "Cargando" else "Descarga")
                if (tel.batteryChargeMah > 0 && tel.batteryFullMah > 0) {
                    append(" · ${tel.batteryChargeMah} / ${tel.batteryFullMah} mAh")
                } else if (tel.batteryChargeMah > 0) {
                    append(" · ${tel.batteryChargeMah} mAh")
                }
            }
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_battery,
                "Consumo / carga",
                subtitle = subCap,
                trailingText = shortTrailing.ifEmpty { null },
                showChevron = false,
                monoSubtitle = true
            ) {})
            list.addView(Ui.divider(activity))
        }
        metricRow(
            R.drawable.ic_thermometer,
            "Temperatura",
            if (state.thermalThrottled) String.format(Locale.US, "%.1f °C (Térmico)", tel.batteryTempC)
            else String.format(Locale.US, "%.1f °C", tel.batteryTempC)
        )
        metricRow(
            R.drawable.ic_link,
            "Desde fuera",
            when {
                state.tunnelRelayMs >= 0 -> "Túnel a ${state.tunnelRelayMs} ms"
                state.direct != null -> when (state.direct.reachable) { true -> "Se puede entrar"; false -> "No se llega"; null -> "Sin comprobar" }
                state.leftOpen -> "Se entra, y no debería"
                state.tunnelAddress.isNotEmpty() -> "Se puede entrar"
                cfg.outside == OutsideAccess.HOME -> "Solo en casa"
                else -> "Cerrado"
            }
        )

        if (cfg.kind != ServerKind.MODS) {
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_cpu,
                "Detector de lag",
                "Analiza qué chunks o entidades consumen más MSPT"
            ) {
                activity.openSubPage(ServerDetailActivity.SubPage.LAG_DETECTOR)
            })
            list.addView(Ui.divider(activity))
        }

        val power = app.serverManager.estimateServerPowerCost()
        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_battery,
            "Gasto eléctrico",
            String.format(Locale.getDefault(), "~%.2f €/mes · %.1f W en enchufe (%d h/día)", power.eurPerMonth, power.wallWatts, power.hoursPerDay)
        ) {
            activity.openSubPage(ServerDetailActivity.SubPage.POWER_COST)
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.navRow(activity, R.drawable.ic_sliders, "Recursos", if (cfg.kind == ServerKind.MODS) "Visión ${cfg.viewDistance} · simulación ${cfg.simulationDistance}" else "${cfg.profile.label} · Visión ${cfg.viewDistance} · ${cfg.computeThreads} hilos") {
            activity.openSubPage(ServerDetailActivity.SubPage.RESOURCES)
        })
        list.addView(Ui.divider(activity))
        list.addView(Ui.navRow(activity, R.drawable.ic_database, "Memoria y reposo", if (cfg.autoMemory) "Automática · ${cfg.worldFormat.label}" else "${cfg.manualMemoryMb} MiB · ${cfg.worldFormat.label}") {
            activity.openSubPage(ServerDetailActivity.SubPage.MEMORY)
        })
        list.addView(Ui.divider(activity))

        return wrapScroll(list)
    }

    fun buildPowerCost(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun metricRow(icon: Int, label: String, value: String, subtitle: String? = null) {
            list.addView(Ui.navRow(activity, icon, label, subtitle = subtitle, trailingText = value, showChevron = false) {})
            list.addView(Ui.divider(activity))
        }

        fun rebuild() {
            list.removeAllViews()
            val price = app.prefs.electricityPriceEurKwh.toDouble()
            val hours = app.prefs.electricityHoursPerDay
            val dimmed = app.prefs.electricityAssumeDimmed
            val est = app.serverManager.estimateServerPowerCost(price, hours, dimmed)
            val estDimmed = ServerManager.computePowerCost(320, price, hours, false)
            val estBright = ServerManager.computePowerCost(500, price, hours, false)

            // Hero summary card
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val pad = Ui.dp(activity, 16)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val m = Ui.dp(activity, 16)
                    setMargins(m, m, m, Ui.dp(activity, 12))
                }
                addView(TextView(activity).apply {
                    text = "Gasto mensual estimado (${cfg.name})"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13f
                })
                addView(TextView(activity).apply {
                    text = String.format(Locale.getDefault(), "%.2f €/mes", est.eurPerMonth)
                    setTextColor(activity.getColor(R.color.text_primary))
                    textSize = 30f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 2))
                })
                addView(TextView(activity).apply {
                    text = String.format(
                        Locale.getDefault(),
                        "≈ %.2f €/año · %.2f kWh/mes · %.1f W en enchufe",
                        est.eurPerYear, est.kwhPerMonth, est.wallWatts
                    )
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13f
                    typeface = Typeface.MONOSPACE
                })
                addView(TextView(activity).apply {
                    text = if (est.isCalibrated) {
                        "Base: consumo real calibrado de este móvil (${est.drawMa} mA)"
                    } else {
                        "Base: estimación para este móvil (${est.drawMa} mA) · desenchufa unos minutos para calibrar"
                    }
                    setTextColor(activity.getColor(if (est.isCalibrated) R.color.status_online else R.color.accent))
                    textSize = 12f
                    setPadding(0, Ui.dp(activity, 8), 0, 0)
                })
            })
            list.addView(Ui.divider(activity))

            val isDefault2026 = kotlin.math.abs(price - 0.204) < 0.002
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_sliders,
                "Precio de la luz",
                if (isDefault2026) "Media España 2026 PVPC (0,16 € + IEE + IVA)" else "Tarifa personalizada (toca para editar)",
                trailingText = String.format(Locale.getDefault(), "%.3f €/kWh", price)
            ) {
                editTextDialog(
                    "Precio de la luz (€/kWh con impuestos)",
                    String.format(Locale.US, "%.3f", price),
                    decimal = true
                ) { v ->
                    val parsed = v.replace(',', '.').toDoubleOrNull()
                    if (parsed != null && parsed in 0.01..5.0) {
                        app.prefs.electricityPriceEurKwh = parsed.toFloat()
                        rebuild()
                    } else {
                        Toast.makeText(activity, "Introduce un valor válido (ej. 0.204)", Toast.LENGTH_SHORT).show()
                    }
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_clock,
                "Horas al día encendido",
                if (hours == 24) "Servidor permanente 24/7" else "Uso parcial diario",
                trailingText = "$hours h/día"
            ) {
                editTextDialog("Horas al día (1 a 24)", hours.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(1, 24)?.let {
                        app.prefs.electricityHoursPerDay = it
                        rebuild()
                    }
                }
            })
            list.addView(Ui.divider(activity))

            if (!est.isCalibrated) {
                list.addView(Ui.switchRow(
                    activity,
                    R.drawable.ic_monitor,
                    "Usar modo «Pantalla» (brillo mín.)",
                    "~320 mA · Ahorra calor y consumo",
                    "~500 mA · Pantalla LCD encendida normal",
                    dimmed
                ) {
                    app.prefs.electricityAssumeDimmed = it
                    rebuild()
                })
                list.addView(Ui.divider(activity))
            } else {
                list.addView(Ui.navRow(
                    activity,
                    R.drawable.ic_battery,
                    "Consumo calibrado de este móvil",
                    "Medido sin enchufar con el servidor activo",
                    trailingText = "${est.drawMa} mA"
                ) {
                    AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Restablecer calibración")
                        .setMessage("¿Borrar el consumo medido (${est.drawMa} mA) para volver a la estimación o recalibrar?")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Restablecer") { _, _ ->
                            app.serverManager.resetPowerCalibration()
                            rebuild()
                        }.show()
                })
                list.addView(Ui.divider(activity))
            }

            // Detailed breakdown
            metricRow(
                R.drawable.ic_cpu,
                "Consumo del teléfono",
                String.format(Locale.getDefault(), "%.2f W", est.phoneWatts),
                "${est.drawMa} mA a 4,0 V nominales"
            )
            metricRow(
                R.drawable.ic_battery,
                "Consumo real en enchufe",
                String.format(Locale.getDefault(), "%.2f W", est.wallWatts),
                "Incluye eficiencia del cargador (~80 %) + 0,2 W"
            )
            metricRow(
                R.drawable.ic_database,
                "Energía mensual",
                String.format(Locale.getDefault(), "%.2f kWh", est.kwhPerMonth),
                String.format(Locale.getDefault(), "%.3f kWh/día · %.1f kWh/año", est.kwhPerDay, est.kwhPerDay * 365.0)
            )
            metricRow(
                R.drawable.ic_clock,
                "Coste diario / mensual / anual",
                String.format(Locale.getDefault(), "%.2f €/mes", est.eurPerMonth),
                String.format(Locale.getDefault(), "%.3f €/día · %.2f €/año", est.eurPerDay, est.eurPerYear)
            )
            metricRow(
                R.drawable.ic_monitor,
                "Comparativa de pantalla",
                String.format(Locale.getDefault(), "%.2f – %.2f €", estDimmed.eurPerMonth, estBright.eurPerMonth),
                String.format(Locale.getDefault(), "Modo Pantalla: %.2f €/mes · Brillo normal: %.2f €/mes", estDimmed.eurPerMonth, estBright.eurPerMonth)
            )

            // Low-battery protection toggle
            list.addView(Ui.switchRow(
                activity,
                R.drawable.ic_warning,
                "Protección batería baja (< 10 %)",
                "Auto-guarda y avisa por el chat cada 10 min",
                "Desactivada",
                app.prefs.lowBatteryAutoSaveAlert
            ) {
                app.prefs.lowBatteryAutoSaveAlert = it
            })
            list.addView(Ui.divider(activity))

            // Charger + battery health note
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 20))
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_warning)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18)).apply {
                        marginEnd = Ui.dp(activity, 12)
                    }
                })
                addView(TextView(activity).apply {
                    text = "Un cargador de 67 W nunca gasta 67 W fijos: al llegar al 100 % solo entrega lo que consume el móvil (~2 W). Usa el botón «Pantalla» y buena ventilación para cuidar la batería."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 12.5f
                })
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    fun buildResources(cfg: ServerConfig): View {
        val mods = cfg.kind == ServerKind.MODS
        var draft = cfg
        var base = cfg
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun radioRow(profile: ServerProfile, selected: Boolean, onPick: () -> Unit): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_row_ripple)
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 14))
                isClickable = true
                addView(Ui.radioIndicator(activity, selected))
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(activity).apply {
                        text = profile.label
                        setTextColor(activity.getColor(R.color.text_primary))
                        textSize = 15.5f
                    })
                    addView(TextView(activity).apply {
                        text = profile.desc
                        setTextColor(activity.getColor(R.color.text_secondary))
                        textSize = 12.5f
                        setPadding(0, Ui.dp(activity, 2), 0, 0)
                    })
                })
                setOnClickListener { onPick() }
            }
        }

        fun sliderRow(icon: Int, label: String, min: Int, max: Int, current: Int, unit: String, onChange: (Int) -> Unit): LinearLayout {
            val valTv = TextView(activity).apply {
                text = "$current $unit".trim()
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13.5f
                typeface = Typeface.MONOSPACE
            }
            return LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 14))
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(ImageView(activity).apply {
                        setImageResource(icon)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 20), Ui.dp(activity, 20)).apply {
                            marginEnd = Ui.dp(activity, 12)
                        }
                    })
                    addView(TextView(activity).apply {
                        text = label
                        setTextColor(activity.getColor(R.color.text_primary))
                        textSize = 15f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(valTv)
                })
                addView(SeekBar(activity).apply {
                    this.max = max - min
                    progress = (current - min).coerceIn(0, max - min)
                    setPadding(0, Ui.dp(activity, 10), 0, 0)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                            val v = min + p
                            valTv.text = "$v $unit".trim()
                            onChange(v)
                        }
                        override fun onStartTrackingTouch(sb: SeekBar?) {}
                        override fun onStopTrackingTouch(sb: SeekBar?) {}
                    })
                })
            }
        }

        fun rebuild() {
            list.removeAllViews()
            if (!mods) {
                for (p in ServerProfile.entries) {
                    list.addView(radioRow(p, draft.profile == p) { draft = draft.copy(profile = p); rebuild() })
                }
                list.addView(Ui.divider(activity))
            }
            list.addView(sliderRow(R.drawable.ic_globe, "Visión", 4, 16, draft.viewDistance, "chunks") {
                draft = draft.copy(viewDistance = it)
            })
            list.addView(Ui.divider(activity))
            list.addView(sliderRow(R.drawable.ic_world, "Simulación", 3, 12, draft.simulationDistance, "chunks") {
                draft = draft.copy(simulationDistance = it)
            })
            list.addView(Ui.divider(activity))
            if (!mods) {
                list.addView(sliderRow(R.drawable.ic_cpu, "Hilos de cálculo", 1, 6, draft.computeThreads, "") {
                    draft = draft.copy(computeThreads = it)
                })
                list.addView(Ui.divider(activity))
            }
            val ram = app.serverManager.readDeviceTelemetry().totalRamMb
            val tuning = DeviceTuning.forThisDevice(ram).let { if (mods) it.withMods(ram) else it }
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_cpu,
                "Ajustar a este móvil",
                "Visión ${tuning.viewDistance} · simulación ${tuning.simulationDistance}" +
                    if (mods) "" else " · ${tuning.computeThreads} hilos. Más hilos no va más rápido y calienta más."
            ) {
                draft = draft.copy(
                    viewDistance = tuning.viewDistance,
                    simulationDistance = tuning.simulationDistance,
                    computeThreads = tuning.computeThreads
                )
                rebuild()
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Memoria y reposo") {
                saveDraft()
                activity.openSubPage(ServerDetailActivity.SubPage.MEMORY)
            })
            list.addView(Ui.divider(activity))
            list.addView(bottomSaveButton("Guardar") {
                if (saveDraft()) activity.toastSaved("Recursos guardados")
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    fun buildMemory(cfg: ServerConfig): View {
        val mods = cfg.kind == ServerKind.MODS
        var draft = cfg
        var base = cfg
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun radioItem(title: String, desc: String, selected: Boolean, onPick: () -> Unit): LinearLayout {
            return LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_row_ripple)
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 12))
                isClickable = true
                addView(Ui.radioIndicator(activity, selected))
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(activity).apply {
                        text = title
                        setTextColor(activity.getColor(R.color.text_primary))
                        textSize = 15f
                    })
                    addView(TextView(activity).apply {
                        text = desc
                        setTextColor(activity.getColor(R.color.text_secondary))
                        textSize = 12.5f
                    })
                })
                setOnClickListener { onPick() }
            }
        }

        fun rebuild() {
            list.removeAllViews()
            list.addView(TextView(activity).apply {
                text = "RAM"
                setTextColor(activity.getColor(R.color.text_primary))
                textSize = 15f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 4))
            })
            list.addView(radioItem("Automática", "Ajusta la memoria según el dispositivo.", draft.autoMemory) {
                draft = draft.copy(autoMemory = true); rebuild()
            })
            list.addView(radioItem("Manual", "Usa un presupuesto fijo de memoria.", !draft.autoMemory) {
                draft = draft.copy(autoMemory = false); rebuild()
            })

            if (!draft.autoMemory) {
                list.addView(Ui.navRow(activity, 0, "Presupuesto", trailingText = "${draft.manualMemoryMb} MiB", showChevron = false) {
                    editTextDialog("Presupuesto de RAM (MiB)", draft.manualMemoryMb.toString(), numeric = true) { v ->
                        v.toIntOrNull()?.coerceIn(256, 6144)?.let { draft = draft.copy(manualMemoryMb = it); rebuild() }
                    }
                })
            }
            list.addView(TextView(activity).apply {
                text = if (mods) {
                    "Ahora, ${app.serverManager.modsHeapMb(draft)} MB para Java. El servidor ocupa algo más que eso. Con muchos mods puede hacer falta más; si le das de más, Android puede cerrarlo."
                } else {
                    "Al 85 % se reduce la distancia de visión, y también si al móvil le queda poca memoria."
                }
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 12.5f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 4), Ui.dp(activity, 16), Ui.dp(activity, 14))
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_clock, "Pausa sin jugadores", trailingText = "${draft.pauseWhenEmptySec} s", showChevron = false) {
                editTextDialog("Segundos antes de pausar ticks (0 = nunca)", draft.pauseWhenEmptySec.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(0, 3600)?.let { draft = draft.copy(pauseWhenEmptySec = it); rebuild() }
                }
            })
            list.addView(Ui.divider(activity))

            if (!mods) {
                list.addView(Ui.switchRow(activity, R.drawable.ic_database, "Liberar caché en reposo", "Activado (60 s)", "Desactivado", draft.releaseWhenEmpty) {
                    draft = draft.copy(releaseWhenEmpty = it)
                })
                list.addView(Ui.divider(activity))
            }

            if (!mods) list.addView(TextView(activity).apply {
                text = "Formato del mundo"
                setTextColor(activity.getColor(R.color.text_primary))
                textSize = 15f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 4))
            })
            if (mods) {
                // Siempre el de Minecraft: no hay nada que elegir.
            } else if (app.repository.hasWorld(cfg.id)) {
                // El motor respeta el formato de un mundo que ya existe: cambiarlo aquí no hacía nada.
                list.addView(Ui.navRow(activity, 0, cfg.worldFormat.label, "Se elige al crear el mundo. Para abrirlo en PC: Copias y migración → Exportar mundo a Vanilla", showChevron = false) {})
            } else {
                for (wf in WorldFormat.entries) {
                    list.addView(radioItem(wf.label, wf.desc, draft.worldFormat == wf) {
                        draft = draft.copy(worldFormat = wf); rebuild()
                    })
                }
            }

            list.addView(bottomSaveButton("Guardar") {
                if (saveDraft()) activity.toastSaved("Memoria y reposo guardados")
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    fun buildWorld(cfg: ServerConfig, state: ServerRuntimeState): View {
        var draft = cfg
        var base = cfg
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val hasWorld = app.repository.hasWorld(cfg.id)
        var worldSize = "Calculando tamaño…"
        var sizeView: TextView? = null

        fun rebuild() {
            list.removeAllViews()
            list.addView(Ui.navRow(activity, R.drawable.ic_world, "Nombre", draft.name) {
                editTextDialog("Nombre del servidor", draft.name) { if (it.isNotEmpty()) { draft = draft.copy(name = it); rebuild() } }
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_terminal, "MOTD", draft.motd) {
                editTextDialog("Mensaje del servidor (MOTD)", draft.motd) { if (it.isNotEmpty()) { draft = draft.copy(motd = it); rebuild() } }
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_gamepad, "Modo de juego", draft.gamemode) {
                val modes = arrayOf("survival", "creative", "adventure", "spectator")
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Modo de juego")
                    .setItems(modes) { _, i -> draft = draft.copy(gamemode = modes[i]); rebuild() }
                    .show()
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_shield, "Dificultad", draft.difficulty) {
                val diffs = arrayOf("peaceful", "easy", "normal", "hard")
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Dificultad")
                    .setItems(diffs) { _, i ->
                        draft = draft.copy(difficulty = diffs[i])
                        if (app.serverManager.getState(cfg.id).status == ServerStatus.ONLINE) {
                            app.serverManager.runCommand(draft.id, "difficulty ${diffs[i]}") {}
                        }
                        rebuild()
                    }.show()
            })
            list.addView(Ui.divider(activity))
            if (hasWorld) {
                list.addView(Ui.navRow(activity, R.drawable.ic_warning, "Modo Hardcore", if (draft.hardcore) "Activado · se fija al crear el mundo" else "Desactivado · se fija al crear el mundo", showChevron = false) {})
            } else {
                list.addView(Ui.switchRow(activity, R.drawable.ic_warning, "Modo Hardcore", "Activado", "Desactivado", draft.hardcore) {
                    draft = draft.copy(hardcore = it)
                })
            }
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_globe, "Semilla", draft.seed.ifEmpty { "Aleatoria" }) {
                editTextDialog("Semilla (para mundos nuevos)", draft.seed) { draft = draft.copy(seed = it); rebuild() }
            })
            list.addView(Ui.divider(activity))
            if (cfg.kind != ServerKind.MODS) {
                list.addView(Ui.navRow(activity, R.drawable.ic_server_stack, "Versiones Java aceptadas", draft.multiversion) {
                    editTextDialog("Versiones: «all» (1.20 a 26.4.1), «none» o una lista: 1.21.4, 26.3", draft.multiversion) {
                        val v = ServerRepository.normalizeVersions(it)
                        if (v != null) {
                            draft = draft.copy(multiversion = v); rebuild()
                        } else {
                            Ui.toast(activity, "Escribe «all», «none» o versiones separadas por comas (ej. 1.21.4, 26.3). Admitidas: ${ServerRepository.SUPPORTED_VERSIONS.first()} a ${ServerRepository.SUPPORTED_VERSIONS.last()}", long = true)
                        }
                    }
                })
                list.addView(Ui.divider(activity))
            }

            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Almacenamiento del servidor", worldSize) {
                activity.openSubPage(ServerDetailActivity.SubPage.STORAGE)
            }.also { row -> sizeView = ((row.getChildAt(1) as LinearLayout).getChildAt(1) as TextView) })
            list.addView(Ui.divider(activity))

            // Server icon 64x64 editor (server-icon.png)
            val iconFile = app.repository.serverIconFile(draft.id)
            val hasIcon = iconFile.exists()
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_row_ripple)
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 12))
                val thumb = ImageView(activity).apply {
                    val bmp = if (hasIcon) BitmapFactory.decodeFile(iconFile.absolutePath) else null
                    val sz = Ui.dp(activity, if (bmp != null) 34 else 21)
                    layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = Ui.dp(activity, 14) }
                    if (bmp != null) setImageBitmap(bmp) else setImageResource(R.drawable.ic_world)
                }
                addView(thumb)
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(activity).apply {
                        text = "Icono del servidor (server-icon.png)"
                        setTextColor(activity.getColor(R.color.text_primary))
                        textSize = 15f
                    })
                    addView(TextView(activity).apply {
                        text = if (hasIcon) "Personalizado 64×64 · toca para cambiar o quitar" else "Sin icono · elige una foto de la galería"
                        setTextColor(activity.getColor(R.color.text_secondary))
                        textSize = 12.5f
                    })
                })
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18))
                })
                setOnClickListener {
                    if (hasIcon) {
                        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("Icono del servidor")
                            .setItems(arrayOf("Elegir nueva imagen (64×64 PNG)", "Quitar icono personalizado")) { _, i ->
                                if (i == 0) {
                                    activity.launchServerIconPicker()
                                } else {
                                    app.repository.deleteServerIcon(draft.id)
                                    activity.toastSaved("Icono eliminado")
                                    rebuild()
                                }
                            }.show()
                    } else {
                        activity.launchServerIconPicker()
                    }
                }
            })
            list.addView(Ui.divider(activity))

            // Clone server
            list.addView(Ui.navRow(activity, R.drawable.ic_copy, "Clonar servidor", "Duplicar configuración o el mundo entero") {
                val input = EditText(activity).apply {
                    setText("${draft.name} copia")
                    setTextColor(activity.getColor(R.color.text_primary))
                    setBackgroundResource(R.drawable.bg_input)
                    val p = Ui.dp(activity, 12); setPadding(p, p, p, p)
                }
                val cbWorld = CheckBox(activity).apply {
                    text = "Incluir el mundo completo (solo si está detenido)"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    isEnabled = state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR
                    isChecked = false
                }
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(Ui.dp(activity, 20), Ui.dp(activity, 12), Ui.dp(activity, 20), 0)
                    addView(input)
                    addView(cbWorld.apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = Ui.dp(activity, 10)
                        }
                    })
                }
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Clonar «${draft.name}»")
                    .setView(box)
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Clonar") { _, _ ->
                        val newName = input.text.toString().trim()
                        val copyWorld = cbWorld.isChecked && cbWorld.isEnabled
                        Ui.work(activity, "Clonando servidor", { app.repository.cloneServer(draft.id, newName, copyWorld) }) { (_, msg) ->
                            Ui.toast(activity, msg, long = true)
                        }
                    }.show()
            })
            list.addView(Ui.divider(activity))

            list.addView(bottomSaveButton("Guardar") {
                if (saveDraft()) activity.toastSaved("Ajustes de mundo guardados")
            })

            if (state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR) {
                list.addView(bottomSaveButton("Eliminar servidor") {
                    AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Eliminar «${draft.name}»")
                        .setMessage(
                            "Se borrarán el mundo, copias de seguridad y configuración. Esta acción no se puede deshacer." +
                                if (app.prefs.mayBeOpen(draft.javaPort)) "\n\nSi no vas a usar otro en su lugar, borra también en tu router la regla del puerto ${draft.javaPort}." else ""
                        )
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Eliminar") { _, _ ->
                            Ui.work(activity, "Eliminando «${draft.name}»", { app.repository.deleteServer(draft.id) }) { ok ->
                                if (ok) activity.finish()
                                else Ui.toast(activity, "No se pudo eliminar: detén el servidor o espera a que termine lo que está haciendo", long = true)
                            }
                        }.show()
                }.apply {
                    ((this as LinearLayout).getChildAt(0) as TextView).setTextColor(activity.getColor(R.color.status_danger))
                })
            }
        }

        refreshIcon = { rebuild() }
        rebuild()
        Thread {
            val mb = app.repository.worldSizeBytes(cfg.id) / (1024 * 1024)
            activity.runOnUiThread {
                worldSize = "$mb MB en el mundo · toca para limpiar logs o copias"
                sizeView?.text = worldSize
            }
        }.start()
        return wrapScroll(list)
    }

    fun buildAccess(cfg: ServerConfig, state: ServerRuntimeState): View {
        var draft = cfg
        var base = cfg
        activity.unsaved = { draft != base }
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            fun setOnline(on: Boolean) {
                if (!on && draft.outside != OutsideAccess.HOME && !draft.tunnelConfirmOffline) {
                    // Sin verificar y abierto a internet: la misma advertencia que al abrirlo.
                    activity.showOfflineTunnelSheet(
                        initialWhitelist = true,
                        onConfirm = { wl ->
                            draft = draft.copy(onlineMode = false, tunnelConfirmOffline = true, whitelist = wl || draft.whitelist)
                            rebuild()
                        },
                        onCancel = { rebuild() }
                    )
                } else {
                    // Lo aceptado valía mientras estaba apagado: si se vuelve a apagar, se pregunta otra vez.
                    draft = draft.copy(onlineMode = on, tunnelConfirmOffline = draft.tunnelConfirmOffline && !on)
                }
            }
            list.addView(Ui.switchRow(activity, R.drawable.ic_lock, "Modo Online (Premium)", "Autenticación Mojang", "Sin verificación (LAN/no-premium)", draft.onlineMode) { on ->
                // Con lo que tiene puesto el servidor, y no con lo guardado: arrepentirse antes de reiniciar no le cambia nada a nadie.
                if (on == (app.repository.appliedOnlineMode(cfg.id) ?: base.onlineMode) || !app.repository.knowsPlayers(cfg.id)) return@switchRow setOnline(on)
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Todos empezarán de cero")
                    .setMessage(
                        "Al cambiar esto, el servidor ve a cada jugador de Java como si fuera otra persona: pierde lo que lleva encima y su sitio, y deja de ser operador. Lo construido sigue igual, y " +
                            "si lo vuelves a poner como estaba, recuperan sus cosas.\n\nLa lista blanca y los vetos se pasan solos, por nombre." +
                            if (on) " A quien nunca haya entrado con su cuenta se le busca al encender el servidor."
                            else " Sin comprobar cuentas importan las mayúsculas: si alguien no puede entrar, quítalo de la lista y apúntalo tal como se llama en su juego."
                    )
                    .setPositiveButton("Cambiarlo") { _, _ -> setOnline(on) }
                    .setNegativeButton("Dejarlo como está") { _, _ -> rebuild() }
                    .setOnCancelListener { rebuild() }
                    .show()
            })
            list.addView(Ui.divider(activity))
            fun setWhitelist(on: Boolean) {
                draft = draft.copy(whitelist = on)
                if (app.serverManager.getState(cfg.id).status == ServerStatus.ONLINE) {
                    val cmd = if (on) "whitelist on" else "whitelist off"
                    app.serverManager.runCommand(draft.id, cmd) { fb ->
                        val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                        // Con el servidor encendido se pone y se guarda al momento: ya no hay nada que guardar.
                        if (ok) base = base.copy(whitelist = on) else Ui.toast(activity, msg, long = true)
                    }
                }
            }
            list.addView(Ui.switchRow(activity, R.drawable.ic_shield, "Lista blanca (Whitelist)", "Solo jugadores permitidos", "Puede entrar cualquiera", draft.whitelist) { on ->
                if (on || draft.outside == OutsideAccess.HOME) return@switchRow setWhitelist(on)
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("¿Quitar la lista blanca?")
                    .setMessage("Este servidor está abierto a internet, y hay programas que buscan servidores de Minecraft abiertos. Sin ella puede entrar cualquiera que lo encuentre.")
                    .setPositiveButton("Dejarla puesta") { _, _ -> rebuild() }
                    .setNegativeButton("Quitarla") { _, _ -> setWhitelist(false) }
                    .setOnCancelListener { rebuild() }
                    .show()
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.switchRow(activity, R.drawable.ic_ban, "Forzar lista blanca", "Expulsa no autorizados al recargar", "Desactivado", draft.enforceWhitelist) {
                draft = draft.copy(enforceWhitelist = it)
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_users, "Máximo de jugadores", "${draft.maxPlayers} jugadores") {
                editTextDialog("Máximo de jugadores", draft.maxPlayers.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(1, ServerConfig.MAX_PLAYERS_LIMIT)?.let { draft = draft.copy(maxPlayers = it); rebuild() }
                }
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_world, "Protección del spawn", "${draft.spawnProtection} bloques") {
                editTextDialog("Radio de protección del spawn (0 = desactivado)", draft.spawnProtection.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(0, 256)?.let { draft = draft.copy(spawnProtection = it); rebuild() }
                }
            })
            list.addView(Ui.divider(activity))

            // Saludo de bienvenida (solo saludo, sin kit)
            list.addView(Ui.switchRow(
                activity,
                R.drawable.ic_terminal,
                "Saludo de bienvenida",
                if (draft.welcomeGreetingEveryJoin) "Se muestra en cada entrada" else "Se muestra la 1.ª vez que entra al mundo",
                "Desactivado",
                draft.welcomeGreetingEnabled
            ) {
                draft = draft.copy(welcomeGreetingEnabled = it)
                rebuild()
            })
            list.addView(Ui.divider(activity))
            if (draft.welcomeGreetingEnabled) {
                list.addView(Ui.switchRow(
                    activity,
                    R.drawable.ic_users,
                    "Repetir saludo en cada entrada",
                    "Mostrar cada vez que se conecte un jugador",
                    "Solo la primera vez que entre al mundo",
                    draft.welcomeGreetingEveryJoin
                ) {
                    draft = draft.copy(welcomeGreetingEveryJoin = it)
                    rebuild()
                })
                list.addView(Ui.divider(activity))
                list.addView(Ui.navRow(
                    activity,
                    R.drawable.ic_terminal,
                    "Mensaje de bienvenida",
                    draft.welcomeGreetingText
                ) {
                    editTextDialog("Mensaje de bienvenida", draft.welcomeGreetingText) { v ->
                        draft = draft.copy(welcomeGreetingText = v.ifEmpty { ServerConfig.DEFAULT_WELCOME_GREETING })
                        rebuild()
                    }
                })
                list.addView(Ui.divider(activity))
                if (state.status == ServerStatus.ONLINE) {
                    list.addView(Ui.navRow(
                        activity,
                        R.drawable.ic_play,
                        "Probar saludo ahora",
                        "Envía el título y sonido a todos los conectados"
                    ) {
                        saveDraft()
                        app.serverManager.sendWelcomeGreeting(draft.id, "@a") { _, msg ->
                            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        }
                    })
                    list.addView(Ui.divider(activity))
                }
            }

            list.addView(bottomSaveButton("Guardar") {
                if (saveDraft()) activity.toastSaved("Ajustes de acceso guardados")
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    fun buildRules(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (state.status != ServerStatus.ONLINE) {
            list.addView(TextView(activity).apply {
                text = "Inicia el servidor para consultar y modificar las gamerules en vivo."
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 14f
                setPadding(Ui.dp(activity, 18), Ui.dp(activity, 24), Ui.dp(activity, 18), Ui.dp(activity, 12))
            })
            return wrapScroll(list)
        }

        val rulesMeta = listOf(
            Triple("keep_inventory", "Mantener inventario al morir", false),
            Triple("advance_time", "Ciclo día/noche", true),
            Triple("advance_weather", "Ciclo de clima", true),
            Triple("spawn_mobs", "Aparición de mobs", true),
            Triple("mob_griefing", "Destrucción por mobs (creepers, endermen)", true),
            Triple("pvp", "Combate entre jugadores (PvP)", true),
            Triple("command_blocks_work", "Bloques de comandos activos", true),
            Triple("send_command_feedback", "Mostrar respuesta de comandos en el chat", true),
            Triple("immediate_respawn", "Reaparición inmediata", false),
            Triple("natural_health_regeneration", "Regeneración natural de vida", true),
            Triple("tnt_explodes", "Explosión de TNT", true),
            Triple("show_death_messages", "Mensajes de muerte en el chat", true)
        )

        list.addView(TextView(activity).apply {
            text = "Cargando reglas del servidor…"
            setTextColor(activity.getColor(R.color.text_secondary))
            setPadding(Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16))
        })

        app.serverManager.queryGamerules(cfg.id) { map ->
            list.removeAllViews()

            // #2: 1-player sleep quick selector (players_sleeping_percentage)
            var currentSleepPct = map["players_sleeping_percentage"]?.toIntOrNull() ?: 100
            val sleepCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val pad = Ui.dp(activity, 14)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val m = Ui.dp(activity, 16)
                    setMargins(m, Ui.dp(activity, 14), m, Ui.dp(activity, 12))
                }
            }
            fun rebuildSleepCard() {
                sleepCard.removeAllViews()
                sleepCard.addView(TextView(activity).apply {
                    text = "Dormir para pasar la noche"
                    setTextColor(activity.getColor(R.color.text_primary))
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                })
                sleepCard.addView(TextView(activity).apply {
                    text = "players_sleeping_percentage = $currentSleepPct %"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 12f
                    typeface = Typeface.MONOSPACE
                    setPadding(0, Ui.dp(activity, 2), 0, Ui.dp(activity, 10))
                })
                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                val opts = listOf("1 jugador" to 1, "Mitad (50%)" to 50, "Todos (100%)" to 100)
                for ((idx, pair) in opts.withIndex()) {
                    val active = (pair.second == 1 && currentSleepPct in 0..1) || currentSleepPct == pair.second
                    row.addView(TextView(activity).apply {
                        text = pair.first
                        setTextColor(activity.getColor(if (active) R.color.text_on_accent else R.color.text_primary))
                        textSize = 12.5f
                        if (active) setTypeface(null, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        setBackgroundResource(if (active) R.drawable.bg_btn_primary else R.drawable.bg_input)
                        val pv = Ui.dp(activity, 9)
                        setPadding(Ui.dp(activity, 6), pv, Ui.dp(activity, 6), pv)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 6)
                        }
                        setOnClickListener {
                            val cmd = "gamerule players_sleeping_percentage ${pair.second}"
                            app.serverManager.runCommand(cfg.id, cmd) { fb ->
                                val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                                if (ok) currentSleepPct = pair.second
                                rebuildSleepCard()
                                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    })
                }
                sleepCard.addView(row)
            }
            rebuildSleepCard()
            list.addView(sleepCard)
            list.addView(Ui.divider(activity))

            for ((key, title, defVal) in rulesMeta) {
                val cur = map[key]?.equals("true", true) ?: defVal
                list.addView(Ui.switchRow(activity, R.drawable.ic_sliders, title, "Activado ($key)", "Desactivado ($key)", cur) { on ->
                    val cmd = "gamerule $key $on"
                    app.serverManager.runCommand(cfg.id, cmd) { fb ->
                        val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    }
                })
                list.addView(Ui.divider(activity))
            }
        }
        return wrapScroll(list)
    }

    fun buildBackups(cfg: ServerConfig, state: ServerRuntimeState): View {
        var draft = cfg
        var base = cfg
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val fmt = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())

        fun rebuild() {
            list.removeAllViews()
            list.addView(Ui.navRow(activity, R.drawable.ic_save, "Crear copia de seguridad ahora", if (state.status == ServerStatus.ONLINE) "En caliente sin desconectar jugadores" else "Inicia el servidor primero") {
                app.serverManager.createBackup(cfg.id) { ok, msg ->
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                    if (ok) rebuild()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_server_stack,
                "Exportar servidor completo (.zip)",
                "Para pasarlo a otro móvil (mundo + config + datapacks + waypoints + ops + icono)"
            ) {
                if (app.repository.isServerActive(cfg.id)) {
                    Toast.makeText(activity, "Detén el servidor primero para exportar una migración limpia", Toast.LENGTH_LONG).show()
                    return@navRow
                }
                val outDir = File(activity.getExternalFilesDir(null) ?: activity.filesDir, "exports").apply { mkdirs() }
                val dest = File(outDir, "${cfg.id}-completo-${System.currentTimeMillis() / 1000}.zip")
                Ui.work(activity, "Empaquetando servidor completo", { app.repository.exportFullServerBundle(cfg.id, dest) }) { (ok, msg) ->
                    if (ok) {
                        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("Paquete de migración listo")
                            .setMessage("$msg\n\nArchivo:\n${dest.absolutePath}\n\nTambién puedes descargarlo sin cables desde el Panel Web Local → «Servidor completo (.zip)».")
                            .setNegativeButton("Cerrar", null)
                            .setPositiveButton("Copiar ruta") { _, _ ->
                                Ui.copyToClipboard(activity, "Ruta paquete", dest.absolutePath)
                            }.show()
                    } else {
                        Ui.toast(activity, msg, long = true)
                    }
                }
            })
            list.addView(Ui.divider(activity))

            val external = ExternalBackups(app, app.repository)
            val folder = external.folderUri?.takeIf { external.hasFolderAccess() }
            val folderName = when (val last = folder?.lastPathSegment?.substringAfterLast(':')) {
                null, "" -> "carpeta elegida"
                "downloads" -> "Descargas" // Así se llama por dentro en Android 10
                else -> last
            }
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_save,
                "Guardar copia fuera de la app",
                if (folder == null) "Elige una carpeta: la copia sobrevive aunque desinstales JS-Craft"
                else "En «$folderName» · se conservan las últimas ${external.keep} (con el servidor detenido)"
            ) {
                if (folder == null) {
                    activity.launchBackupFolderPicker()
                    return@navRow
                }
                if (app.repository.isServerActive(cfg.id)) {
                    Ui.toast(activity, "Detén el servidor primero para guardar una copia completa", long = true)
                    return@navRow
                }
                Ui.work(activity, "Guardando copia fuera de la app", { external.backupNow(cfg.id) }) { r ->
                    Ui.toast(activity, r.message, long = true)
                    if (r.needsFolder) activity.launchBackupFolderPicker()
                }
            })
            list.addView(Ui.divider(activity))
            if (folder != null) {
                list.addView(Ui.navRow(activity, R.drawable.ic_database, "Cambiar carpeta de copias", "Las copias que ya haya en «$folderName» no se borran") {
                    activity.launchBackupFolderPicker()
                })
                list.addView(Ui.divider(activity))
            }

            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Exportar mundo a Vanilla (.zip)", "Formato Anvil: se abre tal cual en Minecraft de PC (con el servidor detenido)") {
                if (app.repository.isServerActive(cfg.id)) {
                    Ui.toast(activity, "Detén el servidor primero para exportar a Vanilla", long = true)
                    return@navRow
                }
                val outDir = File(activity.getExternalFilesDir(null) ?: activity.filesDir, "exports").apply { mkdirs() }
                val dest = File(outDir, "${cfg.id}-vanilla-${System.currentTimeMillis() / 1000}.zip")
                Ui.work(activity, "Exportando mundo a Vanilla", { app.serverManager.exportVanillaZipSync(cfg.id, dest) }) { (ok, msg) ->
                    if (ok) {
                        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("Mundo exportado")
                            .setMessage("$msg\n\nArchivo:\n${dest.absolutePath}\n\nDescomprímelo en .minecraft/saves/ del PC.")
                            .setNegativeButton("Cerrar", null)
                            .setPositiveButton("Copiar ruta") { _, _ -> Ui.copyToClipboard(activity, "Ruta mundo", dest.absolutePath) }
                            .show()
                    } else {
                        Ui.toast(activity, msg, long = true)
                    }
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_world,
                "Importar mundo existente (.zip)",
                if (state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR)
                    "Compatible con mundos de PC / Vanilla (respalda el mundo actual)"
                else
                    "Detén el servidor primero para importar un mundo"
            ) {
                if (app.repository.isServerActive(cfg.id)) {
                    Toast.makeText(activity, "Detén el servidor antes de importar un mundo", Toast.LENGTH_SHORT).show()
                } else {
                    activity.launchWorldZipImport()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Espacio y limpieza de copias", "Ver tamaño y borrar copias o logs viejos") {
                activity.openSubPage(ServerDetailActivity.SubPage.STORAGE)
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_clock, "Copia automática cada", if (draft.backupIntervalMin > 0) "${draft.backupIntervalMin} min" else "Desactivada") {
                editTextDialog("Intervalo en minutos (0 = desactivada)", draft.backupIntervalMin.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(0, 10080)?.let {
                        draft = draft.copy(backupIntervalMin = it)
                        if (saveDraft()) activity.toastSaved("Copia automática guardada")
                        rebuild()
                    }
                }
            })
            list.addView(Ui.divider(activity))

            val backups = app.repository.listBackups(cfg.id)
            list.addView(TextView(activity).apply {
                text = "Copias guardadas (${backups.size})"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 6))
            })
            if (backups.isEmpty()) {
                list.addView(TextView(activity).apply {
                    text = "Todavía no hay copias de seguridad."
                    setTextColor(activity.getColor(R.color.text_tertiary))
                    textSize = 13.5f
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 8), Ui.dp(activity, 16), Ui.dp(activity, 16))
                })
            } else {
                for (b in backups) {
                    val mb = (app.repository.backupSizeBytes(b) / (1024 * 1024)).coerceAtLeast(1)
                    list.addView(Ui.navRow(activity, R.drawable.ic_database, b.name, "${fmt.format(Date(b.lastModified()))} · $mb MB", trailingText = "Restaurar", showChevron = false) {
                        if (app.repository.isServerActive(cfg.id)) {
                            Toast.makeText(activity, "Detén el servidor antes de restaurar", Toast.LENGTH_SHORT).show()
                        } else {
                            AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                                .setTitle("Restaurar copia")
                                .setMessage("¿Restaurar ${b.name}? " + if (cfg.kind == ServerKind.MODS) "El mundo de ahora queda en Almacenamiento → Mundos anteriores." else "Se guardará antes el estado actual.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Restaurar") { _, _ ->
                                    Ui.toast(activity, "Restaurando copia…")
                                    app.serverManager.restoreBackupOffline(cfg.id, b.name) { _, msg ->
                                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                                    }
                                }.show()
                        }
                    })
                    list.addView(Ui.divider(activity))
                }
            }
        }

        rebuild()
        return wrapScroll(list)
    }

    fun buildDatapacks(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        list.addView(Ui.navRow(activity, R.drawable.ic_puzzle, "Añadir datapacks (.zip)", "Puedes elegir varios a la vez") {
            activity.launchUserFilesPicker(mods = false)
        })
        list.addView(Ui.divider(activity))

        if (state.status == ServerStatus.ONLINE) {
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_terminal,
                "Recargar datapacks en vivo (/reload)",
                "Aplica cambios sin reiniciar el servidor"
            ) {
                app.serverManager.runCommand(cfg.id, "reload") { fb ->
                    Toast.makeText(activity, fb.joinToString(" · ").ifBlank { "Datapacks recargados" }, Toast.LENGTH_LONG).show()
                }
            })
            list.addView(Ui.divider(activity))
        }

        if (cfg.kind != ServerKind.MODS && (state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR)) {
            list.addView(Ui.navRow(activity, R.drawable.ic_warning, "Iniciar en modo seguro (--safeMode)", "Arranca solo con el datapack Vanilla si alguno da error") {
                app.serverManager.startServer(cfg.id, safeMode = true)
                activity.popToRootTab(0)
            })
            list.addView(Ui.divider(activity))
        }

        val packs = app.repository.listDatapackFiles(app.repository.serverDir(cfg.id))
        list.addView(filesTitle(if (packs.isEmpty()) "Aún no hay ningún datapack" else "Datapacks (${packs.size})"))
        for ((i, p) in packs.withIndex()) {
            if (i > 0) list.addView(Ui.divider(activity))
            list.addView(padded(UserFilesUi.row(activity, p, enabled = true, action = "Quitar", onAction = {
                Ui.confirm(activity, "Quitar ${p.title}", "Las estructuras ya generadas se quedan; lo nuevo dejará de aparecer tras reiniciar.", "Quitar") {
                    SafeFiles.deleteTree(p.file)
                    activity.refreshCurrentView()
                }
            })))
        }
        return wrapScroll(list)
    }

    fun buildMods(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val root = app.repository.serverDir(cfg.id)
        val active = app.repository.isServerActive(cfg.id)
        list.addView(Ui.navRow(activity, R.drawable.ic_puzzle, "Añadir mods", "Tus .jar de Fabric para ${UserFiles.MINECRAFT}, un .zip con varios o un paquete .mrpack") {
            activity.launchUserFilesPicker(mods = true)
        })
        list.addView(Ui.divider(activity))

        if (!app.repository.modsSeen(root)) {
            list.addView(filesTitle("Mirando tus mods…"))
            Thread {
                app.repository.listMods(root)
                activity.runOnUiThread { if (Ui.alive(activity)) activity.refreshIfOn(ServerDetailActivity.SubPage.MODS) }
            }.start()
            return wrapScroll(list)
        }
        val mods = app.repository.listMods(root)
        val on = mods.filter { !it.file.name.endsWith(ServerRepository.MOD_OFF) }
        list.addView(filesTitle(when {
            mods.isEmpty() -> "Aún no hay ningún mod"
            on.size == mods.size -> "Mods (${mods.size})"
            else -> "Mods (${on.size} encendidos de ${mods.size})"
        }))
        UserFilesUi.missingNotice(activity, on)?.let { list.addView(padded(it)) }
        if (active) list.addView(Ui.navRow(activity, R.drawable.ic_play, "Reiniciar ahora", "El servidor está encendido: los cambios se notan al reiniciarlo") {
            val restart = {
                app.serverManager.restartServer(cfg.id)
                activity.popToRootTab(0)
            }
            if (state.onlineCount == 0) restart() else {
                Ui.confirm(activity, "Reiniciar el servidor", "Hay ${state.onlineCount} dentro y se les cortará un momento.", "Reiniciar") { restart() }
            }
        })
        for ((i, m) in mods.withIndex()) {
            val enabled = m in on
            if (i > 0) list.addView(Ui.divider(activity))
            list.addView(padded(UserFilesUi.row(activity, m, enabled, action = "Quitar", onAction = {
                Ui.confirm(activity, "Quitar ${m.title}", "Si añadía bloques o criaturas, desaparecerán del mundo. Haz antes una copia si no estás seguro.", "Quitar") {
                    m.file.delete()
                    activity.refreshCurrentView()
                }
            }, onClick = {
                fun toggle() {
                    app.repository.setModEnabled(m, !enabled)
                    activity.refreshCurrentView()
                }
                // Para un mundo ya hecho, arrancar sin un mod es lo mismo que quitarlo.
                if (enabled && app.repository.hasWorld(cfg.id)) {
                    Ui.confirm(activity, "Apagar ${m.title}", "Si añadía bloques o criaturas, desaparecerán del mundo al arrancar sin él, y no vuelven al encenderlo otra vez. Haz antes una copia si no estás seguro.", "Apagar") { toggle() }
                } else {
                    toggle()
                }
            })))
        }
        if (mods.isNotEmpty()) list.addView(padded(TextView(activity).apply {
            text = "Toca un mod para apagarlo sin borrarlo."
            setTextColor(activity.getColor(R.color.text_tertiary))
            textSize = 12.5f
            setPadding(0, Ui.dp(activity, 12), 0, Ui.dp(activity, 16))
        }))
        return wrapScroll(list)
    }

    private fun filesTitle(text: String): View = TextView(activity).apply {
        this.text = text
        setTextColor(activity.getColor(R.color.text_secondary))
        textSize = 13f
        setPadding(Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 6))
    }

    private fun padded(v: View): View = v.apply {
        setPadding(paddingLeft + Ui.dp(activity, 16), paddingTop, paddingRight + Ui.dp(activity, 16), paddingBottom)
    }

    // -------------------------------------------------------------------------
    // RESOURCE PACK DEL SERVIDOR (#8)
    // -------------------------------------------------------------------------
    fun buildResourcePack(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): View {
        var draft = cfg
        var base = cfg
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            val hasPack = draft.resourcePackUrl.isNotBlank()
            val isLocalHosted = draft.resourcePackLocalFile.isNotBlank() && draft.resourcePackUrl.contains("/rp/")

            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val pad = Ui.dp(activity, 14)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val m = Ui.dp(activity, 16)
                    setMargins(m, m, m, Ui.dp(activity, 12))
                }
                addView(TextView(activity).apply {
                    text = when {
                        isLocalHosted -> "Pack servido localmente desde este teléfono"
                        hasPack -> "Pack de recursos remoto configurado"
                        else -> "Sin Resource Pack configurado"
                    }
                    setTextColor(activity.getColor(if (hasPack) R.color.status_online else R.color.text_secondary))
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    text = if (hasPack) {
                        draft.resourcePackUrl
                    } else {
                        "Pega una URL directa de descarga (.zip) o sube un archivo .zip local para que Minecraft lo descargue al entrar."
                    }
                    setTextColor(activity.getColor(R.color.text_primary))
                    textSize = 12.5f
                    typeface = if (hasPack) Typeface.MONOSPACE else Typeface.DEFAULT
                    setPadding(0, Ui.dp(activity, 4), 0, 0)
                })
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_link,
                "URL del Resource Pack (.zip)",
                draft.resourcePackUrl.ifBlank { "Toca para pegar enlace HTTPS (Modrinth, Dropbox, GitHub…)" },
                monoSubtitle = draft.resourcePackUrl.isNotBlank()
            ) {
                editTextDialog("URL directa al archivo .zip", draft.resourcePackUrl) { v ->
                    val clean = v.trim()
                    if (clean.isNotEmpty() && !clean.startsWith("https://", true) && !clean.startsWith("http://", true)) {
                        Ui.toast(activity, "El enlace debe empezar por https://", long = true)
                        return@editTextDialog
                    }
                    if (clean != draft.resourcePackUrl) {
                        // El SHA-1 es del pack anterior: con otro enlace el cliente rechazaría la descarga.
                        val local = if (clean.contains("/rp/")) draft.resourcePackLocalFile else ""
                        draft = draft.copy(
                            resourcePackUrl = clean,
                            resourcePackLocalFile = local,
                            resourcePackSha1 = if (local.isNotEmpty()) draft.resourcePackSha1 else ""
                        )
                    }
                    rebuild()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_puzzle,
                "Subir .zip local (servir desde este móvil)",
                if (draft.resourcePackLocalFile.isNotBlank()) "Archivo local: ${draft.resourcePackLocalFile}"
                else "Calcula SHA-1 automático y lo sirve por HTTP en tu Wi-Fi"
            ) {
                activity.launchResourcePackPicker()
            })
            list.addView(Ui.divider(activity))

            val expectedLocalUrl = if (draft.resourcePackLocalFile.isNotBlank()) {
                "http://${tel.localIp}:${app.webPanel.currentPort()}/rp/${cfg.id}/${draft.resourcePackLocalFile}"
            } else ""
            if (isLocalHosted && expectedLocalUrl.isNotEmpty() && draft.resourcePackUrl != expectedLocalUrl) {
                list.addView(Ui.navRow(
                    activity,
                    R.drawable.ic_wifi,
                    "Actualizar URL a la IP actual (${tel.localIp})",
                    "Útil tras migrar de móvil o si tu router cambió la IP",
                    trailingText = "Sync"
                ) {
                    draft = draft.copy(resourcePackUrl = expectedLocalUrl)
                    Toast.makeText(activity, "URL actualizada a ${tel.localIp}", Toast.LENGTH_SHORT).show()
                    rebuild()
                })
                list.addView(Ui.divider(activity))
            }

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_shield,
                "Hash SHA-1",
                draft.resourcePackSha1.ifBlank { "Opcional · toca para calcular desde URL o escribirlo" },
                trailingText = if (draft.resourcePackSha1.isNotBlank()) "OK" else "Calc.",
                monoSubtitle = draft.resourcePackSha1.isNotBlank()
            ) {
                val opts = if (draft.resourcePackUrl.startsWith("http")) {
                    arrayOf("Calcular SHA-1 automáticamente desde la URL", "Escribir SHA-1 manualmente", "Borrar SHA-1")
                } else {
                    arrayOf("Escribir SHA-1 manualmente", "Borrar SHA-1")
                }
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Hash SHA-1 del pack")
                    .setItems(opts) { _, i ->
                        if (draft.resourcePackUrl.startsWith("http") && i == 0) {
                            Toast.makeText(activity, "Descargando pack para calcular SHA-1…", Toast.LENGTH_SHORT).show()
                            val asked = draft
                            Thread {
                                val (ok, res) = app.repository.packSha1(asked)
                                activity.runOnUiThread {
                                    // Si el enlace ha cambiado mientras se descargaba, ese SHA-1 ya no le corresponde.
                                    if (!Ui.alive(activity) || draft.resourcePackUrl != asked.resourcePackUrl) return@runOnUiThread
                                    if (ok) {
                                        draft = draft.copy(resourcePackSha1 = res)
                                        Toast.makeText(activity, "SHA-1 calculado correctamente", Toast.LENGTH_SHORT).show()
                                        rebuild()
                                    } else {
                                        Toast.makeText(activity, "Error: $res", Toast.LENGTH_LONG).show()
                                    }
                                }
                            }.start()
                        } else if ((draft.resourcePackUrl.startsWith("http") && i == 1) || (!draft.resourcePackUrl.startsWith("http") && i == 0)) {
                            editTextDialog("SHA-1 (40 caracteres hex)", draft.resourcePackSha1) { v ->
                                draft = draft.copy(resourcePackSha1 = v.lowercase(Locale.ROOT).replace(Regex("[^0-9a-f]"), "").take(40))
                                rebuild()
                            }
                        } else {
                            draft = draft.copy(resourcePackSha1 = "")
                            rebuild()
                        }
                    }.show()
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.switchRow(
                activity,
                R.drawable.ic_lock,
                "Obligatorio al entrar",
                "Si el jugador lo rechaza, no podrá entrar",
                "Opcional (el jugador decide si descargarlo)",
                draft.resourcePackRequired
            ) { draft = draft.copy(resourcePackRequired = it) })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_terminal,
                "Mensaje al jugador",
                draft.resourcePackPrompt.ifBlank { "Opcional · ej. «Acepta el pack para ver las texturas del server»" }
            ) {
                editTextDialog("Mensaje de aviso al entrar", draft.resourcePackPrompt) { v ->
                    draft = draft.copy(resourcePackPrompt = v)
                    rebuild()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 4))
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_warning)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18)).apply {
                        marginEnd = Ui.dp(activity, 10)
                    }
                })
                addView(TextView(activity).apply {
                    text = "Un .zip servido desde el móvil funciona directo en tu Wi-Fi (${tel.localIp}:${app.webPanel.currentPort()}). Para amigos de fuera de casa, usa una URL pública HTTPS: no abras este puerto en el router, que es también el del panel web."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 12f
                })
            })

            list.addView(bottomSaveButton("Guardar (reinicia para aplicar)") {
                if (!saveDraft()) return@bottomSaveButton
                if (draft.resourcePackLocalFile.isBlank() || ensurePackServer()) activity.toastSaved("Pack de recursos guardado")
            })

            if (hasPack) {
                list.addView(bottomSaveButton("Quitar Resource Pack") {
                    draft = draft.copy(
                        resourcePackUrl = "",
                        resourcePackSha1 = "",
                        resourcePackRequired = false,
                        resourcePackPrompt = "",
                        resourcePackLocalFile = ""
                    )
                    saveDraft()
                    Toast.makeText(activity, "Resource Pack eliminado", Toast.LENGTH_SHORT).show()
                    rebuild()
                }.apply {
                    ((this as LinearLayout).getChildAt(0) as TextView).setTextColor(activity.getColor(R.color.status_danger))
                })
            }
        }

        rebuild()
        return wrapScroll(list)
    }

    fun buildKiosk(): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val isOwner = app.kioskManager.isDeviceOwner()
        val battOk = app.kioskManager.isBatteryOptimizationIgnored()
        val gestures = app.kioskManager.isGestureNavigationEnabled()

        list.addView(Ui.navRow(
            activity, R.drawable.ic_monitor,
            "Device Owner",
            if (isOwner) "Activo · Lock Task total habilitado" else "Inactivo · toca para copiar comando ADB",
            trailingText = if (isOwner) "OK" else "ADB",
            showChevron = !isOwner
        ) {
            if (!isOwner) Ui.confirmDeviceOwner(activity) { Ui.copyToClipboard(activity, "ADB", app.kioskManager.adbProvisionCommand()) }
        })
        list.addView(Ui.divider(activity))

        if (isOwner) {
            list.addView(Ui.navRow(activity, R.drawable.ic_close, "Quitar Device Owner", "Necesario para poder desinstalar JS-Craft") {
                Ui.confirm(activity, "Quitar Device Owner", "El modo kiosco pasará a ser la fijación de pantalla normal de Android. Para recuperarlo habrá que repetir el comando ADB.", "Quitar") {
                    Ui.toast(activity, if (app.kioskManager.removeDeviceOwner(activity)) "JS-Craft ya no es Device Owner" else "Android no ha permitido quitarlo", long = true)
                    activity.refreshCurrentView()
                }
            })
            list.addView(Ui.divider(activity))
        }

        list.addView(Ui.switchRow(activity, R.drawable.ic_lock, "Bloquear pantalla al iniciar server", "Entra en modo kiosco automáticamente", "Sin bloqueo automático", app.prefs.kioskAutoLock) {
            app.prefs.kioskAutoLock = it
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(activity, R.drawable.ic_cpu, "Suspender otras apps de usuario", "Libera CPU y RAM durante la sesión", "Desactivado", app.prefs.kioskSuspendApps) {
            app.prefs.kioskSuspendApps = it
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(activity, R.drawable.ic_warning, "Protección batería baja (< 10 %)", "Auto-guarda y avisa por el chat cada 10 min", "Desactivada", app.prefs.lowBatteryAutoSaveAlert) {
            app.prefs.lowBatteryAutoSaveAlert = it
        })
        list.addView(Ui.divider(activity))

        val critPct = app.prefs.criticalBatteryShutdownPct
        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_battery,
            "Apagado limpio batería crítica",
            if (critPct > 0) "Guarda y detiene el server al llegar al $critPct % sin enchufar" else "Desactivado",
            trailingText = if (critPct > 0) "$critPct %" else "Off"
        ) {
            val labels = arrayOf("Al 3 %", "Al 4 % (recomendado)", "Al 5 %", "Desactivado")
            val vals = intArrayOf(3, 4, 5, 0)
            AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Apagado de emergencia")
                .setItems(labels) { _, i ->
                    app.prefs.criticalBatteryShutdownPct = vals[i]
                    activity.refreshCurrentView()
                }.show()
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_thermometer,
            "Protección térmica automática",
            String.format(Locale.US, "Reduce visión a 4 chunks si pasa de %.0f °C", app.prefs.thermalThresholdC),
            "Desactivada",
            app.prefs.thermalProtectionEnabled
        ) {
            app.prefs.thermalProtectionEnabled = it
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_server_stack,
            "Reinicio automático ante crash",
            "Watchdog: relanza el server tras 5 s (máx. 3 en 10 min)",
            "Desactivado",
            app.prefs.watchdogAutoRestart
        ) {
            app.prefs.watchdogAutoRestart = it
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_wifi,
            "Reanudar al volver la luz o el Wi-Fi",
            "Solo si el servidor ya estaba encendido antes",
            "Desactivado",
            app.prefs.autoResumeOnPowerOrWifi
        ) {
            app.prefs.autoResumeOnPowerOrWifi = it
        })
        list.addView(Ui.divider(activity))

        // #9: Modo Noche / Ahorro silencioso por horario
        val nightStart = String.format(Locale.US, "%02d:00", app.prefs.nightModeStartHour)
        val nightEnd = String.format(Locale.US, "%02d:00", app.prefs.nightModeEndHour)
        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_moon,
            "Modo Noche / Ahorro silencioso",
            "De $nightStart a $nightEnd sin jugadores (vuelve a normal si entra alguien)",
            "Desactivado",
            app.prefs.nightModeEnabled
        ) {
            app.prefs.nightModeEnabled = it
            activity.refreshCurrentView()
        })
        list.addView(Ui.divider(activity))
        if (app.prefs.nightModeEnabled) {
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_clock,
                "Franja del modo noche",
                "Al entrar un jugador se restaura la distancia de visión al instante",
                trailingText = "$nightStart–$nightEnd"
            ) {
                val opts = arrayOf("00:00 – 08:00", "01:00 – 09:00", "02:00 – 10:00 (recomendado)", "03:00 – 11:00", "23:00 – 07:00")
                val starts = intArrayOf(0, 1, 2, 3, 23)
                val ends = intArrayOf(8, 9, 10, 11, 7)
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Horario de ahorro nocturno")
                    .setItems(opts) { _, i ->
                        app.prefs.nightModeStartHour = starts[i]
                        app.prefs.nightModeEndHour = ends[i]
                        activity.refreshCurrentView()
                    }.show()
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.switchRow(
                activity,
                R.drawable.ic_monitor,
                "Atenuar pantalla en modo noche",
                "Activa pantalla oscura si no hay nadie; se quita si entra alguien",
                "Solo bajar distancia de visión",
                app.prefs.nightModeDimScreen
            ) {
                app.prefs.nightModeDimScreen = it
            })
            list.addView(Ui.divider(activity))
        }

        list.addView(Ui.navRow(
            activity, R.drawable.ic_battery,
            "Ahorro de batería",
            if (battOk) "Excluido correctamente" else "Toca para poner en Sin restricciones",
            trailingText = if (battOk) "OK" else "Ajustar"
        ) {
            try {
                activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${activity.packageName}")
                })
            } catch (_: Exception) {
            }
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.navRow(
            activity, R.drawable.ic_sliders,
            "Navegación del sistema",
            if (gestures) "Gestos activos · cambia a 3 botones en Ajustes" else "3 botones activos (correcto para modo kiosco)",
            trailingText = if (gestures) "Aviso" else "OK",
            showChevron = false
        ) {})
        list.addView(Ui.divider(activity))

        return wrapScroll(list)
    }

    private companion object {
        const val IP_RETRY_MS = 20_000L
    }
}
