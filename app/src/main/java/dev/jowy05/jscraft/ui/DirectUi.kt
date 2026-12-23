package dev.jowy05.jscraft.ui

import android.app.Activity
import android.app.AlertDialog
import android.view.View
import android.widget.TextView
import dev.jowy05.jscraft.JsCraftApp
import dev.jowy05.jscraft.R
import dev.jowy05.jscraft.core.HomeNetwork
import dev.jowy05.jscraft.model.OutsideAccess
import dev.jowy05.jscraft.model.ServerStatus

/** Lo que hay que hacer en el router para la entrada directa, y cómo va. */
object DirectUi {
    private val app get() = JsCraftApp.instance

    /** Qué abrir, en una línea. */
    fun rule(port: Int, home: HomeNetwork?): String =
        if (home == null) "Conecta el móvil al Wi-Fi de casa: con datos móviles no se puede entrar directo." else "Puerto $port, TCP, hacia ${home.phoneIp} (este móvil)"

    fun showSteps(a: Activity, port: Int, home: HomeNetwork?) {
        if (home == null) return Ui.toast(a, rule(port, null), long = true)
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Abrir el puerto en tu router")
            .setMessage(
                "1. Con el Wi-Fi de casa, abre http://${home.routerIp} en un navegador.\n\n" +
                    "2. Entra con la contraseña del router. Suele estar en su pegatina y no es la del Wi-Fi.\n\n" +
                    "3. Busca «Puertos», «Abrir puertos» o «NAT» y añade esto:\n" +
                    "     Nombre: JS-Craft\n     Protocolo: TCP\n     Puerto externo: $port\n     Puerto interno: $port\n     Dispositivo o IP: ${home.phoneIp}\n\n" +
                    "4. Guarda.\n\n" +
                    "Abre solo ese puerto. No actives DMZ ni UPnP, y si UPnP está encendido, apágalo: cualquier aparato de la casa podría abrir puertos.\n\n" +
                    "Si el router le cambia la IP a este móvil, dejará de llegar gente y la app te dirá la nueva. Para que no pase, fija su IP en el apartado «DHCP» del router.\n\n" +
                    "Para darte la dirección y comprobarla, la app pregunta a ipify (o a Amazon, si no contesta) y a mcstatus.io, que ven tu IP. El nombre lo pone sslip.io."
            )
            .setPositiveButton("Vale", null)
            .setNeutralButton("Copiar la IP") { _, _ -> Ui.copyToClipboard(a, "IP de este móvil", home.phoneIp) }
            .show()
    }

    /** Ya no se quiere la entrada directa, sino [now]: la regla sigue en el router, y solo la puede quitar una persona. */
    fun showClose(a: Activity, port: Int, now: OutsideAccess) {
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Quita también la regla del router")
            .setMessage(
                (if (now == OutsideAccess.TUNNEL) "Tus amigos entran ahora por la dirección del túnel, y por el puerto ya no." else "Este servidor ya no deja pasar a nadie de fuera.") +
                    " Pero el puerto $port sigue abierto en tu router, y la app no puede cerrarlo.\n\n" +
                    "Entra en http://${app.serverManager.homeNetwork()?.routerIp ?: "192.168.1.1"} y borra la regla donde la pusiste."
            )
            .setPositiveButton("Vale", null)
            .show()
    }

    /** Un texto al día mientras se ve; vacío, no ocupa sitio. La página de Conexión no se rehace sola, que se perdería lo que se esté escribiendo. */
    fun live(a: Activity, everyMs: Long = 1000L, read: () -> Pair<CharSequence, Int>): TextView = object : TextView(a) {
        private val look = object : Runnable {
            override fun run() {
                val (now, color) = read()
                if (now.toString() != text.toString()) text = now
                setTextColor(a.getColor(color))
                visibility = if (now.isEmpty()) View.GONE else View.VISIBLE
                postDelayed(this, everyMs)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            look.run()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(look)
            super.onDetachedFromWindow()
        }
    }

    /** Si se llega desde fuera. */
    fun statusView(a: Activity, serverId: String): TextView = live(a) {
        val st = app.serverManager.getState(serverId)
        val direct = st.direct
        when {
            direct != null -> direct.note to when (direct.reachable) { true -> R.color.status_online; false -> R.color.status_starting; null -> R.color.text_secondary }
            app.serverManager.isDirectOpen(serverId) -> "Comprobando si se llega desde fuera…" to R.color.text_secondary
            st.status == ServerStatus.ONLINE -> "Dale a «Guardar» para abrirla. Si ya lo has hecho, reinicia el servidor." to R.color.status_starting
            else -> "Al encender el servidor se comprueba si se llega desde fuera." to R.color.text_secondary
        }
    }.apply {
        textSize = 12.5f
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    /** Avisa de que el puerto de un servidor que no es de entrada directa sigue abierto en el router. */
    fun leftOpenView(a: Activity, serverId: String, port: Int): TextView = live(a) {
        when {
            app.serverManager.getState(serverId).leftOpen -> "Desde fuera todavía se entra: el puerto $port sigue abierto en tu router. Borra allí esa regla." to R.color.status_danger
            app.prefs.mayBeOpen(port) -> "Si abriste el puerto $port en tu router, borra allí la regla." to R.color.status_starting
            else -> "" to R.color.text_secondary
        }
    }.apply { textSize = 12.5f }

    /** Averigua la IP con la que se ve la casa desde fuera, para enseñar la dirección entera. */
    fun findIp(a: Activity, done: (String) -> Unit) = Thread {
        val ip = try {
            app.serverManager.outsideWorld.myIp()
        } catch (_: Throwable) {
            null
        } ?: return@Thread
        a.runOnUiThread { if (Ui.alive(a)) done(ip) }
    }.start()
}
