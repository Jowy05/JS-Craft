package dev.jowy05.jscraft.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Plugins oficiales de Soulshale que trae la app. Un plugin tiene los permisos de la app: no se admiten ajenos. */
enum class EnginePlugin(
    val id: String,
    val title: String,
    val summary: String,
    val playerNeeds: String,
    val warning: String
) {
    TABLIST(
        "soulshale-tablist",
        "Datos en el tabulador",
        "Muestra la RAM y la CPU del servidor debajo de la lista de jugadores (tecla Tab).",
        "Nada.",
        ""
    ),
    TRIM(
        "soulshale-trim",
        "Recortar mundo",
        "Añade /trim, que borra los chunks por los que solo se pasó de largo para liberar espacio. Si alguien vuelve, " +
            "se generan otra vez igual. Desde la consola: «trim start minecraft:overworld» calcula, «trim confirm» borra " +
            "y «trim undo» lo deshace durante 14 días.",
        "Nada. Solo pueden usarlo la consola y los operadores.",
        "También borra lo pregenerado que nadie haya visitado. Haz una copia antes: el espacio no se recupera del todo " +
            "hasta que caduca el deshacer."
    ),
    VOICE(
        "soulshale-voice",
        "Voz por proximidad",
        "Los jugadores se oyen al acercarse, y pueden hablar en grupos.",
        "El mod Simple Voice Chat (2.6), en Fabric, NeoForge, Forge o Quilt. Sin él se juega igual, pero sin voz.",
        "La voz va por UDP y NO pasa por el túnel. En tu Wi-Fi funciona sin más; para los de fuera hay que abrir en el " +
            "router el puerto UDP y poner abajo tu dirección pública."
    ),
    DISTANT(
        "soulshale-distant",
        "Terreno lejano",
        "Envía el terreno que queda más allá de la distancia de visión, y genera el que falte.",
        "El mod Distant Horizons (3.4). Sin él se juega igual, con la distancia normal.",
        "El mundo crece mucho: con el radio máximo, 1-2 GB por jugador que mire en todas direcciones. Generar terreno " +
            "también calienta el móvil y gasta batería."
    );

    /** Nombre de la biblioteca: el mismo en la APK y el que espera el motor según `library` de su plugin.toml. */
    val libraryFile: String get() = "lib${id.replace('-', '_')}.so"
}

/**
 * Prepara `plugins/` de cada servidor con los plugins activados.
 *
 * El motor busca `plugins/<id>/plugin.toml` con la biblioteca al lado, la copia a `plugins/.cache` y la abre con
 * dlopen. Android no deja ejecutar programas desde la carpeta de datos, pero sí abrir bibliotecas. Las originales
 * viajan en la APK (jniLibs) y aquí solo se enlazan.
 *
 * @param libDir carpeta de bibliotecas de la app; cambia con cada actualización.
 * @param manifest texto de `plugin.toml`, o `null` si esta APK no lo trae.
 */
class EnginePlugins(private val libDir: () -> File, private val manifest: (EnginePlugin) -> String?) {
    private val lock = Any()
    private val hashes = HashMap<String, String>()

    /** Las APK compiladas sin el paso de los plugins no los llevan. */
    fun isIncluded(p: EnginePlugin): Boolean = library(p).isFile && manifest(p) != null

