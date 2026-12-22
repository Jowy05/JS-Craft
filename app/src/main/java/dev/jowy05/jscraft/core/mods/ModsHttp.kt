package dev.jowy05.jscraft.core.mods

import dev.jowy05.jscraft.BuildConfig
import dev.jowy05.jscraft.core.ModrinthCatalog
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL

/** Error con un texto que se puede enseñar tal cual al usuario. */
open class ModsException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** El servidor ha contestado, pero con un código de error. */
class HttpStatusException(val code: Int, host: String) : ModsException("$host ha contestado con el error $code")

/** Hash publicado por la fuente oficial de un archivo. */
data class FileHash(val algorithm: Algorithm, val hex: String) {
    enum class Algorithm(val javaName: String, val hexLength: Int) {
        SHA512("SHA-512", 128), SHA256("SHA-256", 64), SHA1("SHA-1", 40)
    }

    fun matches(file: File): Boolean =
        ModrinthCatalog.digestOf(file, algorithm.javaName).equals(hex, ignoreCase = true)

    companion object {
        private val HEX = Regex("[0-9a-fA-F]+")

        /** null si [hex] no tiene la forma de ese algoritmo: un hash que no se puede comprobar no sirve. */
        fun of(algorithm: Algorithm, hex: String?): FileHash? =
            hex?.trim()?.takeIf { it.length == algorithm.hexLength && HEX.matches(it) }?.let { FileHash(algorithm, it.lowercase()) }
    }
}

/**
 * Límite de peticiones por minuto. Modrinth admite 300 por IP y el móvil comparte la IP con el resto de la
 * casa, así que se usa bastante menos. También obedece a lo que diga el servidor (`X-Ratelimit-*`, 429).
 */
class RequestLimiter(
    private val maxPerMinute: Int = 120,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) }
) {
    private val sent = ArrayDeque<Long>()
    private var pausedUntil = Long.MIN_VALUE

    /** Espera, si hace falta, hasta que se pueda hacer otra petición. */
    @Synchronized
    fun acquire() {
        while (true) {
            val t = now()
            while (sent.isNotEmpty() && t - sent.first() >= WINDOW_MS) sent.removeFirst()
            val readyAt = maxOf(pausedUntil, if (sent.size >= maxPerMinute) sent.first() + WINDOW_MS else t)
            if (readyAt <= t) {
                sent.addLast(t)
                return
            }
            sleep(readyAt - t)
        }
    }

    /** El servidor pide parar [seconds] segundos. Con tope, para que una cabecera absurda no cuelgue la app. */
    @Synchronized
    fun pause(seconds: Long) {
        pausedUntil = maxOf(pausedUntil, now() + seconds.coerceIn(1, 60) * 1000)
    }

    private companion object {
        const val WINDOW_MS = 60_000L
    }
}

/**
 * Cliente HTTP de los mods. Solo habla con las direcciones que acepta [allowed] y lo vuelve a comprobar en
 * cada redirección. Todo es bloqueante: hay que llamarlo fuera del hilo principal.
 */
