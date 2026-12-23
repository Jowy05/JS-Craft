package dev.jowy05.jscraft.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Una tanda de archivos del usuario que entra en [root]: se copian aparte, se miran por dentro y solo los que valen pasan a su sitio. */
internal class FileIntake(
    private val repository: ServerRepository,
    private val root: File,
    private val wantMods: Boolean,
    private val progress: (String) -> Unit,
    private val cancelled: () -> Boolean
) {
    private val copier = Copier(repository::freeStorageBytes, cancelled)

    val ok = ArrayList<UserFile>()

    /** Nombre y motivo de lo que no ha entrado. */
    val rejected = ArrayList<Pair<String, String>>()

    private val stage = File(root, "$STAGE_PREFIX${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }

    fun take(name: String, open: () -> InputStream?) {
        val temp = File(stage, ServerRepository.safeFileName(name))
        try {
            (open() ?: throw IOException(UNREADABLE)).use { copy(it, temp) }
            place(temp, name)
        } catch (e: Exception) {
            if (!cancelled()) rejected.add(name to if (e.message == Copier.NO_ROOM || VerifiedDownload.isDiskFull(e)) Copier.NO_ROOM else UNREADABLE)
        } finally {
            temp.delete()
        }
    }

    fun close() = SafeFiles.deleteTree(stage)

    private fun place(temp: File, name: String, inZip: Boolean = false) {
        val info = UserFiles.inspect(temp, name, wantMods)
        val problem = info.problem ?: when {
            wantMods || info.kind == UserFile.Kind.DATAPACK -> null
            info.kind == UserFile.Kind.MOD -> "Es un mod. Para usarlo, el servidor tiene que ser de tipo «Mods»."
            else -> "Es un paquete de mods. Para usarlo, el servidor tiene que ser de tipo «Mods»."
        }
        if (problem != null || inZip && info.kind == UserFile.Kind.MODS_ZIP) {
            rejected.add(name to (problem ?: "Es un ZIP dentro de otro. Descomprímelo antes."))
            return
        }
        try {
            when (info.kind) {
                UserFile.Kind.DATAPACK -> ok.add(info.copy(file = installDatapack(File(root, "world/datapacks"), temp)))
                UserFile.Kind.MOD -> {
                    val target = File(File(root, ServerRepository.MODS_DIR).apply { mkdirs() }, temp.name.substringBeforeLast('.') + ".jar")
                    dropOtherVersions(listOf(info.copy(file = target)))
                    SafeFiles.moveReplacing(temp, target)
                    ok.add(info.copy(file = target))
                }
                UserFile.Kind.MODPACK -> installPack(temp, info)
                UserFile.Kind.MODS_ZIP -> openZip(temp)
                UserFile.Kind.OTHER -> rejected.add(name to "No es un mod ni un datapack.")
            }
        } catch (e: Exception) {
            if (!cancelled()) rejected.add(name to if (VerifiedDownload.isDiskFull(e)) Copier.NO_ROOM else e.message ?: "No se ha podido guardar.")
        }
    }

    /** Se monta en una carpeta aparte: si se corta la descarga, el servidor se queda como estaba. */
    private fun installPack(pack: File, info: UserFile) {
        val fresh = File(stage, "paquete").apply { SafeFiles.deleteTree(this); mkdirs() }
        ModPack.install(pack, fresh, copier) { done, total -> progress("${info.title}: $done de $total") }
        val mods = File(root, ServerRepository.MODS_DIR)
        dropOtherVersions(repository.listMods(fresh).map { it.copy(file = File(mods, it.file.name)) })
        for (f in SafeFiles.walkFiles(fresh)) {
            val target = File(root, f.relativeTo(fresh).path)
            target.parentFile?.mkdirs()
            SafeFiles.moveReplacing(f, target)
        }
        ok.add(info)
    }

    private fun openZip(file: File) = foreignZip(file).use { zip ->
        for (e in zip.entries()) {
            // Un Mac añade a cada archivo una sombra en `__MACOSX/` que se llama igual y no es un mod.
            if (e.isDirectory || !e.name.endsWith(".jar", true) || e.name.startsWith("META-INF/") || e.name.startsWith("__MACOSX/")) continue
            if (cancelled()) return@use
            val inner = File(stage, ServerRepository.safeFileName(e.name.substringAfterLast('/')))
            zip.getInputStream(e).use { copy(it, inner) }
            progress(inner.name)
            place(inner, inner.name, inZip = true)
            inner.delete()
        }
    }

    /** Fabric no arranca con dos versiones del mismo mod: al llegar una, la otra se va. */
    private fun dropOtherVersions(coming: List<UserFile>) {
        val files = coming.filter { it.id.isNotEmpty() }.associate { it.id to it.file }
        for (old in repository.listMods(root)) if (files[old.id].let { it != null && it != old.file }) old.file.delete()
    }

    /** Si dentro del ZIP va todo metido en una carpeta, la quita: así el juego no encontraba el datapack. */
    private fun installDatapack(dir: File, zip: File): File {
        dir.mkdirs()
        val target = File(dir, zip.name.substringBeforeLast('.') + ".zip")
        val inner = foreignZip(zip).use { z -> UserFiles.packRoot(z.entries().asSequence().map { it.name }.toList()) } ?: throw IOException("Falta pack.mcmeta.")
        if (inner.isEmpty()) {
            SafeFiles.moveReplacing(zip, target)
            return target
        }
        val flat = File(stage, "${zip.name}.plano")
        foreignZip(zip).use { z ->
            ZipOutputStream(FileOutputStream(flat).buffered()).use { out ->
                for (e in z.entries()) {
                    if (e.isDirectory || !e.name.startsWith(inner)) continue
                    out.putNextEntry(ZipEntry(e.name.removePrefix(inner)))
                    z.getInputStream(e).use { copier.copy(it, out) }
                    out.closeEntry()
                }
            }
        }
        SafeFiles.moveReplacing(flat, target)
        return target
    }

    private fun copy(input: InputStream, out: File) = FileOutputStream(out).use { copier.copy(input, it) }

    companion object {
        const val STAGE_PREFIX = ".import_dp_"
        private const val UNREADABLE = "No se ha podido leer."
    }
}
