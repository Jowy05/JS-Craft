package dev.jowy05.jscraft.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.TunnelNames
import dev.jowy05.jscraft.model.ServerConfig

object Ui {
    val easeInOut = AccelerateDecelerateInterpolator()

    fun dp(ctx: Context, value: Int): Int =
        (value * ctx.resources.displayMetrics.density).toInt()

    fun reducedMotion(ctx: Context): Boolean = try {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Exception) {
        false
    }

    fun fadeSwap(target: View, ctx: Context) {
        if (reducedMotion(ctx)) {
            target.alpha = 1f
            return
        }
        target.alpha = 0f
        target.animate()
            .alpha(1f)
            .setDuration(170L)
            .setInterpolator(easeInOut)
            .start()
    }

    fun alive(a: Activity): Boolean = !a.isFinishing && !a.isDestroyed

    fun toast(ctx: Context, text: String, long: Boolean = false) {
        Toast.makeText(ctx, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    /** Por qué un nombre no vale para la entrada directa, si no vale. */
    fun refuseDirectName(name: String): String? = if (TunnelNames.hidesAnIp(name)) "No puede llevar una IP dentro." else null

    fun confirmDeviceOwner(a: Activity, onYes: () -> Unit) = confirm(
        a, "¿Dar a JS-Craft el mando del móvil?",
        "Con esa orden, JS-Craft, y cualquier mod que pongas, puede instalar apps sin preguntar o borrar el móvil. Hazlo solo en uno vacío y dedicado al servidor.", "Copiar la orden", onYes
    )

    /** Hay otro servidor encendido, y la memoria del móvil es para los dos. */
    fun askToSwitch(a: Activity, target: ServerConfig, onBoth: () -> Unit, onSwitch: () -> Unit) {
        val app = JsCraftApp.instance
        val other = app.serverManager.activeServerIds().firstOrNull { it != target.id }?.let { app.repository.loadServer(it)?.name ?: it } ?: return onBoth()
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Rotar servidor")
            .setMessage("«$other» está encendido, y con los dos a la vez se reparten la memoria del móvil. ¿Guardarlo, detenerlo e iniciar «${target.name}»?")
            .setNegativeButton("Cancelar", null)
            .setNeutralButton("Abrir ambos") { _, _ -> onBoth() }
            .setPositiveButton("Rotar ahora") { _, _ ->
                toast(a, "Guardando «$other» y cambiando a «${target.name}»…", long = true)
                onSwitch()
            }
            .show()
    }

    /** Pregunta antes de una acción que no se puede deshacer. */
    fun confirm(a: Activity, title: String, message: String, action: String, onYes: () -> Unit) {
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton(action) { _, _ -> onYes() }
            .show()
    }

    /**
     * Trabajo de disco o red fuera del hilo principal con un aviso que no se puede cerrar.
     * [done] solo se llama si la pantalla sigue viva.
     */
    fun <T> work(a: Activity, title: String, block: () -> T, done: (T) -> Unit) = workStep(a, title, { _ -> block() }, done = done)

    /** Igual que [work], contando por dónde va: [block] recibe con qué cambiar el texto del aviso. Con [onCancel] se puede cancelar. */
    fun <T> workStep(a: Activity, title: String, block: ((String) -> Unit) -> T, onCancel: (() -> Unit)? = null, done: (T) -> Unit) {
        val step = TextView(a).apply {
            text = "No cierres la app…"
            setTextColor(a.getColor(R.color.text_primary))
            setPadding(dp(a, 14), 0, 0, 0)
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = dp(a, 20)
            setPadding(p, p, p, p)
            addView(ProgressBar(a))
            addView(step)
        }
        val dlg = AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title).setView(box).setCancelable(false)
            // Un archivo en la nube puede tardar: el trabajo sigue aunque se quite el aviso.
            .setNegativeButton("Ocultar", null)
            .apply { if (onCancel != null) setNeutralButton("Cancelar") { _, _ -> onCancel() } }
            .show()
        Thread {
            val result = runCatching { block { text -> a.runOnUiThread { step.text = text } } }
            a.runOnUiThread {
                if (!alive(a)) return@runOnUiThread
                dlg.dismiss()
                result.onSuccess(done).onFailure { toast(a, "Error: ${it.message}", long = true) }
            }
        }.start()
    }

    /** Pide el permiso de notificaciones (Android 13+). Sin él no sale ni la del propio servidor. */
    fun askNotifications(a: Activity, force: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = JsCraftApp.instance.prefs
        if (a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (prefs.askedNotifications && !force) return
        prefs.askedNotifications = true
        a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 900)
    }

    /** Envía la notificación de prueba o explica por qué no se vería. */
    fun testNotification(a: Activity, serverId: String?, name: String) {
        val app = JsCraftApp.instance
        if (!app.adminAlerts.canNotify()) {
            askNotifications(a, force = true)
            toast(a, "Las notificaciones de JS-Craft están desactivadas en Android: permítelas para recibir avisos", long = true)
            return
        }
        app.adminAlerts.sendTestNotification(serverId, name)
        toast(a, "Notificación de prueba enviada")
    }

    fun copyToClipboard(ctx: Context, label: String, text: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(ctx, "Copiado: $text", Toast.LENGTH_SHORT).show()
    }

    fun applyEdgeToEdge(activity: Activity) {
        @Suppress("DEPRECATION")
        activity.window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }

    fun statusBarHeight(ctx: Context): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else dp(ctx, 24)
    }

