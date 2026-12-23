package dev.jowy05.jscraft.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/** Un archivo que ha traído el usuario: qué es y si vale para un servidor. */
data class UserFile(
    val file: File,
    val kind: Kind,
    val title: String,
    /** Identificador del mod: dos archivos con el mismo son dos versiones de lo mismo. */
    val id: String = "",
    val version: String = "",
    val description: String = "",
    /** Dónde está su icono dentro del archivo. Se lee al enseñarlo: con cientos de mods, tenerlos todos en memoria pesa. */
    val icon: String? = null,
    /** Por qué no se puede usar. */
    val problem: String? = null,
    /** Se puede usar, pero conviene saberlo. */
    val notice: String? = null,
    /** Mods sin los que no arranca. */
    val needs: Set<String> = emptySet(),
    /** Su identificador y los de lo que trae dentro. */
    val provides: Set<String> = emptySet(),
    /** Datapack que va entero dentro de una carpeta del ZIP. */
    val nested: Boolean = false
) {
    enum class Kind {
        DATAPACK,
        MOD,
        /** Paquete de Modrinth: la lista de lo que hay que descargar. */
        MODPACK,
        /** Un ZIP con mods dentro. */
        MODS_ZIP,
        OTHER
    }

    /** Mod que solo hace algo en el ordenador de quien juega. */
    val playerOnly: Boolean get() = kind == Kind.MOD && notice != null

    override fun equals(other: Any?): Boolean = other is UserFile && other.file == file

    override fun hashCode(): Int = file.hashCode()
}

/** Mira por dentro lo que trae el usuario. Nunca se fía de la extensión: un mismo `.zip` puede ser cinco cosas distintas. */
object UserFiles {
    const val MINECRAFT = "26.4.1"
    private const val MAX_TEXT = 512 * 1024
    private const val MAX_ICON = 256 * 1024
    private const val MAX_NESTED = 4
    private const val MAX_UNPACKED = 512L * 1024 * 1024
    private val SELF = setOf("minecraft", "java", "fabricloader", "fabric-loader", "mixinextras")
    private val KNOWN = mapOf(
        "fabric" to "Fabric API", "fabric-api" to "Fabric API", "fabric-language-kotlin" to "Fabric Language Kotlin",
        "cloth-config" to "Cloth Config", "cloth-config2" to "Cloth Config", "architectury" to "Architectury API",
        "yet_another_config_lib_v3" to "YetAnotherConfigLib", "geckolib" to "GeckoLib", "collective" to "Collective",
        "forgeconfigapiport" to "Forge Config API Port", "balm" to "Balm", "balm-fabric" to "Balm", "moonlight" to "Moonlight Lib",
        "puzzleslib" to "Puzzles Lib", "terrablender" to "TerraBlender", "owo" to "oωo", "cardinal-components-base" to "Cardinal Components API",
        "trinkets" to "Trinkets", "playeranimator" to "playerAnimator", "resourcefullib" to "Resourceful Lib", "lithostitched" to "Lithostitched"
    )

    /** Fabric API son unas cincuenta piezas, y hay mods que piden una suelta: `fabric-lifecycle-events-v1`. */
    private val apiPart = Regex("^fabric-(?:api-base|[a-z0-9-]+-v\\d+)$")

    fun displayName(id: String): String = KNOWN[id] ?: if (apiPart.matches(id)) "Fabric API" else id

