package dev.jowy05.jscraft.core.mods

import dev.jowy05.jscraft.core.SafeFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Archivo de un servidor Fabric. [size] y [hash] son null cuando la fuente oficial no los publica. */
data class ServerFile(val path: String, val url: String, val size: Long?, val hash: FileHash?)

data class FabricServerPlan(
    val minecraft: String,
    val loader: String,
    /** Versión de Java para la que está compilado este Minecraft. */
    val javaMajor: Int,
    val mainClass: String,
    /** Opciones de Java que recomienda Fabric. */
    val jvmArgs: List<String>,
    val gameJar: ServerFile,
    val libraries: List<ServerFile>
) {
    val files: List<ServerFile> get() = libraries + gameJar

    /** Sin contar los archivos que no publican su tamaño (Fabric Loader, unos 2 MB). */
    val knownBytes: Long get() = files.sumOf { it.size ?: 0L }
}

/**
 * Qué archivos necesita un servidor Fabric, según Mojang y Fabric, y su descarga comprobada. No ejecuta nada
 * ni crea `eula.txt`: el EULA de Minecraft lo tiene que aceptar el usuario, y antes de llamar a [download].
 *
 * El `server.jar` de Mojang lleva dentro sus propias librerías: no hay que descargarlas aparte.
 */
