package dev.jowy05.jscraft.core.mods

import dev.jowy05.jscraft.core.SafeFiles
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.time.Instant

data class InstalledMod(
    val projectId: String,
    val slug: String,
    val title: String,
    val versionId: String,
    val versionNumber: String,
    val published: Instant,
    val gameVersions: List<String>,
    val side: ModSide,
    val fileName: String,
    val size: Long,
    val sha512: String,
    val dependencies: List<ModDependency>
)

sealed class RemoveResult {
    data class Removed(val mod: InstalledMod) : RemoveResult()

    /** No se ha quitado: [mods] dejarían de funcionar, directamente o porque dependen de otro que depende de él. */
    data class NeededBy(val mods: List<InstalledMod>) : RemoveResult()

    object NotInstalled : RemoveResult()
}

data class ModUpdate(val installed: InstalledMod, val version: ModVersion)

/** [withoutVersion]: instalados que no tienen versión para ese Minecraft. */
data class ModUpdates(val available: List<ModUpdate>, val withoutVersion: List<InstalledMod>)

/**
 * Mods de un servidor Fabric: los JAR de `mods/` y la lista `jscraft-mods.json`, con de dónde sale cada uno.
 * Bloqueante. El servidor tiene que estar parado para instalar o quitar: Fabric solo mira la carpeta al arrancar.
 */
class ModInstaller(serverDir: File, private val http: ModsHttp = ModsHttp.modrinth) {
    val modsDir = File(serverDir, "mods")
    private val index = File(serverDir, INDEX_NAME)

    fun installed(): List<InstalledMod> = synchronized(LOCK) { readIndex() }

    /** Instalados cuyo JAR ya no está (borrado a mano, copia incompleta…). */
    fun missing(): List<InstalledMod> = installed().filterNot { File(modsDir, it.fileName).isFile }

    /** JAR que alguien ha puesto a mano: Fabric los carga, pero la app no sabe qué son. */
    fun untracked(): List<String> {
        val known = installed().map { it.fileName }.toSet()
        return modsDir.list().orEmpty().filter { it.endsWith(".jar", true) && !it.startsWith(".") && it !in known }.sorted()
    }

    /**
     * Instala un plan de [ModCatalog.resolve]. Primero descarga y comprueba todo; si algo falla, los mods que
     * hubiera se quedan como estaban. [onProgress] recibe los bytes descargados y el total.
     */
    fun install(plan: ModPlan, onProgress: (Long, Long) -> Unit = { _, _ -> }): List<InstalledMod> {
        plan.problems.find { it.kind.blocking }?.let { throw ModsException(it.message) }
        return synchronized(LOCK) {
            val before = readIndex()
            modsDir.mkdirs()
            cleanLeftovers()
            val replacedIds = plan.install.map { it.version.projectId }.toSet()
            val (replaced, kept) = before.partition { it.projectId in replacedIds }
            val taken = (kept.map { it.fileName } + untracked()).mapTo(HashSet()) { it.lowercase() }
            var done = 0L

            val parts = LinkedHashMap<File, InstalledMod>()
            try {
                for (planned in plan.install) {
                    val mod = planned.toInstalled(fileNameFor(planned, taken))
                    taken += mod.fileName.lowercase()
                    val part = File(modsDir, ".${mod.projectId}$PART")
                    parts[part] = mod
                    http.download(planned.version.file.url, mod.size, FileHash(FileHash.Algorithm.SHA512, mod.sha512), part) { n ->
                        done += n
                        onProgress(done, plan.downloadBytes)
                    }
                }
                for ((part, mod) in parts) SafeFiles.moveReplacing(part, File(modsDir, mod.fileName))
            } finally {
                parts.keys.forEach { it.delete() }
            }

            val now = parts.values.toList()
            writeIndex(kept + now)
            // La versión vieja se borra lo último: si se corta antes, sobra un JAR en vez de faltar un mod.
            val current = (kept + now).map { it.fileName }.toSet()
            replaced.filter { it.fileName !in current }.forEach { File(modsDir, it.fileName).delete() }
            now
        }
    }

    /** Quita un mod. Si otros lo necesitan no hace nada y dice cuáles, salvo con [force]. */
    fun remove(projectId: String, force: Boolean = false): RemoveResult = synchronized(LOCK) {
        val mods = readIndex()
        val mod = mods.find { it.projectId == projectId } ?: return@synchronized RemoveResult.NotInstalled
        val dependents = dependents(mod, mods)
        if (dependents.isNotEmpty() && !force) return@synchronized RemoveResult.NeededBy(dependents)
        val jar = File(modsDir, mod.fileName)
        if (!jar.delete() && jar.exists()) throw ModsException("No se ha podido borrar ${mod.fileName}")
        writeIndex(mods - mod)
        RemoveResult.Removed(mod)
    }

    /**
     * Versiones nuevas para [minecraft], que puede ser otro distinto del actual: así se ve antes de actualizar
     * el servidor qué mods se quedarían fuera. Para aplicarlas, pasar [ModUpdate.version] por [ModCatalog.resolve].
     */
    fun updates(catalog: ModCatalog, minecraft: String): ModUpdates {
        val mods = installed()
        val latest = catalog.latest(mods.map { it.sha512 }, minecraft)
        val available = mods.mapNotNull { mod ->
            val version = latest[mod.sha512] ?: return@mapNotNull null
            val worksNow = minecraft in mod.gameVersions
            ModUpdate(mod, version).takeIf { version.id != mod.versionId && (!worksNow || version.published > mod.published) }
        }
        return ModUpdates(available, mods.filter { it.sha512 !in latest && minecraft !in it.gameVersions })
    }

