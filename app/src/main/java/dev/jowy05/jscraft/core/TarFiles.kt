package dev.jowy05.jscraft.core

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Saca archivos de un TAR. Solo archivos normales: los enlaces se saltan, y una ruta que se salga de la carpeta lo para todo. */
object TarFiles {
    private const val BLOCK = 512

    fun unpack(input: InputStream, dir: File, cancelled: () -> Boolean, wanted: (String) -> Boolean) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("no se puede crear la carpeta")
        val head = ByteArray(BLOCK)
        val buf = ByteArray(64 * 1024)
        var longName: String? = null
        while (readBlock(input, head) && head.any { it != 0.toByte() }) {
            if (cancelled()) throw CancelledException()
            checkSum(head)
            val size = octal(head, 124, 12)
            val type = head[156].toInt().toChar()
            // GNU tar manda los nombres de más de cien letras en una entrada aparte, justo antes.
            if (type == 'L') {
                if (size > 4096) throw IOException("un nombre de archivo es demasiado largo")
                longName = String(ByteArray(size.toInt()).also { readFully(input, it, it.size) }).trimEnd('\u0000')
                skip(input, padding(size), buf)
                continue
            }
            val prefix = text(head, 345, 155).takeIf { it.isNotEmpty() && text(head, 257, 5) == "ustar" }
            val name = safePath(longName ?: listOfNotNull(prefix, text(head, 0, 100)).joinToString("/"))
            longName = null
            if ((type == '0' || type == '\u0000') && name.isNotEmpty() && wanted(name)) {
                val target = File(dir, name)
                target.parentFile?.mkdirs()
                FileOutputStream(target).use { out ->
                    copy(input, out, size, buf, cancelled)
                    out.fd.sync()
                }
            } else {
                skip(input, size, buf)
            }
            skip(input, padding(size), buf)
        }
    }

    private fun safePath(raw: String): String {
        val parts = raw.split('/').filter { it.isNotEmpty() && it != "." }
        if (raw.startsWith("/") || '\\' in raw || '\u0000' in raw || ".." in parts) throw IOException("el paquete trae una ruta que no vale")
        return parts.joinToString("/")
    }

    private fun copy(input: InputStream, out: FileOutputStream, size: Long, buf: ByteArray, cancelled: () -> Boolean) {
        var left = size
        while (left > 0) {
            if (cancelled()) throw CancelledException()
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw EOFException("el paquete está cortado")
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun skip(input: InputStream, size: Long, buf: ByteArray) {
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) throw EOFException("el paquete está cortado")
            left -= n
        }
    }

    private fun padding(size: Long) = (BLOCK - size % BLOCK) % BLOCK

    /** `false` si el paquete se acaba justo aquí. */
    private fun readBlock(input: InputStream, head: ByteArray): Boolean {
        val first = input.read(head, 0, BLOCK)
        if (first < 0) return false
        readFully(input, head, BLOCK - first, first)
        return true
    }

    private fun readFully(input: InputStream, b: ByteArray, count: Int, at: Int = 0) {
        var done = 0
        while (done < count) {
            val n = input.read(b, at + done, count - done)
            if (n < 0) throw EOFException("el paquete está cortado")
            done += n
        }
    }

    private fun checkSum(head: ByteArray) {
        // La suma se hace con su propio hueco lleno de espacios.
        val sum = head.indices.sumOf { if (it in 148 until 156) 32 else head[it].toInt() and 0xff }
        if (sum.toLong() != octal(head, 148, 8)) throw IOException("el paquete está dañado")
    }

    private fun text(b: ByteArray, at: Int, max: Int): String {
        val end = (at until at + max).firstOrNull { b[it] == 0.toByte() } ?: (at + max)
        return String(b, at, end - at, Charsets.UTF_8)
    }

    private fun octal(b: ByteArray, at: Int, max: Int): Long =
        text(b, at, max).trim().let { if (it.isEmpty()) 0L else it.toLongOrNull(8) ?: throw IOException("el paquete está dañado") }
}
