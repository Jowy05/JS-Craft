package dev.jowy05.jscraft.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.VanillaGroup
import dev.jowy05.jscraft.core.VanillaProperties
import dev.jowy05.jscraft.core.VanillaProperty
import dev.jowy05.jscraft.core.VanillaType
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerStatus
import java.io.File

/** Ajustes → «Opciones oficiales»: lo que queda de `server.properties` sin pantalla propia. */
class VanillaPropertiesPanel(private val activity: ServerDetailActivity) {
    private val app get() = JsCraftApp.instance

    fun build(cfg: ServerConfig): View {
        val file = File(app.repository.serverDir(cfg.id), VanillaProperties.FILE)
        // Lo que había al abrir o al guardar: solo se escribe lo que cambie respecto a esto.
        var base = try {
            VanillaProperties.read(file)
        } catch (e: Exception) {
            return message("No se pudo leer ${VanillaProperties.FILE}: ${e.message}")
        }
        val draft = LinkedHashMap(base)
        var query = ""

        val rows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val saveLabel = TextView(activity).apply {
            setTextColor(activity.getColor(R.color.text_primary))
            textSize = 15f
        }
        fun pending(): Map<String, String> = draft.filter { (k, v) -> v != base[k] }

        fun rebuild() {
            rows.removeAllViews()
            val found = VanillaProperties.ALL.filter { VanillaProperties.matches(it, query) }
            for (group in VanillaGroup.entries) {
                val inGroup = found.filter { it.group == group }
                if (inGroup.isEmpty()) continue
                rows.addView(groupTitle(group.title))
                for (p in inGroup) {
                    val value = draft.getValue(p.key)
                    rows.addView(row(p, value, unsaved = value != base[p.key], note = VanillaProperties.idleNote(p, cfg)) {
                        draft[p.key] = it
                        rebuild()
                    })
                    rows.addView(Ui.divider(activity))
                }
            }
            if (found.isEmpty()) rows.addView(message("Ninguna opción coincide con «$query»."))
            val n = pending().size
            saveLabel.text = if (n == 0) "Guardar" else "Guardar ($n)"
        }

        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(message(
                    "Son las opciones del archivo server.properties de un servidor oficial. " +
                        "Las que no están aquí tienen su propia pantalla o las lleva la app."
                ))
                addView(rows)
            })
        }
        val saveButton = LinearLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                setMargins(dp(16), dp(10), dp(16), dp(14))
            }
            setBackgroundResource(R.drawable.bg_btn_secondary)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            addView(saveLabel)
            setOnClickListener {
                val changes = pending()
                if (changes.isEmpty()) {
                    Ui.toast(activity, "No hay cambios que guardar")
                } else if (save(cfg.id, file, changes)) {
                    base = LinkedHashMap(draft)
                    rebuild()
                }
            }
        }

        rebuild()
        return LinearLayout(activity).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            orientation = LinearLayout.VERTICAL
            addView(searchBox {
                query = it
                rebuild()
                scroll.scrollTo(0, 0)
            })
            addView(scroll)
            addView(saveButton)
        }
    }

    /** `true` si ha quedado escrito en el fichero. Si no, avisa y el borrador sigue en pantalla. */
    private fun save(id: String, file: File, changes: Map<String, String>): Boolean {
        val repo = app.repository
        val status = app.serverManager.getState(id).status
        // Al arrancar, el motor lee el fichero y lo reescribe: un cambio en medio se perdería sin avisar.
        if (status == ServerStatus.STARTING) {
            Ui.toast(activity, "Espera a que el servidor termine de arrancar", long = true)
            return false
        }
        try {
            // El mismo cerrojo que impide restaurar, importar o borrar este servidor a la vez.
            synchronized(repo.lifecycleLock) {
                repo.busyReason(id)?.let { throw IllegalStateException("espera a que termine: $it") }
                VanillaProperties.write(file, changes)
            }
        } catch (e: Exception) {
            Ui.toast(activity, "No se pudo guardar: ${e.message}", long = true)
            return false
        }
        val online = status == ServerStatus.ONLINE
        val active = repo.isServerActive(id)
        Ui.toast(activity, VanillaProperties.savedMessage(changes.keys, active, online), long = active)
        if (online) {
            for ((key, value) in changes) {
                val cmd = VanillaProperties.liveCommand(key, value) ?: continue
                app.serverManager.runCommand(id, cmd) { fb ->
                    // El fichero ya está bien: si el comando falla, el cambio llega con el reinicio.
                    if (!ServerManager.translateCommandFeedback(cmd, fb).first && Ui.alive(activity)) {
                        Ui.toast(activity, "$key se aplicará al reiniciar el servidor", long = true)
                    }
                }
            }
        }
        return true
    }

    private fun row(p: VanillaProperty, value: String, unsaved: Boolean, note: String?, onChange: (String) -> Unit): View {
        val changed = value != p.official
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, dp(12), 0)
            addView(text(p.name, R.color.text_primary, 15f))
            addView(text(p.key, R.color.text_tertiary, 11.5f, mono = true))
            if (p.type !is VanillaType.YesNo) {
                addView(text(VanillaProperties.describe(p, value), R.color.text_primary, 14f, mono = true).apply {
                    // Unas capas en JSON pueden ocupar media pantalla; enteras se ven al tocar la fila.
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            addView(text(p.help, R.color.text_secondary, 12.5f))
            if (note != null) addView(text(note, R.color.status_starting, 12f))
            addView(text("Oficial: ${VanillaProperties.describe(p, p.official)} · ${p.scope.label}", R.color.text_secondary, 12f))
            if (changed || unsaved) {
                val marks = listOfNotNull("Cambiada".takeIf { changed }, "Sin guardar".takeIf { unsaved })
                addView(text("● " + marks.joinToString(" · "), R.color.accent, 12f, bold = true))
            }
        }
        val main = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_row_ripple)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
            isFocusable = true
            addView(texts)
            if (p.type is VanillaType.YesNo) {
                val sw = Ui.styledSwitch(activity, value == "true") { onChange(it.toString()) }
                sw.contentDescription = p.name
                addView(sw)
                setOnClickListener { sw.toggle() }
            } else {
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                })
                setOnClickListener { edit(p, value, onChange) }
            }
        }
        if (!changed) return main
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(main)
            addView(text("Volver al valor oficial", R.color.accent, 13.5f).apply {
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(44)
                setPadding(dp(16), 0, dp(16), dp(6))
                setBackgroundResource(R.drawable.bg_row_ripple)
                contentDescription = "Volver al valor oficial de ${p.name}"
                isClickable = true
                isFocusable = true
                setOnClickListener { onChange(p.official) }
            })
        }
    }

    private fun edit(p: VanillaProperty, value: String, onChange: (String) -> Unit) {
        val type = p.type
        val builder = AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(p.name)
            .setNegativeButton("Cancelar", null)
        if (type is VanillaType.Choice) {
            builder.setSingleChoiceItems(
                type.options.map { it.second }.toTypedArray(),
                type.options.indexOfFirst { it.first == value }
            ) { d, i ->
                d.dismiss()
                onChange(type.options[i].first)
            }.show()
            return
        }

        val whole = type as? VanillaType.Whole
        val off = whole?.off
        val isOff = off != null && (value.toLongOrNull() ?: 0L) <= off
        val input = EditText(activity).apply {
            setText(if (isOff) "" else value)
            setSelection(text.length)
            hint = if (whole != null) "De ${VanillaProperties.number(whole.min)} a ${VanillaProperties.number(whole.max)}" else (type as VanillaType.Text).hint
            inputType = if (whole != null) {
                InputType.TYPE_CLASS_NUMBER
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            setTextColor(activity.getColor(R.color.text_primary))
            setHintTextColor(activity.getColor(R.color.text_tertiary))
            setBackgroundResource(R.drawable.bg_input)
            maxLines = 6
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val error = text("", R.color.status_danger, 12.5f).apply { visibility = View.GONE }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), 0)
            if (whole != null) addView(text("En ${unitName(whole.unit)}", R.color.text_secondary, 12.5f).apply { setPadding(0, 0, 0, dp(6)) })
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(error)
        }
        builder.setView(box).setPositiveButton("Aceptar", null)
        if (off != null) builder.setNeutralButton(whole.offLabel) { _, _ -> onChange(off.toString()) }
        val dialog = builder.show()
        // Puesto después de abrirlo para que un valor malo no cierre el cuadro ni pierda lo escrito.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                onChange(VanillaProperties.canonical(p, input.text.toString()))
                dialog.dismiss()
            } catch (e: IllegalArgumentException) {
                error.text = e.message
                error.visibility = View.VISIBLE
            }
        }
    }

    private fun unitName(unit: String) = when (unit) {
        "s" -> "segundos"
        "min" -> "minutos"
        "ms" -> "milisegundos (1.000 = 1 segundo)"
        "%" -> "tanto por ciento"
        "por segundo" -> "paquetes por segundo"
        else -> unit
    }

    private fun searchBox(onQuery: (String) -> Unit): View = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_input)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
            setMargins(dp(16), dp(12), dp(16), dp(4))
        }
        setPadding(dp(14), 0, dp(14), 0)
        addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_search)
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) }
        })
        addView(EditText(activity).apply {
            hint = "Buscar opción"
            background = null
            setTextColor(activity.getColor(R.color.text_primary))
            setHintTextColor(activity.getColor(R.color.text_tertiary))
            textSize = 14.5f
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = onQuery(s?.toString()?.trim().orEmpty())
            })
        })
    }

    private fun groupTitle(title: String): View = text(title, R.color.accent, 13f, bold = true).apply {
        setPadding(dp(16), dp(18), dp(16), dp(6))
        isAccessibilityHeading = true
    }

    private fun message(msg: String): View = text(msg, R.color.text_secondary, 13f).apply {
        setPadding(dp(16), dp(10), dp(16), dp(4))
    }

    private fun text(value: String, color: Int, size: Float, mono: Boolean = false, bold: Boolean = false) = TextView(activity).apply {
        text = value
        setTextColor(activity.getColor(color))
        textSize = size
        if (mono) typeface = Typeface.MONOSPACE
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(2), 0, 0)
    }

    private fun dp(value: Int) = Ui.dp(activity, value)
}
