package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.DirectState
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** La red de casa: la IP que tiene en ella este móvil y la del router. Con una [vpn] puesta, lo de fuera no llega por el router. */
data class HomeNetwork(val phoneIp: String, val routerIp: String, val vpn: Boolean = false)

/** Lo que el móvil no puede saber solo: con qué IP se le ve desde fuera y si se llega hasta él. Se pregunta a dos servicios gratuitos. */
open class OutsideWorld {
    /** Quien mira si se llega guarda cada respuesta un minuto: hasta que pasa, puede repetir la de antes. */
    internal open val keptAnswerMs = 70_000L

    open fun myIp(): String? = sequenceOf("https://api.ipify.org", "https://checkip.amazonaws.com").firstNotNullOfOrNull { read(it)?.trim()?.takeIf(::isPublic) }

    /** ¿Contesta ahí un servidor de Minecraft? `null` si no se ha podido mirar. */
    open fun reaches(ip: String, port: Int): Boolean? = try {
        read("https://api.mcstatus.io/v2/status/java/$ip:$port?query=false&timeout=7")?.let(::foreignJson)?.takeIf { it.has("online") }?.optBoolean("online")
    } catch (_: org.json.JSONException) {
        null
    }

    private fun read(url: String): String? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "JS-Craft (Android)")
        }
        try {
            if (conn.responseCode == 200) conn.inputStream.use { it.readUpTo(MAX_ANSWER) }.toString(Charsets.UTF_8) else null
        } finally {
            conn.disconnect()
        }
    } catch (_: IOException) {
        null
    }

    companion object {
        internal val IPV4 = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")
        private const val MAX_ANSWER = 512 * 1024

        /** Una IP con la que se puede llegar a una casa: ni de una red privada ni de las que las operadoras reparten entre varios clientes. */
        internal fun isPublic(ip: String): Boolean {
            if (!IPV4.matches(ip)) return false
            val (a, b, c, d) = ip.split('.').map { it.toInt() }
            if (listOf(a, b, c, d).any { it > 255 }) return false
            return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && b in 64..127 || a == 169 && b == 254 || a == 172 && b in 16..31 || a == 192 && b == 168)
        }

        /** ¿Viene de fuera de casa quien ha entrado desde [ip]? Lo mismo que miran en la puerta el motor y el puente. */
        internal fun isOutside(ip: String): Boolean {
            val address = ip.removePrefix("::ffff:")
            return if (address.contains(':')) address.substringBefore(':').toIntOrNull(16) in 0x2000..0x3fff else isPublic(address)
        }
    }
}

/**
 * Entrar directo, sin pasar por nadie: el router tiene abierto un puerto que lleva a este móvil. Lo abre una persona en la página del
 * router, y así solo se abre ese y solo hacia aquí; la app no le pide nada al router. Lo que hace es decir con qué dirección se entra,
 * mirar si se llega desde fuera y avisar si cambia algo.
 */
class DirectAccess(
    val name: String,
    private val port: Int,
    private val world: OutsideWorld,
    private val home: () -> HomeNetwork?,
    /** No se quiere que se llegue, y se espera a que alguien quite la regla del router: se pregunta también cuando sí se llega. */
    private val guarding: Boolean = false,
    private val onChange: (DirectState) -> Unit
) {
    private val lock = Object()
    @Volatile
    private var stopped = false
    private var asked = false
    /** Cuándo se ha pedido mirar, o cerrado la puerta. Hasta que pasa un rato, la respuesta puede ser de antes. 0: ya ha pasado. */
    private var askedAtMs = 0L
    private var closedAtMs = if (guarding) System.currentTimeMillis() else 0L
    private var tries = 0
    private var seen: Pair<String, String>? = null
    private var reachable: Boolean? = null

    fun start() = Thread({
        while (!stopped) {
            val wait = try {
                step()
            } catch (e: Throwable) {
                // Aquí se lee lo que contestan otros: pase lo que pase, no se cierra la app con el servidor dentro.
                android.util.Log.e("JSCraft", "Mirando la entrada directa", e)
                SOON_MS
            }
            synchronized(lock) { if (!stopped && !asked) lock.wait(wait) }
        }
    }, "jscraft-directa").apply { isDaemon = true }.start()

    fun stop() {
        stopped = true
        synchronized(lock) { lock.notifyAll() }
    }

    fun checkNow() = synchronized(lock) {
        asked = true
        lock.notifyAll()
    }

    /** Mira cómo está todo y devuelve cuánto esperar hasta la próxima vez. */
    internal fun step(): Long {
        val force = synchronized(lock) { asked.also { asked = false } }
        if (force) {
            tries = 0
            askedAtMs = System.currentTimeMillis()
        }
        val net = home()
        val ip = if (net == null) null else world.myIp()
        if (net == null || ip == null) {
            seen = null
            report(DirectState("", false, if (net == null) "El móvil no está en ningún Wi-Fi. Con datos móviles no se puede entrar directo." else "No se ha podido averiguar la dirección de tu casa. ¿Hay internet?"))
            return SOON_MS
        }
        // La dirección se mira siempre; si se llega o no, solo cuando puede haber cambiado: es un servicio de otros.
        val now = ip to net.phoneIp
        if (force || now != seen || reachable != true || guarding || askedAtMs != 0L) {
            // Antes de preguntar: lo que cuenta es si la respuesta ya puede ser nueva.
            val fresh = System.currentTimeMillis() - world.keptAnswerMs
            if (askedAtMs <= fresh) askedAtMs = 0L
            if (closedAtMs <= fresh) closedAtMs = 0L
            val answer = world.reaches(ip, port)
            // Si falla quien lo mira, sigue valiendo lo último que dijo de esta misma dirección.
            if (answer != null || now != seen) reachable = answer
        }
        seen = now
        // Recién cerrado, un «sí» puede ser de antes de cerrar: no se da la alarma hasta verlo otra vez.
        if (guarding && reachable == true && closedAtMs != 0L) return AGAIN_MS
        val note = when (reachable) {
            true -> "Se llega desde fuera."
            false -> if (net.vpn) "No se llega desde fuera porque el móvil tiene una VPN puesta. Quítala para entrar directo."
            else "Todavía no se llega desde fuera. Abre en tu router el puerto $port (TCP) hacia ${net.phoneIp}, que es este móvil." +
                if (tries < QUICK_TRIES) "" else " Si ya lo has abierto, puede que tu operadora comparta tu IP con otras casas: pídele una propia."
            null -> "No se ha podido comprobar si se llega desde fuera."
        }
        report(DirectState(address(name, ip, port), reachable, note, ip))
        if (reachable == true) tries = 0
        return when {
            askedAtMs != 0L || closedAtMs != 0L -> AGAIN_MS
            reachable == true -> if (guarding) LATER_MS else CALM_MS
            tries++ < QUICK_TRIES -> SOON_MS
            else -> LATER_MS
        }
    }

    private fun report(state: DirectState) {
        if (!stopped) onChange(state)
    }

    companion object {
        private const val AGAIN_MS = 20_000L
        private const val SOON_MS = 60_000L
        private const val LATER_MS = 5 * 60_000L
        private const val CALM_MS = 10 * 60_000L
        private const val QUICK_TRIES = 15

        /** sslip.io convierte en nombre cualquier IP que lleve dentro, sin registrarse. Lo de delante es libre. */
        fun address(name: String, ip: String, port: Int): String {
            val host = if (name.isEmpty()) ip else "$name.${ip.replace('.', '-')}.sslip.io"
            return if (port == 25565) host else "$host:$port"
        }
    }
}