    fun divider(ctx: Context, marginHorizontalDp: Int = 0): View {
        return View(ctx).apply {
            setBackgroundColor(ctx.getColor(R.color.divider))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                maxOf(1, dp(ctx, 1))
            ).apply {
                val mh = dp(ctx, marginHorizontalDp)
                setMargins(mh, 0, mh, 0)
            }
        }
    }

    fun styledSwitch(ctx: Context, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        return Switch(ctx).apply {
            isChecked = checked
            setTrackResource(R.drawable.switch_track)
            setThumbResource(R.drawable.switch_thumb)
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
    }

    fun navRow(
        ctx: Context,
        iconRes: Int,
        title: String,
        subtitle: String? = null,
        trailingText: String? = null,
        showChevron: Boolean = true,
        monoSubtitle: Boolean = false,
        /** En vez de [subtitle], uno que se pone al día solo. */
        liveSubtitle: TextView? = null,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_row_ripple)
            setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }

            if (iconRes != 0) {
                addView(ImageView(ctx).apply {
                    setImageResource(iconRes)
                    layoutParams = LinearLayout.LayoutParams(dp(ctx, 21), dp(ctx, 21)).apply {
                        marginEnd = dp(ctx, 14)
                    }
                })
            }

            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(0, 0, dp(ctx, 12), 0)
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(ctx.getColor(R.color.text_primary))
                    textSize = 15f
                })
                val below = liveSubtitle ?: subtitle?.takeIf { it.isNotEmpty() }?.let {
                    TextView(ctx).apply {
                        text = it
                        setTextColor(ctx.getColor(R.color.text_secondary))
                    }
                }
                below?.apply {
                    textSize = 12.5f
                    if (monoSubtitle) typeface = Typeface.MONOSPACE
                    setPadding(0, dp(ctx, 2), 0, 0)
                }?.let(::addView)
            })

            if (!trailingText.isNullOrEmpty()) {
                addView(TextView(ctx).apply {
                    text = trailingText
                    setTextColor(ctx.getColor(R.color.text_primary))
                    textSize = 14f
                    typeface = Typeface.MONOSPACE
                    setPadding(dp(ctx, 8), 0, if (showChevron) dp(ctx, 6) else 0, 0)
                })
            }

            if (showChevron) {
                addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    layoutParams = LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18))
                })
            }
        }
    }

    fun switchRow(
        ctx: Context,
        iconRes: Int,
        title: String,
        subtitleOn: String = "Activado",
        subtitleOff: String = "Desactivado",
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 16), dp(ctx, 13), dp(ctx, 16), dp(ctx, 13))

            if (iconRes != 0) {
                addView(ImageView(ctx).apply {
                    setImageResource(iconRes)
                    layoutParams = LinearLayout.LayoutParams(dp(ctx, 21), dp(ctx, 21)).apply {
                        marginEnd = dp(ctx, 14)
                    }
                })
            }

            val subView = TextView(ctx).apply {
                text = if (checked) subtitleOn else subtitleOff
                setTextColor(ctx.getColor(R.color.text_secondary))
                textSize = 12.5f
                setPadding(0, dp(ctx, 2), 0, 0)
            }

            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(0, 0, dp(ctx, 14), 0)
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(ctx.getColor(R.color.text_primary))
                    textSize = 15f
                })
                addView(subView)
            })

            val sw = styledSwitch(ctx, checked) { isChecked ->
                subView.text = if (isChecked) subtitleOn else subtitleOff
                onChange(isChecked)
            }
            addView(sw)
            setBackgroundResource(R.drawable.bg_row_ripple)
            isClickable = true
            isFocusable = true
            setOnClickListener { sw.toggle() }
        }
    }

    /** Una dirección que, si no cabe en una línea, se parte por los puntos y no por la mitad de un número. */
    fun breakable(address: String): String = address.replace(".", "\u200B.").replace(":", "\u200B:")

    /** Una fila de botones de los que solo uno puede estar puesto. [options]: clave y texto. */
    fun chips(ctx: Context, options: List<Pair<String, String>>, initial: String, onSelect: (String) -> Unit): LinearLayout {
        var selected = initial
        val views = ArrayList<Pair<String, TextView>>()
        fun refresh() {
            for ((key, tv) in views) {
                val on = key == selected
                tv.setBackgroundResource(if (on) R.drawable.bg_btn_primary else R.drawable.bg_btn_secondary)
                tv.setTextColor(ctx.getColor(if (on) R.color.text_on_accent else R.color.text_primary))
                tv.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
                tv.isSelected = on // para quien usa lector de pantalla
            }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, option) in options.withIndex()) {
            val tv = TextView(ctx).apply {
                text = option.second
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(ctx, 6), dp(ctx, 10), dp(ctx, 6), dp(ctx, 10))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(ctx, 8) }
                setOnClickListener {
                    selected = option.first
                    refresh()
                    onSelect(option.first)
                }
            }
            views.add(option.first to tv)
            row.addView(tv)
        }
        refresh()
        return row
    }

    fun radioIndicator(ctx: Context, selected: Boolean): View {
        return View(ctx).apply {
            val size = dp(ctx, 22)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(ctx, 14)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (selected) {
                    setColor(ctx.getColor(R.color.status_online))
                    setStroke(dp(ctx, 5), 0xFF1F3826.toInt())
                } else {
                    setColor(0x00000000)
                    setStroke(dp(ctx, 2), 0xFFD0C7DE.toInt())
                }
            }
        }
    }
}
