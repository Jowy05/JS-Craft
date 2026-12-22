package dev.jowy05.jscraft.core.mods

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.DateTimeException
import java.time.Instant
import java.time.OffsetDateTime

/** Quién tiene que instalar un mod, visto desde quien monta el servidor. */
enum class ModSide(val label: String) {
    SERVER_ONLY("Solo servidor"),
    EVERYONE("Lo tienen que instalar todos"),
    PLAYER_CHOICE("Opcional para los jugadores: aporta más si también lo instalan"),
    CLIENT_ONLY("No sirve en un servidor"),
    UNKNOWN("El autor no dice quién tiene que instalarlo");

    companion object {
        /**
         * [environment] es el campo nuevo de Modrinth y manda; `client_side` y `server_side` están obsoletos
         * en su API, pero son lo único que resume un proyecto cuyas versiones no coinciden entre sí.
         */
        fun of(environment: String?, clientSide: String = "", serverSide: String = ""): ModSide = when (environment) {
            "client_and_server" -> EVERYONE
            "server_only", "server_only_client_optional", "dedicated_server_only",
            "client_or_server" -> SERVER_ONLY
            "client_only_server_optional", "client_or_server_prefers_both" -> PLAYER_CHOICE
            "client_only", "singleplayer_only" -> CLIENT_ONLY
            else -> when {
                serverSide == "unsupported" -> CLIENT_ONLY
                serverSide != "required" && serverSide != "optional" -> UNKNOWN
                clientSide == "required" -> if (serverSide == "required") EVERYONE else PLAYER_CHOICE
                clientSide == "optional" || clientSide == "unsupported" -> SERVER_ONLY
                else -> UNKNOWN
            }
        }
    }
}

data class ModSummary(
    val projectId: String,
    val slug: String,
    val title: String,
    val description: String,
    val author: String,
    val downloads: Long,
    val side: ModSide
)

data class ModPage(val mods: List<ModSummary>, val offset: Int, val total: Int) {
    /** Desde dónde pedir la página siguiente, o null si no hay más. */
    val nextOffset: Int? get() = (offset + mods.size).takeIf { mods.isNotEmpty() && it < total }
}

/** De más a menos estable. */
enum class ModChannel { RELEASE, BETA, ALPHA }

enum class DependencyKind { REQUIRED, OPTIONAL, INCOMPATIBLE, EMBEDDED }

data class ModDependency(
    val kind: DependencyKind,
    val projectId: String?,
    val versionId: String?,
    val fileName: String? = null
)

data class ModFile(val url: String, val name: String, val size: Long, val sha512: String)

data class ModVersion(
    val id: String,
    val projectId: String,
    val number: String,
    val channel: ModChannel,
    val published: Instant,
    val gameVersions: List<String>,
    val side: ModSide,
    val file: ModFile,
    val dependencies: List<ModDependency>
)

/** Mod que se quiere instalar (id o slug). Sin [versionId] se elige la versión. */
data class ModRequest(val project: String, val versionId: String? = null)

data class PlannedMod(
    val title: String,
    val slug: String,
    val version: ModVersion,
    val side: ModSide,
    /** false si solo entra porque otro mod lo necesita. */
    val requested: Boolean
)

data class ModProblem(val kind: Kind, val message: String) {
    enum class Kind(val blocking: Boolean) {
        NOT_FOUND(true),
        NO_VERSION(true),
        NOT_FOR_SERVER(true),
        INCOMPATIBLE(true),

        /** Necesita un archivo que no está en Modrinth. */
        EXTERNAL_FILE(true),

        /** Piden versiones exactas distintas de la misma biblioteca: se usa la más nueva, que suele valer. */
        VERSION_MISMATCH(false)
    }
}

