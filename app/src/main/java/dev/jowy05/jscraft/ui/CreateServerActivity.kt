package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.DirectAccess
import dev.jowy05.jscraft.core.HomeNetwork
import dev.jowy05.jscraft.core.ModsLog
import dev.jowy05.jscraft.core.SafeFiles
import dev.jowy05.jscraft.core.Seeds
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TunnelNames
import dev.jowy05.jscraft.core.UserFiles
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
import dev.jowy05.jscraft.model.ServerProfile
import dev.jowy05.jscraft.model.WorldFormat
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class CreateServerActivity : BaseActivity() {
    private val app get() = JsCraftApp.instance

    private var kind = ServerKind.VANILLA
    /** Lo que va trayendo el usuario, hasta que se crea el servidor. */
    private var draft: File? = null
    private lateinit var filesBox: LinearLayout
    private lateinit var address: AddressField
    private lateinit var directAddress: AddressField
    private lateinit var tunnelBox: LinearLayout
    private lateinit var directBox: LinearLayout
    private lateinit var tvOutside: TextView
    private lateinit var tvRule: TextView
    private lateinit var waysBox: LinearLayout
    private lateinit var guestsBox: LinearLayout
    private lateinit var etGuests: EditText
    private lateinit var whitelistBox: LinearLayout
    private lateinit var etPort: EditText
    /** La red en la que está el móvil y la IP con la que se ve desde fuera, cuando se averigüe. */
    private var home: HomeNetwork? = null
    private var publicIp = ""
    private val soulshaleOnly = ArrayList<View>()
    private lateinit var tvKind: TextView
    private lateinit var tvEula: TextView
    /** Cuántas tandas de archivos se están copiando: hasta que acaben no se puede crear. */
    private val importing = AtomicInteger()
    /** Se ha salido de la pantalla: lo que se esté copiando se para y se borra. */
    @Volatile
    private var left = false

    private var gamemode = "survival"
    private var difficulty = "normal"
    private var hardcore = false
    private var onlineMode = true
    private var whitelist = true
    /** La ha puesto o quitado a mano: ya no cambia sola con la forma de entrar. */
    private var whitelistChosen = false
    private var outside = OutsideAccess.DIRECT
    private var bedrockEnabled = false
    private var profile = ServerProfile.BALANCED
    private var eulaChecked = false
    private var creating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        eulaChecked = app.prefs.eulaAccepted
        savedInstanceState?.let { restoreChoices(it) }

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

        tvEula = TextView(this)
        val etName = addInput(form, R.id.input_name, "Nombre del servidor", "Ej. Survival", "Mi mundo")
        // La dirección se pide nada más empezar: es lo primero que preguntan los amigos.
        form.addView(sectionLabel("Cómo entran tus amigos"))
        waysBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(waysBox)
        tvOutside = TextView(this).apply {
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12.5f
            setPadding(0, Ui.dp(this@CreateServerActivity, 8), 0, 0)
        }
        form.addView(tvOutside)
        address = AddressField(
            this, R.id.input_address, current = "", full = TunnelNames::address, freeText = "Libre. Será tuya al encender el servidor.",
            mine = { app.repository.ownerOfAddress(it) }, look = { app.tunnelKeys.look(it) }
        )
        tunnelBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionLabel("Dirección para tus amigos"))
            addView(address)
        }
        form.addView(tunnelBox)
        directAddress = AddressField(
            this, R.id.input_direct_name, current = "", full = { DirectAccess.address(it, publicIp.ifEmpty { "tu-ip" }, portOrDefault()) }, refuse = Ui::refuseDirectName
        )
        tvRule = TextView(this).apply {
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12.5f
            setPadding(0, Ui.dp(this@CreateServerActivity, 6), 0, 0)
        }
        directBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionLabel("Dirección para tus amigos"))
            addView(directAddress)
            addView(tvRule)
            addView(TextView(this@CreateServerActivity).apply {
                text = "Cómo se abre el puerto"
                setTextColor(getColor(R.color.accent))
                textSize = 13f
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val pv = Ui.dp(this@CreateServerActivity, 9)
                setPadding(pv, pv, pv, pv)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@CreateServerActivity, 8) }
                setOnClickListener { DirectUi.showSteps(this@CreateServerActivity, portOrDefault(), home) }
            })
        }
        form.addView(directBox)
        guestsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        etGuests = addInput(guestsBox, R.id.input_guests, "Quién puede entrar", "Tu nombre de Minecraft y los de tus amigos", "")
        guestsBox.addView(TextView(this).apply {
            text = "Separados por comas. Son los de la lista blanca; luego se cambian en «Jugadores»."
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12.5f
            setPadding(0, Ui.dp(this@CreateServerActivity, 6), 0, 0)
        })
        form.addView(guestsBox)

        val etMotd = addInput(form, R.id.input_motd, "Descripción (MOTD)", "Mensaje en la lista de Minecraft", "Servidor JS-Craft")

        form.addView(sectionLabel("Tipo de servidor"))
        tvKind = TextView(this).apply {
            setTextColor(getColor(R.color.text_secondary))
            textSize = 12.5f
            setPadding(0, Ui.dp(this@CreateServerActivity, 8), 0, 0)
        }
        filesBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_btn_secondary)
            val pad = Ui.dp(this@CreateServerActivity, 12)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@CreateServerActivity, 10)
            }
        }
        form.addView(Ui.chips(this, ServerKind.entries.map { it.key to it.label }, kind.key) { key ->
            kind = ServerKind.entries.first { it.key == key }
            showKind()
            showOutside()
            Ui.fadeSwap(filesBox, this)
        })
        form.addView(tvKind)
        form.addView(filesBox)

        // Seed input + curated seeds picker
        val etSeed = addInput(form, R.id.input_seed, "Semilla (opcional)", "Vacío = aleatoria", "")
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

        val etMaxPlayers = addInput(form, R.id.input_max_players, "Máximo de jugadores", "8", "8", InputType.TYPE_CLASS_NUMBER)
        etPort = addInput(form, R.id.input_port, "Puerto Java (TCP)", "25565", app.repository.nextFreePort().toString(), InputType.TYPE_CLASS_NUMBER)
        etPort.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) = showRule()
        })

        form.addView(sectionLabel("Modo de juego"))
        form.addView(Ui.chips(
            this,
            options = listOf("survival" to "Supervivencia", "creative" to "Creativo", "adventure" to "Aventura"),
            initial = gamemode
        ) { gamemode = it })

        form.addView(sectionLabel("Dificultad"))
        form.addView(Ui.chips(
            this,
            options = listOf("peaceful" to "Pacífico", "easy" to "Fácil", "normal" to "Normal", "hard" to "Difícil"),
            initial = difficulty
        ) { difficulty = it })

        val profileLabel = sectionLabel("Perfil de rendimiento")
        val profileChips = Ui.chips(
            this,
            options = listOf(
                ServerProfile.BALANCED.key to "Equilibrado",
                ServerProfile.VANILLA.key to "Vanilla",
                ServerProfile.PERFORMANCE.key to "Ahorro"
            ),
            initial = profile.key
        ) { k -> profile = ServerProfile.entries.first { it.key == k } }
        form.addView(profileLabel)
        form.addView(profileChips)
        soulshaleOnly.add(profileLabel)
        soulshaleOnly.add(profileChips)

        form.addView(Ui.divider(this).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = Ui.dp(this@CreateServerActivity, 14)
        })

        form.addView(Ui.switchRow(this, R.drawable.ic_shield, "Modo Hardcore", "Activado (1 vida)", "Desactivado", hardcore) { hardcore = it })
        form.addView(Ui.divider(this))
        form.addView(Ui.switchRow(this, R.drawable.ic_lock, "Modo Online (Premium)", "Cuentas oficiales Mojang", "Sin verificación (LAN/no-premium)", onlineMode) { onlineMode = it })
        form.addView(Ui.divider(this))
        whitelistBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(whitelistBox)
        form.addView(Ui.divider(this))
        val bedrockRow = Ui.switchRow(this, R.drawable.ic_gamepad, "Permitir Bedrock", "Cross-play (puerto UDP ${app.repository.nextFreeBedrockPort()})", "Solo Minecraft Java", bedrockEnabled) { bedrockEnabled = it }
        val bedrockDivider = Ui.divider(this)
        form.addView(bedrockRow)
        form.addView(bedrockDivider)
        soulshaleOnly.add(bedrockRow)
        soulshaleOnly.add(bedrockDivider)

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
            addView(tvEula.apply {
                setTextColor(getColor(R.color.text_secondary))
                textSize = 12.5f
                setPadding(Ui.dp(this@CreateServerActivity, 6), 0, 0, 0)
            })
        }
        form.addView(eulaBox)
        showKind()
        showOutside()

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
            val label = TextView(this@CreateServerActivity).apply {
                text = CREATE_LABEL
                setTextColor(getColor(R.color.text_on_accent))
                textSize = 16.5f
                setTypeface(null, Typeface.BOLD)
            }
            addView(label)
            // Si la dirección no vale, no se crea nada y se vuelve a ella.
            fun withAddress(then: (String) -> Unit) {
                val field = when (outside) { OutsideAccess.TUNNEL -> address; OutsideAccess.DIRECT -> directAddress; OutsideAccess.HOME -> return then("") }
                // Mientras se mira se puede cambiar otra cosa, y para eso ya no vale lo que se ha confirmado.
                fun chosen() = listOf(kind, outside, onlineMode, whitelist)
                val asked = chosen()
                label.text = "Comprobando la dirección…"
                field.require(onFail = {
                    label.text = CREATE_LABEL
                    scroll.post { scroll.smoothScrollTo(0, (tvOutside.top - Ui.dp(this@CreateServerActivity, 90)).coerceAtLeast(0)) }
                }) {
                    label.text = CREATE_LABEL
                    if (chosen() == asked) then(it)
                }
            }
            setOnClickListener {
                if (creating) return@setOnClickListener
                if (importing.get() > 0) {
                    Ui.toast(this@CreateServerActivity, "Espera a que acaben de copiarse los archivos")
                    return@setOnClickListener
                }
                if (!eulaChecked) {
                    // Está al final del formulario: sin llevar a ella, el aviso no dice dónde.
                    scroll.post { scroll.smoothScrollTo(0, eulaBox.bottom) }
                    Ui.toast(this@CreateServerActivity, "Falta marcar la casilla del EULA de Minecraft", long = true)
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
                val missing = if (kind == ServerKind.MODS) UserFiles.missing(currentFiles()) else emptyMap()
                fun create() {
                    val name = etName.text.toString().trim().ifEmpty { "Mi mundo" }
                    withAddress { address -> createServer(
                        address = address,
                        name = name,
                        motd = etMotd.text.toString().trim().ifEmpty { "Servidor $name" },
                        seed = etSeed.text.toString().trim(),
                        maxPlayers = etMaxPlayers.text.toString().toIntOrNull()?.coerceIn(1, ServerConfig.MAX_PLAYERS_LIMIT) ?: 8,
                        port = port,
                        start = missing.isEmpty()
                    ) }
                }
                fun toGuests() {
                    scroll.post { scroll.smoothScrollTo(0, guestsBox.top) }
                    etGuests.requestFocus()
                }
                fun confirm() {
                    if (outside == OutsideAccess.HOME || onlineMode) return create()
                    AlertDialog.Builder(this@CreateServerActivity, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Abierto a internet sin verificar")
                        .setMessage("Sin Modo Online, cualquiera puede entrar con el nombre de otro jugador, incluso de un operador, y la lista blanca no lo evita si se saben un nombre. Déjalo así solo si quien entra es de confianza, o elige «Solo en casa».")
                        .setNegativeButton("Volver", null)
                        .setNeutralButton("Entiendo el riesgo") { _, _ -> create() }
                        .apply {
                            // Con ella ya puesta no hay nada que ofrecer.
                            if (!whitelist) setPositiveButton("Con lista blanca") { _, _ ->
                                whitelist = true
                                whitelistChosen = true
                                showOutside()
                                if (guests().isNotEmpty()) return@setPositiveButton create()
                                Ui.toast(this@CreateServerActivity, "Apunta quién puede entrar, tú también", long = true)
                                toGuests()
                            }
                        }
                        .show()
                }
                fun ask(title: String, message: String, stay: String, go: String, then: () -> Unit) {
                    AlertDialog.Builder(this@CreateServerActivity, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle(title).setMessage(message)
                        .setPositiveButton(stay) { _, _ -> toGuests() }
                        .setNegativeButton(go) { _, _ -> then() }
                        .show()
                }
                fun askForGuests() {
                    val bad = ServerRepository.badGuests(etGuests.text.toString())
                    when {
                        !whitelist && outside != OutsideAccess.HOME -> AlertDialog.Builder(this@CreateServerActivity, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("¿Sin lista blanca?")
                            .setMessage("Hay programas que recorren internet buscando servidores de Minecraft abiertos. Sin lista blanca puede entrar cualquiera que encuentre el tuyo.")
                            .setPositiveButton("Ponerla") { _, _ ->
                                whitelist = true
                                whitelistChosen = true
                                showOutside()
                                toGuests()
                            }
                            .setNegativeButton("Crear sin ella") { _, _ -> confirm() }
                            .show()
                        !whitelist -> confirm()
                        guests().isEmpty() -> ask(
                            "Así no podrá entrar nadie", "La lista blanca está puesta y no has apuntado a nadie, ni a ti. Escribe los nombres en «Quién puede entrar».", "Escribirlos", "Crear así"
                        ) { confirm() }
                        bad.isNotEmpty() -> ask(
                            "Hay nombres que no valen", "${ModsLog.listed(bad)}: un nombre de Minecraft lleva de 2 a 16 letras sin tildes, números o guiones bajos.", "Corregirlos", "Crear sin ellos"
                        ) { confirm() }
                        else -> confirm()
                    }
                }
                if (missing.isEmpty()) return@setOnClickListener askForGuests()
                AlertDialog.Builder(this@CreateServerActivity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle(if (missing.size == 1) "Falta un mod" else "Faltan mods")
                    .setMessage("Falta ${ModsLog.listed(missing.keys.toList())}, y sin eso el servidor no arranca. Puedes traerlo ahora, o crear el servidor sin encenderlo y añadirlo después en «Mods».")
                    .setNeutralButton("Crear sin encender") { _, _ -> askForGuests() }
                    .setPositiveButton("Traerlo ahora", null)
                    .show()
            }
        }
        root.addView(btnCreate)
        setContentView(root)
    }

    /** Pone la pantalla de acuerdo con la forma de entrar elegida. */
    private fun showOutside() {
        val ways = OutsideAccess.of(kind)
        if (outside !in ways) outside = ways.first()
        waysBox.removeAllViews()
        waysBox.addView(Ui.chips(this, ways.map { it.name to it.label }, outside.name) {
            outside = OutsideAccess.valueOf(it)
            // Hay programas que recorren internet buscando servidores abiertos: ahí, de entrada, solo quien uno diga.
            if (!whitelistChosen) whitelist = outside != OutsideAccess.HOME
            showOutside()
        })
        tvOutside.text = outside.desc
        tunnelBox.visibility = if (outside == OutsideAccess.TUNNEL) View.VISIBLE else View.GONE
        directBox.visibility = if (outside == OutsideAccess.DIRECT) View.VISIBLE else View.GONE
        guestsBox.visibility = if (whitelist) View.VISIBLE else View.GONE
        whitelistBox.removeAllViews()
        whitelistBox.addView(Ui.switchRow(this, R.drawable.ic_users, "Lista blanca (Whitelist)", "Solo jugadores autorizados", "Abierto a cualquiera", whitelist) {
            whitelist = it
            whitelistChosen = true
            guestsBox.visibility = if (it) View.VISIBLE else View.GONE
        })
        if (outside == OutsideAccess.DIRECT) lookAtHome()
    }

    override fun onResume() {
        super.onResume()
        if (outside == OutsideAccess.DIRECT) lookAtHome()
    }

    /** Qué abrir en el router y con qué IP. Se mira otra vez al volver a la pantalla, por si el móvil ha cambiado de red. */
    private fun lookAtHome() {
        val now = app.serverManager.homeNetwork()
        if (now != home) publicIp = ""
        home = now
        showRule()
        // Con datos móviles saldría la de la operadora, por la que no se entra.
        if (now != null && publicIp.isEmpty()) DirectUi.findIp(this) {
            if (home != now) return@findIp
            publicIp = it
            directAddress.showFull()
        }
    }

    private fun guests(): List<String> = ServerRepository.parseGuests(etGuests.text.toString())

    private fun showRule() {
        tvRule.text = if (home == null) DirectUi.rule(portOrDefault(), null) else "En tu router hay que abrir: ${DirectUi.rule(portOrDefault(), home)}"
        directAddress.showFull()
    }

    private fun portOrDefault(): Int = if (::etPort.isInitialized) etPort.text.toString().trim().toIntOrNull() ?: 25565 else 25565

    private fun createServer(name: String, address: String, motd: String, seed: String, maxPlayers: Int, port: Int, start: Boolean) {
        if (creating) return
        creating = true
        val id = app.repository.slugify(name)
        app.prefs.eulaAccepted = true
        val ram = app.serverManager.readDeviceTelemetry().totalRamMb
        val tuning = DeviceTuning.forThisDevice(ram).let { if (kind == ServerKind.MODS) it.withMods(ram) else it }
        val cfg = ServerConfig(
            id = id,
            name = name,
            kind = kind,
            motd = motd,
            gamemode = gamemode,
            difficulty = difficulty,
            hardcore = hardcore,
            seed = seed,
            maxPlayers = maxPlayers,
            onlineMode = onlineMode,
            whitelist = whitelist,
            guests = if (whitelist) guests() else emptyList(),
            javaPort = port,
            tunnelEnabled = outside == OutsideAccess.TUNNEL,
            tunnelName = if (outside == OutsideAccess.TUNNEL) address else "",
            directEnabled = outside == OutsideAccess.DIRECT,
            directName = if (outside == OutsideAccess.DIRECT) address else "",
            tunnelConfirmOffline = outside != OutsideAccess.HOME && !onlineMode,
            bedrockEnabled = bedrockEnabled && kind != ServerKind.MODS,
            bedrockPort = app.repository.nextFreeBedrockPort(),
            profile = profile,
            viewDistance = tuning.viewDistance,
            simulationDistance = tuning.simulationDistance,
            computeThreads = tuning.computeThreads,
            backupIntervalMin = 360,
            autoMemory = true,
            worldFormat = if (kind == ServerKind.MODS) WorldFormat.ANVIL else WorldFormat.SOULSHALE
        )
        val files = draft
        Ui.work(this, "Creando el servidor", {
            try {
                app.repository.createServer(cfg, files.takeIf { cfg.kind != ServerKind.VANILLA })
                files?.let { SafeFiles.deleteTree(it) } // se trajeron archivos y al final es Vanilla
                null
            } catch (e: Exception) {
                e.message ?: "error de disco"
            }
        }) { problem ->
            if (problem == null) return@work launchCreatedServer(id, start)
            creating = false
            Ui.toast(this, "No se pudo crear el servidor: $problem", long = true)
        }
    }

    /** Pone la pantalla de acuerdo con el tipo elegido. Lo que solo tiene Soulshale no se ofrece en un servidor con mods. */
    private fun showKind() {
        tvKind.text = kindText()
        tvEula.text = eulaText()
        filesBox.visibility = if (kind == ServerKind.VANILLA) View.GONE else View.VISIBLE
        for (v in soulshaleOnly) v.visibility = if (kind == ServerKind.MODS) View.GONE else View.VISIBLE
        refreshFiles()
    }

    private fun kindText(): String {
        val ram = app.serverManager.readDeviceTelemetry().totalRamMb
        return if (kind == ServerKind.MODS && ram in 1 until SMALL_PHONE_MB) "${kind.desc} Este móvil tiene poca memoria: mejor pocos mods." else kind.desc
    }

    private fun eulaText(): String = "Acepto el EULA oficial de Minecraft (aka.ms/MinecraftEULA) y que " +
        if (kind == ServerKind.MODS) "la primera vez se descarguen el servidor de Minecraft, Fabric y Java." else "Soulshale descargue los datos Vanilla en el primer arranque."

    /** Lo que se vería en el servidor si se creara ahora. */
    private fun currentFiles() = draft?.let { d ->
        (if (kind == ServerKind.MODS) app.repository.listMods(d) else emptyList()) + app.repository.listDatapackFiles(d)
    }.orEmpty()

    private fun refreshFiles() {
        filesBox.removeAllViews()
        if (kind == ServerKind.VANILLA) return
        val mods = kind == ServerKind.MODS
        val files = currentFiles()
        filesBox.addView(TextView(this).apply {
            text = when {
                files.isNotEmpty() -> "Llevas ${files.size}"
                mods -> "Aún no hay ningún mod"
                else -> "Aún no hay ningún datapack"
            }
            setTextColor(getColor(R.color.text_primary))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
        })
        if (files.isEmpty()) {
            filesBox.addView(TextView(this).apply {
                text = if (mods) "Trae tus .jar de Fabric para Minecraft ${UserFiles.MINECRAFT}. También valen un .zip con varios, un paquete .mrpack de Modrinth y datapacks."
                else "Trae tus .zip. Puedes elegir varios a la vez."
                setTextColor(getColor(R.color.text_secondary))
                textSize = 12.5f
                setPadding(0, Ui.dp(this@CreateServerActivity, 3), 0, 0)
            })
        }
        for ((i, f) in files.withIndex()) {
            if (i > 0) filesBox.addView(Ui.divider(this))
            filesBox.addView(UserFilesUi.row(this, f, enabled = true, action = "Quitar", onAction = {
                f.file.delete()
                refreshFiles()
            }))
        }
        if (mods) UserFilesUi.missingNotice(this, files)?.let { filesBox.addView(it) }
        filesBox.addView(TextView(this).apply {
            text = if (mods) "+ Añadir mods" else "+ Añadir datapacks"
            setTextColor(getColor(R.color.accent))
            textSize = 14f
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(this@CreateServerActivity, 11)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(this@CreateServerActivity, 10)
            }
            setOnClickListener {
                UserFilesUi.warnAboutMods(this@CreateServerActivity, mods) {
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(UserFilesUi.pickIntent(), REQ_PICK_FILES)
                    } catch (_: android.content.ActivityNotFoundException) {
                        Ui.toast(this@CreateServerActivity, "Este móvil no tiene ninguna app para elegir archivos", long = true)
                    }
                }
            }
        })
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_FILES || resultCode != RESULT_OK) return
        val picked = UserFilesUi.picked(this, data)
        if (picked.isEmpty()) return
        val root = draft ?: app.repository.newDraft().also { draft = it }
        val mods = kind == ServerKind.MODS
        val cancelled = AtomicBoolean()
        importing.incrementAndGet()
        Ui.workStep(this, if (mods) "Añadiendo mods" else "Añadiendo datapacks", { step ->
            try {
                app.repository.addUserFiles(root, picked, mods, { left || cancelled.get() }, step)
            } finally {
                if (importing.decrementAndGet() == 0 && left) SafeFiles.deleteTree(root)
            }
        }, onCancel = { cancelled.set(true) }) {
            if (!cancelled.get()) UserFilesUi.report(this, it)
            refreshFiles()
        }
    }

    override fun onDestroy() {
        // Lo copiado no se queda ocupando sitio. (Si se está creando, ya se encarga él.)
        if (isFinishing && !creating) draft?.let { d ->
            left = true
            if (importing.get() == 0) Thread { SafeFiles.deleteTree(d) }.start()
        }
        super.onDestroy()
    }

    /** Al ir a por un archivo o al navegador, Android puede cerrar la app. Lo escrito lo recuerda él. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SAVED_DRAFT, draft?.name)
        outState.putStringArray(SAVED_CHOICES, arrayOf(kind.key, gamemode, difficulty, profile.key, outside.name))
        outState.putBooleanArray(SAVED_SWITCHES, booleanArrayOf(hardcore, onlineMode, whitelist, bedrockEnabled, eulaChecked, whitelistChosen))
    }

    private fun restoreChoices(saved: Bundle) {
        draft = saved.getString(SAVED_DRAFT)?.let { File(app.repository.serversRoot, it) }?.takeIf { it.isDirectory }
        saved.getStringArray(SAVED_CHOICES)?.let { c ->
            kind = ServerKind.entries.first { it.key == c[0] }
            gamemode = c[1]
            difficulty = c[2]
            profile = ServerProfile.entries.first { it.key == c[3] }
            outside = OutsideAccess.valueOf(c[4])
        }
        saved.getBooleanArray(SAVED_SWITCHES)?.let { s ->
            hardcore = s[0]
            onlineMode = s[1]
            whitelist = s[2]
            bedrockEnabled = s[3]
            eulaChecked = s[4]
            whitelistChosen = s[5]
        }
    }

    private fun showCuratedSeedsDialog(targetInput: EditText) {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@CreateServerActivity, 12), Ui.dp(this@CreateServerActivity, 6), Ui.dp(this@CreateServerActivity, 12), Ui.dp(this@CreateServerActivity, 6))
        }
        var dlg: AlertDialog? = null
        for ((idx, item) in Seeds.CURATED.withIndex()) {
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

    private fun launchCreatedServer(serverId: String, start: Boolean) {
        val detail = Intent(this, ServerDetailActivity::class.java).apply {
            putExtra(ServerDetailActivity.EXTRA_SERVER_ID, serverId)
            putExtra(ServerDetailActivity.EXTRA_AUTO_START, start)
            putExtra(ServerDetailActivity.EXTRA_JUST_CREATED, true)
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
        id: Int,
        label: String,
        hint: String,
        initial: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT
    ): EditText {
        parent.addView(sectionLabel(label))
        val et = EditText(this).apply {
            this.id = id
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

    private companion object {
        const val REQ_PICK_FILES = 501
        const val SMALL_PHONE_MB = 4_800
        const val CREATE_LABEL = "Crear e iniciar servidor"
        const val SAVED_DRAFT = "draft"
        const val SAVED_CHOICES = "choices"
        const val SAVED_SWITCHES = "switches"
    }
}