    /** [wantMods]: algunos archivos valen como datapack y como mod, y manda lo que se esté montando. */
    fun inspect(file: File, name: String, wantMods: Boolean): UserFile {
        fun other(problem: String) = UserFile(file, UserFile.Kind.OTHER, name, problem = problem)
        return try {
            foreignZip(file).use { zip ->
                val names = zip.entries().asSequence().map { it.name }.toList()
                val set = names.toHashSet()
                val root = packRoot(names)
                val isPack = root != null && names.any { it.startsWith(root + "data/") }
                val hasCode = names.any { it.endsWith(".class") || it.startsWith("META-INF/jars/") }
                when {
                    "modrinth.index.json" in set -> readModpack(zip, file, name)
                    "fabric.mod.json" in set && !(isPack && !hasCode && !wantMods) -> readMod(zip, file, name)
                    isPack -> UserFile(file, UserFile.Kind.DATAPACK, name.substringBeforeLast('.').replace('_', ' '), description = packText(zip, root!!), notice = datapackNotice(names, root), nested = root.isNotEmpty())
                    "META-INF/neoforge.mods.toml" in set -> other("Es un mod de NeoForge y aquí funcionan los de Fabric. Mira si tiene versión para Fabric.")
                    "META-INF/mods.toml" in set || "mcmod.info" in set -> other("Es un mod de Forge y aquí funcionan los de Fabric. Mira si tiene versión para Fabric.")
                    "quilt.mod.json" in set -> other("Es un mod de Quilt y aquí funcionan los de Fabric.")
                    "plugin.yml" in set || "paper-plugin.yml" in set -> other("Es un plugin de Paper o Spigot, no un mod.")
                    root != null -> other("Es un pack de texturas. Se pone en Ajustes → Pack de recursos.")
                    "manifest.json" in set && text(zip, "manifest.json").contains("minecraftModpack") ->
                        other("Es un paquete de CurseForge, que no deja descargar sus mods desde otra app. Busca el mismo en Modrinth (.mrpack) o trae los .jar.")
                    names.any { it.endsWith("level.dat") } -> other("Es un mundo. Se importa en Ajustes → Copias y migración, con el servidor creado.")
                    names.any { it.endsWith(".jar") && !it.startsWith("META-INF/") } -> UserFile(file, UserFile.Kind.MODS_ZIP, name)
                    else -> other("No es un mod ni un datapack.")
                }
            }
        } catch (_: Exception) {
            other(if (looksLikeZip(file)) "El archivo está dañado o a medio descargar." else "No es un mod ni un datapack.")
        }
    }

    /** Un `.jar` es también un ZIP, y todos empiezan igual. Uno vacío es que se ha quedado a medias. */
    private fun looksLikeZip(file: File): Boolean = file.inputStream().use { val head = ByteArray(2); it.read(head) < 2 || head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() }

    fun iconBytes(f: UserFile): ByteArray? = try {
        f.icon?.let { path -> foreignZip(f.file).use { bytes(it, path, MAX_ICON) } }
    } catch (_: Exception) {
        null
    }

    /** Dónde está `pack.mcmeta`: en la raíz o dentro de una única carpeta, como los ZIP que da GitHub. */
    fun packRoot(names: List<String>): String? = when {
        "pack.mcmeta" in names -> ""
        else -> names.firstOrNull { it.endsWith("/pack.mcmeta") && it.count { c -> c == '/' } == 1 }?.removeSuffix("pack.mcmeta")
    }

    /** Nombres de lo que les falta a [mods] para arrancar, listos para enseñar. */
    fun missing(mods: List<UserFile>): Map<String, List<String>> {
        val have = mods.flatMapTo(HashSet()) { it.provides } + SELF
        val out = LinkedHashMap<String, LinkedHashSet<String>>()
        for (mod in mods) for (id in mod.needs) if (id !in have) out.getOrPut(displayName(id)) { LinkedHashSet() }.add(mod.title)
        return out.mapValues { it.value.toList() }
    }