/** Lo que hay que descargar para que lo pedido funcione. Las dependencias van antes que quien las necesita. */
data class ModPlan(
    val minecraft: String,
    val install: List<PlannedMod>,
    val problems: List<ModProblem>,
    /** Mods que se necesitan entre sí, por nombre. Se pueden instalar igual: es solo información. */
    val cycles: List<List<String>>
) {
    val blocked: Boolean get() = problems.any { it.kind.blocking }
    val downloadBytes: Long get() = install.sumOf { it.version.file.size }

    /** Los que tienen que instalar también los amigos. */
    val everyoneNeeds: List<PlannedMod> get() = install.filter { it.side == ModSide.EVERYONE }
}

/** Mods de Fabric en Modrinth: búsqueda, versiones y dependencias. Bloqueante: fuera del hilo principal. */
class ModCatalog(
    private val http: ModsHttp = ModsHttp.modrinth,
    private val api: String = "https://api.modrinth.com/v2"
) {
    /** Busca mods de Fabric para [minecraft]. Sin [query], los más descargados. */
    fun search(query: String, minecraft: String, offset: Int = 0, limit: Int = 20, hideClientOnly: Boolean = true): ModPage {
        val facets = JSONArray()
            .put(JSONArray().put("project_type:mod"))
            .put(JSONArray().put("categories:$LOADER"))
            .put(JSONArray().put("versions:$minecraft"))
        if (hideClientOnly) facets.put(JSONArray().put("server_side!=unsupported"))
        val text = query.trim()
        val json = http.getText(
            "$api/search?query=${enc(text)}&facets=${enc(facets.toString())}" +
                "&index=${if (text.isEmpty()) "downloads" else "relevance"}" +
                "&offset=${offset.coerceAtLeast(0)}&limit=${limit.coerceIn(1, 100)}"
        )
        return parsing(SOURCE) {
            val root = JSONObject(json)
            val hits = root.getJSONArray("hits")
            ModPage(
                mods = (0 until hits.length()).map { parseSummary(hits.getJSONObject(it)) },
                offset = root.optInt("offset"),
                total = root.optInt("total_hits")
            )
        }
    }

    /** Versiones de Fabric de un mod para [minecraft], la mejor primero. Solo las que se pueden comprobar. */
    fun versions(project: String, minecraft: String): List<ModVersion> {
        val json = http.getText(
            "$api/project/${enc(project)}/version?loaders=${encList(listOf(LOADER))}" +
                "&game_versions=${encList(listOf(minecraft))}&include_changelog=false"
        )
        return parsing(SOURCE) {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { parseVersion(arr.getJSONObject(it)) }
                .filter { minecraft in it.gameVersions }
                .sortedWith(BEST_FIRST)
        }
    }

    /**
     * Última versión para [minecraft] de cada archivo, a partir de su SHA-512. Una sola petición para todos;
     * hay una segunda, con betas, solo para los que no tienen versión estable.
     */
    fun latest(sha512: Collection<String>, minecraft: String): Map<String, ModVersion> {
        val stable = latest(sha512, minecraft, listOf(ModChannel.RELEASE))
        return stable + latest(sha512 - stable.keys, minecraft, listOf(ModChannel.BETA, ModChannel.ALPHA))
    }

    private fun latest(sha512: Collection<String>, minecraft: String, channels: List<ModChannel>): Map<String, ModVersion> {
        if (sha512.isEmpty()) return emptyMap()
        val body = JSONObject()
            .put("hashes", JSONArray(sha512))
            .put("algorithm", "sha512")
            .put("loaders", JSONArray(listOf(LOADER)))
            .put("game_versions", JSONArray(listOf(minecraft)))
            .put("version_types", JSONArray(channels.map { it.name.lowercase() }))
        val json = http.postJson("$api/version_files/update", body)
        return parsing(SOURCE) {
            val root = JSONObject(json)
            sha512.mapNotNull { hash ->
                val version = root.optJSONObject(hash)?.let(::parseVersion) ?: return@mapNotNull null
                if (minecraft in version.gameVersions) hash to version else null
            }.toMap()
        }
    }

    /**
     * Calcula qué instalar para que funcione [requests], con todas sus dependencias obligatorias.
     * Lo que ya está en [installed] y vale para [minecraft] no se vuelve a descargar.
     */
    fun resolve(requests: List<ModRequest>, minecraft: String, installed: List<InstalledMod> = emptyList()): ModPlan =
        Resolution(requests, minecraft, installed.associateBy { it.projectId }).run()

    private class Project(val id: String, val slug: String, val title: String, val side: ModSide)

    /** Los que no existen simplemente no vienen en la respuesta. */
    private fun projects(ids: Collection<String>): List<Project> = ids.distinct().chunked(100).flatMap { chunk ->
        val json = http.getText("$api/projects?ids=${encList(chunk)}")
        parsing(SOURCE) {
            val arr = JSONArray(json)
            (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                Project(it.getString("id"), it.text("slug"), it.text("title").ifEmpty { it.text("slug") }, sideOf(it))
            }
        }
    }

    private inner class Resolution(
        private val requests: List<ModRequest>,
        private val minecraft: String,
        private val installed: Map<String, InstalledMod>
    ) {
        private val versionCache = HashMap<String, List<ModVersion>>()
        private val names = HashMap<String, Project>()
        private val problems = LinkedHashSet<ModProblem>()

        /** Versión exacta pedida para un mod. Solo cambia a otra más nueva, así que el recorrido siempre termina. */
        private val pins = HashMap<String, ModVersion>()
        private val userPins = HashSet<String>()
        private val mismatched = LinkedHashSet<String>()

        private val chosen = LinkedHashMap<String, ModVersion>()
        private val needs = HashMap<String, LinkedHashSet<String>>()

        fun run(): ModPlan {
            val known = projects(requests.map { it.project })
            known.forEach { names[it.id] = it }
            val roots = LinkedHashSet<String>()
            for (request in requests) {
                val project = known.find { it.id == request.project || it.slug.equals(request.project, ignoreCase = true) }
                if (project == null) {
                    problem(ModProblem.Kind.NOT_FOUND, "«${request.project}» no está en Modrinth")
                    continue
                }
                roots += project.id
                if (request.versionId != null) {
                    val version = available(project.id).find { it.id == request.versionId }
                    if (version != null) {
                        pins[project.id] = version
                        userPins += project.id
                    } else {
                        problem(ModProblem.Kind.NO_VERSION, "La versión elegida de ${project.title} no es para Fabric $minecraft")
                    }
                }
            }
            // Si a mitad de camino aparece una versión exacta de algo ya elegido, se empieza de nuevo con ella:
            // sus dependencias pueden ser otras.
            while (!walk(roots)) Unit
            return plan(roots)
        }

        /** Recorre las dependencias. false si hay que repetir porque ha cambiado una versión ya usada. */
        private fun walk(roots: Set<String>): Boolean {
            chosen.clear()
            needs.clear()
            val seen = LinkedHashSet(roots)
            val pending = ArrayDeque(roots)
            while (pending.isNotEmpty()) {
                val id = pending.removeFirst()
                val version = choose(id, id in roots) ?: continue
                chosen[id] = version
                for (dep in version.dependencies.filter { it.kind == DependencyKind.REQUIRED }) {
                    val target = targetOf(dep) ?: continue
                    needs.getOrPut(id) { LinkedHashSet() } += target
                    if (dep.versionId != null && pin(target, dep.versionId) && target in seen) return false
                    if (seen.add(target)) pending.addLast(target)
                    if (seen.size > MAX_MODS) throw ModsException("Son demasiados mods de una vez (más de $MAX_MODS)")
                }
            }
            return true
        }

        /** Versión a descargar, o null si no hace falta (ya está) o no hay ninguna. */
        private fun choose(id: String, requested: Boolean): ModVersion? {
            val current = installed[id]?.takeIf { minecraft in it.gameVersions }
            val pinned = pins[id]
            if (current != null && pinned == null && !requested) return null
            val best = pinned ?: available(id).firstOrNull()
            if (current == null || best == null) return best
            // Una dependencia nunca hace retroceder lo instalado; solo lo hace el usuario al elegir versión.
            val sameOrOlder = best.id == current.versionId || (id !in userPins && best.published <= current.published)
            return if (sameOrOlder) null else best
        }

        private fun available(id: String): List<ModVersion> =
            versionCache.getOrPut(id) { ifFound { versions(id, minecraft) }.orEmpty() }

        /** Mod al que apunta una dependencia, o null si no está en Modrinth. */
        private fun targetOf(dep: ModDependency): String? {
            val project = dep.projectId ?: dep.versionId?.let { version ->
                ifFound { http.getText("$api/version/${enc(version)}") }
                    ?.let { parsing(SOURCE) { JSONObject(it).textOrNull("project_id") } }
            }
            if (project == null) {
                problem(
                    ModProblem.Kind.EXTERNAL_FILE,
                    "Hace falta «${dep.fileName ?: dep.versionId ?: "otro archivo"}», que no está en Modrinth"
                )
            }
            return project
        }

        /** Apunta la versión exacta que pide una dependencia. true si cambia la que se iba a usar. */
        private fun pin(id: String, versionId: String): Boolean {
            // Si esa versión exacta no es para este Minecraft, no se puede cumplir: se elige como si no la dijera.
            val wanted = available(id).find { it.id == versionId } ?: return false
            val current = pins[id]
            if (current?.id == wanted.id) return false
            if (current != null) {
                mismatched += id
                if (id in userPins || wanted.published <= current.published) return false
            }
            pins[id] = wanted
            return chosen[id]?.id != wanted.id
        }

        private fun plan(roots: Set<String>): ModPlan {
            projects((chosen.keys + needs.values.flatten()).filter { it !in names }).forEach { names[it.id] = it }

            for (id in roots + needs.values.flatten()) {
                if (id in chosen || installed[id]?.gameVersions?.contains(minecraft) == true) continue
                val user = needs.entries.find { id in it.value }?.key
                val why = if (user != null && id !in roots) " (lo necesita ${name(user)})" else ""
                problem(ModProblem.Kind.NO_VERSION, "${name(id)} no tiene versión de Fabric para Minecraft $minecraft$why")
            }
            for (id in mismatched) {
                problem(ModProblem.Kind.VERSION_MISMATCH, "Varios mods piden versiones distintas de ${name(id)}: se usa ${pins[id]?.number}")
            }
            for (id in roots) {
                val version = chosen[id] ?: continue
                if (sideOf(version) == ModSide.CLIENT_ONLY) {
                    problem(ModProblem.Kind.NOT_FOR_SERVER, "${name(id)} es solo para el Minecraft del jugador: en el servidor no hace nada")
                }
            }
            incompatible()

            val cycles = ArrayList<List<String>>()
            val install = ordered(cycles).map { id ->
                val version = chosen.getValue(id)
                PlannedMod(name(id), names[id]?.slug ?: id, version, sideOf(version), id in roots)
            }
            return ModPlan(minecraft, install, problems.toList(), cycles)
        }

        private fun incompatible() {
            val versions = installed.mapValues { it.value.versionId } + chosen.mapValues { it.value.id }
            val rules = installed.mapValues { it.value.dependencies } + chosen.mapValues { it.value.dependencies }
            val reported = HashSet<Set<String>>()
            for ((id, dependencies) in rules) {
                for (dep in dependencies.filter { it.kind == DependencyKind.INCOMPATIBLE }) {
                    val other = versions.entries.find { (project, version) ->
                        project != id && (dep.projectId == null || dep.projectId == project) &&
                            (if (dep.versionId != null) dep.versionId == version else dep.projectId != null)
                    }?.key ?: continue
                    // Lo que ya estaba instalado y no cambia no es asunto de este plan.
                    if (id !in chosen && other !in chosen) continue
                    if (reported.add(setOf(id, other))) {
                        problem(ModProblem.Kind.INCOMPATIBLE, "${name(id)} no es compatible con ${name(other)}")
                    }
                }
            }
        }

        /** Dependencias primero. Los ciclos no se pueden ordenar: se apuntan en [cycles] y se sigue. */
        private fun ordered(cycles: MutableList<List<String>>): List<String> {
            val done = LinkedHashSet<String>()
            val path = ArrayList<String>()
            fun visit(id: String) {
                if (id in done) return
                val start = path.indexOf(id)
                if (start >= 0) {
                    cycles += path.subList(start, path.size).map(::name)
                    return
                }
                path += id
                needs[id].orEmpty().filter { it in chosen }.forEach(::visit)
                path.removeAt(path.lastIndex)
                done += id
            }
            chosen.keys.forEach(::visit)
            return done.toList()
        }

        private fun sideOf(version: ModVersion): ModSide =
            version.side.takeIf { it != ModSide.UNKNOWN } ?: names[version.projectId]?.side ?: ModSide.UNKNOWN

        private fun name(id: String): String = names[id]?.title ?: installed[id]?.title ?: id

        private fun problem(kind: ModProblem.Kind, message: String) {
            problems += ModProblem(kind, message)
        }
    }

    private inline fun <T> ifFound(request: () -> T): T? = try {
        request()
    } catch (e: HttpStatusException) {
        if (e.code != 404) throw e
        null
    }

    private fun parseSummary(o: JSONObject) = ModSummary(
        projectId = o.getString("project_id"),
        slug = o.text("slug"),
        title = o.text("title").ifEmpty { o.text("slug") },
        description = o.text("description"),
        author = o.text("author"),
        downloads = o.optLong("downloads"),
        side = sideOf(o)
    )

    /** En un proyecto vienen los entornos de todas sus versiones: solo vale si coinciden. */
    private fun sideOf(o: JSONObject): ModSide =
        ModSide.of(o.texts("environment").singleOrNull(), o.text("client_side"), o.text("server_side"))

    /** null si no hay un JAR de Modrinth que se pueda comprobar. */
    private fun parseVersion(o: JSONObject): ModVersion? {
        val file = o.objects("files").sortedByDescending { it.optBoolean("primary") }.firstNotNullOfOrNull(::parseFile)
            ?: return null
        return ModVersion(
            id = o.getString("id"),
            projectId = o.getString("project_id"),
            number = o.text("version_number"),
            channel = when (o.text("version_type")) {
                "release" -> ModChannel.RELEASE
                "beta" -> ModChannel.BETA
                else -> ModChannel.ALPHA
            },
            published = instant(o.text("date_published")),
            gameVersions = o.texts("game_versions"),
            side = ModSide.of(o.textOrNull("environment")),
            file = file,
            dependencies = o.objects("dependencies").mapNotNull(::parseDependency)
        )
    }

    private fun parseFile(o: JSONObject): ModFile? {
        // Los que llevan tipo son extras (código fuente, documentación…).
        if (!o.optBoolean("primary") && o.textOrNull("file_type") != null) return null
        val hash = FileHash.of(FileHash.Algorithm.SHA512, o.optJSONObject("hashes")?.text("sha512")) ?: return null
        val file = ModFile(o.text("url"), o.text("filename"), o.optLong("size"), hash.hex)
        return file.takeIf { it.size > 0 && it.name.endsWith(".jar", true) && http.accepts(it.url) }
    }

    internal companion object {
        private const val LOADER = "fabric"
        private const val SOURCE = "Modrinth"
        private const val MAX_MODS = 200

        /** Primero lo estable; dentro de cada canal, lo más nuevo. */
        private val BEST_FIRST = compareBy<ModVersion> { it.channel }.thenByDescending { it.published }

        /** Mismo formato que Modrinth: también se usa para guardar los instalados. */
        fun parseDependency(o: JSONObject): ModDependency? {
            val kind = DependencyKind.entries.find { it.name.equals(o.text("dependency_type"), ignoreCase = true) } ?: return null
            return ModDependency(kind, o.textOrNull("project_id"), o.textOrNull("version_id"), o.textOrNull("file_name"))
        }

        fun instant(text: String): Instant = try {
            OffsetDateTime.parse(text).toInstant()
        } catch (_: DateTimeException) {
            Instant.EPOCH
        }

        private fun enc(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

        private fun encList(items: List<String>): String = enc(JSONArray(items).toString())
    }
}
