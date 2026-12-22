package dev.jowy05.jscraft.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.EnginePlugin
import dev.jowy05.jscraft.core.EnginePlugins
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import java.io.File

/** Ajustes → Plugins: los oficiales de Soulshale que trae la app, con un interruptor cada uno. */
class PluginsPanel(private val activity: ServerDetailActivity) {
    private val app get() = JsCraftApp.instance
    private val plugins get() = app.repository.plugins

    fun build(cfg: ServerConfig, state: ServerRuntimeState): View {
        val dir = app.repository.serverDir(cfg.id)
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            list.removeAllViews()
            list.addView(note("Añaden funciones al motor. Se aplica al reiniciar el servidor. Solo se cargan los que trae la app.", top = 14))
            list.addView(Ui.divider(activity))
            val enabled = plugins.enabled(dir)
            for (p in EnginePlugin.entries) {
                if (plugins.isIncluded(p)) {
                    list.addView(Ui.switchRow(activity, R.drawable.ic_puzzle, p.title, checked = p in enabled) { on ->
                        toggle(dir, p, on)
                        rebuild()
                    })
                } else {
                    list.addView(Ui.navRow(activity, R.drawable.ic_puzzle, p.title, "Esta versión de la app no lo incluye", showChevron = false) {})
                }
                list.addView(note(p.summary))
                list.addView(note("Qué instala el jugador: ${p.playerNeeds}"))
                if (p.warning.isNotEmpty()) list.addView(note(p.warning, warning = true))
                if (p in enabled && p == EnginePlugin.VOICE) addVoiceSettings(list, cfg, dir) { rebuild() }
                if (p in enabled && p == EnginePlugin.DISTANT) addDistantSettings(list, dir) { rebuild() }
                list.addView(Ui.divider(activity))
            }
            if (state.status == ServerStatus.ONLINE) {
                list.addView(Ui.navRow(activity, R.drawable.ic_terminal, "Ver los cargados ahora", "Pregunta al motor (/plugins)") {
                    app.serverManager.runCommand(cfg.id, "plugins") { fb ->
                        if (Ui.alive(activity)) message("Plugins cargados", fb.joinToString("\n").ifBlank { "El motor no ha contestado" })
                    }
                })
                list.addView(Ui.divider(activity))
            }
            list.addView(note("Ninguno de estos impide que el servidor vacío entre en reposo.", top = 12, bottom = 20))
        }

        rebuild()
        return ScrollView(activity).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
    }

    private fun toggle(dir: File, p: EnginePlugin, on: Boolean) = save("${p.title}: ${if (on) "activado" else "desactivado"}") {
        plugins.setEnabled(dir, p, on)
    }

    private fun save(done: String, block: () -> Unit) {
        try {
            block()
            activity.toastSaved(done)
        } catch (e: Exception) {
            Ui.toast(activity, "No se pudo guardar: ${e.message}", long = true)
        }
    }

    private fun addVoiceSettings(list: LinearLayout, cfg: ServerConfig, dir: File, rebuild: () -> Unit) {
        val port = plugins.voicePort(dir)
        val host = plugins.voiceHost(dir)
        list.addView(Ui.navRow(activity, R.drawable.ic_wifi, "Puerto de la voz", "UDP $port", showChevron = false, monoSubtitle = true) {
            Ui.copyToClipboard(activity, "Puerto de la voz", "$port")
        })
        list.addView(Ui.navRow(activity, R.drawable.ic_globe, "Dirección pública para la voz", host.ifEmpty { "Sin poner: solo se oyen los de tu red" }, monoSubtitle = host.isNotEmpty()) {
            askHost(host) { v -> save("Dirección de la voz guardada") { plugins.setVoiceHost(dir, v) }; rebuild() }
        })
        if (cfg.bedrockEnabled && cfg.bedrockPort == port) {
            list.addView(note("Bedrock usa ese mismo puerto UDP: la voz no arrancará. Cambia el de Bedrock en Conexión.", warning = true))
        }
        val others = app.repository.listServers().filter { it.id != cfg.id }.map { app.repository.serverDir(it.id) }
        if (others.any { EnginePlugin.VOICE in plugins.enabled(it) && plugins.voicePort(it) == port }) {
            list.addView(note("Otro servidor tuyo también tiene voz en ese puerto: si enciendes los dos a la vez, solo sonará el primero.", warning = true))
        }
    }

    private fun askHost(current: String, onOk: (String) -> Unit) {
        val input = EditText(activity).apply {
            setText(current)
            setSelection(current.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "85.12.34.56 o micasa.ddns.net"
            setTextColor(activity.getColor(R.color.text_primary))
            setHintTextColor(activity.getColor(R.color.text_tertiary))
            setBackgroundResource(R.drawable.bg_input)
            val p = Ui.dp(activity, 12)
            setPadding(p, p, p, p)
        }
        val box = LinearLayout(activity).apply {
            setPadding(Ui.dp(activity, 20), Ui.dp(activity, 12), Ui.dp(activity, 20), 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Dirección pública para la voz")
            .setMessage("La IP o el dominio de tu casa, no la del túnel. Déjala vacía si solo jugáis en tu Wi-Fi.")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aceptar") { _, _ ->
                val v = input.text.toString().trim()
                if (EnginePlugins.isValidVoiceHost(v)) onOk(v)
                else Ui.toast(activity, "Escribe una IP o un dominio, sin «http://» ni espacios", long = true)
            }
            .show()
    }

    private fun addDistantSettings(list: LinearLayout, dir: File, rebuild: () -> Unit) {
        val current = plugins.distantRadius(dir)
        list.addView(note("Radio en chunks (y lo que puede crecer el mundo por jugador):"))
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Ui.dp(activity, 16), Ui.dp(activity, 2), Ui.dp(activity, 16), Ui.dp(activity, 14))
        }
        for ((i, radius) in EnginePlugins.DISTANT_RADII.withIndex()) {
            val active = radius == current
            val mb = EnginePlugins.distantMaxMb(radius)
            row.addView(TextView(activity).apply {
                text = "$radius\n${if (mb >= 1000) "~${(mb + 512) / 1024} GB" else "~${mb / 10 * 10} MB"}"
                setTextColor(activity.getColor(if (active) R.color.text_on_accent else R.color.text_primary))
                textSize = 12.5f
                if (active) setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundResource(if (active) R.drawable.bg_btn_primary else R.drawable.bg_input)
                val pv = Ui.dp(activity, 9)
                setPadding(Ui.dp(activity, 6), pv, Ui.dp(activity, 6), pv)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = Ui.dp(activity, 6)
                }
                setOnClickListener {
                    save("Radio de $radius chunks") { plugins.setDistantRadius(dir, radius) }
                    rebuild()
                }
            })
        }
        list.addView(row)
    }

    private fun message(title: String, text: String) {
        AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton("Cerrar", null)
            .show()
    }

    private fun note(text: String, warning: Boolean = false, top: Int = 0, bottom: Int = 10): TextView = TextView(activity).apply {
        this.text = if (warning) "Aviso: $text" else text
        setTextColor(activity.getColor(if (warning) R.color.text_primary else R.color.text_secondary))
        textSize = 12.5f
        setPadding(Ui.dp(activity, 16), Ui.dp(activity, top), Ui.dp(activity, 16), Ui.dp(activity, bottom))
    }
}
