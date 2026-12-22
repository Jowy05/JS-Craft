package dev.jowy05.jscraft.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Direcciones y mensajes de los webhooks de Discord. */
object DiscordWebhook {
    // Entera y sin excepciones: ni otro puerto, ni usuario, ni parámetros que puedan llevarla a otro sitio.
    private val urlRegex = Regex("""https://(discord|discordapp)\.com/api/webhooks/(\d{5,25})/([A-Za-z0-9_-]{20,200})/?""")
    private val markdownRegex = Regex("""[\\*_~`|>#\[\]()<:@-]""")
    private const val MAX_TEXT = 1900
    private const val NO_LINK_PREVIEWS = 4

    /** La dirección lista para usar, o `null` si no es un webhook de Discord. */
    fun parseUrl(raw: String?): String? = raw?.trim()?.takeIf(urlRegex::matches)?.trimEnd('/')

    /** Para enseñarla en pantalla: solo el final del número, que no sirve para escribir en el canal. */
    fun masked(url: String): String =
        "discord.com/…/" + (urlRegex.matchEntire(url)?.groupValues?.get(2)?.takeLast(4)?.let { "••••$it" } ?: "••••") + "/••••••••"

    /** Los nombres los elige cada jugador: que no puedan dar formato ni simular menciones o enlaces. */
    fun escape(name: String): String = name.filterNot { it.isISOControl() }.replace(markdownRegex) { "\\" + it.value }

    fun payload(text: String): String = JSONObject()
        .put("content", if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT) + "…")
        // Vacío = Discord no avisa a nadie aunque el texto lleve @everyone.
        .put("allowed_mentions", JSONObject().put("parse", JSONArray()))
        .put("flags", NO_LINK_PREVIEWS)
        .toString()
}

enum class WebhookResult { SENT, RATE_LIMITED, REJECTED, NO_NETWORK, FAILED, DROPPED }

/**
 * Cola de envío: un solo hilo, que se cierra solo cuando no hay nada, y pocos mensajes en espera. Si no
 * hay red se pierden avisos, pero nunca se acumulan ni esperan a nadie. No escribe nada en el log: los
 * errores de red llevan dentro la dirección, que es secreta.
 */
class WebhookQueue(
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private class Reply(val code: Int, val waitMs: Long)

    private val pool = ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, ArrayBlockingQueue(CAPACITY), { task ->
        Thread(task, "jscraft-webhook").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }).apply { allowCoreThreadTimeOut(true) }

    /** Discord ha pedido no mandar nada antes de este momento. Solo lo toca el hilo de envío. */
    private var notBefore = Long.MIN_VALUE

    fun isIdle(): Boolean = pool.queue.isEmpty()

    /**
     * Apunta un mensaje y vuelve en el acto. [target] se mira al enviarlo: si mientras tanto se ha quitado
     * el webhook, no sale. Los [minor] (entradas y salidas) dejan sitio libre para los importantes.
     */
    fun offer(
        target: () -> String?,
        text: String,
        minor: Boolean = false,
        attempts: Int = MAX_ATTEMPTS,
        done: (WebhookResult) -> Unit = {}
    ) {
        if (minor && pool.queue.size >= CAPACITY / 2) return done(WebhookResult.DROPPED)
        try {
            pool.execute {
                val result = try {
                    deliver(target, DiscordWebhook.payload(text), attempts)
                } catch (_: Exception) {
                    WebhookResult.FAILED
                }
                done(result)
            }
        } catch (_: RejectedExecutionException) {
            done(WebhookResult.DROPPED)
        }
    }

    private fun deliver(target: () -> String?, body: String, attempts: Int): WebhookResult {
        var last = WebhookResult.NO_NETWORK
        for (attempt in 1..attempts) {
            val wait = if (notBefore == Long.MIN_VALUE) 0L else notBefore - now()
            // Una espera larga no se hace: se pierde este aviso y se respeta igualmente para los siguientes.
            if (wait > MAX_WAIT_MS) return WebhookResult.RATE_LIMITED
            if (wait > 0) sleep(wait)
            val url = target() ?: return WebhookResult.DROPPED
            val reply = post(url, body)
            if (reply != null && reply.waitMs > 0) notBefore = now() + reply.waitMs
            last = when {
                reply == null -> WebhookResult.NO_NETWORK
                reply.code in 200..299 -> return WebhookResult.SENT
                reply.code == 429 -> WebhookResult.RATE_LIMITED
                // Borrado o clave cambiada: insistir no lo arregla, y Discord bloquea a quien insiste.
                reply.code == 401 || reply.code == 404 -> return WebhookResult.REJECTED
                reply.code < 500 -> return WebhookResult.FAILED
                else -> WebhookResult.FAILED
            }
            if (reply?.code != 429 && attempt < attempts) sleep(RETRY_MS * attempt)
        }
        return last
    }

    private fun post(url: String, body: String): Reply? {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (_: Exception) {
            return null
        }
        return try {
            conn.requestMethod = "POST"
            // Una redirección mandaría el aviso a otro sitio.
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            // El que pone Android lleva el modelo del móvil.
            conn.setRequestProperty("User-Agent", "JS-Craft")
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            Reply(code, waitAsked(code, conn))
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** Cuánto pide esperar Discord: tras un 429, o porque este era el último mensaje permitido por ahora. */
    private fun waitAsked(code: Int, conn: HttpURLConnection): Long {
        fun header(name: String) = conn.getHeaderField(name)?.toDoubleOrNull()
        val seconds = when {
            code == 429 -> listOfNotNull(retryAfterInBody(conn), header("Retry-After")).maxOrNull() ?: DEFAULT_RETRY_S
            header("X-RateLimit-Remaining") == 0.0 -> header("X-RateLimit-Reset-After") ?: 0.0
            else -> 0.0
        }
        return if (seconds.isFinite() && seconds > 0) (seconds.coerceAtMost(MAX_RETRY_S) * 1000).toLong() + 50 else 0L
    }

    private fun retryAfterInBody(conn: HttpURLConnection): Double? = try {
        val buf = CharArray(2048)
        val n = conn.errorStream?.reader()?.use { it.read(buf) } ?: 0
        if (n <= 0) null else JSONObject(String(buf, 0, n)).optDouble("retry_after").takeIf { it.isFinite() }
    } catch (_: Exception) {
        null
    }

    companion object {
        const val CAPACITY = 20
        const val MAX_ATTEMPTS = 3
        const val MAX_WAIT_MS = 60_000L
        private const val RETRY_MS = 5_000L
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val DEFAULT_RETRY_S = 5.0
        private const val MAX_RETRY_S = 24 * 3600.0
    }
}
