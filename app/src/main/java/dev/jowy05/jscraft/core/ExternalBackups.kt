package dev.jowy05.jscraft.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Copias completas de un servidor en una carpeta elegida por el usuario, fuera de la app: sobreviven
 * a desinstalarla. Cada una es el mismo paquete que «Exportar servidor completo» y se recupera con
 * «Importar servidor completo».
 *
 * Solo con el servidor detenido: copiar un mundo en marcha daría un paquete incoherente. De eso se
 * encarga [ServerRepository.exportFullServerBundle], que reserva el servidor mientras empaqueta.
 *
 * Tiene sus propias preferencias. [backupNow] y [listBackups] tardan: nunca en el hilo de la interfaz.
 */
class ExternalBackups(private val context: Context, private val repository: ServerRepository) {
    private val sp = context.getSharedPreferences("jscraft_external_backups", Context.MODE_PRIVATE)

    val folderUri: Uri?
        get() = sp.getString("folder_uri", null)?.let(Uri::parse)

    /** Copias que se conservan de cada servidor. */
    var keep: Int
        get() = sp.getInt("keep", DEFAULT_KEEP).coerceIn(1, MAX_KEEP)
        set(value) = sp.edit().putInt("keep", value.coerceIn(1, MAX_KEEP)).apply()

    /** Selector de carpeta. La respuesta (`data.data`) va a [setFolder]. */
    fun pickFolderIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
        ACCESS_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    )

    /** Guarda la carpeta y su permiso permanente. Si falla, se queda la que había. */
    fun setFolder(uri: Uri): Boolean {
        val previous = folderUri
        try {
            context.contentResolver.takePersistableUriPermission(uri, ACCESS_FLAGS)
        } catch (_: SecurityException) {
            return false
        }
        sp.edit().putString("folder_uri", uri.toString()).apply()
        if (previous != null && previous != uri) releasePermission(previous)
        return true
    }

    /** Deja de usar la carpeta. Las copias que haya dentro no se tocan. */
    fun clearFolder() {
        val previous = folderUri ?: return
        sp.edit().remove("folder_uri").apply()
        releasePermission(previous)
    }

    /** `false` si no hay carpeta o si se retiró el permiso desde los ajustes de Android. */
    fun hasFolderAccess(): Boolean {
        val uri = folderUri ?: return false
        return context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
    }

    /** Copias del servidor en la carpeta, de la más nueva a la más antigua; `null` si no se puede leer. */
    fun listBackups(serverId: String): List<ExternalBackup>? {
        val uri = folderUri?.takeIf { hasFolderAccess() } ?: return null
        return try {
            ExternalBackupRunner.backupsOf(serverId, SafBackupFolder(context.contentResolver, uri).list())
        } catch (_: Exception) {
            null
        }
    }

    /** Cuándo se guardó la última copia desde este móvil, a mano o automática; 0 si nunca. */
    fun lastOkMs(serverId: String): Long = sp.getLong("last_ok_$serverId", 0L)

    /** [export] crea el paquete completo en el fichero que recibe; lo normal es con el servidor ya detenido. */
    fun backupNow(
        serverId: String,
        export: (File) -> Pair<Boolean, String> = { repository.exportFullServerBundle(serverId, it) }
    ): ExternalBackupResult {
        if (!ServerRepository.isValidServerId(serverId)) return ExternalBackupResult(false, "ID de servidor inválido")
        val uri = folderUri ?: return ExternalBackupResult(false, "Elige antes una carpeta para las copias", needsFolder = true)
        if (!hasFolderAccess()) {
            return ExternalBackupResult(false, "JS-Craft ya no tiene permiso para usar la carpeta de copias. Elígela otra vez", needsFolder = true)
        }
        if (!running.compareAndSet(false, true)) return ExternalBackupResult(false, "Ya se está guardando otra copia")
        try {
            // El paquete se hace primero dentro de la app: así el servidor solo está reservado ese rato.
            val tempDir = File(context.cacheDir, "external_backups")
            SafeFiles.deleteTree(tempDir)
            tempDir.mkdirs()
            if (tempDir.usableSpace < repository.worldSizeBytes(serverId) + MIN_FREE_BYTES) {
                return ExternalBackupResult(false, "No hay espacio libre en el móvil para preparar la copia")
            }
            return ExternalBackupRunner.run(
                folder = SafBackupFolder(context.contentResolver, uri),
                serverId = serverId,
                keep = keep,
                nowMs = System.currentTimeMillis(),
                tempZip = File(tempDir, "$serverId.zip"),
                export = export
            ).also { if (it.ok) sp.edit().putLong("last_ok_$serverId", System.currentTimeMillis()).apply() }
        } finally {
            running.set(false)
        }
    }

    private fun releasePermission(uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(uri, ACCESS_FLAGS)
        } catch (_: SecurityException) {
            // Ya la había retirado el usuario.
        }
    }

    companion object {
        const val DEFAULT_KEEP = 5
        const val MAX_KEEP = 50
        private const val MIN_FREE_BYTES = 256L * 1024 * 1024
        private const val ACCESS_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        /** Común a todas las instancias: comparten carpeta temporal. */
        private val running = AtomicBoolean(false)
        val isBusy: Boolean get() = running.get()
    }
}
