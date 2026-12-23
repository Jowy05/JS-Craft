package dev.jowy05.jscraft.core

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Paquetes de Modrinth (`.mrpack`): un ZIP con la lista de mods que hay que descargar y sus ajustes. Se baja solo lo que
 * hace falta en el servidor, y cada archivo se comprueba con la huella que trae la lista.
 */
object ModPack {
    data class Entry(val path: String, val urls: List<String>, val sha512: String, val size: Long)

    data class Index(val name: String, val version: String, val minecraft: String, val files: List<Entry>, val problem: String?)

    /** Los únicos sitios que admite el formato. */
    private val HOSTS = setOf("cdn.modrinth.com", "github.com", "raw.githubusercontent.com", "gitlab.com")
    private const val MAX_INDEX = 8 * 1024 * 1024
    private const val MAX_FILE = 512L * 1024 * 1024
    private const val ATTEMPTS = 3
    private const val RETRY_MS = 1500L
    private const val AGENT = "JS-Craft (servidor de Minecraft para Android)"

    /** Lo que es del servidor y no de un paquete: ajustes de la app, permisos de jugadores, mundo y clave del túnel. */
    private val OURS = setOf(
        "server.properties", "eula.txt", "ops.json", "whitelist.json", "banned-players.json", "banned-ips.json", "usercache.json", "jscraft.json",
        "panic.json", "waypoints.json", "known_players.json", "soulshale.toml", "tunnel.key", "tunnel.pass", "tunnel.name", "world", "backups", "logs", "cache",
        "puente.sock", "resourcepacks", "shaderpacks", "saves"
    ) + PlayerIdentities.FILES

    fun read(zip: ZipFile): Index {
        val entry = zip.getEntry("modrinth.index.json") ?: throw IOException("falta modrinth.index.json")
        val json = foreignJson(zip.getInputStream(entry).use { it.readUpTo(MAX_INDEX) }.toString(Charsets.UTF_8))
        val deps = json.optJSONObject("dependencies") ?: JSONObject()
        val minecraft = deps.optString("minecraft")
        val list = json.optJSONArray("files")
        val files = ArrayList<Entry>()
        for (i in 0 until (list?.length() ?: 0)) {
            val f = list!!.getJSONObject(i)
            if (f.optJSONObject("env")?.optString("server") == "unsupported") continue
            val path = f.getString("path").replace('\\', '/')
            if (!isOurBusiness(path)) continue
            val urls = f.getJSONArray("downloads").let { a -> (0 until a.length()).map { a.getString(it) } }.filter(::isAllowed)
            val sha = f.getJSONObject("hashes").optString("sha512").lowercase(Locale.ROOT)
            if (sha.length != 128) throw IOException("sin huella: $path")
            files.add(Entry(path, urls, sha, f.optLong("fileSize", -1)))
        }
        val problem = when {
            deps.has("neoforge") -> "Es un paquete de NeoForge y aquí funcionan los de Fabric."
            deps.has("forge") -> "Es un paquete de Forge y aquí funcionan los de Fabric."
            deps.has("quilt-loader") -> "Es un paquete de Quilt y aquí funcionan los de Fabric."
            minecraft != UserFiles.MINECRAFT -> "Es para Minecraft $minecraft y este servidor es ${UserFiles.MINECRAFT}. Mira si el paquete tiene versión para ${UserFiles.MINECRAFT}."
            files.any { it.urls.isEmpty() } -> "Descarga mods de un sitio que no está permitido."
            else -> null
        }
        return Index(json.optString("name"), json.optString("versionId"), minecraft, files, problem)
    }

    /**
     * Deja el paquete en [target], con la misma forma que la carpeta de un servidor. [progress]: archivos hechos y total.
     * Lanza [IOException] con un mensaje que se puede enseñar.
     */
    internal fun install(pack: File, target: File, copier: Copier, progress: (Int, Int) -> Unit) {
        foreignZip(pack).use { zip ->
            val index = read(zip)
            index.problem?.let { throw IOException(it) }
            copier.requireRoom(index.files.sumOf { it.size.coerceAtLeast(0) })
            for ((n, f) in index.files.withIndex()) {
                progress(n, index.files.size)
                download(f, inside(target, f.path), copier)
            }
            // Lo de `server-overrides` manda sobre lo común.
            for (folder in listOf("overrides/", "server-overrides/")) {
                for (e in zip.entries()) {
                    val path = e.name.removePrefix(folder)
                    if (e.isDirectory || path == e.name || !isOurBusiness(path)) continue
                    val out = inside(target, path).apply { parentFile?.mkdirs() }
                    zip.getInputStream(e).use { input -> FileOutputStream(out).use { copier.copy(input, it) } }
                }
            }
            progress(index.files.size, index.files.size)
        }
    }

    fun isAllowed(url: String): Boolean = try {
        URL(url).let { it.protocol == "https" && it.host.lowercase(Locale.ROOT) in HOSTS && it.userInfo == null }
    } catch (_: Exception) {
        false
    }

    /** Rutas relativas, sin `..`, y que no pisen lo que es del servidor. */
    fun isOurBusiness(path: String): Boolean {
        val parts = path.split('/')
        return parts.none { it.isEmpty() || it == "." || it == ".." || ':' in it || '\u0000' in it } &&
            parts[0].lowercase(Locale.ROOT) !in OURS && !parts[0].startsWith(".")
    }

    private fun inside(root: File, path: String): File {
        val out = File(root, path)
        if (!out.canonicalPath.startsWith(root.canonicalPath + File.separator)) throw IOException("El paquete tiene una ruta que no vale: $path")
        return out
    }

    /** Con cientos de archivos por Wi-Fi, que uno se corte es normal: se repite antes de tirar todo lo demás. */
    private fun download(entry: Entry, out: File, copier: Copier) {
        out.parentFile?.mkdirs()
        var last: IOException? = null
        for (attempt in 0 until ATTEMPTS) {
            if (attempt > 0) Thread.sleep(attempt * RETRY_MS)
            for (url in entry.urls) {
                val problem = problemWith(url, out, entry, copier) ?: return
                out.delete()
                if (copier.cancelled() || problem.message == Copier.NO_ROOM) throw problem
                if (VerifiedDownload.isDiskFull(problem)) throw IOException(Copier.NO_ROOM)
                last = problem
            }
        }
        throw IOException(last?.message?.takeIf { it.startsWith(out.name) } ?: "No se ha podido descargar ${out.name}. ¿Tienes internet?")
    }

    /** `null` si ya está descargado y es el que tiene que ser. */
    private fun problemWith(url: String, out: File, entry: Entry, copier: Copier): IOException? = try {
        if (fetch(url, out, entry.size, copier) == entry.sha512) null else IOException("${out.name} no es el archivo que dice el paquete.")
    } catch (e: IOException) {
        e
    }

    /** Descarga y devuelve su SHA-512. Las redirecciones de GitHub van a otros servidores suyos: lo que manda es la huella. */
    private fun fetch(url: String, out: File, size: Long, copier: Copier): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", AGENT)
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val md = MessageDigest.getInstance("SHA-512")
            val limit = if (size > 0) size else MAX_FILE
            FileOutputStream(out).use { file ->
                copier.copy(conn.inputStream, object : OutputStream() {
                    private var total = 0L
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        total += len
                        if (total > limit) throw IOException("${out.name} ocupa más de lo que dice el paquete.")
                        md.update(b, off, len)
                        file.write(b, off, len)
                    }
                })
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }
}
