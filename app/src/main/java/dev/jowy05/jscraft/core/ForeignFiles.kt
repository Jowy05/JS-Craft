package dev.jowy05.jscraft.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

// Leer archivos que vienen de fuera: hechos con cualquier programa, a medias o preparados para hacer daño.

/** Windows guarda las ñ y los acentos en su codificación antigua, y hasta Android 14 leerlos como UTF-8 falla. Los marcados como UTF-8 salen bien igual. */
internal fun foreignZip(file: File): ZipFile = ZipFile(file, Charsets.ISO_8859_1)

/**
 * Igual, leyendo de seguido. [budget] es cuánto se puede descomprimir en total: un archivo pequeño puede llevar dentro otro que no se acaba
 * nunca, y para saltárselo hay que descomprimirlo.
 */
internal class ForeignZipStream(input: InputStream, private val budget: LongArray = longArrayOf(Long.MAX_VALUE)) : ZipInputStream(input, Charsets.ISO_8859_1) {
    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
        if (it > 0) budget[0] -= it.toLong()
        if (budget[0] < 0) throw IOException("demasiado grande")
    }
}

/** El lector de JSON de Android se llama a sí mismo en cada nivel: con miles se queda sin pila, y eso cerraba la app. */
internal fun foreignJson(text: String): JSONObject = nestedSafely { JSONObject(text) }

internal fun foreignJsonArray(text: String): JSONArray = nestedSafely { JSONArray(text) }

private inline fun <T> nestedSafely(read: () -> T): T = try {
    read()
} catch (_: StackOverflowError) {
    throw JSONException("demasiados niveles")
}

/** El texto de uno de los archivos pequeños de un servidor: listas, puntos guardados… Pueden venir en un ZIP de otro. */
internal fun File.readSmall(): String = if (length() > 8L * 1024 * 1024) throw IOException("$name es demasiado grande") else readText()

/** Como `readNBytes`, que no existe en Android 10 a 12: con ese nombre, Kotlin llamaría al del sistema. */
internal fun InputStream.readUpTo(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Copia lo que trae el usuario: se puede cancelar, y se para antes de llenar el móvil, que dejaría sin sitio a los mundos. */
internal class Copier(private val freeBytes: () -> Long, val cancelled: () -> Boolean = { false }) {
    private var untilCheck = 0L

    fun copy(input: InputStream, out: OutputStream) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            if (cancelled()) throw IOException("Cancelado.")
            if (untilCheck <= 0) {
                if (freeBytes() < MIN_FREE) throw IOException(NO_ROOM)
                untilCheck = 16L * MB
            }
            val n = input.read(buf)
            if (n < 0) return
            out.write(buf, 0, n)
            untilCheck -= n
        }
    }

    /** Antes de empezar algo que va a ocupar [bytes]: mejor saberlo ya que después de descargar 300 MB. */
    fun requireRoom(bytes: Long) {
        val free = freeBytes()
        if (free - bytes < MIN_FREE) throw IOException("No hay sitio en el móvil: hacen falta ${(bytes + MIN_FREE) / MB} MB libres y quedan ${free / MB} MB.")
    }

    companion object {
        private const val MB = 1024 * 1024
        private const val MIN_FREE = 200L * MB
        const val NO_ROOM = "No queda sitio en el móvil."
    }
}
