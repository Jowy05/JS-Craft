package dev.jowy05.jscraft.ui

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.WebhookEvent

/** Alertas del móvil → Avisos en Discord. */
class WebhookAlertsActivity : BaseActivity() {
    private val webhook get() = JsCraftApp.instance.adminAlerts.webhook

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    private fun dp(value: Int) = Ui.dp(this, value)

    private fun note(message: String) = TextView(this).apply {
        text = message
        setTextColor(getColor(R.color.text_secondary))
        textSize = 13f
        setPadding(dp(16), dp(14), dp(16), dp(12))
    }

    private fun render() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun add(v: View) {
            body.addView(v)
            body.addView(Ui.divider(this))
        }

        add(note(
            "Manda los avisos a un canal de Discord. En Discord: Editar canal → Integraciones → Webhooks → " +
                "Nuevo webhook → Copiar URL, y pégala aquí.\n\nSi el móvil se queda sin internet, no podrá avisar."
        ))
        val hidden = webhook.maskedUrl
        add(Ui.navRow(
            this, R.drawable.ic_link, "Webhook de Discord",
            when {
                hidden == null -> "Sin configurar: no se envía nada. Toca para pegarlo"
                webhook.rejected -> "$hidden\nDiscord ya no lo reconoce: pega uno nuevo"
                else -> hidden
            }
        ) { askUrl() })

        if (hidden != null) {
            add(Ui.switchRow(
                this, R.drawable.ic_send, "Enviar avisos a Discord", "Activado", "En pausa", webhook.enabled
            ) { webhook.enabled = it })
            for (event in WebhookEvent.entries) {
                add(Ui.switchRow(this, icon(event), event.title, event.hint, "Desactivado", webhook.isOn(event)) { webhook.setOn(event, it) })
            }
            body.addView(testButton())
            body.addView(Ui.divider(this))
            add(Ui.navRow(this, R.drawable.ic_close, "Quitar webhook", "Se borra de este móvil y dejan de enviarse avisos", showChevron = false) {
                Ui.confirm(this, "Quitar webhook", "Los avisos dejarán de llegar a Discord. El webhook seguirá existiendo en tu canal hasta que lo borres allí.", "Quitar") {
                    webhook.clearUrl()
                    render()
                }
            })
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg_root))
            addView(topBar())
            addView(Ui.divider(context))
            addView(ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
                addView(body)
            })
        })
    }

    private fun icon(event: WebhookEvent): Int = when (event) {
        WebhookEvent.SERVER_ON -> R.drawable.ic_play
        WebhookEvent.SERVER_OFF -> R.drawable.ic_stop_square
        WebhookEvent.CRASH -> R.drawable.ic_warning
        WebhookEvent.BATTERY -> R.drawable.ic_battery
        WebhookEvent.HEAT -> R.drawable.ic_thermometer
        WebhookEvent.BACKUP_FAILED -> R.drawable.ic_save
        WebhookEvent.PLAYERS -> R.drawable.ic_users
    }

    private fun topBar() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(10), dp(16), dp(10))
        addView(ImageButton(context).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundResource(R.drawable.bg_row_ripple)
            contentDescription = "Volver"
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { finish() }
        })
        addView(TextView(context).apply {
            text = "Avisos en Discord"
            setTextColor(getColor(R.color.text_primary))
            textSize = 20f
            typeface = Typeface.SERIF
            setPadding(dp(8), 0, 0, 0)
        })
    }

    private fun testButton() = LinearLayout(this).apply {
        setPadding(dp(16), dp(18), dp(16), dp(18))
        addView(TextView(context).apply {
            text = "Enviar prueba"
            setTextColor(getColor(R.color.text_on_accent))
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_btn_primary)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                isEnabled = false
                text = "Enviando…"
                webhook.sendTest { _, message ->
                    if (!Ui.alive(this@WebhookAlertsActivity)) return@sendTest
                    Ui.toast(this@WebhookAlertsActivity, message, long = true)
                    render()
                }
            }
        })
    }

    private fun askUrl() {
        // Vacío y tapado: el que ya hay no se vuelve a enseñar.
        val input = EditText(this).apply {
            hint = "https://discord.com/api/webhooks/…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_tertiary))
            setBackgroundResource(R.drawable.bg_input)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(12), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Pega la URL del webhook")
            .setMessage("Trátala como una contraseña: quien la tenga puede escribir en tu canal.")
            .setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Guardar") { _, _ ->
                if (webhook.setUrl(input.text.toString())) {
                    Ui.toast(this, "Webhook guardado. Pulsa «Enviar prueba»")
                } else {
                    Ui.toast(this, "Eso no es un webhook de Discord: tiene que empezar por https://discord.com/api/webhooks/", long = true)
                }
                render()
            }
            .show()
    }
}
