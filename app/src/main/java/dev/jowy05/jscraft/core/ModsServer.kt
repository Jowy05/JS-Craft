package dev.jowy05.jscraft.core

/** Lee lo que Minecraft y Fabric escriben al arrancar: por dónde van y, si no pueden, qué falla y de quién es. */
object ModsLog {
    private val loadingRegex = Regex("""^Loading (\d+) mods?:""")
    private val spawnRegex = Regex("""^Preparing spawn area: (\d{1,3})%""")
    /** Los motivos que da Fabric en una línea que no cambia con el idioma del móvil. */
    private val reasonRegex = Regex("""(?:^|: )Reason: \[(.+)]$""")
    private val dependencyRegex = Regex("""(NEG_)?HARD_DEP (\S+) \S+ \{(?:depends|breaks) (\S+) @ \[(.*?)]\}""")
    private val providedRegex = Regex("""provided by '([a-z0-9_.-]+)'""")
    private val mixinRegex = Regex("""(?:from mod |in config \[)([a-z0-9_-]+)""")

    /** (porcentaje, texto) para enseñar mientras arranca, o `null` si la línea no dice nada nuevo. */
    fun step(line: String): Pair<Int, String>? {
        loadingRegex.find(line)?.let { return 62 to "Cargando ${it.groupValues[1]} mods…" }
        spawnRegex.find(line)?.let { return (88 + (it.groupValues[1].toIntOrNull() ?: 0).coerceIn(0, 100) / 10) to "Preparando el punto de aparición: ${it.groupValues[1]} %" }
        return when {
            line.startsWith("Loading Minecraft ") -> 58 to "Abriendo Minecraft con Fabric…"
            line.startsWith("Loaded ") && line.contains("recipes") -> 74 to "Recetas y objetos listos"
            line.startsWith("Starting minecraft server") || line.startsWith("Starting Minecraft server") -> 76 to "Encendiendo el servidor…"
            line.startsWith("Preparing level") -> 82 to "Preparando el mundo…"
            line.startsWith("Preparing start region") -> 86 to "Preparando el punto de aparición…"
            else -> null
        }
    }

    /** Por qué no ha arrancado, en cristiano. `null` si el registro no lo aclara. [titles]: identificador → nombre de los mods puestos. */
    fun failure(lines: List<String>, titles: Map<String, String> = emptyMap()): String? {
        fun name(id: String) = titles[id] ?: UserFiles.displayName(id)
        val out = LinkedHashSet<String>()
        val missing = LinkedHashMap<String, LinkedHashSet<String>>()
        lines.lastOrNull { reasonRegex.containsMatchIn(it) }?.let { line ->
            for (m in dependencyRegex.findAll(line)) {
                val (against, who, what, range) = m.destructured
                when {
                    against.isNotEmpty() -> out.add("«${name(who)}» y «${name(what)}» no pueden ir juntos: quita uno.")
                    what == "minecraft" -> out.add("«${name(who)}» es para otro Minecraft ($range) y este es ${UserFiles.MINECRAFT}.")
                    what in titles -> out.add("«${name(who)}» necesita otra versión de «${name(what)}» ($range).")
                    else -> missing.getOrPut(name(what)) { LinkedHashSet() }.add(name(who))
                }
            }
        }
        for ((what, who) in missing) out.add("Falta $what: lo pide${if (who.size > 1) "n" else ""} ${listed(who.toList())}.")
        if (out.isNotEmpty()) return out.take(4).joinToString(" ") + if (out.size > 4) " Y ${out.size - 4} motivos más." else ""
        lines.firstOrNull { it.contains("FAILED TO BIND TO PORT") }?.let { return "El puerto ya lo usa otra app o servidor. Cámbialo en Conexión." }
        lines.firstOrNull { it.contains("Address already in use", true) }?.let {
            return "Un mod pide un puerto que ya está cogido, quizá por otro servidor encendido con el mismo mod. Se cambia en los ajustes de ese mod."
        }
        lines.firstOrNull { it.contains("OutOfMemoryError") }?.let { return "Se ha quedado sin memoria. Quita mods o dale más en Rendimiento → Memoria." }
        val culprit = lines.firstNotNullOfOrNull { l -> providedRegex.find(l)?.groupValues?.get(1) }
            ?: lines.firstOrNull { it.contains("Mixin apply", true) && it.contains("failed", true) }?.let { mixinRegex.find(it)?.groupValues?.get(1) }
        return culprit?.let { "Falla «${name(it)}». Quítalo o busca otra versión." }
    }

    /** «Uno», «Dos» y 3 más. */
    fun listed(names: List<String>): String {
        val shown = names.take(3).map { "«$it»" } + if (names.size > 3) listOf("${names.size - 3} más") else emptyList()
        return if (shown.size < 2) shown.joinToString() else shown.dropLast(1).joinToString(", ") + " y " + shown.last()
    }
}
