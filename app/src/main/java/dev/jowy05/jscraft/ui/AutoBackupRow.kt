package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.widget.LinearLayout
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.AutoBackupPeriod
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Fila «Copia automática fuera de la app» de Copias y migración. */
object AutoBackupRow {
    /** [pickFolder] se llama en vez de activarla si todavía no hay carpeta. */
    fun build(a: Activity, serverId: String, hasFolder: Boolean, pickFolder: () -> Unit, changed: () -> Unit): LinearLayout {
        val auto = JsCraftApp.instance.autoBackups
        val period = auto.period(serverId)
        val last = auto.lastOkMs(serverId)
        val lastText = if (last > 0) "última: ${SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(last))}" else "aún no hay ninguna"
        val error = auto.lastError(serverId)
        val subtitle = when {
            period == AutoBackupPeriod.OFF -> "Desactivada"
            !hasFolder -> "${period.label} · falta elegir la carpeta"
            error != null -> "${period.label} · $lastText\nÚltimo intento fallido: $error"
            else -> "${period.label} · $lastText"
        }
        return Ui.navRow(a, R.drawable.ic_clock, "Copia automática fuera de la app", subtitle) {
            if (!hasFolder && period == AutoBackupPeriod.OFF) {
                Ui.toast(a, "Elige primero la carpeta donde se guardarán")
                pickFolder()
                return@navRow
            }
            choose(a, serverId, period, changed)
        }
    }

    private fun choose(a: Activity, serverId: String, current: AutoBackupPeriod, changed: () -> Unit) {
        val auto = JsCraftApp.instance.autoBackups
        val options = AutoBackupPeriod.entries
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Copia automática fuera de la app")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(current)) { dialog, i ->
                dialog.dismiss()
                val picked = options[i]
                if (picked == AutoBackupPeriod.OFF || current != AutoBackupPeriod.OFF) {
                    auto.setPeriod(serverId, picked)
                    changed()
                    return@setSingleChoiceItems
                }
                Ui.confirm(
                    a, "Antes de activarla",
                    "Con el servidor apagado, se copia sin más. Si está encendido y no hay nadie, se apaga un momento, " +
                        "se copia y se vuelve a encender solo. Con jugadores dentro, espera a que salgan.\n\n" +
                        "Las copias automáticas y las que hagas a mano comparten el límite de copias guardadas.",
                    "Activar"
                ) {
                    auto.setPeriod(serverId, picked)
                    changed()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
