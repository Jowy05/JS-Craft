package dev.jowy05.jscraft.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Typeface
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.TunnelKeys
import dev.jowy05.jscraft.core.TunnelNames

/**
 * La dirección con la que entran los amigos: se escribe o se genera. Con [look], al dejar de escribir se mira si está libre, fuera del hilo de
 * la pantalla; sin él, vale cualquiera que esté bien escrita.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class AddressField(
    private val activity: Activity,
    inputId: Int,
    /** La que ya tiene el servidor, si tiene. */
    private val current: String,
    /** Cómo queda la dirección entera con ese nombre. */
    private val full: (String) -> String,
    private val freeText: String = "",
    /** Cuál de los servidores de este móvil usa ya ese nombre, si es alguno. */
    private val mine: (String) -> String? = { null },
    /** Lo que hay que saber de [current] mientras no sea suya de verdad, y su color: aún no se ha estrenado, o el servicio no se la da. */
    notYet: Pair<String, Int>? = null,
    /** Por qué no vale un nombre que se puede escribir. */
    private val refuse: (String) -> String? = { null },
    private val look: ((name: String) -> TunnelKeys.State)? = null
) : LinearLayout(activity) {
    private val owned = if (notYet == null) current else ""

    /** El último nombre que se sabe que vale, si es el que hay escrito. */
    private var good: String? = owned.ifEmpty { null }

    /** Sube con cada cambio: las respuestas a lo de antes ya no sirven. */
    private var turn = 0
    private var asking: String? = null
    private var whenReady: ((String) -> Unit)? = null
    private var whenNot: (() -> Unit)? = null

    private val input = EditText(activity).apply {
        id = inputId // con esto Android recuerda lo escrito si cierra la app
        setText(current)
        hint = "escribe la tuya"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_DONE
        filters = arrayOf(InputFilter.LengthFilter(80))
        setTextColor(activity.getColor(R.color.text_primary))
        setHintTextColor(activity.getColor(R.color.text_tertiary))
        textSize = 15f
        typeface = Typeface.MONOSPACE
        setBackgroundResource(R.drawable.bg_input)
        val p = Ui.dp(activity, 12)
        setPadding(p, p, p, p)
        layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    }
    private val whole = TextView(activity).apply {
        textSize = 12.5f
        typeface = Typeface.MONOSPACE
        setTextColor(activity.getColor(R.color.text_secondary))
        setPadding(0, Ui.dp(activity, 8), 0, 0)
    }
    private val status = TextView(activity).apply {
        textSize = 12.5f
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(0, Ui.dp(activity, 3), 0, 0)
    }

    init {
        orientation = VERTICAL
        addView(LinearLayout(activity).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(input)
            addView(TextView(activity).apply {
                text = "Generar"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(activity.getColor(R.color.accent))
                setBackgroundResource(R.drawable.bg_btn_secondary)
                val p = Ui.dp(activity, 14)
                setPadding(p, Ui.dp(activity, 13), p, Ui.dp(activity, 13))
                layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(activity, 8) }
                setOnClickListener { generate() }
            })
        })
        addView(whole)
        addView(status)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) {
                val clean = TunnelNames.clean(s.toString(), typing = true)
                if (clean != s.toString()) {
                    s.replace(0, s.length, clean)
                    return
                }
                edited()
            }
        })
        input.setOnFocusChangeListener { _, focus -> if (!focus) checkSoon(0L) }
        input.setOnEditorActionListener { _, _, _ -> checkSoon(0L); false }
        if (notYet != null) show(notYet.first, notYet.second) else if (current.isEmpty()) idle() else show("Es la que tiene ahora.", R.color.text_secondary)
        showFull()
    }

    /** La que ya tiene no se toca, aunque sea de las raras: `mi--casa` valía antes. */
    val name: String get() = input.text.toString().let { if (it == current) it else TunnelNames.clean(it) }

    /** Llama a [then] si la dirección vale, o a [onFail] si no: aquí ya se ve por qué. */
    fun require(onFail: () -> Unit, then: (String) -> Unit) {
        val n = name
        when {
            n.length < TunnelNames.MIN -> {
                show(if (n.isEmpty()) "Escribe una dirección o pulsa «Generar»." else "Tiene que llevar al menos ${TunnelNames.MIN} letras.", R.color.status_danger)
                input.requestFocus()
                onFail()
            }
            refuse(n) != null -> {
                show(refuse(n)!!, R.color.status_danger)
                onFail()
            }
            n == good || look == null -> then(n)
            else -> {
                whenReady = then
                whenNot = onFail
                if (asking != n) check()
            }
        }
    }

    fun showFull() {
        whole.text = Ui.breakable(full(name.ifEmpty { "tu-nombre" }))
        whole.setTextColor(activity.getColor(if (name.isEmpty()) R.color.text_tertiary else R.color.text_primary))
        // La que ya tiene se enseña debajo, con su botón de copiar.
        whole.visibility = if (name.isNotEmpty() && name == current) GONE else VISIBLE
    }

    private fun idle() = show("Es la que darás a tus amigos. Letras, números y guiones.", R.color.text_secondary)

    private fun edited() {
        showFull()
        val n = name
        if (n == good) return
        turn++
        asking = null
        good = null
        dropWait()
        when {
            n.length < TunnelNames.MIN -> idle()
            n == owned -> {
                good = n
                show("Es la que tiene ahora.", R.color.text_secondary)
            }
            look == null -> show(refuse(n).orEmpty(), R.color.status_danger)
            else -> {
                show("Comprobando…", R.color.text_secondary)
                checkSoon(TYPING_PAUSE_MS)
            }
        }
    }

    private fun checkSoon(delay: Long) {
        val mine = turn
        postDelayed({ if (mine == turn && look != null && name != good && name.length >= TunnelNames.MIN && asking != name) check() }, delay)
    }

    private fun check() {
        // Si es de otro servidor de este móvil, ya se sabe.
        if (mine(name) != null) return settle(TunnelKeys.State.TAKEN)
        show("Comprobando…", R.color.text_secondary)
        ask(::settle)
    }

    /** Prueba nombres hasta dar con uno libre. */
    private fun generate(attempt: Int = 0) {
        val candidate = TunnelNames.random(attempt)
        input.setText(candidate)
        input.setSelection(candidate.length)
        if (look == null) return
        turn++ // que no lo mire también por su cuenta
        show("Buscando una libre…", R.color.text_secondary)
        ask { if (it == TunnelKeys.State.TAKEN && attempt < MAX_ATTEMPTS) generate(attempt + 1) else settle(it) }
    }

    /** Si mientras se pregunta se escribe otra cosa, la respuesta se tira. */
    private fun ask(done: (TunnelKeys.State) -> Unit) {
        val asked = turn
        val n = name
        asking = n
        Thread {
            val state = look!!(n)
            activity.runOnUiThread {
                if (!Ui.alive(activity) || turn != asked) return@runOnUiThread
                asking = null
                done(state)
            }
        }.start()
    }

    private fun settle(state: TunnelKeys.State) {
        when (state) {
            TunnelKeys.State.FREE -> accept(freeText)
            TunnelKeys.State.OWN -> accept("Es la que tiene ahora.")
            TunnelKeys.State.TAKEN -> show(mine(name)?.let { "Es la de tu servidor «$it». Prueba otra." } ?: "Ya la usa otro servidor. Prueba otra.", R.color.status_danger)
            TunnelKeys.State.KEPT -> {
                show("Era de un servidor tuyo que ya no está. Toca aquí para usarla. Si ese servidor lo pasaste a otro móvil, allí dejará de funcionar.", R.color.status_starting)
                status.setOnClickListener { accept("Tuya otra vez.") }
            }
            TunnelKeys.State.UNKNOWN -> {
                show("No se ha podido comprobar. ¿Tienes internet? Toca para repetir.", R.color.status_starting)
                status.setOnClickListener { check() }
            }
        }
        dropWait()
    }

    private fun accept(text: String) {
        good = name
        show(text, R.color.status_online)
        whenReady.also { whenNot = null; whenReady = null }?.let { it(name) }
    }

    /** Había alguien esperando esta respuesta y ya no va a llegar, o no es la buena. */
    private fun dropWait() {
        whenReady = null
        whenNot.also { whenNot = null }?.invoke()
    }

    private fun show(text: String, color: Int) {
        status.text = text
        status.setTextColor(activity.getColor(color))
        status.setOnClickListener(null)
    }

    private companion object {
        const val TYPING_PAUSE_MS = 900L
        const val MAX_ATTEMPTS = 6
    }
}
