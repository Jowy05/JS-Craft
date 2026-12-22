package dev.jowy05.jscraft.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Operaciones de disco seguras: escritura atómica (nunca deja un fichero a medias si se llena el
 * disco o se corta la luz) y recorridos que no siguen enlaces simbólicos (`cache` de cada servidor
 * apunta a la caché Vanilla común de todos).
 */
object SafeFiles {
    /** [durable]: espera a que esté en el disco. No hace falta en lo que se regenera en cada arranque. */
    fun writeAtomically(target: File, text: String, durable: Boolean = true) {
        val dir = target.parentFile ?: throw IOException("Ruta sin carpeta: $target")
        dir.mkdirs()
        val tmp = File(dir, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                if (durable) out.fd.sync()
            }
            moveReplacing(tmp, target)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** Renombra sustituyendo el destino; copia solo si el sistema no permite renombrar. */
    fun moveReplacing(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun isLink(f: File): Boolean = Files.isSymbolicLink(f.toPath())

    /** Borra un árbol sin entrar en los enlaces simbólicos: de un enlace solo se quita el enlace. */
    fun deleteTree(root: File): Boolean {
        if (isLink(root)) {
            return try {
                Files.delete(root.toPath())
                true
            } catch (_: IOException) {
                false
            }
        }
        var ok = true
        if (root.isDirectory) {
            root.listFiles()?.forEach { if (!deleteTree(it)) ok = false }
        }
        return (root.delete() || !root.exists()) && ok
    }

    /** Ficheros normales bajo [root], sin seguir enlaces. [skipTop] descarta hijos directos por nombre. */
    fun walkFiles(root: File, skipTop: (String) -> Boolean = { false }): Sequence<File> =
        root.walkTopDown()
            .onEnter { it == root || (!isLink(it) && !(it.parentFile == root && skipTop(it.name))) }
            .filter { it.isFile && !isLink(it) && !(it.parentFile == root && skipTop(it.name)) }

    fun sizeBytes(file: File): Long = when {
        !file.exists() -> 0L
        file.isFile -> file.length()
        else -> walkFiles(file).sumOf { it.length() }
    }
}
