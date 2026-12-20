package dev.jowy05.jscraft.ui

import android.app.Activity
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerProfile
import dev.jowy05.jscraft.model.WorldFormat

class CreateServerActivity : Activity() {
    private val app get() = JsCraftApp.instance

    private var gamemode = "survival"
    private var difficulty = "normal"
    private var hardcore = false
    private var onlineMode = true
    private var whitelist = false
    private var tunnelEnabled = false
    private var bedrockEnabled = false
    private var profile = ServerProfile.BALANCED
    private var eulaChecked = false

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
        val etSeed = addInput(form, "Semilla (opcional)", "Vacío = aleatoria", "")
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
        form.addView(Ui.switchRow(this, R.drawable.ic_link, "Túnel sin abrir puertos", "Publicar en *.tunnel.soulshale.org", "Solo red Wi-Fi local", tunnelEnabled) { tunnelEnabled = it })
        form.addView(Ui.divider(this))
        form.addView(Ui.switchRow(this, R.drawable.ic_gamepad, "Permitir Bedrock", "Cross-play (puerto UDP 19132)", "Solo Minecraft Java", bedrockEnabled) { bedrockEnabled = it })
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
                if (!eulaChecked) {
                    Toast.makeText(this@CreateServerActivity, "Debes aceptar el EULA de Minecraft", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val name = etName.text.toString().trim().ifEmpty { "Mi mundo" }
                val port = etPort.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: 25565
                val maxP = etMaxPlayers.text.toString().toIntOrNull()?.coerceIn(1, 64) ?: 8
                val id = app.repository.slugify(name)
                app.prefs.eulaAccepted = true

                val cfg = ServerConfig(
                    id = id,
                    name = name,
                    motd = etMotd.text.toString().trim().ifEmpty { "Servidor $name" },
                    gamemode = gamemode,
                    difficulty = difficulty,
                    hardcore = hardcore,
                    seed = etSeed.text.toString().trim(),
                    maxPlayers = maxP,
                    onlineMode = onlineMode,
                    whitelist = whitelist,
                    javaPort = port,
                    tunnelEnabled = tunnelEnabled,
                    tunnelConfirmOffline = tunnelEnabled && !onlineMode,
                    bedrockEnabled = bedrockEnabled,
                    profile = profile,
                    viewDistance = 8,
                    simulationDistance = 6,
                    computeThreads = 3,
                    autoMemory = true,
                    worldFormat = WorldFormat.SOULSHALE
                )
                app.repository.saveServer(cfg)

                val detail = Intent(this@CreateServerActivity, ServerDetailActivity::class.java).apply {
                    putExtra(ServerDetailActivity.EXTRA_SERVER_ID, id)
                    putExtra(ServerDetailActivity.EXTRA_AUTO_START, true)
                }
                startActivity(detail)
                finish()
            }
        }
        root.addView(btnCreate)
        setContentView(root)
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
