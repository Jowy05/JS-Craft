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
import dev.jowy05.jscraft.core.ExternalBackups
import dev.jowy05.jscraft.core.SafeFiles
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.ServerConfig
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
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Puerto Java", "TCP ${draft.javaPort}", monoSubtitle = true) {
                editTextDialog("Puerto Java (TCP)", draft.javaPort.toString(), numeric = true) { v ->
                    checkPort(cfg.id, v, except = draft.bedrockPort.takeIf { draft.bedrockEnabled })?.let { draft = draft.copy(javaPort = it); rebuild() }
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.switchRow(activity, R.drawable.ic_link, "Túnel", "Activado", "Desactivado", draft.tunnelEnabled) { on ->
                if (on && !draft.onlineMode && !draft.tunnelConfirmOffline) {
                    activity.showOfflineTunnelSheet(
                        initialWhitelist = draft.whitelist,
                        onConfirm = { enableWl ->
                            draft = draft.copy(tunnelEnabled = true, tunnelConfirmOffline = true, whitelist = enableWl)
                            if (saveDraft()) applyTunnel(draft)
                            rebuild()
                        },
                        onCancel = { rebuild() }
                    )
                } else {
                    draft = draft.copy(tunnelEnabled = on)
                    rebuild()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_globe, "Subdominio", draft.tunnelName.ifEmpty { "Automático" }, monoSubtitle = draft.tunnelName.isNotEmpty()) {
                editTextDialog("Subdominio del túnel (a-z, 0-9, -)", draft.tunnelName) { v ->
                    val clean = v.trim().lowercase(Locale.ROOT)
                    if (clean.isEmpty() || ServerRepository.isValidTunnelName(clean)) {
                        draft = draft.copy(tunnelName = clean)
                        rebuild()
                    } else {
                        Ui.toast(activity, "De 3 a 32 caracteres: letras a-z, números y guiones (no al principio ni al final)", long = true)
                    }
                }
            })
            list.addView(Ui.divider(activity))

            val tunnelHost = state.tunnelAddress.ifEmpty {
                if (draft.tunnelName.isNotEmpty()) "${draft.tunnelName}.tunnel.soulshale.org"
                else "Sin conectar aún"
            }
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 14))
                setBackgroundResource(R.drawable.bg_row_ripple)
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_link)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 20), Ui.dp(activity, 20)).apply {
                        marginEnd = Ui.dp(activity, 14)
                    }
                })
                addView(TextView(activity).apply {
                    text = tunnelHost
                    setTextColor(activity.getColor(R.color.text_primary))
                    textSize = 13.5f
                    typeface = Typeface.MONOSPACE
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_copy)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18))
                })
                setOnClickListener {
                    if (tunnelHost.contains(".")) Ui.copyToClipboard(activity, "Dirección túnel", tunnelHost)
                }
            })
            list.addView(Ui.divider(activity))

            if (state.tunnelCaptchaUrl != null) {
                list.addView(Ui.navRow(activity, R.drawable.ic_shield, "Verificar túnel (QR)", "Se requiere verificación Turnstile") {
                    activity.openSubPage(ServerDetailActivity.SubPage.TUNNEL_QR)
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

            list.addView(Ui.switchRow(activity, R.drawable.ic_globe, "Xbox Live", "Activado", "Sin verificar (solo LAN)", draft.bedrockOnlineMode) {
                draft = draft.copy(bedrockOnlineMode = it); rebuild()
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_sliders, "Prefijo", draft.bedrockPrefix.ifEmpty { "(ninguno)" }) {
                editTextDialog("Prefijo de nombres Bedrock", draft.bedrockPrefix) { v ->
                    if (ServerRepository.isValidBedrockPrefix(v)) {
                        draft = draft.copy(bedrockPrefix = v); rebuild()
                    } else {
                        Ui.toast(activity, "De 1 a 8 caracteres y al menos un símbolo (ej. «.» o «*»): evita que un jugador Bedrock se llame igual que uno de Java", long = true)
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
                    text = "El túnel solo admite Java. Bedrock externo requiere abrir el puerto UDP."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 12.5f
                })
            })

            list.addView(bottomSaveButton("Guardar") {
                if (saveDraft()) {
                    applyTunnel(draft)
                    activity.toastSaved("Conexión guardada")
                }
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

    private fun applyTunnel(cfg: ServerConfig) {
        if (app.serverManager.getState(cfg.id).status != ServerStatus.ONLINE) return
        val sm = app.serverManager
        if (!cfg.tunnelEnabled) {
            sm.runCommand(cfg.id, "soulshale tunnel off") {}
            return
        }
        val open = {
            if (cfg.tunnelName.isNotEmpty()) sm.runCommand(cfg.id, "soulshale tunnel name ${cfg.tunnelName}") {}
            sm.runCommand(cfg.id, if (cfg.onlineMode) "soulshale tunnel on" else "soulshale tunnel on confirm") {}
        }
        if (!cfg.whitelist) {
            open()
            return
        }
        // Primero cerrar la puerta y después abrir el servidor a internet.
        sm.runCommand(cfg.id, "whitelist on") { fb ->
            val (ok, msg) = ServerManager.translateCommandFeedback("whitelist on", fb)
            if (ok) open() else Ui.toast(activity, "No se abre el túnel: la lista blanca no se pudo activar ($msg)", long = true)
        }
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
                    text = if (state.status == ServerStatus.ONLINE) String.format(Locale.US, "%.1f TPS", state.tps) else "— TPS"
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

        val online = state.status == ServerStatus.ONLINE
        metricRow(R.drawable.ic_clock, "MSPT medio", if (online) String.format(Locale.US, "%.1f ms", state.msptMean) else "—")
        metricRow(R.drawable.ic_sliders, "P95", if (online) String.format(Locale.US, "%.1f ms", state.msptP95) else "—")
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
            "Relay",
            if (state.tunnelRelayMs >= 0) "${state.tunnelRelayMs} ms" else if (state.tunnelAddress.isNotEmpty()) "Conectado" else "Inactivo"
        )

        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_cpu,
            "Detector de lag",
            "Analiza qué chunks o entidades consumen más MSPT"
        ) {
            activity.openSubPage(ServerDetailActivity.SubPage.LAG_DETECTOR)
        })
        list.addView(Ui.divider(activity))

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

        list.addView(Ui.navRow(activity, R.drawable.ic_sliders, "Recursos", "${cfg.profile.label} · Visión ${cfg.viewDistance} · ${cfg.computeThreads} hilos") {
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
            for (p in ServerProfile.entries) {
                list.addView(radioRow(p, draft.profile == p) { draft = draft.copy(profile = p); rebuild() })
            }
            list.addView(Ui.divider(activity))
            list.addView(sliderRow(R.drawable.ic_globe, "Visión", 4, 16, draft.viewDistance, "chunks") {
                draft = draft.copy(viewDistance = it)
            })
            list.addView(Ui.divider(activity))
            list.addView(sliderRow(R.drawable.ic_world, "Simulación", 3, 12, draft.simulationDistance, "chunks") {
                draft = draft.copy(simulationDistance = it)
            })
            list.addView(Ui.divider(activity))
            list.addView(sliderRow(R.drawable.ic_cpu, "Hilos de cálculo", 1, 6, draft.computeThreads, "") {
                draft = draft.copy(computeThreads = it)
            })
            list.addView(Ui.divider(activity))
            val tuning = DeviceTuning.forThisDevice(app.serverManager.readDeviceTelemetry().totalRamMb)
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_cpu,
                "Ajustar a este móvil",
                "Visión ${tuning.viewDistance} · simulación ${tuning.simulationDistance} · ${tuning.computeThreads} hilos. Más hilos no va más rápido y calienta más."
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
                text = "Al 85 % se reduce la distancia de visión automáticamente."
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

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_clock,
                "Dormir sin jugadores",
                "Suelta casi toda la RAM y despierta al entrar alguien. Con el túnel o Bedrock activos no se duerme.",
                trailingText = if (draft.sleepWhenEmptyMin > 0) "${draft.sleepWhenEmptyMin} min" else "Nunca",
                showChevron = false
            ) {
                editTextDialog("Minutos vacío antes de dormirse (0 = nunca)", draft.sleepWhenEmptyMin.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(0, 1440)?.let { draft = draft.copy(sleepWhenEmptyMin = it); rebuild() }
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.switchRow(activity, R.drawable.ic_database, "Liberar caché en reposo", "Activado (60 s)", "Desactivado", draft.releaseWhenEmpty) {
                draft = draft.copy(releaseWhenEmpty = it)
            })
            list.addView(Ui.divider(activity))

            list.addView(TextView(activity).apply {
                text = "Formato del mundo"
                setTextColor(activity.getColor(R.color.text_primary))
                textSize = 15f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 4))
            })
            if (app.repository.hasWorld(cfg.id)) {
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
                        .setMessage("Se borrarán el mundo, copias de seguridad y configuración. Esta acción no se puede deshacer.")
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
        fun saveDraft(): Boolean {
            draft = activity.updateServerConfig(draft, base) ?: return false
            base = draft
            return true
        }
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            list.addView(Ui.switchRow(activity, R.drawable.ic_lock, "Modo Online (Premium)", "Autenticación Mojang", "Sin verificación (LAN/no-premium)", draft.onlineMode) { on ->
                if (!on && draft.tunnelEnabled && !draft.tunnelConfirmOffline) {
                    // Sin verificar y abierto a internet: la misma advertencia que al activar el túnel.
                    activity.showOfflineTunnelSheet(
                        initialWhitelist = true,
                        onConfirm = { wl ->
                            draft = draft.copy(onlineMode = false, tunnelConfirmOffline = true, whitelist = wl || draft.whitelist)
                            rebuild()
                        },
                        onCancel = { rebuild() }
                    )
                } else {
                    draft = draft.copy(onlineMode = on)
                }
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.switchRow(activity, R.drawable.ic_shield, "Lista blanca (Whitelist)", "Solo jugadores permitidos", "Abierto", draft.whitelist) {
                draft = draft.copy(whitelist = it)
                if (app.serverManager.getState(cfg.id).status == ServerStatus.ONLINE) {
                    val cmd = if (it) "whitelist on" else "whitelist off"
                    app.serverManager.runCommand(draft.id, cmd) { fb ->
                        val (ok, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                        if (!ok) Ui.toast(activity, msg, long = true)
                    }
                }
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.switchRow(activity, R.drawable.ic_ban, "Forzar lista blanca", "Expulsa no autorizados al recargar", "Desactivado", draft.enforceWhitelist) {
                draft = draft.copy(enforceWhitelist = it)
            })
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_users, "Máximo de jugadores", "${draft.maxPlayers} jugadores") {
                editTextDialog("Máximo de jugadores", draft.maxPlayers.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(1, 100)?.let { draft = draft.copy(maxPlayers = it); rebuild() }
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
            list.addView(AutoBackupRow.build(activity, cfg.id, folder != null, { activity.launchBackupFolderPicker() }) { rebuild() })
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
                                .setMessage("¿Restaurar ${b.name}? Se guardará antes el estado actual.")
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
        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_globe,
            "Catálogo Top 10 Modrinth (26.4.1)",
            "Descarga e instala datapacks populares sin mods en cliente"
        ) {
            showModrinthCatalogDialog(cfg, state)
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.navRow(activity, R.drawable.ic_puzzle, "Importar datapack (.zip)", "Se copiará en world/datapacks/") {
            activity.launchDatapackPicker()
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

        if (state.status == ServerStatus.STOPPED || state.status == ServerStatus.ERROR) {
            list.addView(Ui.navRow(activity, R.drawable.ic_warning, "Iniciar en modo seguro (--safeMode)", "Arranca solo con el datapack Vanilla si alguno da error") {
                app.serverManager.startServer(cfg.id, safeMode = true)
                activity.popToRootTab(0)
            })
            list.addView(Ui.divider(activity))
        }

        val packs = app.repository.listDatapacks(cfg.id)
        list.addView(TextView(activity).apply {
            text = "Datapacks instalados (${packs.size})"
            setTextColor(activity.getColor(R.color.text_secondary))
            textSize = 13f
            setPadding(Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 6))
        })
        if (packs.isEmpty()) {
            list.addView(TextView(activity).apply {
                text = "Ningún datapack adicional instalado."
                setTextColor(activity.getColor(R.color.text_tertiary))
                textSize = 13.5f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 8), Ui.dp(activity, 16), Ui.dp(activity, 16))
            })
        } else {
            for (p in packs) {
                list.addView(Ui.navRow(activity, R.drawable.ic_puzzle, p.name, "${p.length() / 1024} KB", trailingText = "Quitar", showChevron = false) {
                    Ui.confirm(activity, "Quitar ${p.name}", "Las estructuras ya generadas se quedan; lo nuevo dejará de aparecer tras reiniciar.", "Quitar") {
                        SafeFiles.deleteTree(p)
                        Toast.makeText(activity, "Eliminado ${p.name}", Toast.LENGTH_SHORT).show()
                        activity.refreshCurrentView()
                    }
                })
                list.addView(Ui.divider(activity))
            }
        }
        return wrapScroll(list)
    }

    private fun showModrinthCatalogDialog(cfg: ServerConfig, state: ServerRuntimeState) {
        val packs = dev.jowy05.jscraft.core.ModrinthCatalog.TOP_10_PACKS
        val installed = app.repository.listDatapacks(cfg.id).map { it.name.lowercase(Locale.ROOT) }.toSet()
        val labels = packs.map { p ->
            val tag = if (installed.contains(p.fileName.lowercase(Locale.ROOT))) " [Instalado]" else ""
            "#${p.rank} ${p.title}$tag (${p.downloadsLabel} · ${p.sizeLabel})"
        }.toTypedArray()
        val checked = BooleanArray(packs.size) { false }

        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Top 10 Modrinth (Datapacks 26.4.1)")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Instalar") { _, _ ->
                val chosen = packs.filterIndexed { i, _ -> checked[i] }
                if (chosen.isEmpty()) return@setPositiveButton
                val tvStatus = TextView(activity).apply {
                    text = "Descargando ${chosen.size} pack(s)…"
                    setTextColor(activity.getColor(R.color.text_primary))
                    setPadding(Ui.dp(activity, 14), 0, 0, 0)
                }
                val box = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val p = Ui.dp(activity, 20); setPadding(p, p, p, p)
                    addView(ProgressBar(activity))
                    addView(tvStatus)
                }
                val dlg = AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Descargando desde Modrinth")
                    .setView(box)
                    .setCancelable(false)
                    .show()

                val dpDir = File(app.repository.serverDir(cfg.id), "world/datapacks").apply { mkdirs() }
                Thread {
                    var okCount = 0
                    for ((idx, pack) in chosen.withIndex()) {
                        activity.runOnUiThread {
                            tvStatus.text = "${idx + 1}/${chosen.size}: ${pack.title} (${pack.sizeLabel})…"
                        }
                        val (ok, _) = dev.jowy05.jscraft.core.ModrinthCatalog.downloadPack(pack, dpDir)
                        if (ok) okCount++
                    }
                    activity.runOnUiThread {
                        if (!Ui.alive(activity)) return@runOnUiThread
                        dlg.dismiss()
                        if (okCount > 0 && app.serverManager.getState(cfg.id).status == ServerStatus.ONLINE) {
                            app.serverManager.runCommand(cfg.id, "reload") {}
                            Toast.makeText(activity, "$okCount/${chosen.size} instalados y /reload enviado", Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(activity, "$okCount/${chosen.size} instalados en world/datapacks/", Toast.LENGTH_LONG).show()
                        }
                        activity.refreshCurrentView()
                    }
                }.start()
            }.show()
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
                    text = "Un .zip servido desde el móvil funciona directo en tu Wi-Fi (${tel.localIp}:${app.webPanel.currentPort()}). Si entran amigos por el túnel externo, usa una URL pública HTTPS."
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
            if (!isOwner) Ui.copyToClipboard(activity, "ADB", app.kioskManager.adbProvisionCommand())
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
}
