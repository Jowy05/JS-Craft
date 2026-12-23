package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.ModsLog
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.UserFile
import dev.jowy05.jscraft.core.UserFiles

/** Elegir, enseñar y quitar los mods y datapacks que trae el usuario. */
object UserFilesUi {
    /** La primera vez que se traen mods se dice qué son; después, y con datapacks, se sigue sin preguntar. */
    fun warnAboutMods(a: Activity, mods: Boolean, then: () -> Unit) {
        val prefs = JsCraftApp.instance.prefs
        if (!mods || prefs.warnedAboutMods) return then()
        Ui.confirm(
            a, "Un mod es un programa",
            "Puede leer todo lo de JS-Craft y hablar con los aparatos de tu Wi-Fi. Trae solo los que conozcas, de Modrinth o de la página de su autor.", "Entendido"
        ) {
            prefs.warnedAboutMods = true
            then()
        }
    }

    /**
     * Cada gestor de archivos llama de una manera a los `.jar` y los `.mrpack`: se dejan ver todos y luego se mira qué son.
     */
    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
    }

    fun picked(a: Activity, data: Intent?): List<Pair<Uri, String>> {
        val uris = data?.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } } ?: listOfNotNull(data?.data)
        return uris.distinct().mapIndexed { i, uri -> uri to (displayName(a, uri) ?: "archivo-${i + 1}") }
    }

    private fun displayName(a: Activity, uri: Uri): String? = try {
        a.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
        }
    } catch (_: Exception) {
        null
    }

    /** Cuenta lo que no ha entrado y por qué, y lo que conviene saber de lo que sí. Todo junto: con cien mods, un aviso por cada uno no acaba nunca. */
    fun report(a: Activity, added: ServerRepository.Added) {
        val n = added.rejected.size
        val parts = added.rejected.take(12).mapTo(ArrayList()) { (name, why) -> "$name\n$why" }
        if (n > 12) parts.add("…y ${n - 12} más.")
        for ((notice, files) in added.files.filter { it.notice != null }.groupBy { it.notice }) parts.add("${ModsLog.listed(files.map { it.title })}\n$notice")
        if (parts.isEmpty()) return
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(when (n) { 0 -> "Añadido, pero ten en cuenta"; 1 -> "Uno no se ha podido añadir"; else -> "$n no se han podido añadir" })
            .setMessage(parts.joinToString("\n\n"))
            .setPositiveButton("Vale", null)
            .show()
    }

    /** «Falta Fabric API»: sin lo que piden, el servidor no llega a arrancar. `null` si está todo. */
    fun missingNotice(a: Activity, mods: List<UserFile>): View? {
        val missing = UserFiles.missing(mods)
        if (missing.isEmpty()) return null
        return TextView(a).apply {
            text = missing.entries.take(6).joinToString("\n") { (what, who) ->
                "Falta $what: lo pide${if (who.size > 1) "n" else ""} ${ModsLog.listed(who)}."
            } + "\nSin eso el servidor no arranca."
            setTextColor(a.getColor(R.color.status_starting))
            textSize = 12.5f
            setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 4))
        }
    }

    fun row(a: Activity, f: UserFile, enabled: Boolean, action: String, onAction: () -> Unit, onClick: (() -> Unit)? = null): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(a, 9), 0, Ui.dp(a, 9))
        if (onClick != null) {
            setBackgroundResource(R.drawable.bg_row_ripple)
            setOnClickListener { onClick() }
        }
        val size = Ui.dp(a, 32)
        addView(ImageView(a).apply {
            setImageResource(R.drawable.ic_puzzle)
            val p = Ui.dp(a, 5)
            setPadding(p, p, p, p)
            if (f.icon != null) loadIcon(a, f, size, this)
            alpha = if (enabled) 1f else 0.4f
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = Ui.dp(a, 12) }
        })
        addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(a).apply {
                text = f.title
                setTextColor(a.getColor(if (enabled) R.color.text_primary else R.color.text_tertiary))
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(TextView(a).apply {
                text = f.problem ?: listOf(if (enabled) "" else "Apagado", if (f.playerOnly) "Solo sirve en el PC" else "", f.version, size(f), f.description).filter { it.isNotBlank() }.joinToString(" · ")
                setTextColor(a.getColor(if (f.problem != null) R.color.status_danger else R.color.text_secondary))
                textSize = 12f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        })
        addView(TextView(a).apply {
            text = action
            setTextColor(a.getColor(R.color.accent))
            textSize = 13f
            val p = Ui.dp(a, 10)
            setPadding(p, p, 0, p)
            contentDescription = "$action ${f.title}"
            setOnClickListener { onAction() }
        })
    }

    private val icons = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "jscraft-iconos").apply { isDaemon = true } }

    private fun loadIcon(a: Activity, f: UserFile, size: Int, into: ImageView) = icons.execute {
        val art = UserFiles.iconBytes(f)?.let { b ->
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
                o.inSampleSize = Integer.highestOneBit((o.outWidth / size).coerceAtLeast(1))
                o.inJustDecodeBounds = false
                BitmapFactory.decodeByteArray(b, 0, b.size, o)
            } catch (_: Exception) {
                null
            }
        } ?: return@execute
        a.runOnUiThread {
            into.setPadding(0, 0, 0, 0)
            into.setImageBitmap(art)
        }
    }

    private fun size(f: UserFile): String {
        val kb = f.file.length() / 1024
        return if (kb >= 1024) String.format(java.util.Locale.getDefault(), "%.1f MB", kb / 1024.0) else if (kb > 0) "$kb KB" else "${f.file.length()} B"
    }
}