    /** Los que el usuario ha activado, los traiga esta APK o no. */
    fun enabled(serverDir: File): Set<EnginePlugin> = synchronized(lock) {
        try {
            val ids = JSONObject(File(serverDir, STATE_FILE).readText()).getJSONArray("enabled")
            val names = (0 until ids.length()).map { ids.optString(it) }
            EnginePlugin.entries.filter { it.id in names }.toSet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    /** Solo apunta la elección: con el motor en marcha `plugins/` es suya, y [install] corre en el siguiente arranque. */
    fun setEnabled(serverDir: File, p: EnginePlugin, on: Boolean): Unit = synchronized(lock) {
        val ids = (if (on) enabled(serverDir) + p else enabled(serverDir) - p).sorted().map { it.id }
        SafeFiles.writeAtomically(File(serverDir, STATE_FILE), JSONObject().put("enabled", JSONArray(ids)).toString(2))
    }

    /**
     * Deja `plugins/` como diga [enabled]. Llamar solo con el motor parado.
     * Devuelve el valor de `plugins.pins`; vacío si no hay ninguno. Con él, el motor rechaza cualquier otro plugin
     * (por ejemplo, el que llegue dentro de un servidor importado) y cualquier biblioteca que no sea la de la app.
     */
    fun install(serverDir: File): String = synchronized(lock) {
        val root = File(serverDir, "plugins")
        val active = enabled(serverDir).filter { isIncluded(it) }
        for (p in EnginePlugin.entries) if (p !in active) remove(File(root, p.id), p)
        if (active.isEmpty()) {
            SafeFiles.deleteTree(File(root, ".cache"))
            return ""
        }
        active.joinToString(",") { p ->
            val dir = File(root, p.id).apply { mkdirs() }
            if (!dir.isDirectory) throw IOException("no se puede crear plugins/${p.id}")
            // El motor mira antes en native/: un resto importado ahí taparía la biblioteca buena.
            SafeFiles.deleteTree(File(dir, "native"))
            place(library(p), File(dir, p.libraryFile))
            val config = File(dir, CONFIG_FILE)
            if (p == EnginePlugin.DISTANT && !config.exists()) SafeFiles.writeAtomically(config, DISTANT_PHONE_CONFIG)
            SafeFiles.writeAtomically(File(dir, "plugin.toml"), manifest(p).orEmpty(), durable = false)
            "${p.id}=${sha256(library(p))}"
        }
    }

    /** Sin plugin.toml el motor ya no lo carga. Los ajustes y datos se quedan por si se vuelve a activar. */
    private fun remove(dir: File, p: EnginePlugin) {
        for (name in listOf("plugin.toml", p.libraryFile, "native")) SafeFiles.deleteTree(File(dir, name))
    }

    private fun library(p: EnginePlugin) = File(libDir(), p.libraryFile)

    /** Un enlace ahorra otra copia. Se rehace en cada arranque porque al actualizar la app cambia la ruta. */
    private fun place(lib: File, target: File) {
        val link = target.toPath()
        if (SafeFiles.isLink(target) && Files.readSymbolicLink(link) == lib.toPath()) return
        SafeFiles.deleteTree(target)
        try {
            Files.createSymbolicLink(link, lib.toPath())
        } catch (_: Exception) {
            lib.copyTo(target, overwrite = true)
        }
    }

    private fun sha256(lib: File): String = hashes.getOrPut("$lib|${lib.length()}|${lib.lastModified()}") {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        lib.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    // --- Ajustes propios de cada plugin (plugins/<id>/config.toml) -----------------------------

    fun distantRadius(serverDir: File): Int =
        readSetting(config(serverDir, EnginePlugin.DISTANT), "radius")?.toIntOrNull()
            ?: if (config(serverDir, EnginePlugin.DISTANT).isFile) DISTANT_ENGINE_RADIUS else DISTANT_RADII.first()

    fun setDistantRadius(serverDir: File, chunks: Int) =
        writeSetting(config(serverDir, EnginePlugin.DISTANT), "radius", "$chunks", DISTANT_PHONE_CONFIG)

    fun voicePort(serverDir: File): Int =
        readSetting(config(serverDir, EnginePlugin.VOICE), "port")?.toIntOrNull() ?: VOICE_PORT

    fun voiceHost(serverDir: File): String =
        readSetting(config(serverDir, EnginePlugin.VOICE), "host")?.trim('"').orEmpty()

    /** Dirección a la que los jugadores mandan la voz; vacía = la misma con la que entraron. */
    fun setVoiceHost(serverDir: File, host: String) {
        require(isValidVoiceHost(host)) { "dirección no válida" }
        // Lo que falte en el fichero lo pone el plugin con sus valores normales.
        writeSetting(config(serverDir, EnginePlugin.VOICE), "host", "\"$host\"", "port = $VOICE_PORT\n")
    }

    private fun config(serverDir: File, p: EnginePlugin) = File(File(serverDir, "plugins/${p.id}"), CONFIG_FILE)

    private fun readSetting(file: File, key: String): String? =
        if (file.isFile) readKey(file.readText(), key) else null

    private fun writeSetting(file: File, key: String, value: String, initial: String): Unit = synchronized(lock) {
        SafeFiles.writeAtomically(file, replaceKey(if (file.isFile) file.readText() else initial, key, value))
    }

    companion object {
        const val STATE_FILE = "jscraft-plugins.json"
        const val VOICE_PORT = 24454
        val DISTANT_RADII = listOf(64, 128, 256)
        private const val DISTANT_ENGINE_RADIUS = 256
        private const val CONFIG_FILE = "config.toml"

        /** Los límites de fábrica están pensados para un PC: en un móvil la generación dejaría sin CPU a los jugadores. */
        val DISTANT_PHONE_CONFIG = """
            |# Límites de JS-Craft para un móvil. Se aplican al reiniciar el servidor.
            |radius = 64
            |threads = 1
            |max-threads = 2
            |generate-chunks-per-second = 8
            |max-generate-chunks-per-second = 32
            |""".trimMargin()

        /** Los config.toml de los plugins no tienen tablas: basta con cambiar la línea, y así se conservan sus notas. */
        private fun keyLine(key: String) = Regex("""(?m)^[ \t]*${Regex.escape(key)}[ \t]*=[ \t]*([^\r\n]*)""")

        fun readKey(toml: String, key: String): String? {
            val raw = keyLine(key).find(toml)?.groupValues?.get(1)?.trim() ?: return null
            return if (raw.startsWith("\"")) raw.substring(0, raw.indexOf('"', 1).coerceAtLeast(0) + 1)
            else raw.substringBefore('#').trim()
        }

        fun replaceKey(toml: String, key: String, value: String): String {
            val m = keyLine(key).find(toml)
                ?: return (if (toml.isEmpty() || toml.endsWith("\n")) toml else "$toml\n") + "$key = $value\n"
            return toml.replaceRange(m.range, "$key = $value")
        }

        fun isValidVoiceHost(host: String): Boolean {
            if (host.isEmpty()) return true
            val m = Regex("""^([A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?)(?::(\d{1,5}))?$""").find(host) ?: return false
            val port = m.groupValues[2]
            return port.isEmpty() || port.toInt() in 1..65535
        }

        /** Tope de lo que ocupa generar todo el radio, en MB: unos 10 KB por chunk (docs/distant.md del motor). */
        fun distantMaxMb(radius: Int): Int = (Math.PI * radius * radius * 10 / 1024).toInt()
    }
}
