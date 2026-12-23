package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.model.ServerKind

class AppSettingsActivity : BaseActivity() {
    private val app get() = JsCraftApp.instance

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.bg_root))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@AppSettingsActivity, 8), Ui.dp(this@AppSettingsActivity, 10), Ui.dp(this@AppSettingsActivity, 16), Ui.dp(this@AppSettingsActivity, 10))
            addView(ImageButton(this@AppSettingsActivity).apply {
                setImageResource(R.drawable.ic_back)
                setBackgroundResource(R.drawable.bg_row_ripple)
                setPadding(Ui.dp(this@AppSettingsActivity, 10), Ui.dp(this@AppSettingsActivity, 10), Ui.dp(this@AppSettingsActivity, 10), Ui.dp(this@AppSettingsActivity, 10))
                setOnClickListener { finish() }
            })
            addView(TextView(this@AppSettingsActivity).apply {
                text = "Ajustes de JS-Craft"
                setTextColor(getColor(R.color.text_primary))
                textSize = 20f
                typeface = Typeface.SERIF
                setPadding(Ui.dp(this@AppSettingsActivity, 8), 0, 0, 0)
            })
        }
        root.addView(topBar)
        root.addView(Ui.divider(this))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val isOwner = app.kioskManager.isDeviceOwner()
        val battOk = app.kioskManager.isBatteryOptimizationIgnored()
        val gestures = app.kioskManager.isGestureNavigationEnabled()
        val tel = app.serverManager.readDeviceTelemetry()
        val binExists = app.serverManager.binaryFile().exists()
        val binSizeMb = if (binExists) app.serverManager.binaryFile().length() / (1024 * 1024) else 0L

        body.addView(Ui.navRow(
            this, R.drawable.ic_monitor,
            "Device Owner (Modo kiosco real)",
            if (isOwner) "Activo · bloqueo total habilitado" else "Inactivo · toca para copiar comando ADB",
            trailingText = if (isOwner) "OK" else "ADB",
            showChevron = !isOwner
        ) {
            if (!isOwner) {
                Ui.confirmDeviceOwner(this) { Ui.copyToClipboard(this, "ADB Device Owner", app.kioskManager.adbProvisionCommand()) }
            } else {
                Toast.makeText(this, "Device Owner activo correctamente", Toast.LENGTH_SHORT).show()
            }
        })
        body.addView(Ui.divider(this))

        body.addView(Ui.navRow(
            this, R.drawable.ic_battery,
            "Optimización de batería",
            if (battOk) "Sin restricciones (recomendado)" else "Restringida · toca para excluir JS-Craft",
            trailingText = if (battOk) "OK" else "Abrir"
        ) {
            try {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(i)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        })
        body.addView(Ui.divider(this))

        if (gestures) {
            body.addView(Ui.navRow(
                this, R.drawable.ic_warning,
                "Navegación por gestos detectada",
                "En algunos móviles el modo kiosco falla con gestos. Si te pasa, usa 3 botones",
                showChevron = false
            ) {})
            body.addView(Ui.divider(this))
        }

        body.addView(Ui.switchRow(
            this, R.drawable.ic_lock,
            "Activar modo kiosco al encender server",
            "Bloquea la pantalla en el servidor automáticamente",
            "No bloquear automáticamente",
            app.prefs.kioskAutoLock
        ) { app.prefs.kioskAutoLock = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_cpu,
            "Suspender otras apps durante el server",
            "Congela apps de terceros (requiere Device Owner)",
            "Dejar otras apps activas",
            app.prefs.kioskSuspendApps
        ) { app.prefs.kioskSuspendApps = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_clock,
            "Abrir automáticamente al encender el móvil",
            "Relanza el último servidor tras reiniciar",
            "Inicio manual",
            app.prefs.kioskAutoStartOnBoot
        ) { app.prefs.kioskAutoStartOnBoot = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_wifi,
            "Reanudar al volver la luz o el Wi-Fi",
            "Solo si el servidor ya estaba encendido antes",
            "Desactivado",
            app.prefs.autoResumeOnPowerOrWifi
        ) { app.prefs.autoResumeOnPowerOrWifi = it })
        body.addView(Ui.divider(this))

        val nStart = String.format(java.util.Locale.US, "%02d:00", app.prefs.nightModeStartHour)
        val nEnd = String.format(java.util.Locale.US, "%02d:00", app.prefs.nightModeEndHour)
        body.addView(Ui.switchRow(
            this, R.drawable.ic_moon,
            "Modo Noche / Ahorro silencioso",
            "De $nStart a $nEnd si está vacío · vuelve a normal si entra alguien",
            "Desactivado",
            app.prefs.nightModeEnabled
        ) { app.prefs.nightModeEnabled = it; render() })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_warning,
            "Protección batería baja (< 10 %)",
            "Auto-guarda el mundo y avisa por el chat cada 10 min",
            "Desactivada",
            app.prefs.lowBatteryAutoSaveAlert
        ) { app.prefs.lowBatteryAutoSaveAlert = it })
        body.addView(Ui.divider(this))

        val critPct = app.prefs.criticalBatteryShutdownPct
        body.addView(Ui.navRow(
            this, R.drawable.ic_battery,
            "Apagado limpio por batería crítica",
            if (critPct > 0) "Guarda y apaga el servidor al llegar al $critPct % sin cable" else "Desactivado",
            trailingText = if (critPct > 0) "$critPct %" else "Off"
        ) {
            val labels = arrayOf("Al 3 %", "Al 4 % (recomendado)", "Al 5 %", "Desactivado")
            val vals = intArrayOf(3, 4, 5, 0)
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Apagado de emergencia")
                .setItems(labels) { _, i ->
                    app.prefs.criticalBatteryShutdownPct = vals[i]
                    render()
                }.show()
        })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_thermometer,
            "Protección térmica automática",
            "Reduce visión temporalmente si supera 44 °C",
            "Desactivada",
            app.prefs.thermalProtectionEnabled
        ) { app.prefs.thermalProtectionEnabled = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_server_stack,
            "Reinicio automático ante crash (Watchdog)",
            "Relanza el servidor automáticamente si se cierra con error",
            "Desactivado",
            app.prefs.watchdogAutoRestart
        ) { app.prefs.watchdogAutoRestart = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_wifi,
            "Panel web local en el Wi-Fi",
            "Activo en http://${tel.localIp}:${app.webPanel.currentPort()} · PIN ${app.prefs.webPanelPin}",
            "Desactivado (controla el server desde el navegador del PC)",
            app.webPanel.isRunning()
        ) { on ->
            app.prefs.webPanelEnabled = on
            if (!on) {
                app.webPanel.stop()
            } else if (!app.webPanel.start(app.prefs.webPanelPort)) {
                app.prefs.webPanelEnabled = false
                Ui.toast(this, "No se pudo abrir el puerto ${app.prefs.webPanelPort}: ${app.webPanel.lastError}", long = true)
            }
            render()
        })
        body.addView(Ui.divider(this))

        // #9: Full server migration import (from another phone)
        body.addView(Ui.navRow(
            this, R.drawable.ic_server_stack,
            "Importar servidor completo (.zip)",
            "Restaura un paquete exportado desde otro móvil (mundo + config + datapacks + waypoints + ops)"
        ) {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            }
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_IMPORT_FULL_BUNDLE)
        })
        body.addView(Ui.divider(this))

        // #10: Smart admin notifications
        body.addView(Ui.switchRow(
            this, R.drawable.ic_users,
            "Alertas: entrada y salida de jugadores",
            "Notifica en Android cuando entra o sale alguien",
            "Desactivado",
            app.prefs.alertOnPlayerJoinLeave
        ) { app.prefs.alertOnPlayerJoinLeave = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_sliders,
            "Alertas: TPS bajos (< 15 TPS)",
            "Notifica si cae el rendimiento del servidor",
            "Desactivado",
            app.prefs.alertOnLowTps
        ) { app.prefs.alertOnLowTps = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.switchRow(
            this, R.drawable.ic_thermometer,
            "Alertas: temperatura alta (>= 42 °C)",
            "Avisa si el teléfono se calienta demasiado",
            "Desactivado",
            app.prefs.alertOnHighTemp
        ) { app.prefs.alertOnHighTemp = it })
        body.addView(Ui.divider(this))

        body.addView(Ui.navRow(
            this, R.drawable.ic_warning,
            "Probar notificación de alerta",
            "Envía una alerta de prueba a la barra de Android"
        ) {
            Ui.testNotification(this, app.prefs.lastActiveServerId, "JS-Craft")
        })
        body.addView(Ui.divider(this))

        body.addView(Ui.navRow(
            this, R.drawable.ic_server_stack,
            "Motor Soulshale (ARM64 Android)",
            if (binExists) "v0.1.0-beta.35+mc26.4.1 · $binSizeMb MB · Apache-2.0" else "Binario no empaquetado",
            showChevron = false
        ) {})
        body.addView(Ui.divider(this))

        val runtime = app.serverManager.modsRuntime
        var hasRuntime = false
        val runtimeRow = Ui.navRow(this, R.drawable.ic_puzzle, "Java y Minecraft para los mods", "Mirando cuánto ocupa…", showChevron = false) {
            val inUse = app.serverManager.activeServerIds().any { app.repository.loadServer(it)?.kind == ServerKind.MODS }
            when {
                inUse -> Ui.toast(this, "Hay un servidor con mods encendido. Páralo antes.", long = true)
                hasRuntime -> Ui.confirm(this, "Borrar Java y Minecraft", "No se toca ningún servidor. Se vuelven a descargar la próxima vez que enciendas uno con mods.", "Borrar") {
                    Ui.work(this, "Borrando", { runtime.remove() }) { recreate() }
                }
            }
        }
        body.addView(runtimeRow)
        Thread {
            // Son miles de archivos: contarlos tarda.
            val mb = runtime.diskBytes() / (1024 * 1024)
            runOnUiThread {
                hasRuntime = mb > 0 // también si la descarga se quedó a medias
                val sub = (runtimeRow.getChildAt(1) as LinearLayout).getChildAt(1) as TextView
                sub.text = if (mb > 0) "$mb MB, para todos los servidores con mods · toca para borrar" else "Se descargan al encender el primer servidor con mods"
            }
        }.start()
        body.addView(Ui.divider(this))

        body.addView(Ui.navRow(
            this, R.drawable.ic_database,
            "Estado del dispositivo",
            "RAM libre: ${tel.availRamMb} MB / ${tel.totalRamMb} MB · IP: ${tel.localIp}\nBatería: ${tel.formatBatteryHeadline()} · ${String.format(java.util.Locale.US, "%.1f", tel.batteryTempC)} °C",
            showChevron = false
        ) {})
        body.addView(Ui.divider(this))

        body.addView(Ui.navRow(
            this, R.drawable.ic_shield,
            "Licencias y atribución (Apache 2.0)",
            "Soulshale © 2026 Hannes Thöne · JS-Craft by Jowy05",
            showChevron = true
        ) {
            showLicenseDialog()
        })
        body.addView(Ui.divider(this))

        root.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(body)
        })
        setContentView(root)
    }

    private fun showLicenseDialog() {
        val text = try {
            assets.open("licenses/SOULSHALE-NOTICE.txt").bufferedReader().readText()
        } catch (_: Exception) {
            "Soulshale — Apache License 2.0 (https://github.com/hthoene/soulshale)"
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Licencias (Apache 2.0)")
            .setMessage(text)
            .setPositiveButton("Cerrar", null)
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_IMPORT_FULL_BUNDLE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            fun import(mine: Boolean) = Ui.work(this, "Importando servidor completo", { app.repository.importFullServerBundle(uri, mine) }) { (cfg, msg) ->
                if (cfg == null) return@work Ui.toast(this, msg, long = true)
                AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Servidor importado").setMessage(msg).setPositiveButton("Vale") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
            }
            AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("¿Es tuyo este servidor?")
                .setMessage(
                    "Si lo has exportado tú desde otro móvil, entra tal cual.\n\nSi te lo ha pasado otra persona, entran el mundo, los datapacks y los mods, pero no sus operadores, " +
                        "listas, tareas ni ajustes escritos a mano: con ellos podría mandar en él. Se queda en «Solo en casa»."
                )
                .setPositiveButton("Es mío") { _, _ -> import(true) }
                .setNegativeButton("Me lo han pasado") { _, _ -> import(false) }
                .show()
        }
    }

    companion object {
        private const val REQ_IMPORT_FULL_BUNDLE = 501
    }
}