class FabricServerFiles(
    private val http: ModsHttp = ModsHttp.fabric,
    private val manifestUrl: String = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json",
    private val fabricMeta: String = "https://meta.fabricmc.net/v2"
) {
    /** Calcula el plan sin descargar los archivos. Sin [loader], el último estable de Fabric. */
    fun plan(minecraft: String, loader: String? = null): FabricServerPlan {
        requireSafe(minecraft)
        loader?.let(::requireSafe)
        val version = minecraftVersion(minecraft)
        val server = version.optJSONObject("downloads")?.optJSONObject("server")
            ?: throw ModsException("Mojang no publica servidor para Minecraft $minecraft")
        val gameJar = parsing("Mojang") {
            ServerFile(
                path = GAME_JAR,
                url = server.getString("url"),
                size = server.getLong("size"),
                hash = FileHash.of(FileHash.Algorithm.SHA1, server.getString("sha1"))
            )
        }
        val loaderVersion = loader ?: stableLoader()
        val profile = fabricProfile(minecraft, loaderVersion)
        val plan = parsing("Fabric") {
            FabricServerPlan(
                minecraft = minecraft,
                loader = loaderVersion,
                // Las versiones muy antiguas no lo dicen: eran de Java 8.
                javaMajor = version.optJSONObject("javaVersion")?.optInt("majorVersion", 8) ?: 8,
                mainClass = profile.getString("mainClass"),
                jvmArgs = profile.optJSONObject("arguments")?.texts("jvm").orEmpty(),
                gameJar = gameJar,
                libraries = profile.objects("libraries").map(::library)
            )
        }
        plan.files.find { !http.accepts(it.url) }?.let { throw ModsException("${it.path} no viene de una fuente oficial") }
        return plan
    }

    /**
     * Descarga en [dir] lo que falte del plan. Lo que ya está y coincide con su hash no se repite, así que se
     * puede reanudar. Un archivo sin hash no se descarga: no habría con qué comprobarlo.
     */
    fun download(plan: FabricServerPlan, dir: File, onProgress: (Long, Long) -> Unit = { _, _ -> }) {
        plan.files.find { it.hash == null }?.let { throw ModsException("${it.path} no se puede comprobar: no publica su hash") }
        var done = 0L
        for (file in plan.files) {
            val hash = file.hash ?: continue
            val target = File(dir, file.path)
            val ready = target.isFile && (file.size == null || target.length() == file.size) && hash.matches(target)
            if (!ready) {
                val part = File(target.parentFile, ".${target.name}.part")
                val start = done
                var received = 0L
                http.download(file.url, file.size, hash, part) { n ->
                    received += n
                    if (file.size != null) onProgress(start + received, plan.knownBytes)
                }
                SafeFiles.moveReplacing(part, target)
            }
            done += file.size ?: 0L
            onProgress(done, plan.knownBytes)
        }
    }

    private fun minecraftVersion(minecraft: String): JSONObject = parsing("Mojang") {
        val entry = JSONObject(http.getText(manifestUrl)).objects("versions").find { it.text("id") == minecraft }
            ?: throw ModsException("Minecraft $minecraft no está en la lista de Mojang")
        val bytes = http.getBytes(entry.getString("url"))
        // La lista trae el hash de esta ficha, y la ficha el del servidor: se comprueba toda la cadena.
        val sha1 = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        if (!sha1.equals(entry.getString("sha1"), ignoreCase = true)) {
            throw ModsException("La ficha de Minecraft $minecraft no coincide con la lista de Mojang")
        }
        JSONObject(bytes.toString(Charsets.UTF_8))
    }

    private fun stableLoader(): String = parsing("Fabric") {
        val arr = JSONArray(http.getText("$fabricMeta/versions/loader"))
        val stable = (0 until arr.length()).map { arr.getJSONObject(it) }.find { it.optBoolean("stable") }
            ?: throw ModsException("Fabric no publica ninguna versión estable")
        stable.getString("version").also(::requireSafe)
    }

    private fun fabricProfile(minecraft: String, loader: String): JSONObject {
        val json = try {
            http.getText("$fabricMeta/versions/loader/$minecraft/$loader/server/json")
        } catch (e: HttpStatusException) {
            // Fabric contesta 400 si no conoce ese Minecraft o ese Loader.
            if (e.code != 400 && e.code != 404) throw e
            throw ModsException("Fabric $loader no está disponible para Minecraft $minecraft", e)
        }
        return parsing("Fabric") { JSONObject(json) }
    }

    private fun library(o: JSONObject): ServerFile {
        val path = mavenPath(o.getString("name"))
        val url = o.text("url").trimEnd('/') + "/" + path
        val hash = FileHash.of(FileHash.Algorithm.SHA512, o.text("sha512"))
            ?: FileHash.of(FileHash.Algorithm.SHA256, o.text("sha256"))
            ?: FileHash.of(FileHash.Algorithm.SHA1, o.text("sha1"))
            ?: publishedHash(url)
        return ServerFile("libraries/$path", url, o.optLong("size").takeIf { it > 0 }, hash)
    }

    /** Fabric Loader e Intermediary vienen sin hash en la ficha, pero el Maven de Fabric lo publica al lado. */
    private fun publishedHash(url: String): FileHash? {
        for (algorithm in listOf(FileHash.Algorithm.SHA512, FileHash.Algorithm.SHA1)) {
            try {
                FileHash.of(algorithm, http.getText("$url.${algorithm.name.lowercase()}"))?.let { return it }
            } catch (e: HttpStatusException) {
                if (e.code != 404) throw e
            }
        }
        return null
    }

    /** Estos textos acaban en rutas y direcciones: nada de barras ni «..». */
    private fun requireSafe(part: String) {
        if (!SAFE_PART.matches(part) || part.all { it == '.' }) throw ModsException("Versión no válida: $part")
    }

    /** `grupo:nombre:versión[:clasificador]` a ruta de Maven. */
    private fun mavenPath(coordinate: String): String {
        val parts = coordinate.split(':')
        if (parts.size !in 3..4) throw ModsException("Librería no válida: $coordinate")
        val group = parts[0].split('.')
        (group + parts.drop(1)).forEach(::requireSafe)
        val name = parts[1]
        val version = parts[2]
        val classifier = parts.getOrNull(3)?.let { "-$it" }.orEmpty()
        return "${group.joinToString("/")}/$name/$version/$name-$version$classifier.jar"
    }

    companion object {
        const val GAME_JAR = "server.jar"
        private val SAFE_PART = Regex("[A-Za-z0-9._+-]{1,80}")
    }
}