    private fun dependents(mod: InstalledMod, all: List<InstalledMod>): List<InstalledMod> {
        val broken = linkedSetOf(mod)
        do {
            val more = all.filter { other ->
                other !in broken && other.dependencies.any { dep ->
                    dep.kind == DependencyKind.REQUIRED &&
                        broken.any { if (dep.projectId != null) it.projectId == dep.projectId else it.versionId == dep.versionId }
                }
            }
            broken += more
        } while (more.isNotEmpty())
        return broken.drop(1)
    }

    private fun PlannedMod.toInstalled(fileName: String) = InstalledMod(
        projectId = version.projectId,
        slug = slug,
        title = title,
        versionId = version.id,
        versionNumber = version.number,
        published = version.published,
        gameVersions = version.gameVersions,
        side = side,
        fileName = fileName,
        size = version.file.size,
        sha512 = version.file.sha512,
        dependencies = version.dependencies
    )

    /** El nombre viene de fuera: si no es un nombre de JAR normal, o lo usa otro mod, se pone uno propio. */
    private fun fileNameFor(planned: PlannedMod, taken: Set<String>): String {
        val version = planned.version
        if (!SAFE_ID.matches(version.projectId) || !SAFE_ID.matches(version.id)) {
            throw ModsException("Modrinth ha devuelto un identificador raro para ${planned.title}")
        }
        val own = "${version.projectId}-${version.id}.jar"
        val name = version.file.name
        if (!isSafeJarName(name)) return own
        if (name.lowercase() !in taken) return name
        // Puede ser el mismo JAR puesto a mano, o que se cortara la luz antes de guardar la lista: se adopta.
        val same = name in untracked() &&
            FileHash(FileHash.Algorithm.SHA512, version.file.sha512).matches(File(modsDir, name))
        return if (same) name else own
    }

    private fun cleanLeftovers() {
        modsDir.listFiles().orEmpty().filter { it.name.startsWith(".") && it.name.endsWith(PART) }.forEach { it.delete() }
    }

    private fun readIndex(): List<InstalledMod> {
        if (!index.isFile) return emptyList()
        return try {
            JSONObject(index.readText()).objects("mods").mapNotNull(::parseInstalled)
        } catch (_: JSONException) {
            // Los JAR siguen ahí y salen en untracked(). Se guarda el original por si se puede rescatar.
            SafeFiles.moveReplacing(index, File(index.parentFile, "$INDEX_NAME.roto"))
            emptyList()
        }
    }

    /** La lista puede venir de una copia ajena: un nombre de archivo raro no se usa para borrar nada. */
    private fun parseInstalled(o: JSONObject): InstalledMod? {
        val hash = FileHash.of(FileHash.Algorithm.SHA512, o.text("sha512")) ?: return null
        val name = o.text("file").takeIf(::isSafeJarName) ?: return null
        val project = o.textOrNull("project_id") ?: return null
        return InstalledMod(
            projectId = project,
            slug = o.text("slug"),
            title = o.text("title").ifEmpty { name },
            versionId = o.text("version_id"),
            versionNumber = o.text("version_number"),
            published = ModCatalog.instant(o.text("date_published")),
            gameVersions = o.texts("game_versions"),
            side = ModSide.entries.find { it.name == o.text("side") } ?: ModSide.UNKNOWN,
            fileName = name,
            size = o.optLong("size"),
            sha512 = hash.hex,
            dependencies = o.objects("dependencies").mapNotNull(ModCatalog::parseDependency)
        )
    }

    private fun writeIndex(mods: List<InstalledMod>) {
        val list = JSONArray()
        mods.sortedBy { it.title.lowercase() }.forEach { list.put(toJson(it)) }
        SafeFiles.writeAtomically(index, JSONObject().put("format", 1).put("mods", list).toString(2))
    }

    private fun toJson(mod: InstalledMod): JSONObject {
        val dependencies = JSONArray()
        for (dep in mod.dependencies) {
            dependencies.put(
                JSONObject()
                    .put("dependency_type", dep.kind.name.lowercase())
                    .putOpt("project_id", dep.projectId)
                    .putOpt("version_id", dep.versionId)
                    .putOpt("file_name", dep.fileName)
            )
        }
        return JSONObject()
            .put("project_id", mod.projectId)
            .put("slug", mod.slug)
            .put("title", mod.title)
            .put("version_id", mod.versionId)
            .put("version_number", mod.versionNumber)
            .put("date_published", mod.published.toString())
            .put("game_versions", JSONArray(mod.gameVersions))
            .put("side", mod.side.name)
            .put("file", mod.fileName)
            .put("size", mod.size)
            .put("sha512", mod.sha512)
            .put("dependencies", dependencies)
    }

    companion object {
        const val INDEX_NAME = "jscraft-mods.json"
        private const val PART = ".jar.part"
        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

        /** Común a todas las instancias: la app y el panel web pueden tocar el mismo servidor. */
        private val LOCK = Any()

        internal fun isSafeJarName(name: String): Boolean =
            name.length in 5..180 && name.endsWith(".jar", true) && !name.startsWith(".") &&
                name.none { it in "/\\:*?\"<>|" || it.isISOControl() }
    }
}