    private fun readMod(zip: ZipFile, file: File, name: String): UserFile {
        val json = foreignJson(text(zip, "fabric.mod.json"))
        val id = json.optString("id")
        val depends = json.optJSONObject("depends") ?: JSONObject()
        val client = json.optString("environment") == "client"
        val provides = hashSetOf(id)
        json.optJSONArray("provides")?.let { a -> for (i in 0 until a.length()) provides.add(a.optString(i)) }
        try {
            val budget = longArrayOf(MAX_UNPACKED)
            for (e in zip.entries()) if (isNested(e.name)) zip.getInputStream(e).use { nested(it, provides, 1, budget) }
        } catch (_: java.io.IOException) {
            // No se sigue mirando dentro. Si faltara algo, ya lo dirá Fabric.
        }
        val wants = strings(depends.opt("minecraft"))
        val wrong = wants.isNotEmpty() && FabricVersions.matches(wants, MINECRAFT) == false
        return UserFile(
            file = file,
            kind = UserFile.Kind.MOD,
            title = json.optString("name").ifBlank { id.ifBlank { name } }.take(60),
            id = id,
            version = json.optString("version").takeIf { !it.startsWith("\${") }.orEmpty().take(40),
            description = json.optString("description").replace(Regex("\\s+"), " ").trim().take(160),
            icon = iconPath(json.opt("icon")),
            problem = if (wrong) "Pide Minecraft ${wants.joinToString(" o ")} y este servidor es $MINECRAFT. Busca su versión para $MINECRAFT." else null,
            notice = if (client) "Solo sirve en el PC de cada jugador. En el servidor no estorba, pero no hace nada." else null,
            needs = if (client) emptySet() else depends.keys().asSequence().filter { it !in SELF }.toSet(),
            provides = provides
        )
    }

    private fun readModpack(zip: ZipFile, file: File, name: String): UserFile = try {
        val index = ModPack.read(zip)
        UserFile(file, UserFile.Kind.MODPACK, index.name.ifBlank { name }, version = index.version, description = "${index.files.size} archivos para descargar", problem = index.problem)
    } catch (e: Exception) {
        UserFile(file, UserFile.Kind.OTHER, name, problem = "No se entiende este paquete de Modrinth.")
    }

    private fun isNested(path: String) = path.startsWith("META-INF/jars/") && path.endsWith(".jar")

    /** Los mods llevan otros dentro (Fabric API, unos cincuenta), y lo que traen también cuenta. */
    private fun nested(input: InputStream, into: MutableSet<String>, depth: Int, budget: LongArray) {
        val zip = ForeignZipStream(input, budget)
        while (true) {
            val e = zip.nextEntry ?: return
            if (e.name == "fabric.mod.json") {
                val json = foreignJson(zip.readUpTo(MAX_TEXT).toString(Charsets.UTF_8))
                into.add(json.optString("id"))
                json.optJSONArray("provides")?.let { a -> for (i in 0 until a.length()) into.add(a.optString(i)) }
            } else if (depth < MAX_NESTED && isNested(e.name)) {
                nested(zip, into, depth + 1, budget)
            }
        }
    }

    private fun datapackNotice(names: List<String>, root: String): String? =
        if (names.any { it.startsWith(root + "data/watching/") }) {
            "From The Fog hace esperar al servidor a que se genere terreno: con varios explorando se notan tirones."
        } else {
            null
        }

    private fun packText(zip: ZipFile, root: String): String = try {
        when (val d = foreignJson(text(zip, root + "pack.mcmeta")).optJSONObject("pack")?.opt("description")) {
            is String -> d
            is JSONObject -> d.optString("text").ifBlank { d.optString("fallback") }
            is JSONArray -> (0 until d.length()).joinToString("") { i -> (d.opt(i) as? JSONObject)?.optString("text") ?: d.optString(i) }
            else -> ""
        }.replace(Regex("§."), "").replace(Regex("\\s+"), " ").trim().take(160)
    } catch (_: Exception) {
        ""
    }

    private fun strings(value: Any?): List<String> = when (value) {
        is String -> listOf(value)
        is JSONArray -> (0 until value.length()).map { value.optString(it) }
        else -> emptyList()
    }

    /** Un archivo, o uno por tamaño: `{"16": "...", "128": "..."}`. */
    private fun iconPath(value: Any?): String? = when (value) {
        is String -> value
        is JSONObject -> value.keys().asSequence().minByOrNull { k -> Math.abs((k.toIntOrNull() ?: 9999) - 64) }?.let { value.optString(it) }
        else -> null
    }?.removePrefix("./")?.removePrefix("/")

    private fun bytes(zip: ZipFile, path: String, max: Int): ByteArray? {
        val e = zip.getEntry(path) ?: return null
        val b = zip.getInputStream(e).use { it.readUpTo(max + 1) }
        return b.takeIf { it.size <= max }
    }

    private fun text(zip: ZipFile, path: String): String = bytes(zip, path, MAX_TEXT)?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF").orEmpty()
}
