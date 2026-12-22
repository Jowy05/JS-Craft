package dev.jowy05.jscraft.core

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32

/** Un fichero de la carpeta elegida. [ref] es lo que la carpeta necesita para volver a encontrarlo. */
data class BackupFile(val ref: String, val name: String)

/** Una copia terminada. [createdAtMs] sale del nombre: la fecha del fichero cambia al moverlo. */
data class ExternalBackup(val file: BackupFile, val createdAtMs: Long)

/** [needsFolder]: la carpeta ya no sirve (permiso retirado, borrada, tarjeta fuera) y hay que elegirla otra vez. */
data class ExternalBackupResult(val ok: Boolean, val message: String, val needsFolder: Boolean = false)

/** La carpeta no se puede usar: sin permiso, borrada o en una tarjeta que ya no está. */
class BackupFolderLostException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Carpeta de destino. Todas las operaciones lanzan [IOException] si fallan. */
interface BackupFolder {
    /** Solo ficheros, sin subcarpetas. */
    fun list(): List<BackupFile>
    fun create(name: String): BackupFile
    fun write(file: BackupFile, input: InputStream)
    fun open(file: BackupFile): InputStream
    /** Devuelve el fichero con el nombre que le ha quedado de verdad: algunas carpetas lo cambian. */
    fun rename(file: BackupFile, newName: String): BackupFile
    fun delete(file: BackupFile)
}

/**
 * Guarda una copia completa en una [BackupFolder] y conserva solo las últimas.
 *
 * La copia se escribe como `.part`, se relee para comprobarla y solo entonces pasa a `.zip`. Las
 * antiguas se borran al final, cuando la nueva ya está en la carpeta: un fallo a medias nunca
 * cuesta una copia buena. Solo se tocan ficheros con el nombre exacto de las copias de ese servidor.
 */
object ExternalBackupRunner {
    /** [export] crea el paquete en el fichero que recibe y devuelve si pudo y un mensaje para el usuario. */
    fun run(
        folder: BackupFolder,
        serverId: String,
        keep: Int,
        nowMs: Long,
        tempZip: File,
        export: (File) -> Pair<Boolean, String>
    ): ExternalBackupResult {
        try {
            // Antes de empaquetar: si la carpeta no está, se sabe ya y no después de varios minutos.
            val before = folder.list()
            before.filter { isPartial(it.name, serverId) }.forEach { deleteQuietly(folder, it) }

            val (exported, exportMsg) = export(tempZip)
            if (!exported) return ExternalBackupResult(false, exportMsg)

            val name = freeName(serverId, nowMs, before)
            store(folder, tempZip, name)
            val failed = rotate(folder, serverId, keep, name)
            val warning = if (failed == 0) "" else ". No se pudieron borrar $failed copias antiguas"
            return ExternalBackupResult(true, "Copia guardada: $name$warning")
        } catch (e: BackupFolderLostException) {
            return ExternalBackupResult(false, e.message ?: "No se puede usar la carpeta de copias", needsFolder = true)
        } catch (e: Exception) {
            return ExternalBackupResult(false, "No se pudo guardar la copia: ${e.message ?: "error de disco"}")
        } finally {
            tempZip.delete()
        }
    }

    /** Copias terminadas de un servidor, de la más nueva a la más antigua. */
    fun backupsOf(serverId: String, files: List<BackupFile>): List<ExternalBackup> =
        files.mapNotNull { f -> createdAt(f.name, serverId)?.let { ExternalBackup(f, it) } }
            .sortedByDescending { it.createdAtMs }

    /** Fecha en UTC: con hora local, el cambio de hora desordenaría las copias. */
    fun fileName(serverId: String, timeMs: Long): String = "$PREFIX${serverId}_${stampFormat().format(Date(timeMs))}$ZIP"

    private fun store(folder: BackupFolder, zip: File, name: String) {
        var current = folder.create(name + PART)
        try {
            FileInputStream(zip).use { folder.write(current, it) }
            if (folder.open(current).use(::crc) != FileInputStream(zip).use(::crc)) {
                throw IOException("la copia no coincide con el original")
            }
            current = folder.rename(current, name)
            if (current.name != name) throw IOException("la carpeta cambia el nombre de los archivos")
        } catch (e: Exception) {
            deleteQuietly(folder, current)
            throw e
        }
    }

    /** Devuelve cuántas antiguas no se pudieron borrar. La copia nueva ya está a salvo: aquí nada es un error. */
    private fun rotate(folder: BackupFolder, serverId: String, keep: Int, newName: String): Int {
        val all = try {
            backupsOf(serverId, folder.list())
        } catch (_: Exception) {
            return 0
        }
        // Si la lista no enseña aún la nueva, está incompleta: no se borra nada con ella.
        if (all.none { it.file.name == newName }) return 0
        // La nueva se aparta: con el reloj atrasado parecería la más antigua.
        return all.filter { it.file.name != newName }
            .drop(keep.coerceAtLeast(1) - 1)
            .count { !deleteQuietly(folder, it.file) }
    }

    private fun freeName(serverId: String, nowMs: Long, existing: List<BackupFile>): String {
        val used = existing.mapTo(HashSet()) { it.name }
        return generateSequence(nowMs) { it + 1000 }.map { fileName(serverId, it) }.first { it !in used }
    }

    private fun isPartial(name: String, serverId: String): Boolean =
        name.endsWith(PART) && createdAt(name.removeSuffix(PART), serverId) != null

    private fun createdAt(name: String, serverId: String): Long? {
        val start = "$PREFIX${serverId}_"
        if (!name.startsWith(start) || !name.endsWith(ZIP) || name.length < start.length + ZIP.length) return null
        val stamp = name.substring(start.length, name.length - ZIP.length)
        if (!STAMP_REGEX.matches(stamp)) return null
        return stampFormat().parse(stamp, ParsePosition(0))?.time
    }

    private fun deleteQuietly(folder: BackupFolder, file: BackupFile): Boolean = try {
        folder.delete(file)
        true
    } catch (_: Exception) {
        false
    }

    private fun crc(input: InputStream): Pair<Long, Long> {
        val crc = CRC32()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) return crc.value to total
            crc.update(buf, 0, n)
            total += n
        }
    }

    private fun stampFormat() = SimpleDateFormat("yyyyMMdd-HHmmss'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
        isLenient = false
    }

    private const val PREFIX = "jscraft_"
    private const val ZIP = ".zip"
    private const val PART = ".part"
    private val STAMP_REGEX = Regex("""\d{8}-\d{6}Z""")
}
