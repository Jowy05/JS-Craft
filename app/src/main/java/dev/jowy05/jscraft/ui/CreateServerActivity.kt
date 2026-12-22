package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.ModrinthCatalog
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerProfile
import dev.jowy05.jscraft.model.WorldFormat
import java.io.File

class CreateServerActivity : BaseActivity() {
    private val app get() = JsCraftApp.instance

    private var serverEdition = "vanilla" // "vanilla" or "modpack"
    private val selectedPackSlugs = LinkedHashSet<String>().apply {
        ModrinthCatalog.TOP_10_PACKS.filter { it.defaultSelected }.forEach { add(it.slug) }
    }

    private var gamemode = "survival"
    private var difficulty = "normal"
    private var hardcore = false
    private var onlineMode = true
    private var whitelist = false
    private var tunnelEnabled = true // Red externa activada por defecto
    private var bedrockEnabled = false
    private var profile = ServerProfile.BALANCED
    private var eulaChecked = false
    private var creating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        eulaChecked = app.prefs.eulaAccepted

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg_root))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@CreateServerActivity, 8), Ui.dp(this@CreateServerActivity, 10), Ui.dp(this@CreateServerActivity, 16), Ui.dp(this@CreateServerActivity, 10))
            addView(ImageButton(this@CreateServerActivity).apply {
                setImageResource(R.drawable.ic_back)
                setBackgroundResource(R.drawable.bg_row_ripple)
                setPadding(Ui.dp(this@CreateServerActivity, 10), Ui.dp(this@CreateServerActivity, 10), Ui.dp(this@CreateServerActivity, 10), Ui.dp(this@CreateServerActivity, 10))
                setOnClickListener { finish() }
            })
            addView(TextView(this@CreateServerActivity).apply {
                text = "Crear servidor"
                setTextColor(getColor(R.color.text_primary))
                textSize = 20f
                typeface = Typeface.SERIF
                setPadding(Ui.dp(this@CreateServerActivity, 8), 0, 0, 0)
            })
        }
        root.addView(topBar)
        root.addView(Ui.divider(this))

        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@CreateServerActivity, 18), Ui.dp(this@CreateServerActivity, 14), Ui.dp(this@CreateServerActivity, 18), Ui.dp(this@CreateServerActivity, 24))
        }

        val etName = addInput(form, "Nombre del servidor", "Ej. Survival", "Mi mundo")
        val etMotd = addInput(form, "Descripción (MOTD)", "Mensaje en la lista de Minecraft", "Servidor JS-Craft")

        // Edition selector: Vanilla vs Modpack (Top 10 Modrinth Datapacks)
        form.addView(sectionLabel("Tipo de servidor"))
        val modpackContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setBackgroundResource(R.drawable.bg_btn_secondary)
            val pad = Ui.dp(this@CreateServerActivity, 12)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@CreateServerActivity, 10)
            }
        }
        fun refreshModpackPanel() {
            modpackContainer.removeAllViews()
            modpackContainer.addView(TextView(this).apply {
                text = "Top 10 Modpacks (Datapacks Modrinth · 26.4.1)"
                setTextColor(getColor(R.color.text_primary))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
            })
            modpackContainer.addView(TextView(this).apply {
                text = "Compatible con Soulshale Vanilla: tus amigos entran sin instalar mods. Seleccionados: ${selectedPackSlugs.size}/10."
                setTextColor(getColor(R.color.text_secondary))
                textSize = 12f
                setPadding(0, Ui.dp(this@CreateServerActivity, 3), 0, Ui.dp(this@CreateServerActivity, 10))
            })

            // Quick preset buttons
            val presetRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Ui.dp(this@CreateServerActivity, 10)
                }
            }
            fun smallBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
                text = label
                setTextColor(getColor(R.color.text_primary))
                textSize = 12f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_input)
                val pv = Ui.dp(this@CreateServerActivity, 7)
                setPadding(Ui.dp(this@CreateServerActivity, 8), pv, Ui.dp(this@CreateServerActivity, 8), pv)
                setOnClickListener { onClick() }
            }
            presetRow.addView(smallBtn("Aventura (5)") {
                selectedPackSlugs.clear()
                ModrinthCatalog.TOP_10_PACKS.filter { it.defaultSelected }.forEach { selectedPackSlugs.add(it.slug) }
                refreshModpackPanel()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
            presetRow.addView(smallBtn("Los 10") {
                selectedPackSlugs.clear()
                ModrinthCatalog.TOP_10_PACKS.forEach { selectedPackSlugs.add(it.slug) }
                refreshModpackPanel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = Ui.dp(this@CreateServerActivity, 6)
                }
            })
            presetRow.addView(smallBtn("Ninguno") {
                selectedPackSlugs.clear()
                refreshModpackPanel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = Ui.dp(this@CreateServerActivity, 6)
                }
            })
            modpackContainer.addView(presetRow)

            // Render Top 10 checkboxes
            for ((idx, pack) in ModrinthCatalog.TOP_10_PACKS.withIndex()) {
                if (idx > 0) modpackContainer.addView(Ui.divider(this))
                val checked = selectedPackSlugs.contains(pack.slug)
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, Ui.dp(this@CreateServerActivity, 8), 0, Ui.dp(this@CreateServerActivity, 8))
                    val cb = CheckBox(this@CreateServerActivity).apply {
                        isChecked = checked
                        isClickable = false
                        isFocusable = false
                    }
                    addView(cb)
                    addView(LinearLayout(this@CreateServerActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = Ui.dp(this@CreateServerActivity, 6)
                        }
                        addView(TextView(this@CreateServerActivity).apply {
                            text = "#${pack.rank} ${pack.title}"
                            setTextColor(getColor(R.color.text_primary))
                            textSize = 13.5f
                            setTypeface(null, if (checked) Typeface.BOLD else Typeface.NORMAL)
                        })
                        addView(TextView(this@CreateServerActivity).apply {
                            text = "${pack.downloadsLabel} descargas · ${pack.sizeLabel}"
                            setTextColor(getColor(R.color.accent))
                            textSize = 11.5f
                            typeface = Typeface.MONOSPACE
                        })
                        addView(TextView(this@CreateServerActivity).apply {
                            text = pack.description
                            setTextColor(getColor(R.color.text_secondary))
                            textSize = 11.5f
                        })
                    })
                    setOnClickListener {
                        if (selectedPackSlugs.contains(pack.slug)) selectedPackSlugs.remove(pack.slug)
                        else selectedPackSlugs.add(pack.slug)
                        refreshModpackPanel()
                    }
                }
                modpackContainer.addView(row)
            }
        }
        refreshModpackPanel()

        form.addView(chipSelector(
            options = listOf("vanilla" to "Vanilla", "modpack" to "Modpack (Top 10)"),
            initial = serverEdition
        ) { ed ->
            serverEdition = ed
            modpackContainer.visibility = if (ed == "modpack") View.VISIBLE else View.GONE
            if (ed == "modpack") Ui.fadeSwap(modpackContainer, this)
        })
        form.addView(modpackContainer)

        // Seed input + curated seeds picker
        val etSeed = addInput(form, "Semilla (opcional)", "Vacío = aleatoria", "")
        form.addView(TextView(this).apply {
            text = "Elegir semilla recomendada (26.4.1)"
            setTextColor(getColor(R.color.accent))
            textSize = 13f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_secondary)
            val pv = Ui.dp(this@CreateServerActivity, 9)
            setPadding(Ui.dp(this@CreateServerActivity, 12), pv, Ui.dp(this@CreateServerActivity, 12), pv)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@CreateServerActivity, 8)
            }
            setOnClickListener { showCuratedSeedsDialog(etSeed) }
        })

        val etMaxPlayers = addInput(form, "Máximo de jugadores", "8", "8", InputType.TYPE_CLASS_NUMBER)
        val etPort = addInput(form, "Puerto Java (TCP)", "25565", app.repository.nextFreePort().toString(), InputType.TYPE_CLASS_NUMBER)

        form.addView(sectionLabel("Modo de juego"))
        form.addView(chipSelector(
            options = listOf("survival" to "Supervivencia", "creative" to "Creativo", "adventure" to "Aventura"),
            initial = gamemode
        ) { gamemode = it })

        form.addView(sectionLabel("Dificultad"))
        form.addView(chipSelector(
            options = listOf("peaceful" to "Pacífico", "easy" to "Fácil", "normal" to "Normal", "hard" to "Difícil"),
            initial = difficulty
        ) { difficulty = it })

        form.addView(sectionLabel("Perfil de rendimiento"))
        form.addView(chipSelector(
            options = listOf(
                ServerProfile.BALANCED.key to "Equilibrado",
                ServerProfile.VANILLA.key to "Vanilla",
                ServerProfile.PERFORMANCE.key to "Ahorro"
            ),
            initial = profile.key
        ) { k -> profile = ServerProfile.entries.first { it.key == k } })

        form.addView(Ui.divider(this).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(this@CreateServerActivity, 14)
        })

        form.addView(Ui.switchRow(this, R.drawable.ic_shield, "Modo Hardcore", "Activado (1 vida)", "Desactivado", hardcore) { hardcore = it })
        form.addView(Ui.divider(this))
        form.addView(Ui.switchRow(this, R.drawable.ic_lock, "Modo Online (Premium)", "Cuentas oficiales Mojang", "Sin verificación (LAN/no-premium)", onlineMode) { onlineMode = it })
        form.addView(Ui.divider(this))
        form.addView(Ui.switchRow(this, R.drawable.ic_users, "Lista blanca (Whitelist)", "Solo jugadores autorizados", "Abierto a cualquiera", whitelist) { whitelist = it })
        form.addView(Ui.divider(this))
        form.addView(Ui.switchRow(
            this,
            R.drawable.ic_link,
            "Red externa (Túnel sin abrir puertos)",
            "Activado por defecto · *.tunnel.soulshale.org",
            "Solo red Wi-Fi local",
            tunnelEnabled
        ) { tunnelEnabled = it })
        form.addView(Ui.divider(this))
        form.addView(Ui.switchRow(this, R.drawable.ic_gamepad, "Permitir Bedrock", "Cross-play (puerto UDP ${app.repository.nextFreeBedrockPort()})", "Solo Minecraft Java", bedrockEnabled) { bedrockEnabled = it })
        form.addView(Ui.divider(this))

        // EULA acceptance block
        val eulaBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(this@CreateServerActivity, 16), 0, Ui.dp(this@CreateServerActivity, 8))
            val cb = CheckBox(this@CreateServerActivity).apply {
                isChecked = eulaChecked
                setOnCheckedChangeListener { _, checked -> eulaChecked = checked }
            }
            addView(cb)
            addView(TextView(this@CreateServerActivity).apply {
                text = "Acepto el EULA oficial de Minecraft (aka.ms/MinecraftEULA) y que Soulshale descargue los datos Vanilla en el primer arranque."
                setTextColor(getColor(R.color.text_secondary))
                textSize = 12.5f
                setPadding(Ui.dp(this@CreateServerActivity, 6), 0, 0, 0)
            })
        }
        form.addView(eulaBox)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(form)
        }
        root.addView(scroll)

        // Create button
        val btnCreate = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@CreateServerActivity, 52)).apply {
                val m = Ui.dp(this@CreateServerActivity, 18)
                setMargins(m, Ui.dp(this@CreateServerActivity, 8), m, Ui.dp(this@CreateServerActivity, 18))
            }
            setBackgroundResource(R.drawable.bg_btn_primary)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            addView(TextView(this@CreateServerActivity).apply {
                text = "Crear e iniciar servidor"
                setTextColor(getColor(R.color.text_on_accent))
                textSize = 16.5f
                setTypeface(null, Typeface.BOLD)
            })
            setOnClickListener {
                if (creating) return@setOnClickListener
                if (!eulaChecked) {
                    Toast.makeText(this@CreateServerActivity, "Debes aceptar el EULA de Minecraft", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val port = etPort.text.toString().trim().ifEmpty { app.repository.nextFreePort().toString() }.toIntOrNull()
                if (port == null || port !in 1024..65535) {
                    Ui.toast(this@CreateServerActivity, "El puerto debe estar entre 1024 y 65535", long = true)
                    return@setOnClickListener
                }
                if (port in app.repository.usedPorts() || (app.webPanel.isRunning() && port == app.webPanel.currentPort())) {
                    Ui.toast(this@CreateServerActivity, "El puerto $port ya lo usa otro servidor. Libre: ${app.repository.nextFreePort()}", long = true)
                    return@setOnClickListener
                }
                val create = {
                    val name = etName.text.toString().trim().ifEmpty { "Mi mundo" }
                    createServer(
                        name = name,
                        motd = etMotd.text.toString().trim().ifEmpty { "Servidor $name" },
                        seed = etSeed.text.toString().trim(),
                        maxPlayers = etMaxPlayers.text.toString().toIntOrNull()?.coerceIn(1, ServerConfig.MAX_PLAYERS_LIMIT) ?: 8,
                        port = port
                    )
                }
                if (tunnelEnabled && !onlineMode) {
                    AlertDialog.Builder(this@CreateServerActivity, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Abierto a internet sin verificar")
                        .setMessage("Con el túnel activado y sin Modo Online, cualquiera podría entrar con el nombre de otro jugador, incluso de un operador. Lo recomendable es usar la lista blanca o dejarlo solo en tu Wi-Fi.")
                        .setNegativeButton("Volver", null)
                        .setNeutralButton("Entiendo el riesgo") { _, _ -> create() }
                        .setPositiveButton("Con lista blanca") { _, _ -> whitelist = true; create() }
                        .show()
                } else {
                    create()
                }
            }
        }
        root.addView(btnCreate)
        setContentView(root)
    }

    private fun createServer(name: String, motd: String, seed: String, maxPlayers: Int, port: Int) {
        if (creating) return
        creating = true
        val id = app.repository.slugify(name)
        app.prefs.eulaAccepted = true
        val tuning = DeviceTuning.forThisDevice(app.serverManager.readDeviceTelemetry().totalRamMb)
        val cfg = ServerConfig(
            id = id,
            name = name,
            motd = motd,
            gamemode = gamemode,
            difficulty = difficulty,
            hardcore = hardcore,
            seed = seed,
            maxPlayers = maxPlayers,
            onlineMode = onlineMode,
            whitelist = whitelist,
            javaPort = port,
            tunnelEnabled = tunnelEnabled,
            tunnelConfirmOffline = tunnelEnabled && !onlineMode,
            bedrockEnabled = bedrockEnabled,
            bedrockPort = app.repository.nextFreeBedrockPort(),
            profile = profile,
            viewDistance = tuning.viewDistance,
            simulationDistance = tuning.simulationDistance,
            computeThreads = tuning.computeThreads,
            backupIntervalMin = 360,
            autoMemory = true,
            worldFormat = WorldFormat.SOULSHALE
        )
        try {
            app.repository.saveServer(cfg)
        } catch (e: Exception) {
            creating = false
            Ui.toast(this, "No se pudo crear el servidor: ${e.message}", long = true)
            return
        }

        val packs = if (serverEdition == "modpack") {
            ModrinthCatalog.TOP_10_PACKS.filter { selectedPackSlugs.contains(it.slug) }
        } else {
            emptyList()
        }
        if (packs.isEmpty()) launchCreatedServer(id) else downloadPacksAndStart(id, packs)
    }

    private fun showCuratedSeedsDialog(targetInput: EditText) {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@CreateServerActivity, 12), Ui.dp(this@CreateServerActivity, 6), Ui.dp(this@CreateServerActivity, 12), Ui.dp(this@CreateServerActivity, 6))
        }
        var dlg: AlertDialog? = null
        for ((idx, item) in ModrinthCatalog.CURATED_SEEDS.withIndex()) {
            if (idx > 0) list.addView(Ui.divider(this))
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_row_ripple)
                val pad = Ui.dp(this@CreateServerActivity, 12)
                setPadding(pad, pad, pad, pad)
                addView(TextView(this@CreateServerActivity).apply {
                    text = item.name
                    setTextColor(getColor(R.color.text_primary))
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                })
                addView(TextView(this@CreateServerActivity).apply {
                    text = item.seed
                    setTextColor(getColor(R.color.accent))
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                    setPadding(0, Ui.dp(this@CreateServerActivity, 2), 0, Ui.dp(this@CreateServerActivity, 3))
                })
                addView(TextView(this@CreateServerActivity).apply {
                    text = item.description
                    setTextColor(getColor(R.color.text_secondary))
                    textSize = 12f
                })
                setOnClickListener {
                    targetInput.setText(item.seed)
                    Toast.makeText(this@CreateServerActivity, "Semilla aplicada: ${item.name}", Toast.LENGTH_SHORT).show()
                    dlg?.dismiss()
                }
            })
        }
        val scroll = ScrollView(this).apply { addView(list) }
        dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Semillas recomendadas (26.4.1)")
            .setView(scroll)
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun downloadPacksAndStart(serverId: String, packs: List<dev.jowy05.jscraft.model.CuratedPack>) {
        val tvStatus = TextView(this).apply {
            text = "Preparando descarga de ${packs.size} packs desde Modrinth…"
            setTextColor(getColor(R.color.text_primary))
            textSize = 13.5f
            setPadding(Ui.dp(this@CreateServerActivity, 14), 0, 0, 0)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = Ui.dp(this@CreateServerActivity, 20)
            setPadding(p, p, p, p)
            addView(ProgressBar(this@CreateServerActivity))
            addView(tvStatus)
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Instalando Modpack")
            .setView(box)
            .setCancelable(false)
            .show()

        val dpDir = File(app.repository.serverDir(serverId), "world/datapacks").apply { mkdirs() }
        Thread {
            var okCount = 0
            for ((idx, pack) in packs.withIndex()) {
                runOnUiThread {
                    tvStatus.text = "Descargando ${idx + 1}/${packs.size}: ${pack.title} (${pack.sizeLabel})…"
                }
                val (ok, _) = ModrinthCatalog.downloadPack(pack, dpDir)
                if (ok) okCount++
            }
            runOnUiThread {
                if (!Ui.alive(this)) return@runOnUiThread
                dlg.dismiss()
                val msg = if (okCount == packs.size) {
                    "$okCount/${packs.size} packs instalados correctamente"
                } else {
                    "Instalados $okCount/${packs.size} packs (puedes reintentar desde Ajustes → Datapacks)"
                }
                Toast.makeText(this@CreateServerActivity, msg, Toast.LENGTH_LONG).show()
                launchCreatedServer(serverId)
            }
        }.start()
    }

    private fun launchCreatedServer(serverId: String) {
        val detail = Intent(this, ServerDetailActivity::class.java).apply {
            putExtra(ServerDetailActivity.EXTRA_SERVER_ID, serverId)
            putExtra(ServerDetailActivity.EXTRA_AUTO_START, true)
        }
        startActivity(detail)
        finish()
    }

    private fun sectionLabel(title: String): TextView = TextView(this).apply {
        text = title
        setTextColor(getColor(R.color.text_secondary))
        textSize = 13f
        setPadding(0, Ui.dp(this@CreateServerActivity, 14), 0, Ui.dp(this@CreateServerActivity, 6))
    }

    private fun addInput(
        parent: LinearLayout,
        label: String,
        hint: String,
        initial: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        parent.addView(sectionLabel(label))
        val et = EditText(this).apply {
            setText(initial)
            this.hint = hint
            this.inputType = inputType
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_tertiary))
            textSize = 15f
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(this@CreateServerActivity, 12)
            setPadding(p, p, p, p)
        }
        parent.addView(et)
        return et
    }

    private fun chipSelector(
        options: List<Pair<String, String>>,
        initial: String,
        onSelect: (String) -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        var selectedKey = initial
        val views = mutableListOf<Pair<String, TextView>>()

        fun refresh() {
            for ((k, tv) in views) {
                val sel = k == selectedKey
                tv.setBackgroundResource(if (sel) R.drawable.bg_btn_primary else R.drawable.bg_btn_secondary)
                tv.setTextColor(getColor(if (sel) R.color.text_on_accent else R.color.text_primary))
                tv.setTypeface(null, if (sel) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        for ((idx, pair) in options.withIndex()) {
            val tv = TextView(this).apply {
                text = pair.second
                textSize = 13f
                gravity = Gravity.CENTER
                val pv = Ui.dp(this@CreateServerActivity, 10)
                setPadding(Ui.dp(this@CreateServerActivity, 8), pv, Ui.dp(this@CreateServerActivity, 8), pv)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = Ui.dp(this@CreateServerActivity, 8)
                }
                setOnClickListener {
                    selectedKey = pair.first
                    refresh()
                    onSelect(pair.first)
                }
            }
            views.add(pair.first to tv)
            row.addView(tv)
        }
        refresh()
        return row
    }
}
