package dev.jowy05.jscraft.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.LagTracker
import dev.jowy05.jscraft.core.PregenPlan
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.core.WorldStatsReader
import dev.jowy05.jscraft.model.DeviceTelemetry
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.HealthCheckItem
import dev.jowy05.jscraft.model.HealthStatus
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerKind
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.Waypoint
import dev.jowy05.jscraft.model.WorldFormat
import dev.jowy05.jscraft.ui.views.HistoryChartView
import dev.jowy05.jscraft.ui.views.PlayerAvatarView
import dev.jowy05.jscraft.ui.views.QrCodeView
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class ServerAdminPanels(
    private val activity: ServerDetailActivity
) {
    private val app get() = JsCraftApp.instance

    private var pregenWorld = "minecraft:overworld"
    private var pregenRadiusBlocks = 1000
    private var pregenShape = "circle"
    private var pregenOutput = ""
    private var pregenAwaitingConfirm = false

    private var lagRankingTab = "chunks"
    private var lagOutput = ""

    private var scheduleOutput = ""
    private var worldBorderOutput = ""
    private var hofSortMode = "time" // time | blocks | diamonds | mobs | dist
    private var historyHours = 24
    private var historyMetric = "tps" // tps | temp | ram | batt | ma | w
    private var bossBarDraftTitle = ""
    private var bossBarDraftColor = "purple"
    private var bossBarDraftStyle = "progress"
    private var bossBarDraftProgress = 100

    /** Estado de ahora mismo: el panel puede llevar abierto desde antes de arrancar o de parar. */
    private fun isOnline(cfg: ServerConfig) = app.serverManager.getState(cfg.id).status == ServerStatus.ONLINE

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

    private fun actionBtn(label: String, primary: Boolean = false, onClick: () -> Unit): TextView {
        return TextView(activity).apply {
            text = label
            setTextColor(activity.getColor(if (primary) R.color.text_on_accent else R.color.text_primary))
            textSize = 14f
            if (primary) setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(if (primary) R.drawable.bg_btn_primary else R.drawable.bg_btn_secondary)
            val pv = Ui.dp(activity, 11)
            setPadding(Ui.dp(activity, 12), pv, Ui.dp(activity, 12), pv)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun consoleBox(text: String, placeholder: String): TextView {
        return TextView(activity).apply {
            this.text = text.ifBlank { placeholder }
            setTextColor(activity.getColor(if (text.isBlank()) R.color.text_tertiary else R.color.text_primary))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setBackgroundResource(R.drawable.bg_input)
            val pad = Ui.dp(activity, 12)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                val m = Ui.dp(activity, 16)
                setMargins(m, Ui.dp(activity, 10), m, Ui.dp(activity, 10))
            }
        }
    }

    private fun editDialog(title: String, initial: String, numeric: Boolean = false, onOk: (String) -> Unit) {
        val input = EditText(activity).apply {
            setText(initial)
            setSelection(initial.length)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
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

    // -------------------------------------------------------------------------
    // 1. PREGENERADOR DE MUNDO (soulshale pregen)
    // -------------------------------------------------------------------------
    /** Llenar el almacenamiento puede dejar el mundo sin guardar. */
    private fun hasRoomFor(bytes: Long): Boolean {
        val free = app.repository.freeStorageBytes()
        if (free >= bytes + PregenPlan.KEEP_FREE_BYTES) return true
        Ui.toast(activity, "No cabe: ocuparía unos ${PregenPlan.sizeText(bytes)} y hay que dejar ${PregenPlan.sizeText(PregenPlan.KEEP_FREE_BYTES)} libres. Quedan ${PregenPlan.sizeText(free)}.", long = true)
        return false
    }

    fun buildPregen(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            if (!isOnline(cfg)) {
                list.addView(TextView(activity).apply {
                    text = "Inicia el servidor para pregenerar chunks y eliminar tirones al explorar."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 14f
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 18), Ui.dp(activity, 16), Ui.dp(activity, 10))
                })
            }

            val dimLabels = mapOf(
                "minecraft:overworld" to "Overworld",
                "minecraft:the_nether" to "Nether",
                "minecraft:the_end" to "The End"
            )
            list.addView(Ui.navRow(activity, R.drawable.ic_world, "Dimensión", dimLabels[pregenWorld] ?: pregenWorld) {
                val keys = arrayOf("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end")
                val labels = arrayOf("Overworld", "Nether", "The End")
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Dimensión a pregenerar")
                    .setItems(labels) { _, i -> pregenWorld = keys[i]; pregenAwaitingConfirm = false; rebuild() }
                    .show()
            })
            list.addView(Ui.divider(activity))

            state.pregen?.let { p ->
                val left = if (p.isPaused(System.currentTimeMillis())) "En pausa" else p.secondsLeft?.let { "Quedan ${PregenPlan.timeText(it)}" }
                val disk = if (p.disk == "0 B") null else "${p.disk} en disco"
                list.addView(Ui.navRow(
                    activity,
                    R.drawable.ic_clock,
                    "Generando terreno · ${dimLabels[p.dimension] ?: p.dimension}",
                    listOfNotNull(left, disk).joinToString(" · ").ifEmpty { null },
                    trailingText = String.format(Locale.US, "%.1f %%", p.percent),
                    showChevron = false
                ) {})
                list.addView(Ui.divider(activity))
            }

            val anvil = cfg.worldFormat != WorldFormat.SOULSHALE
            val needed = PregenPlan.bytes(pregenRadiusBlocks, pregenShape, pregenWorld, anvil)
            val radiusText = "$pregenRadiusBlocks bloques · unos ${PregenPlan.sizeText(needed)}"
            list.addView(Ui.navRow(activity, R.drawable.ic_globe, "Radio desde el spawn", radiusText) {
                val opts = arrayOf("500 bloques (rápido)", "1000 bloques (recomendado)", "1500 bloques", "2000 bloques", "Personalizado…")
                val vals = intArrayOf(500, 1000, 1500, 2000, -1)
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Radio de pregeneración")
                    .setItems(opts) { _, i ->
                        if (vals[i] > 0) {
                            pregenRadiusBlocks = vals[i]; pregenAwaitingConfirm = false; rebuild()
                        } else {
                            editDialog("Radio en bloques (100 a 10000)", pregenRadiusBlocks.toString(), numeric = true) { v ->
                                v.toIntOrNull()?.coerceIn(100, 10000)?.let { pregenRadiusBlocks = it; pregenAwaitingConfirm = false; rebuild() }
                            }
                        }
                    }.show()
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_sliders, "Forma", if (pregenShape == "circle") "Círculo (menos espacio)" else "Cuadrado") {
                pregenShape = if (pregenShape == "circle") "square" else "circle"
                pregenAwaitingConfirm = false
                rebuild()
            })
            list.addView(Ui.divider(activity))

            // Primary start / confirm buttons
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 14), m, Ui.dp(activity, 6))
                addView(actionBtn(if (pregenAwaitingConfirm) "Recalcular" else "Calcular pregeneración", primary = !pregenAwaitingConfirm) {
                    if (!isOnline(cfg)) {
                        Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                        return@actionBtn
                    }
                    val cmd = "soulshale pregen start $pregenWorld spawn radius $pregenRadiusBlocks blocks shape $pregenShape"
                    app.serverManager.runCommand(cfg.id, cmd) { fb ->
                        pregenOutput = fb.joinToString("\n").ifBlank { "Solicitud enviada." }
                        pregenAwaitingConfirm = true
                        rebuild()
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (pregenAwaitingConfirm) {
                    addView(actionBtn("Confirmar e iniciar", primary = true) {
                        if (!hasRoomFor(needed)) return@actionBtn
                        app.serverManager.runCommand(cfg.id, "soulshale pregen confirm") { fb ->
                            pregenOutput = fb.joinToString("\n").ifBlank { "Pregeneración iniciada." }
                            pregenAwaitingConfirm = false
                            rebuild()
                        }
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = Ui.dp(activity, 10)
                        }
                    })
                }
            })

            // Control row: Estado | Pausar | Reanudar | Cancelar
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 6), m, Ui.dp(activity, 6))
                val actions = listOf(
                    "Estado" to "soulshale pregen status",
                    "Pausar" to "soulshale pregen pause",
                    "Seguir" to "soulshale pregen continue",
                    "Cancelar" to "soulshale pregen cancel"
                )
                for ((idx, pair) in actions.withIndex()) {
                    addView(actionBtn(pair.first) {
                        if (!isOnline(cfg)) {
                            Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                            return@actionBtn
                        }
                        app.serverManager.runCommand(cfg.id, pair.second) { fb ->
                            pregenOutput = fb.joinToString("\n").ifBlank { "Hecho." }
                            pregenAwaitingConfirm = false
                            rebuild()
                        }
                    }.apply {
                        textSize = 12.5f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 6)
                        }
                    })
                }
            })

            list.addView(consoleBox(pregenOutput, "Pulsa «Calcular pregeneración» para ver cuántos chunks y espacio ocupará, o «Estado» para ver el progreso actual."))

            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_clock,
                "Pregeneración automática en reposo",
                "Genera el Overworld solo cuando no hay nadie conectado (radio $pregenRadiusBlocks)",
                trailingText = "Activar / Off"
            ) {
                if (!isOnline(cfg)) {
                    Toast.makeText(activity, "Inicia el servidor para configurar pregen.idle", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                val items = arrayOf("Activar en reposo (radio $pregenRadiusBlocks bloques)", "Desactivar en reposo")
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Pregeneración sin jugadores")
                    .setItems(items) { _, which ->
                        if (which == 0) {
                            if (!hasRoomFor(PregenPlan.bytes(pregenRadiusBlocks, "circle", "minecraft:overworld", anvil))) return@setItems
                            app.serverManager.runCommand(cfg.id, "soulshale config set pregen.idle-radius $pregenRadiusBlocks") {}
                            app.serverManager.runCommand(cfg.id, "soulshale config set pregen.idle true") { fb ->
                                pregenOutput = fb.joinToString("\n")
                                val (ok, msg) = ServerManager.translateCommandFeedback("", fb)
                                Ui.toast(activity, if (ok) "Pregeneración en reposo activada" else msg)
                                rebuild()
                            }
                        } else {
                            app.serverManager.runCommand(cfg.id, "soulshale config set pregen.idle false") { fb ->
                                pregenOutput = fb.joinToString("\n")
                                val (ok, msg) = ServerManager.translateCommandFeedback("", fb)
                                Ui.toast(activity, if (ok) "Pregeneración en reposo desactivada" else msg)
                                rebuild()
                            }
                        }
                    }.show()
            })

            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 18))
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_warning)
                    layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 18), Ui.dp(activity, 18)).apply {
                        marginEnd = Ui.dp(activity, 10)
                    }
                })
                addView(TextView(activity).apply {
                    text = "Hazlo con el móvil enchufado. Mientras haya gente jugando va más despacio si el servidor se resiente; la de reposo se para del todo."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 12.5f
                })
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 2. DETECTOR DE LAG VISUAL (soulshale lag)
    // -------------------------------------------------------------------------
    fun buildLagDetector(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun queryRanking(kind: String) {
            lagRankingTab = kind
            if (!isOnline(cfg)) {
                Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                return
            }
            app.serverManager.runCommand(cfg.id, "soulshale lag $kind") { fb ->
                lagOutput = fb.joinToString("\n").ifBlank { "Aún no hay informe. Pulsa «Analizar 15 s» o «30 s» primero." }
                activity.refreshCurrentView()
            }
        }

        fun rebuild() {
            list.removeAllViews()
            list.addView(TextView(activity).apply {
                text = if (isOnline(cfg)) {
                    "Analiza qué chunks, entidades o granjas consumen más tiempo de tick (MSPT)."
                } else {
                    "Inicia el servidor para analizar el origen del lag."
                }
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13.5f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 8))
            })

            // Start analysis buttons
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 6), m, Ui.dp(activity, 8))
                val buttons = listOf(
                    Triple("Analizar 15 s", "soulshale lag 15", true),
                    Triple("Analizar 30 s", "soulshale lag 30", false),
                    Triple("Detener", "soulshale lag stop", false)
                )
                for ((idx, b) in buttons.withIndex()) {
                    addView(actionBtn(b.first, primary = b.third) {
                        if (!isOnline(cfg)) {
                            Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                            return@actionBtn
                        }
                        app.serverManager.runCommand(cfg.id, b.second) { fb ->
                            lagOutput = fb.joinToString("\n").ifBlank { "Análisis en curso… espera unos segundos y pulsa una pestaña." }
                            rebuild()
                        }
                    }.apply {
                        textSize = 13f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 8)
                        }
                    })
                }
            })

            // Ranking tabs: Chunks | Entidades | Bloques | Mundos
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 6), m, Ui.dp(activity, 4))
                val tabs = listOf("chunks" to "Chunks", "entities" to "Entidades", "blocks" to "Bloques", "worlds" to "Mundos")
                for ((idx, t) in tabs.withIndex()) {
                    val active = lagRankingTab == t.first
                    addView(actionBtn(t.second, primary = active) { queryRanking(t.first) }.apply {
                        textSize = 12f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 6)
                        }
                    })
                }
            })

            list.addView(consoleBox(lagOutput, "1. Pulsa «Analizar 15 s» mientras jugáis.\n2. Cuando pasen los 15 s, toca «Chunks», «Entidades» o «Bloques» para ver el ranking de consumo."))

            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_cpu, "Resumen instantáneo (status + memoria)", "Muestra TPS, MSPT, memoria y mundos") {
                if (!isOnline(cfg)) {
                    Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                app.serverManager.runCommand(cfg.id, "soulshale status") { fb ->
                    lagOutput = fb.joinToString("\n")
                    rebuild()
                }
            })
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 3. TAREAS PROGRAMADAS Y REINICIOS (soulshale schedule / restart)
    // -------------------------------------------------------------------------
    fun buildSchedules(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun refreshList() {
            if (!isOnline(cfg)) return
            app.serverManager.runCommand(cfg.id, "soulshale schedule list") { fb ->
                scheduleOutput = fb.joinToString("\n").ifBlank { "No hay tareas programadas." }
                activity.refreshCurrentView()
            }
        }

        fun promptNewSchedule(kind: String) {
            if (!isOnline(cfg)) {
                Toast.makeText(activity, "Inicia el servidor para gestionar tareas", Toast.LENGTH_SHORT).show()
                return
            }
            val etName = EditText(activity).apply {
                hint = "Nombre corto (ej. reinicio_noche)"
                setText(when (kind) {
                    "restart" -> "reinicio_diario"
                    "backup" -> "copia_auto"
                    "announce" -> "aviso"
                    else -> "tarea"
                })
                setTextColor(activity.getColor(R.color.text_primary))
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(activity, 10); setPadding(p, p, p, p)
            }
            val etWhen = EditText(activity).apply {
                hint = "Cuándo (ej. daily 04:00, every 6h)"
                setText(when (kind) {
                    "restart" -> "daily 04:00"
                    "backup" -> "every 6h"
                    else -> "every 1h"
                })
                setTextColor(activity.getColor(R.color.text_primary))
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(activity, 10); setPadding(p, p, p, p)
            }
            val etText = EditText(activity).apply {
                hint = if (kind == "announce") "Mensaje en el chat" else "Comando (sin /)"
                setTextColor(activity.getColor(R.color.text_primary))
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(activity, 10); setPadding(p, p, p, p)
            }
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val p = Ui.dp(activity, 18)
                setPadding(p, Ui.dp(activity, 10), p, 0)
                addView(etName)
                addView(etWhen.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = Ui.dp(activity, 10)
                    }
                })
                if (kind == "announce" || kind == "command") {
                    addView(etText.apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = Ui.dp(activity, 10)
                        }
                    })
                }
                addView(TextView(activity).apply {
                    text = "Ejemplos: daily 04:00 · weekends 12:00 · every 30m · every 6h"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 11.5f
                    setPadding(0, Ui.dp(activity, 8), 0, 0)
                })
            }
            AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Nueva tarea ($kind)")
                .setView(box)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Añadir") { _, _ ->
                    val name = etName.text.toString().trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    val whenStr = etWhen.text.toString().trim()
                    val text = etText.text.toString().trim()
                    if (name.isEmpty() || whenStr.isEmpty()) {
                        Ui.toast(activity, "Falta el nombre o cuándo se ejecuta", long = true)
                        return@setPositiveButton
                    }
                    val cmd = when (kind) {
                        "restart", "backup" -> "soulshale schedule add $name $kind $whenStr"
                        else -> {
                            if (text.isEmpty()) {
                                Ui.toast(activity, if (kind == "announce") "Falta el mensaje del anuncio" else "Falta el comando", long = true)
                                return@setPositiveButton
                            }
                            "soulshale schedule add $name $kind \"$whenStr\" $text"
                        }
                    }
                    app.serverManager.runCommand(cfg.id, cmd) { fb ->
                        val (_, msg) = ServerManager.translateCommandFeedback(cmd, fb)
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        refreshList()
                    }
                }.show()
        }

        fun promptTaskAction(action: String, title: String) {
            if (!isOnline(cfg)) {
                Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                return
            }
            editDialog(title, "") { taskName ->
                if (taskName.isEmpty()) return@editDialog
                val cmd = "soulshale schedule $action $taskName"
                app.serverManager.runCommand(cfg.id, cmd) { fb ->
                    Toast.makeText(activity, fb.joinToString(" · ").ifBlank { "Hecho" }, Toast.LENGTH_LONG).show()
                    refreshList()
                }
            }
        }

        // Restart countdown section
        list.addView(Ui.navRow(
            activity,
            R.drawable.ic_clock,
            "Reiniciar servidor con aviso (60 s)",
            "Avisa por el chat, guarda el mundo y rearranca solo"
        ) {
            if (!isOnline(cfg)) {
                Toast.makeText(activity, "El servidor está detenido", Toast.LENGTH_SHORT).show()
                return@navRow
            }
            app.serverManager.runCommand(cfg.id, "soulshale restart 60 Reinicio programado por el administrador") { fb ->
                Toast.makeText(activity, fb.joinToString(" · ").ifBlank { "Cuenta atrás iniciada (60 s)" }, Toast.LENGTH_LONG).show()
            }
        })
        list.addView(Ui.divider(activity))
        list.addView(Ui.navRow(activity, R.drawable.ic_close, "Cancelar reinicio en curso") {
            if (!isOnline(cfg)) {
                Ui.toast(activity, "El servidor está detenido")
                return@navRow
            }
            app.serverManager.runCommand(cfg.id, "soulshale restart cancel") { fb ->
                Toast.makeText(activity, fb.joinToString(" · ").ifBlank { "Reinicio cancelado" }, Toast.LENGTH_SHORT).show()
            }
        })
        list.addView(Ui.divider(activity))

        // Add presets
        list.addView(Ui.navRow(activity, R.drawable.ic_clock, "+ Programar reinicio automático", "Ej. todos los días a las 04:00") {
            promptNewSchedule("restart")
        })
        list.addView(Ui.divider(activity))
        list.addView(Ui.navRow(activity, R.drawable.ic_database, "+ Programar copia de seguridad", "Ej. cada 6 horas") {
            promptNewSchedule("backup")
        })
        list.addView(Ui.divider(activity))
        list.addView(Ui.navRow(activity, R.drawable.ic_terminal, "+ Programar anuncio o comando", "Anuncio en chat o comando recurrente") {
            val opts = arrayOf("Anuncio en el chat", "Comando del servidor")
            AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Tipo de tarea")
                .setItems(opts) { _, i -> promptNewSchedule(if (i == 0) "announce" else "command") }
                .show()
        })
        list.addView(Ui.divider(activity))

        // Manage buttons
        list.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            val m = Ui.dp(activity, 16)
            setPadding(m, Ui.dp(activity, 10), m, Ui.dp(activity, 4))
            addView(actionBtn("Actualizar", primary = true) {
                if (isOnline(cfg)) refreshList() else Ui.toast(activity, "Inicia el servidor primero")
            }.apply {
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(actionBtn("Ejecutar") { promptTaskAction("run", "Nombre de la tarea a ejecutar ya") }.apply {
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = Ui.dp(activity, 6) }
            })
            addView(actionBtn("Pausar") {
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setItems(arrayOf("Pausar una tarea", "Reanudar una tarea pausada")) { _, i ->
                        if (i == 0) promptTaskAction("pause", "Nombre de la tarea a pausar")
                        else promptTaskAction("resume", "Nombre de la tarea a reanudar")
                    }.show()
            }.apply {
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = Ui.dp(activity, 6) }
            })
            addView(actionBtn("Eliminar") { promptTaskAction("remove", "Nombre de la tarea a eliminar") }.apply {
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = Ui.dp(activity, 6) }
            })
        })

        list.addView(consoleBox(
            scheduleOutput,
            if (isOnline(cfg)) "Pulsa «Actualizar» para ver las tareas programadas en Soulshale." else "Inicia el servidor para consultar o añadir tareas programadas."
        ))
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 4. PANEL WEB LOCAL EN EL WI-FI (con PIN)
    // -------------------------------------------------------------------------
    fun buildWebPanel(tel: DeviceTelemetry): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            val active = app.webPanel.isRunning()
            val port = app.webPanel.currentPort()
            val url = "http://${tel.localIp}:$port"
            val pin = app.prefs.webPanelPin

            list.addView(Ui.switchRow(
                activity,
                R.drawable.ic_wifi,
                "Panel web local",
                "Escuchando en $url",
                "Desactivado",
                active
            ) { on ->
                app.prefs.webPanelEnabled = on
                if (on) {
                    val ok = app.webPanel.start(app.prefs.webPanelPort)
                    app.prefs.webPanelEnabled = ok
                    Toast.makeText(
                        activity,
                        if (ok) "Panel web activo en http://${tel.localIp}:${app.webPanel.currentPort()}"
                        else "Error: ${app.webPanel.lastError}",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    app.webPanel.stop()
                    Toast.makeText(activity, "Panel web detenido", Toast.LENGTH_SHORT).show()
                }
                rebuild()
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_link,
                "Dirección en tu Wi-Fi",
                if (active) url else "$url (inactivo)",
                trailingText = "Copiar",
                showChevron = false,
                monoSubtitle = true
            ) {
                Ui.copyToClipboard(activity, "Panel web local", url)
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_lock,
                "PIN de acceso",
                "Necesario para entrar desde el navegador del PC",
                trailingText = pin,
                showChevron = true
            ) {
                val opts = arrayOf("Copiar PIN ($pin)", "Cambiar PIN manualmente", "Generar PIN aleatorio nuevo")
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("PIN del panel web")
                    .setItems(opts) { _, i ->
                        when (i) {
                            0 -> Ui.copyToClipboard(activity, "PIN JS-Craft", pin)
                            1 -> editDialog("Nuevo PIN (4 a 10 dígitos)", pin, numeric = true) { v ->
                                if (v.length in 4..10) {
                                    app.prefs.webPanelPin = v
                                    app.webPanel.clearSessions()
                                    Toast.makeText(activity, "PIN actualizado (sesiones cerradas)", Toast.LENGTH_SHORT).show()
                                    rebuild()
                                } else {
                                    Toast.makeText(activity, "Usa entre 4 y 10 dígitos", Toast.LENGTH_SHORT).show()
                                }
                            }
                            2 -> {
                                val nextPin = String.format(Locale.US, "%06d", SecureRandom().nextInt(1_000_000))
                                app.prefs.webPanelPin = nextPin
                                app.webPanel.clearSessions()
                                Toast.makeText(activity, "Nuevo PIN: $nextPin", Toast.LENGTH_SHORT).show()
                                rebuild()
                            }
                        }
                    }.show()
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_database,
                "Puerto HTTP local",
                "Solo accesible desde dispositivos en tu mismo Wi-Fi",
                trailingText = app.prefs.webPanelPort.toString()
            ) {
                editDialog("Puerto del panel web (1024 a 65535)", app.prefs.webPanelPort.toString(), numeric = true) { v ->
                    v.toIntOrNull()?.coerceIn(1024, 65535)?.let { newPort ->
                        if (newPort in app.repository.usedPorts()) return@editDialog Ui.toast(activity, "El puerto $newPort es el de un servidor", long = true)
                        val previous = app.prefs.webPanelPort
                        app.prefs.webPanelPort = newPort
                        if (app.webPanel.isRunning() && !app.webPanel.start(newPort)) {
                            Ui.toast(activity, "El puerto $newPort no se puede usar (${app.webPanel.lastError}). Sigue en $previous", long = true)
                            app.prefs.webPanelPort = previous
                            app.webPanel.start(previous)
                        }
                        rebuild()
                    }
                }
            })
            list.addView(Ui.divider(activity))

            if (active) {
                list.addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 18), Ui.dp(activity, 16), Ui.dp(activity, 16))
                    addView(QrCodeView(activity).apply {
                        val sz = Ui.dp(activity, 180)
                        layoutParams = LinearLayout.LayoutParams(sz, sz)
                        setContent(url)
                    })
                    addView(TextView(activity).apply {
                        text = "Abre $url en el navegador de tu PC (o escanea el QR) e introduce el PIN $pin."
                        setTextColor(activity.getColor(R.color.text_secondary))
                        textSize = 12.5f
                        gravity = Gravity.CENTER
                        setPadding(Ui.dp(activity, 12), Ui.dp(activity, 12), Ui.dp(activity, 12), 0)
                    })
                })
            }
        }

        rebuild()
        return wrapScroll(list)
    }

    /** Volver a uno de los mundos que se cambiaron por otro, o borrarlos todos. */
    private fun previousWorlds(cfg: ServerConfig, fmtSize: (Long) -> String, rebuild: () -> Unit) {
        val worlds = app.repository.listPreviousWorlds(cfg.id)
        val fmt = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
        val names = worlds.map { w -> w.name.removePrefix(ServerRepository.PREVIOUS_PREFIX).toLongOrNull()?.let { "Hasta el ${fmt.format(Date(it * 1000))}" } ?: w.name }
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Mundos anteriores: toca uno para volver a él")
            .setItems(names.toTypedArray()) { _, i ->
                Ui.confirm(activity, "Volver a este mundo", "${names[i]}. El de ahora pasa a «Mundos anteriores», así que puedes deshacerlo.", "Volver") {
                    Ui.work(activity, "Cambiando de mundo", { app.repository.returnToWorld(cfg.id, worlds[i]) }) { (_, msg) ->
                        Ui.toast(activity, msg, long = true)
                        rebuild()
                    }
                }
            }
            .setNegativeButton("Cerrar", null)
            .setNeutralButton("Borrar todos") { _, _ ->
                Ui.confirm(activity, "Borrar mundos anteriores", "Se borran para siempre. El mundo actual no se toca.", "Borrar") {
                    Ui.work(activity, "Borrando mundos anteriores", { app.repository.deletePreviousWorlds(cfg.id) }) { freed ->
                        Ui.toast(activity, "Liberados ${fmtSize(freed)}")
                        rebuild()
                    }
                }
            }
            .show()
    }

    // -------------------------------------------------------------------------
    // 5. ALMACENAMIENTO Y LIMPIEZA (logs, backups, mundo, caché)
    // -------------------------------------------------------------------------
    fun buildStorage(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun fmtSize(bytes: Long): String {
            return when {
                bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
                bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
                bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
                else -> "$bytes B"
            }
        }

        fun render(s: dev.jowy05.jscraft.model.StorageBreakdown, rebuild: () -> Unit) {
            list.removeAllViews()
            val totalServer = s.worldBytes + s.previousWorldsBytes + s.backupsBytes + s.logsBytes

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
                    text = "Espacio usado por «${cfg.name}»"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13f
                })
                addView(TextView(activity).apply {
                    text = fmtSize(totalServer)
                    setTextColor(activity.getColor(R.color.text_primary))
                    textSize = 28f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 2))
                })
                addView(TextView(activity).apply {
                    text = "Espacio libre en el teléfono: ${fmtSize(s.deviceFreeBytes)}"
                    setTextColor(activity.getColor(R.color.status_online))
                    textSize = 12.5f
                    typeface = Typeface.MONOSPACE
                })
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(activity, R.drawable.ic_world, "Mundo (world/)", "Chunks, entidades y datos de jugadores", trailingText = fmtSize(s.worldBytes), showChevron = false) {})
            list.addView(Ui.divider(activity))
            if (s.previousWorldsCount > 0) {
                list.addView(Ui.navRow(
                    activity,
                    R.drawable.ic_world,
                    "Mundos anteriores",
                    "Lo que había antes de importar otro mundo o de restaurar una copia (${s.previousWorldsCount})",
                    trailingText = fmtSize(s.previousWorldsBytes)
                ) {
                    previousWorlds(cfg, ::fmtSize, rebuild)
                })
                list.addView(Ui.divider(activity))
            }
            list.addView(Ui.navRow(activity, R.drawable.ic_database, "Copias de seguridad", if (s.backupCount == 1) "1 copia guardada" else "${s.backupCount} copias guardadas", trailingText = fmtSize(s.backupsBytes), showChevron = false) {})
            list.addView(Ui.divider(activity))
            list.addView(Ui.navRow(activity, R.drawable.ic_terminal, "Registros (logs/)", "${s.logCount} archivos de log", trailingText = fmtSize(s.logsBytes), showChevron = false) {})
            list.addView(Ui.divider(activity))
            if (cfg.kind != ServerKind.MODS) {
                list.addView(Ui.navRow(activity, R.drawable.ic_server_stack, "Caché Vanilla compartida", "Se comparte entre todos tus servidores", trailingText = fmtSize(s.sharedCacheBytes), showChevron = false) {})
                list.addView(Ui.divider(activity))
            }

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_terminal,
                "Limpiar logs antiguos",
                "Elimina logs comprimidos antiguos y mantiene latest.log"
            ) {
                val freed = app.repository.cleanOldLogs(cfg.id)
                Toast.makeText(activity, if (freed > 0) "Liberados ${fmtSize(freed)} de logs" else "No hay logs antiguos que limpiar", Toast.LENGTH_SHORT).show()
                rebuild()
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_database,
                "Limpiar copias antiguas",
                "Conserva solo las últimas copias más recientes"
            ) {
                if (app.repository.isServerActive(cfg.id)) {
                    Toast.makeText(activity, "Detén el servidor para limpiar copias con seguridad", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                val opts = arrayOf("Mantener las últimas 3 copias", "Mantener las últimas 5 copias", "Mantener solo la última copia")
                val keeps = intArrayOf(3, 5, 1)
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Limpiar copias antiguas")
                    .setItems(opts) { _, i ->
                        Ui.work(activity, "Limpiando copias", { app.repository.pruneOldBackups(cfg.id, keeps[i]) }) { (count, freed) ->
                            Ui.toast(
                                activity,
                                if (count > 0) "Eliminadas $count copias (${fmtSize(freed)} liberados)" else "No sobran copias que eliminar",
                                long = true
                            )
                            rebuild()
                        }
                    }.show()
            })
            list.addView(Ui.divider(activity))
        }

        fun load() {
            // Recorrer un mundo grande tarda: nunca en el hilo principal.
            if (list.childCount == 0) {
                list.addView(TextView(activity).apply {
                    text = "Calculando espacio…"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 18), Ui.dp(activity, 16), Ui.dp(activity, 18))
                })
            }
            Thread {
                val s = app.repository.storageBreakdown(cfg.id)
                activity.runOnUiThread { if (Ui.alive(activity)) render(s) { load() } }
            }.start()
        }

        load()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 6. MANTENIMIENTO, ESCUDO PÁNICO, LIMPIEZA SEGURA Y WORLDBORDER
    // -------------------------------------------------------------------------
    fun buildMaintenance(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            val curState = app.serverManager.getState(cfg.id)
            val panicOn = curState.panicModeActive

            // 1. Panic / Anti-Grief Shield Card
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
                    text = if (panicOn) "MODO PÁNICO ACTIVO" else "Escudo Anti-Grief (Modo Pánico)"
                    setTextColor(activity.getColor(if (panicOn) R.color.status_danger else R.color.text_primary))
                    textSize = 16.5f
                    setTypeface(null, Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    text = if (panicOn) {
                        "Whitelist activada y jugadores sin OP en modo Aventura, también los que entren ahora. Sigue activo aunque el servidor se reinicie."
                    } else {
                        "En 1 toque: activa whitelist, pone a los no-OP en modo Aventura, avisa en el chat y crea una copia de seguridad inmediata."
                    }
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 12.5f
                    setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 12))
                })
                addView(actionBtn(
                    if (panicOn) "Desactivar modo pánico" else "Activar Modo Pánico ahora",
                    primary = !panicOn
                ) {
                    if (!isOnline(cfg) && !panicOn) {
                        Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                        return@actionBtn
                    }
                    if (!panicOn) {
                        Toast.makeText(activity, "Activando escudo anti-grief y copia…", Toast.LENGTH_SHORT).show()
                        app.serverManager.activatePanicMode(cfg.id) { _, msg ->
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                            rebuild()
                        }
                    } else {
                        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                            .setTitle("Desactivar modo pánico")
                            .setMessage(
                                "Cada jugador recuperará el modo de juego que tenía (los desconectados, al volver a entrar). ¿Qué quieres hacer con la lista blanca?" +
                                    if (cfg.outside == OutsideAccess.HOME) "" else "\n\nEste servidor está abierto a internet: mejor déjala puesta."
                            )
                            .setNegativeButton("Cancelar", null)
                            .setNeutralButton("Mantener whitelist ON") { _, _ ->
                                app.serverManager.deactivatePanicMode(cfg.id, disableWhitelist = false) { _, msg ->
                                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                                    rebuild()
                                }
                            }
                            .setPositiveButton("Abrir (whitelist OFF)") { _, _ ->
                                app.serverManager.deactivatePanicMode(cfg.id, disableWhitelist = true) { _, msg ->
                                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                                    rebuild()
                                }
                            }.show()
                    }
                }.apply {
                    if (panicOn) setTextColor(activity.getColor(R.color.status_danger))
                })
            })
            list.addView(Ui.divider(activity))

            // 2. Safe lag cleanup actions
            list.addView(TextView(activity).apply {
                text = "Limpieza rápida de lag"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 4))
            })
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_sliders,
                "Limpiar ítems del suelo (aviso 10 s)",
                "Avisa a todos en el chat y borra los objetos tirados tras 10 s",
                trailingText = "10 s"
            ) {
                if (!isOnline(cfg)) {
                    Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                app.serverManager.cleanGroundItemsWithCountdown(cfg.id) { _, msg ->
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_shield,
                "Limpiar mobs hostiles",
                "Elimina zombies, creepers, esqueletos… (respeta aldeanos y mascotas)"
            ) {
                if (!isOnline(cfg)) {
                    Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                app.serverManager.cleanHostileMobs(cfg.id) { _, msg ->
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            })
            list.addView(Ui.divider(activity))

            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_users,
                "Curar y alimentar a todos",
                "Restaura vida y barra de hambre a todos los jugadores conectados"
            ) {
                if (!isOnline(cfg)) {
                    Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                app.serverManager.healAllPlayers(cfg.id) { _, msg ->
                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                }
            })
            list.addView(Ui.divider(activity))

            // 3. WorldBorder manager
            list.addView(TextView(activity).apply {
                text = "Borde del mundo (/worldborder)"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 6))
            })
            val presetsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, 0, m, Ui.dp(activity, 6))
                val sizes = listOf("1000" to "1000", "2000" to "2000", "4000" to "4000", "10k" to "10000", "Libre" to "59999968")
                for ((idx, pair) in sizes.withIndex()) {
                    addView(actionBtn(pair.first) {
                        if (!isOnline(cfg)) {
                            Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                            return@actionBtn
                        }
                        val apply = {
                            app.serverManager.runCommand(cfg.id, "worldborder set ${pair.second}") { fb ->
                                worldBorderOutput = fb.joinToString("\n").ifBlank { "Borde ajustado a ${pair.second} bloques." }
                                Toast.makeText(activity, worldBorderOutput, Toast.LENGTH_SHORT).show()
                                rebuild()
                            }
                        }
                        if (pair.first == "Libre") {
                            apply()
                        } else {
                            Ui.confirm(activity, "Borde de ${pair.second} bloques", "Quien esté fuera de ese borde empezará a recibir daño, y sus construcciones quedarán inaccesibles.", "Aplicar") { apply() }
                        }
                    }.apply {
                        textSize = 12f
                        val pv = Ui.dp(activity, 9)
                        setPadding(Ui.dp(activity, 4), pv, Ui.dp(activity, 4), pv)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 5)
                        }
                    })
                }
            }
            list.addView(presetsRow)

            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 4), m, Ui.dp(activity, 4))
                addView(actionBtn("Consultar actual") {
                    if (!isOnline(cfg)) {
                        Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                        return@actionBtn
                    }
                    app.serverManager.runCommand(cfg.id, "worldborder get") { fb ->
                        worldBorderOutput = fb.joinToString("\n").ifBlank { "Consulta enviada." }
                        rebuild()
                    }
                }.apply {
                    textSize = 12.5f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(actionBtn("Centrar en 0, 0") {
                    if (!isOnline(cfg)) {
                        Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                        return@actionBtn
                    }
                    app.serverManager.runCommand(cfg.id, "worldborder center 0 0") { fb ->
                        worldBorderOutput = fb.joinToString("\n").ifBlank { "Borde centrado en (0, 0)." }
                        Toast.makeText(activity, worldBorderOutput, Toast.LENGTH_SHORT).show()
                        rebuild()
                    }
                }.apply {
                    textSize = 12.5f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = Ui.dp(activity, 8)
                    }
                })
            })
            list.addView(consoleBox(worldBorderOutput, "Limitar el borde del mundo (ej. 2000 o 4000 bloques) evita que el mapa crezca demasiado y mantiene fluida la RAM del móvil."))
            list.addView(Ui.divider(activity))

            // 4. Optional Shutdown Timer / Idle Shutdown (OFF by default!)
            list.addView(TextView(activity).apply {
                text = "Temporizador de apagado (desactivado por defecto)"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 6))
            })
            val remFixedMin = if (curState.shutdownAtMs > System.currentTimeMillis()) {
                ((curState.shutdownAtMs - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(1)
            } else 0
            val timerStatusText = when {
                remFixedMin > 0 -> "Apagado programado activo: quedan ~$remFixedMin min (con avisos en el chat)"
                else -> "Desactivado · el servidor seguirá encendido hasta que lo detengas"
            }
            list.addView(TextView(activity).apply {
                text = timerStatusText
                setTextColor(activity.getColor(if (remFixedMin > 0) R.color.status_starting else R.color.text_tertiary))
                textSize = 12.5f
                setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), Ui.dp(activity, 8))
            })
            val timerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, 0, m, Ui.dp(activity, 8))
                val opts = listOf("30m" to 30, "1h" to 60, "2h" to 120, "3h" to 180, "Off" to 0)
                for ((idx, pair) in opts.withIndex()) {
                    addView(actionBtn(pair.first, primary = (pair.second == 0 && remFixedMin == 0)) {
                        if (!isOnline(cfg)) {
                            Toast.makeText(activity, "Inicia el servidor para activar el temporizador", Toast.LENGTH_SHORT).show()
                            return@actionBtn
                        }
                        val applied = app.serverManager.setShutdownTimer(cfg.id, pair.second)
                        Toast.makeText(
                            activity,
                            if (!applied) "El servidor ya no está en marcha" else if (pair.second > 0) "Apagado programado en ${pair.first}" else "Temporizador cancelado",
                            Toast.LENGTH_SHORT
                        ).show()
                        rebuild()
                    }.apply {
                        textSize = 12.5f
                        val pv = Ui.dp(activity, 9)
                        setPadding(Ui.dp(activity, 4), pv, Ui.dp(activity, 4), pv)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 5)
                        }
                    })
                }
            }
            list.addView(timerRow)
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_clock,
                "Apagar cuando se vayan todos",
                if (curState.idleShutdownMinutes > 0) "Guardará y apagará tras ${curState.idleShutdownMinutes} min sin jugadores"
                else "Desactivado (no viene activado por defecto)",
                trailingText = if (curState.idleShutdownMinutes > 0) "${curState.idleShutdownMinutes} min" else "Off"
            ) {
                if (!isOnline(cfg)) {
                    Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                    return@navRow
                }
                val labels = arrayOf("Desactivado", "Tras 15 min vacío", "Tras 30 min vacío", "Tras 60 min vacío")
                val vals = intArrayOf(0, 15, 30, 60)
                AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Apagar si se queda vacío")
                    .setItems(labels) { _, i ->
                        val applied = app.serverManager.setIdleShutdownTimer(cfg.id, vals[i])
                        Toast.makeText(activity, if (!applied) "El servidor ya no está en marcha" else if (vals[i] > 0) "Se apagará tras ${vals[i]} min vacío" else "Apagado por inactividad desactivado", Toast.LENGTH_SHORT).show()
                        rebuild()
                    }.show()
            })
            list.addView(Ui.divider(activity))

            // 5. Quick server rotation
            list.addView(Ui.navRow(
                activity,
                R.drawable.ic_server_stack,
                "Rotar a otro servidor",
                "Guarda y detiene este mundo para iniciar otro en 1 toque"
            ) {
                activity.promptSwitchServer()
            })
            list.addView(Ui.divider(activity))
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 7. TEST DE SALUD / DIAGNÓSTICO RÁPIDO EN 1 TOQUE
    // -------------------------------------------------------------------------
    fun buildHealthCheck(cfg: ServerConfig, state: ServerRuntimeState, tel: DeviceTelemetry): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun renderChecks(items: List<HealthCheckItem>, loading: Boolean) {
            list.removeAllViews()
            val errCount = items.count { it.status == HealthStatus.ERROR }
            val warnCount = items.count { it.status == HealthStatus.WARN }
            val headline = when {
                loading -> "Analizando teléfono y red…"
                errCount > 0 -> "$errCount problema(s) detectado(s)"
                warnCount > 0 -> "Todo operativo · $warnCount aviso(s)"
                else -> "Todo listo para jugar"
            }
            val headColor = when {
                loading -> R.color.accent
                errCount > 0 -> R.color.status_danger
                warnCount > 0 -> R.color.status_starting
                else -> R.color.status_online
            }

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
                    text = "Diagnóstico de «${cfg.name}»"
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13f
                })
                addView(TextView(activity).apply {
                    text = headline
                    setTextColor(activity.getColor(headColor))
                    textSize = 21f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 10))
                })
                addView(actionBtn(if (loading) "Comprobando…" else "Repetir diagnóstico", primary = !loading) {
                    if (!loading) {
                        renderChecks(emptyList(), loading = true)
                        app.serverManager.runHealthDiagnostics(cfg.id) { fresh ->
                            if (Ui.alive(activity)) renderChecks(fresh, loading = false)
                        }
                    }
                })
            })
            list.addView(Ui.divider(activity))

            for (item in items) {
                val badgeText = when (item.status) {
                    HealthStatus.OK -> "OK"
                    HealthStatus.WARN -> "Aviso"
                    HealthStatus.ERROR -> "Error"
                }
                val badgeColor = when (item.status) {
                    HealthStatus.OK -> R.color.status_online
                    HealthStatus.WARN -> R.color.status_starting
                    HealthStatus.ERROR -> R.color.status_danger
                }
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_row_ripple)
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 13), Ui.dp(activity, 16), Ui.dp(activity, 13))
                    if (item.title.contains("Estabilidad") && item.status != HealthStatus.OK) {
                        setOnClickListener { activity.openSubPage(ServerDetailActivity.SubPage.KIOSK) }
                    } else if (item.title.contains("desde fuera") && item.status != HealthStatus.OK) {
                        setOnClickListener { activity.openSubPage(ServerDetailActivity.SubPage.CONNECTION) }
                    }
                    addView(View(activity).apply {
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 9), Ui.dp(activity, 9)).apply {
                            marginEnd = Ui.dp(activity, 12)
                        }
                        setBackgroundResource(
                            when (item.status) {
                                HealthStatus.OK -> R.drawable.dot_online
                                HealthStatus.WARN -> R.drawable.dot_starting
                                HealthStatus.ERROR -> R.drawable.dot_error
                            }
                        )
                    })
                    addView(LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        addView(TextView(activity).apply {
                            text = item.title
                            setTextColor(activity.getColor(R.color.text_primary))
                            textSize = 14.5f
                        })
                        addView(TextView(activity).apply {
                            text = item.detail
                            setTextColor(activity.getColor(R.color.text_secondary))
                            textSize = 12f
                            setPadding(0, Ui.dp(activity, 2), 0, 0)
                        })
                    })
                    addView(TextView(activity).apply {
                        text = badgeText
                        setTextColor(activity.getColor(badgeColor))
                        textSize = 12.5f
                        setTypeface(null, Typeface.BOLD)
                        setPadding(Ui.dp(activity, 10), 0, 0, 0)
                    })
                }
                list.addView(row)
                list.addView(Ui.divider(activity))
            }
        }

        // Siempre se repite al entrar: antes enseñaba el resultado viejo, incluso de otro servidor.
        renderChecks(emptyList(), loading = true)
        app.serverManager.runHealthDiagnostics(cfg.id) { fresh ->
            if (Ui.alive(activity)) renderChecks(fresh, loading = false)
        }
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 8. SALÓN DE LA FAMA (estadísticas Vanilla desde world/players/stats/)
    // -------------------------------------------------------------------------
    fun buildHallOfFame(cfg: ServerConfig): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            val raw = WorldStatsReader.loadHallOfFame(
                app.repository.serverDir(cfg.id),
                app.repository.loadKnownPlayerUuids(cfg.id)
            )
            val sorted = when (hofSortMode) {
                "blocks" -> raw.sortedByDescending { it.blocksMined }
                "diamonds" -> raw.sortedByDescending { it.diamondsMined }
                "mobs" -> raw.sortedByDescending { it.mobKills }
                "dist" -> raw.sortedByDescending { it.distanceMeters }
                else -> raw.sortedByDescending { it.playTimeMinutes }
            }

            // Sort chips
            val chipsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 12), m, Ui.dp(activity, 10))
                val tabs = listOf(
                    "time" to "Tiempo",
                    "blocks" to "Bloques",
                    "diamonds" to "Diam.",
                    "mobs" to "Mobs",
                    "dist" to "Dist."
                )
                for ((idx, pair) in tabs.withIndex()) {
                    addView(actionBtn(pair.second, primary = hofSortMode == pair.first) {
                        hofSortMode = pair.first
                        rebuild()
                    }.apply {
                        textSize = 11.5f
                        val pv = Ui.dp(activity, 8)
                        setPadding(Ui.dp(activity, 4), pv, Ui.dp(activity, 4), pv)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 5)
                        }
                    })
                }
            }
            list.addView(chipsRow)
            list.addView(Ui.divider(activity))

            if (sorted.isEmpty()) {
                list.addView(TextView(activity).apply {
                    text = "Todavía no hay estadísticas guardadas en este mundo.\n\nEn cuanto los jugadores entren y el mundo guarde, aparecerán aquí sus horas jugadas, bloques picados, diamantes, mobs y distancia recorrida sin gastar RAM del servidor."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13.5f
                    setPadding(Ui.dp(activity, 18), Ui.dp(activity, 24), Ui.dp(activity, 18), Ui.dp(activity, 16))
                })
                return
            }

            for ((idx, p) in sorted.withIndex()) {
                val highlight = when (hofSortMode) {
                    "blocks" -> "${p.blocksMined} blq"
                    "diamonds" -> "${p.diamondsMined} diam"
                    "mobs" -> "${p.mobKills} mobs"
                    "dist" -> WorldStatsReader.formatDistance(p.distanceMeters)
                    else -> WorldStatsReader.formatPlayTime(p.playTimeMinutes)
                }
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 12), Ui.dp(activity, 16), Ui.dp(activity, 12))
                    addView(TextView(activity).apply {
                        text = "#${idx + 1}"
                        setTextColor(activity.getColor(if (idx == 0) R.color.status_starting else R.color.text_tertiary))
                        textSize = 14f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        layoutParams = LinearLayout.LayoutParams(Ui.dp(activity, 30), ViewGroup.LayoutParams.WRAP_CONTENT)
                    })
                    addView(PlayerAvatarView(activity).apply {
                        setPlayerName(p.name)
                        val sz = Ui.dp(activity, 34)
                        layoutParams = LinearLayout.LayoutParams(sz, sz).apply { marginEnd = Ui.dp(activity, 12) }
                    })
                    addView(LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        addView(TextView(activity).apply {
                            text = p.name
                            setTextColor(activity.getColor(R.color.text_primary))
                            textSize = 15f
                            setTypeface(null, Typeface.BOLD)
                        })
                        addView(TextView(activity).apply {
                            text = "${WorldStatsReader.formatPlayTime(p.playTimeMinutes)} · ${p.blocksMined} bloques · ${p.diamondsMined} diam. · ${p.mobKills} mobs · ${p.deaths} muertes · ${WorldStatsReader.formatDistance(p.distanceMeters)}"
                            setTextColor(activity.getColor(R.color.text_secondary))
                            textSize = 11.5f
                            typeface = Typeface.MONOSPACE
                        })
                    })
                    addView(TextView(activity).apply {
                        text = highlight
                        setTextColor(activity.getColor(R.color.accent))
                        textSize = 13f
                        setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                        setPadding(Ui.dp(activity, 8), 0, 0, 0)
                    })
                }
                list.addView(row)
                list.addView(Ui.divider(activity))
            }
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 9. WAYPOINTS / PUNTOS DE INTERÉS (TP en 1 toque + pines en Radar 2D)
    // -------------------------------------------------------------------------
    fun buildWaypoints(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun promptManualWaypoint(onSaved: () -> Unit) {
            val etName = EditText(activity).apply {
                hint = "Nombre (ej. Aldea Spawn, Portal End)"
                setTextColor(activity.getColor(R.color.text_primary))
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(activity, 10); setPadding(p, p, p, p)
            }
            val etCoords = EditText(activity).apply {
                hint = "Coordenadas X Y Z (ej. 120 72 -45)"
                setTextColor(activity.getColor(R.color.text_primary))
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(activity, 10); setPadding(p, p, p, p)
            }
            var dim = "overworld"
            val tvDim = TextView(activity).apply {
                text = "Dimensión: Overworld (toca para cambiar)"
                setTextColor(activity.getColor(R.color.accent))
                textSize = 13f
                setPadding(0, Ui.dp(activity, 10), 0, 0)
                setOnClickListener {
                    dim = when (dim) {
                        "overworld" -> "the_nether"
                        "the_nether" -> "the_end"
                        else -> "overworld"
                    }
                    text = "Dimensión: ${when (dim) { "the_nether" -> "Nether"; "the_end" -> "The End"; else -> "Overworld" }} (toca para cambiar)"
                }
            }
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(activity, 20), Ui.dp(activity, 10), Ui.dp(activity, 20), 0)
                addView(etName)
                addView(etCoords.apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = Ui.dp(activity, 10)
                    }
                })
                addView(tvDim)
            }
            AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Nuevo Waypoint")
                .setView(box)
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Guardar") { _, _ ->
                    val name = etName.text.toString().trim()
                    val pos = ServerManager.parseCoordinates(etCoords.text.toString())
                    if (name.isEmpty() || pos == null) {
                        Ui.toast(activity, "Hace falta un nombre y 3 números: X Y Z (ej. 120 72 -45)", long = true)
                        return@setPositiveButton
                    }
                    val (x, y, z) = pos
                    app.repository.saveWaypoint(cfg.id, Waypoint(UUID.randomUUID().toString().take(8), name, x, y, z, dim))
                    Toast.makeText(activity, "Waypoint «$name» guardado", Toast.LENGTH_SHORT).show()
                    onSaved()
                }.show()
        }

        fun promptCaptureFromPlayer(onSaved: () -> Unit) {
            val players = app.serverManager.getState(cfg.id).onlinePlayers
            if (!isOnline(cfg) || players.isEmpty()) {
                Toast.makeText(activity, "Hace falta al menos 1 jugador conectado para capturar su posición", Toast.LENGTH_LONG).show()
                return
            }
            val arr = players.toTypedArray()
            AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("¿De qué jugador guardar posición?")
                .setItems(arr) { _, i ->
                    val player = arr[i]
                    editDialog("Nombre del Waypoint", "Base de $player") { wpName ->
                        if (wpName.isEmpty()) return@editDialog
                        app.serverManager.capturePlayerWaypoint(cfg.id, player, wpName) { _, msg, _ ->
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                            onSaved()
                        }
                    }
                }.show()
        }

        fun rebuild() {
            list.removeAllViews()
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 14), m, Ui.dp(activity, 10))
                addView(actionBtn("Capturar jugador", primary = true) { promptCaptureFromPlayer { rebuild() } }.apply {
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(actionBtn("+ Manual") { promptManualWaypoint { rebuild() } }.apply {
                    textSize = 13f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = Ui.dp(activity, 8)
                    }
                })
            })
            list.addView(TextView(activity).apply {
                text = "Los waypoints aparecen también marcados con ◆ en el Radar 2D del Panel Web Local."
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 12f
                setPadding(Ui.dp(activity, 16), 0, Ui.dp(activity, 16), Ui.dp(activity, 10))
            })
            list.addView(Ui.divider(activity))

            val wps = app.repository.listWaypoints(cfg.id)
            if (wps.isEmpty()) {
                list.addView(TextView(activity).apply {
                    text = "Aún no has guardado ningún punto de interés en «${cfg.name}»."
                    setTextColor(activity.getColor(R.color.text_tertiary))
                    textSize = 13.5f
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 20), Ui.dp(activity, 16), Ui.dp(activity, 16))
                })
                return
            }

            for (wp in wps) {
                val dimLabel = when (ServerManager.normalizeDimension(wp.dimension)) {
                    "the_nether" -> "Nether"
                    "the_end" -> "The End"
                    else -> "Overworld"
                }
                list.addView(Ui.navRow(
                    activity,
                    R.drawable.ic_globe,
                    wp.name,
                    "X: ${wp.x}  Y: ${wp.y}  Z: ${wp.z} · $dimLabel",
                    trailingText = "TP",
                    monoSubtitle = true
                ) {
                    val actions = arrayOf("TP a un jugador aquí…", "TP a todos (@a) aquí", "Copiar coordenadas", "Eliminar waypoint")
                    AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("${wp.name} (${wp.x}, ${wp.y}, ${wp.z})")
                        .setItems(actions) { _, idx ->
                            when (idx) {
                                0 -> {
                                    val players = app.serverManager.getState(cfg.id).onlinePlayers
                                    if (!isOnline(cfg) || players.isEmpty()) {
                                        Toast.makeText(activity, "No hay jugadores conectados", Toast.LENGTH_SHORT).show()
                                    } else {
                                        val pArr = players.toTypedArray()
                                        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                                            .setTitle("¿Quién va a «${wp.name}»?")
                                            .setItems(pArr) { _, pi ->
                                                app.serverManager.teleportToWaypoint(cfg.id, pArr[pi], wp) { _, msg ->
                                                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            }.show()
                                    }
                                }
                                1 -> app.serverManager.teleportToWaypoint(cfg.id, "@a", wp) { _, msg ->
                                    Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                                }
                                2 -> Ui.copyToClipboard(activity, wp.name, "${wp.x} ${wp.y} ${wp.z}")
                                3 -> {
                                    Ui.confirm(activity, "Eliminar «${wp.name}»", "Se perderán sus coordenadas.", "Eliminar") {
                                        app.repository.deleteWaypoint(cfg.id, wp.id)
                                        Ui.toast(activity, "Waypoint eliminado")
                                        rebuild()
                                    }
                                }
                            }
                        }.show()
                })
                list.addView(Ui.divider(activity))
            }
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 10. HISTÓRICO 24h / 7d (TPS, Temp, RAM, Batería % y Consumo mA / W)
    // -------------------------------------------------------------------------
    fun buildHistory(cfg: ServerConfig): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            val samples = app.historyStore.query(historyHours, serverIdFilter = cfg.id)
            val summary = TelemetryHistoryStore.summarize(samples, app.prefs.electricityPriceEurKwh.toDouble())

            // Range switch: 24h | 7 días
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 12), m, Ui.dp(activity, 8))
                addView(actionBtn("Últimas 24 h", primary = historyHours == 24) {
                    historyHours = 24; rebuild()
                }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                addView(actionBtn("Últimos 7 días", primary = historyHours == 168) {
                    historyHours = 168; rebuild()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = Ui.dp(activity, 8)
                    }
                })
            })

            // Metric selector (2 crisp rows of 3)
            val metricsRow1 = listOf("tps" to "TPS", "temp" to "Temp °C", "ram" to "RAM MB")
            val metricsRow2 = listOf("batt" to "Batería %", "ma" to "Consumo mA", "w" to "Enchufe W")
            for (rowPairs in listOf(metricsRow1, metricsRow2)) {
                list.addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    val m = Ui.dp(activity, 16)
                    setPadding(m, 0, m, Ui.dp(activity, 6))
                    for ((idx, pair) in rowPairs.withIndex()) {
                        addView(actionBtn(pair.second, primary = historyMetric == pair.first) {
                            historyMetric = pair.first; rebuild()
                        }.apply {
                            textSize = 12f
                            val pv = Ui.dp(activity, 8)
                            setPadding(Ui.dp(activity, 4), pv, Ui.dp(activity, 4), pv)
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (idx > 0) marginStart = Ui.dp(activity, 6)
                            }
                        })
                    }
                })
            }

            // Native chart view
            val chart = HistoryChartView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 185)).apply {
                    val m = Ui.dp(activity, 16)
                    setMargins(m, Ui.dp(activity, 6), m, Ui.dp(activity, 12))
                }
            }
            val (pts, color, unit, minO, maxO) = when (historyMetric) {
                "temp" -> listOf(samples.map { it.timestampMs to it.tempC }, 0xFFE6C16C.toInt(), "°C", null, null)
                "ram" -> listOf(samples.map { it.timestampMs to it.serverRamMb.toFloat() }, 0xFFC7B3E6.toInt(), "MB", 0f, null)
                "batt" -> listOf(samples.map { it.timestampMs to it.batteryPct.toFloat() }, 0xFF5CD673.toInt(), "%", 0f, 100f)
                "ma" -> listOf(samples.map { it.timestampMs to it.drawMa.toFloat() }, 0xFFFF8B6B.toInt(), "mA", 0f, null)
                "w" -> listOf(samples.map { it.timestampMs to it.wallWatts }, 0xFFB7A3E3.toInt(), "W", 0f, null)
                else -> listOf(samples.map { it.timestampMs to it.tps }, 0xFF5CD673.toInt(), "TPS", 0f, 20f)
            }
            @Suppress("UNCHECKED_CAST")
            chart.setData(pts as List<Pair<Long, Float>>, color as Int, unit as String, minO as Float?, maxO as Float?)
            list.addView(chart)
            list.addView(Ui.divider(activity))

            fun row(icon: Int, title: String, sub: String, trailing: String) {
                list.addView(Ui.navRow(activity, icon, title, sub, trailingText = trailing, showChevron = false) {})
                list.addView(Ui.divider(activity))
            }

            if (summary.sampleCount == 0) {
                list.addView(TextView(activity).apply {
                    text = "Sin muestras todavía para este rango. El histórico guarda automáticamente una muestra cada 5 min mientras el servidor está encendido."
                    setTextColor(activity.getColor(R.color.text_secondary))
                    textSize = 13f
                    setPadding(Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16))
                })
            } else {
                row(
                    R.drawable.ic_sliders,
                    "TPS y jugadores",
                    String.format(Locale.US, "Mínimo: %.1f TPS · Pico jugadores: %d · %d muestras", summary.minTps, summary.maxPlayers, summary.sampleCount),
                    String.format(Locale.US, "%.1f TPS", summary.avgTps)
                )
                row(
                    R.drawable.ic_warning,
                    "Retrasos",
                    when {
                        summary.lags < 0 -> "Se cuentan desde la versión 0.6.3"
                        summary.lags == 0 -> "Ningún parón de más de 2 s"
                        else -> "El peor, ${LagTracker.seconds(summary.worstLagMs)}"
                    },
                    if (summary.lags < 0) "—" else summary.lags.toString()
                )
                row(
                    R.drawable.ic_cpu,
                    "Memoria RAM del servidor",
                    "Pico máximo: ${summary.maxRamMb} MB",
                    "${summary.avgRamMb} MB"
                )
                row(
                    R.drawable.ic_thermometer,
                    "Temperatura del teléfono",
                    String.format(Locale.US, "Pico máximo: %.1f °C", summary.maxTempC),
                    String.format(Locale.US, "%.1f °C", summary.avgTempC)
                )
                row(
                    R.drawable.ic_battery,
                    "Batería registrada",
                    "Mínimo alcanzado: ${summary.minBatteryPct} %",
                    "${summary.avgBatteryPct} %"
                )
                row(
                    R.drawable.ic_clock,
                    "Consumo eléctrico medido",
                    String.format(Locale.US, "Media: %d mA · %.2f W en enchufe", summary.avgDrawMa, summary.avgWallWatts),
                    String.format(Locale.US, "%.2f Wh", summary.estimatedWh)
                )
                row(
                    R.drawable.ic_database,
                    "Coste real en este período",
                    String.format(Locale.US, "Calculado a %.3f €/kWh", app.prefs.electricityPriceEurKwh),
                    String.format(Locale.US, "%.3f €", summary.estimatedEur)
                )
                list.addView(Ui.navRow(activity, R.drawable.ic_close, "Borrar histórico guardado", "Solo el de «${cfg.name}»") {
                    Ui.confirm(activity, "Borrar histórico", "Se borrarán las gráficas de «${cfg.name}». No se puede deshacer.", "Borrar") {
                        app.historyStore.clear(cfg.id)
                        Ui.toast(activity, "Histórico borrado")
                        rebuild()
                    }
                })
                list.addView(Ui.divider(activity))
            }
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 11. BARRA SUPERIOR EN PANTALLA (/bossbar — #6)
    // -------------------------------------------------------------------------
    fun buildBossBar(cfg: ServerConfig, state: ServerRuntimeState): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        if (bossBarDraftTitle.isEmpty() && state.activeBossBar.active) {
            bossBarDraftTitle = state.activeBossBar.title
            bossBarDraftColor = state.activeBossBar.color
            bossBarDraftStyle = state.activeBossBar.style
            bossBarDraftProgress = state.activeBossBar.progressPct
        }

        fun rebuild() {
            list.removeAllViews()
            val cur = app.serverManager.getState(cfg.id).activeBossBar

            // Status card
            list.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val pad = Ui.dp(activity, 14)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    val m = Ui.dp(activity, 16)
                    setMargins(m, m, m, Ui.dp(activity, 10))
                }
                addView(TextView(activity).apply {
                    text = if (cur.active) "Barra activa en pantalla" else "Sin barra superior activa"
                    setTextColor(activity.getColor(if (cur.active) R.color.status_online else R.color.text_secondary))
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                })
                addView(TextView(activity).apply {
                    text = if (cur.active) {
                        "«${cur.title}» (${cur.progressPct} %)"
                    } else {
                        "Muestra un anuncio fijo arriba en la pantalla de todos los jugadores (incluso a los nuevos que entren)."
                    }
                    setTextColor(activity.getColor(R.color.text_primary))
                    textSize = 13.5f
                    setPadding(0, Ui.dp(activity, 4), 0, 0)
                })
            })

            val form = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                val m = Ui.dp(activity, 16)
                setPadding(m, Ui.dp(activity, 4), m, Ui.dp(activity, 16))
            }

            form.addView(TextView(activity).apply {
                text = "Texto del anuncio"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(0, 0, 0, Ui.dp(activity, 6))
            })
            val etTitle = EditText(activity).apply {
                setText(bossBarDraftTitle)
                hint = "Ej. Evento dragón hoy a las 22:00"
                setTextColor(activity.getColor(R.color.text_primary))
                setHintTextColor(activity.getColor(R.color.text_tertiary))
                textSize = 14.5f
                setBackgroundResource(R.drawable.bg_input)
                val p = Ui.dp(activity, 12); setPadding(p, p, p, p)
            }
            form.addView(etTitle)

            // Quick presets
            val presetsRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(activity, 8)
                }
            }
            val presets = listOf(
                "Evento" to "Evento especial en curso",
                "Mantenim." to "Mantenimiento en 10 minutos",
                "JS-Servers" to "Jugando en JS-Servers"
            )
            for ((idx, pair) in presets.withIndex()) {
                presetsRow.addView(actionBtn(pair.first) {
                    bossBarDraftTitle = pair.second
                    etTitle.setText(pair.second)
                }.apply {
                    textSize = 12f
                    val pv = Ui.dp(activity, 7)
                    setPadding(Ui.dp(activity, 6), pv, Ui.dp(activity, 6), pv)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx > 0) marginStart = Ui.dp(activity, 6)
                    }
                })
            }
            form.addView(presetsRow)

            // Color chips (2 neat rows of 3)
            form.addView(TextView(activity).apply {
                text = "Color de la barra"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(0, Ui.dp(activity, 14), 0, Ui.dp(activity, 6))
            })
            val colorRows = listOf(
                listOf("purple" to "Morado", "green" to "Verde", "yellow" to "Dorado"),
                listOf("red" to "Rojo", "blue" to "Azul", "white" to "Blanco")
            )
            for (rColors in colorRows) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = Ui.dp(activity, 6)
                    }
                }
                for ((idx, pair) in rColors.withIndex()) {
                    row.addView(actionBtn(pair.second, primary = bossBarDraftColor == pair.first) {
                        bossBarDraftTitle = etTitle.text.toString()
                        bossBarDraftColor = pair.first
                        rebuild()
                    }.apply {
                        textSize = 12.5f
                        val pv = Ui.dp(activity, 8)
                        setPadding(Ui.dp(activity, 4), pv, Ui.dp(activity, 4), pv)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (idx > 0) marginStart = Ui.dp(activity, 6)
                        }
                    })
                }
                form.addView(row)
            }

            // Style chips
            form.addView(TextView(activity).apply {
                text = "Estilo"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(0, Ui.dp(activity, 10), 0, Ui.dp(activity, 6))
            })
            val styleRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val styles = listOf("progress" to "Continua", "notched_6" to "6", "notched_10" to "10", "notched_20" to "20")
            for ((idx, pair) in styles.withIndex()) {
                styleRow.addView(actionBtn(pair.second, primary = bossBarDraftStyle == pair.first) {
                    bossBarDraftTitle = etTitle.text.toString()
                    bossBarDraftStyle = pair.first
                    rebuild()
                }.apply {
                    textSize = 12f
                    val pv = Ui.dp(activity, 8)
                    setPadding(Ui.dp(activity, 4), pv, Ui.dp(activity, 4), pv)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx > 0) marginStart = Ui.dp(activity, 6)
                    }
                })
            }
            form.addView(styleRow)

            // Progress slider
            val tvProg = TextView(activity).apply {
                text = "Progreso de barra: $bossBarDraftProgress %"
                setTextColor(activity.getColor(R.color.text_secondary))
                textSize = 13f
                setPadding(0, Ui.dp(activity, 14), 0, Ui.dp(activity, 4))
            }
            form.addView(tvProg)
            form.addView(SeekBar(activity).apply {
                max = 100
                progress = bossBarDraftProgress
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        bossBarDraftProgress = p
                        tvProg.text = "Progreso de barra: $p %"
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })

            // Action buttons
            form.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(activity, 16)
                }
                addView(actionBtn(if (cur.active) "Actualizar barra" else "Mostrar barra", primary = true) {
                    if (!isOnline(cfg)) {
                        Toast.makeText(activity, "Inicia el servidor primero", Toast.LENGTH_SHORT).show()
                        return@actionBtn
                    }
                    bossBarDraftTitle = etTitle.text.toString().trim()
                    app.serverManager.showAnnouncementBossBar(
                        cfg.id,
                        bossBarDraftTitle,
                        bossBarDraftColor,
                        bossBarDraftStyle,
                        bossBarDraftProgress
                    ) { _, msg ->
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        rebuild()
                    }
                }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                addView(actionBtn("Quitar barra") {
                    app.serverManager.hideAnnouncementBossBar(cfg.id) { _, msg ->
                        Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        rebuild()
                    }
                }.apply {
                    setTextColor(activity.getColor(R.color.status_danger))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = Ui.dp(activity, 8)
                    }
                })
            })

            list.addView(form)
        }

        rebuild()
        return wrapScroll(list)
    }

    // -------------------------------------------------------------------------
    // 12. NOTIFICACIONES INTELIGENTES DE ADMINISTRADOR (#10)
    // -------------------------------------------------------------------------
    fun buildAlerts(cfg: ServerConfig): View {
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        list.addView(TextView(activity).apply {
            text = "Avisos en la barra de notificaciones de Android (canal independiente del servicio en segundo plano)."
            setTextColor(activity.getColor(R.color.text_secondary))
            textSize = 13f
            setPadding(Ui.dp(activity, 16), Ui.dp(activity, 14), Ui.dp(activity, 16), Ui.dp(activity, 8))
        })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_users,
            "Entrada y salida de jugadores",
            "Notifica quién se conecta o sale del servidor",
            "Desactivado",
            app.prefs.alertOnPlayerJoinLeave
        ) { app.prefs.alertOnPlayerJoinLeave = it })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_sliders,
            "Aviso de TPS bajos (< 15 TPS)",
            "Avisa si el rendimiento cae (tras los 30 s iniciales, máx. 1 cada 5 min)",
            "Desactivado",
            app.prefs.alertOnLowTps
        ) { app.prefs.alertOnLowTps = it })
        list.addView(Ui.divider(activity))

        list.addView(Ui.switchRow(
            activity,
            R.drawable.ic_thermometer,
            "Aviso de temperatura alta (>= 42 °C)",
            "Avisa antes de llegar al límite térmico de 44 °C (máx. 1 cada 10 min)",
            "Desactivado",
            app.prefs.alertOnHighTemp
        ) { app.prefs.alertOnHighTemp = it })
        list.addView(Ui.divider(activity))

        list.addView(LinearLayout(activity).apply {
            val m = Ui.dp(activity, 16)
            setPadding(m, Ui.dp(activity, 18), m, Ui.dp(activity, 18))
            addView(actionBtn("Enviar notificación de prueba", primary = true) {
                Ui.testNotification(activity, cfg.id, cfg.name)
            }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) })
        })

        return wrapScroll(list)
    }
}
