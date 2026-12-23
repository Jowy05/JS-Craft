package dev.jowy05.jscraft.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Archivo que se descarga: cómo se llama en pantalla, de dónde sale (en orden de preferencia), cuánto pesa y su SHA-256. */
data class RemoteFile(val label: String, val urls: List<String>, val bytes: Long, val sha256: String)

/** Se ha pedido parar. Lo ya descargado se conserva. */
class CancelledException : IOException("Cancelado")

/**
 * Descarga archivos grandes con una conexión mala: si se corta, sigue donde iba, también en otra pasada o tras cerrar la app.
 * Solo da por bueno lo que coincide con su SHA-256; lo demás lo borra.
 */
class VerifiedDownload(private val allowHttp: Boolean = false, private val pauseMs: Long = 1000) {

    /** [onBytes] recibe lo que lleva el archivo en total, contando lo de otras veces. */
    fun fetch(file: RemoteFile, dest: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit) {
        if (dest.length() == file.bytes && matches(dest, file)) return onBytes(file.bytes)
        dest.parentFile?.mkdirs()
        var problem: IOException? = null
        for (url in file.urls) {
            try {
                fetchFrom(url, file, dest, cancelled, onBytes)
                return
            } catch (e: CancelledException) {
                throw e
            } catch (e: IOException) {
                if (isDiskFull(e)) {
                    dest.delete()
                    throw IOException("No queda sitio en el móvil para ${file.label}")
                }
                // Si una dirección da otro archivo y la siguiente no contesta, lo primero es lo que hay que contar.
                if (problem !is WrongFileException) problem = e
            }
        }
        throw IOException("No se ha podido descargar ${file.label}: ${reason(problem)}", problem)
    }

    private fun fetchFrom(url: String, file: RemoteFile, dest: File, cancelled: () -> Boolean, onBytes: (Long) -> Unit) {
        var attempts = 0
        while (true) {
            val before = dest.length().takeIf { it < file.bytes } ?: 0L.also { dest.delete() }
            try {
                transfer(url, file, dest, before, cancelled, onBytes)
                if (matches(dest, file)) return
                dest.delete()
                // Lo que había de otra vez podía estar mal: se repite entera antes de culpar al archivo.
                if (before == 0L) throw WrongFileException()
            } catch (e: IOException) {
                if (e is CancelledException || e is FinalException || isDiskFull(e)) throw e
                // Con una conexión que se corta pero avanza, se sigue las veces que haga falta.
                attempts = if (dest.length() > before) 1 else attempts + 1
                if (attempts >= MAX_ATTEMPTS) throw e
                pause(pauseMs * attempts, cancelled)
            }
        }
    }

    private fun transfer(url: String, file: RemoteFile, dest: File, from: Long, cancelled: () -> Boolean, onBytes: (Long) -> Unit) {
        if (cancelled()) throw CancelledException()
        val conn = open(url)
        try {
            if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
            val code = conn.responseCode
            checkSecure(conn.url)
            val resumed = code == HttpURLConnection.HTTP_PARTIAL && conn.getHeaderField("Content-Range")?.startsWith("bytes $from-") == true
            if (code == HTTP_RANGE_NOT_SATISFIABLE) dest.delete()
            if (code != HttpURLConnection.HTTP_OK && !resumed) {
                val text = "la página de descarga contesta con el error $code"
                throw if (code in RETRY_CODES || code >= 500) BusyException(text) else FinalException(text)
            }
            var done = if (resumed) from else 0L
            val coming = conn.getHeaderFieldLong("Content-Length", -1)
            if (coming >= 0 && done + coming != file.bytes) throw WrongFileException()
            FileOutputStream(dest, resumed).use { out ->
                conn.inputStream.use { input ->
                    val buf = ByteArray(64 * 1024)
                    onBytes(done)
                    while (true) {
                        if (cancelled()) throw CancelledException()
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > file.bytes) throw WrongFileException()
                        out.write(buf, 0, n)
                        onBytes(done)
                    }
                }
            }
            if (done < file.bytes) throw SocketException("La conexión se ha cortado")
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val u = URL(url)
        checkSecure(u)
        return (u.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "JS-Craft (Android)")
            // Sin esto Android pide el archivo comprimido, y no se podría seguir a medias.
            setRequestProperty("Accept-Encoding", "identity")
        }
    }

    private fun checkSecure(url: URL) {
        if (!allowHttp && url.protocol != "https") throw FinalException("la dirección no es segura")
    }

    private fun pause(ms: Long, cancelled: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (cancelled()) throw CancelledException()
            Thread.sleep(minOf(100, ms))
        }
    }

    private fun matches(f: File, file: RemoteFile) = f.length() == file.bytes && sha256(f).equals(file.sha256, ignoreCase = true)

    private fun reason(e: IOException?): String = when (e) {
        is FinalException, is BusyException -> e.message.orEmpty()
        is SSLHandshakeException, is SSLPeerUnverifiedException ->
            "falla la conexión segura. Mira que la fecha del móvil esté bien y que la Wi-Fi no pida iniciar sesión"
        else -> "no hay conexión a Internet o se corta. Vuelve a intentarlo y seguirá donde iba"
    }

    /** Repetir no lo arregla. */
    private open class FinalException(message: String) : IOException(message)

    private class WrongFileException : FinalException("el archivo que ha llegado no es el que se esperaba")

    private class BusyException(message: String) : IOException(message)

    companion object {
        private const val MAX_ATTEMPTS = 5
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private val RETRY_CODES = setOf(408, HTTP_RANGE_NOT_SATISFIABLE, 429)

        fun isDiskFull(e: Throwable?): Boolean =
            generateSequence(e) { it.cause }.take(5).any { val m = it.message.orEmpty(); "ENOSPC" in m || "No space left" in m }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