class ModsHttp(
    private val limiter: RequestLimiter = RequestLimiter(),
    private val allowed: (URL) -> Boolean
) {
    fun accepts(url: String): Boolean = try {
        allowed(URL(url))
    } catch (_: IOException) {
        false
    }

    fun getBytes(url: String): ByteArray = api(url, null)

    fun getText(url: String): String = getBytes(url).toString(Charsets.UTF_8)

    fun postJson(url: String, body: JSONObject): String =
        api(url, body.toString().toByteArray(Charsets.UTF_8)).toString(Charsets.UTF_8)

    /**
     * Descarga [url] en [dest] y comprueba tamaño y hash. Si algo falla, borra [dest]: lo que queda en disco
     * al volver está siempre comprobado. Quien llama lo mueve a su sitio.
     */
    fun download(url: String, size: Long?, hash: FileHash, dest: File, onBytes: (Long) -> Unit = {}) {
        val name = url.substringBefore('?').substringAfterLast('/')
        val dir = dest.absoluteFile.parentFile ?: throw ModsException("Ruta sin carpeta: $dest")
        dir.mkdirs()
        if (size != null && dir.usableSpace < size) throw ModsException("No queda espacio para descargar $name")
        var ok = false
        try {
            withConnection(url, null) { conn -> save(conn, name, size, dest, onBytes) }
            if (!hash.matches(dest)) throw ModsException("$name no coincide con el archivo publicado: se ha descartado")
            ok = true
        } finally {
            if (!ok) dest.delete()
        }
    }

    private fun save(conn: HttpURLConnection, name: String, size: Long?, dest: File, onBytes: (Long) -> Unit) {
        if (conn.responseCode !in 200..299) throw HttpStatusException(conn.responseCode, conn.url.host)
        val limit = size ?: MAX_UNKNOWN_SIZE
        var total = 0L
        conn.inputStream.use { input ->
            saving(name) { FileOutputStream(dest) }.use { out ->
                input.forEachChunk { buf, n ->
                    total += n
                    // Sin esto, un servidor averiado podría llenar el móvil.
                    if (total > limit) throw ModsException("$name ocupa más de lo que dice su ficha")
                    saving(name) { out.write(buf, 0, n) }
                    onBytes(n.toLong())
                }
                saving(name) { out.fd.sync() }
            }
        }
        if (size != null && total != size) throw ModsException("La descarga de $name se ha quedado a medias")
    }

    /** Un fallo del disco no se debe contar como fallo de la conexión. */
    private inline fun <T> saving(name: String, block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw ModsException("No se ha podido guardar $name (¿queda espacio?)", e)
    }

    private fun api(url: String, body: ByteArray?): ByteArray {
        var attempt = 1
        while (true) {
            limiter.acquire()
            val answer = withConnection(url, body) { conn -> read(conn, lastAttempt = attempt == MAX_ATTEMPTS) }
            if (answer != null) return answer
            attempt++
        }
    }

    /** null si el servidor pide esperar y hay que repetir. */
    private fun read(conn: HttpURLConnection, lastAttempt: Boolean): ByteArray? {
        val code = conn.responseCode
        val reset = conn.getHeaderField("X-Ratelimit-Reset")?.toLongOrNull()
        if (code == 429) {
            limiter.pause(conn.getHeaderField("Retry-After")?.toLongOrNull() ?: reset ?: 10)
            if (!lastAttempt) return null
        } else if (conn.getHeaderField("X-Ratelimit-Remaining")?.toLongOrNull() == 0L) {
            limiter.pause(reset ?: 10)
        }
        if (code !in 200..299) throw HttpStatusException(code, conn.url.host)
        val out = ByteArrayOutputStream()
        conn.inputStream.use { input ->
            input.forEachChunk { buf, n ->
                if (out.size() + n > MAX_ANSWER) throw ModsException("La respuesta de ${conn.url.host} es demasiado grande")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    /** Sigue las redirecciones a mano: `HttpURLConnection` no dejaría comprobar a dónde llevan. */
    private fun <T> withConnection(url: String, body: ByteArray?, use: (HttpURLConnection) -> T): T {
        var current = URL(url)
        repeat(MAX_REDIRECTS + 1) {
            if (!allowed(current)) throw ModsException("Dirección no permitida: ${current.protocol}://${current.host}")
            val conn = current.openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10_000
                conn.readTimeout = 25_000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body) }
                }
                if (conn.responseCode !in REDIRECTS) return use(conn)
                val location = conn.getHeaderField("Location")
                    ?: throw ModsException("${current.host} redirige sin decir a dónde")
                current = URL(current, location)
            } catch (e: ModsException) {
                throw e
            } catch (e: InterruptedIOException) {
                // También es la excepción del tiempo de espera; una cancelación de verdad deja marcado el hilo.
                if (Thread.currentThread().isInterrupted) throw e
                throw ModsException("${current.host} no contesta (revisa la conexión)", e)
            } catch (e: IOException) {
                throw ModsException("No se ha podido conectar con ${current.host} (revisa la conexión)", e)
            } finally {
                conn.disconnect()
            }
        }
        throw ModsException("Demasiadas redirecciones al abrir ${URL(url).host}")
    }

    /** Lee a trozos y para si se interrumpe el hilo, para poder cancelar descargas largas. */
    private inline fun InputStream.forEachChunk(use: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(32 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Cancelado")
            val n = read(buf)
            if (n < 0) return
            use(buf, n)
        }
    }

    companion object {
        /** Modrinth pide que identifique la app. Sin nombres, cuentas ni correos de nadie. */
        const val USER_AGENT = "JS-Craft/${BuildConfig.VERSION_NAME} (Android; servidores de Minecraft)"

        private const val MAX_ANSWER = 16 * 1024 * 1024
        private const val MAX_UNKNOWN_SIZE = 64L * 1024 * 1024
        private const val MAX_REDIRECTS = 4
        private const val MAX_ATTEMPTS = 3
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** Uno para toda la app: el límite de peticiones es por IP, no por pantalla. */
        val modrinth: ModsHttp by lazy { ModsHttp(allowed = httpsOnly("api.modrinth.com", "cdn.modrinth.com")) }

        val fabric: ModsHttp by lazy {
            ModsHttp(
                allowed = httpsOnly(
                    "piston-meta.mojang.com", "piston-data.mojang.com", "meta.fabricmc.net", "maven.fabricmc.net"
                )
            )
        }

        fun httpsOnly(vararg hosts: String): (URL) -> Boolean = { url ->
            url.protocol == "https" && url.host.lowercase() in hosts && url.port in setOf(-1, 443) && url.userInfo == null
        }
    }
}

/** `optString` de Android devuelve el texto "null" si el campo es null. */
internal fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

internal fun JSONObject.textOrNull(key: String): String? = text(key).ifEmpty { null }

internal fun JSONObject.texts(key: String): List<String> =
    optJSONArray(key)?.let { arr -> (0 until arr.length()).map { arr.optString(it) } }.orEmpty()

internal fun JSONObject.objects(key: String): List<JSONObject> =
    optJSONArray(key)?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }.orEmpty()

/** Una respuesta que no se entiende se cuenta como error del servidor, no como fallo de la app. */
internal inline fun <T> parsing(source: String, block: () -> T): T = try {
    block()
} catch (e: JSONException) {
    throw ModsException("No se entiende la respuesta de $source", e)
}
