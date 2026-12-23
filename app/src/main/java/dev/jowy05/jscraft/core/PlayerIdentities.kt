package dev.jowy05.jscraft.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Quién es cada nombre para el servidor. Con las cuentas comprobadas lo dice Mojang (versión 4); sin ellas sale del propio nombre (versión 3). Son
 * dos personas distintas, así que al encender o apagar el Modo Online las listas se quedaban apuntando a quien ya no iba a entrar, y encima no se
 * podía volver a apuntar a nadie: el servidor contestaba que ya estaba.
 */
internal object PlayerIdentities {
    const val WHITELIST = "whitelist.json"
    const val BANS = "banned-players.json"
    private const val OPS = "ops.json"
    private const val NAMES = "usercache.json"

    /** Quién era cada uno cuando el servidor tenía el Modo Online al revés: para las estadísticas, y para reconocerlos al volver. */
    const val OLD_NAMES_FILE = "usercache-antes.json"

    /** Lo que es de la app: va con el servidor, y no puede venir en un paquete de mods. */
    val FILES = listOf(OLD_NAMES_FILE, waitingName(WHITELIST), waitingName(BANS))

    /** En el archivo de los que esperan: el servidor ya lo ha apuntado con su cuenta, y esta es la entrada que tenía sin ella. */
    private const val SETTLED = "apuntado"

    private val javaName = Regex("[A-Za-z0-9_]{1,16}")

    /** Alguien que está en una lista por su nombre, y con qué motivo si es un veto. */
    class Waiting(val name: String, val reason: String)

    /**
     * Con el servidor parado, pasa las listas de [dir] al modo [onlineMode]: son listas de nombres, y cada uno sigue donde estaba. Operador no, que sin
     * cuentas lo sería cualquiera que se pusiera ese nombre; con [opsMayEnter] pasa a la lista blanca, que a los operadores no los paraba.
     *
     * Con cuentas, la de quien no haya entrado nunca con ella solo la sabe Mojang. Ese se queda en [waiting] hasta que el servidor lo apunta. Y se guarda la
     * entrada que tenía cada uno: Mojang escribe «Luna» lo que aquí se apuntó como «luna», y sin cuentas son dos personas.
     */
    @Synchronized
    fun switch(dir: File, onlineMode: Boolean, opsMayEnter: Boolean) {
        val names = File(dir, NAMES)
        val oldNames = File(dir, OLD_NAMES_FILE)
        // El servidor olvida a quien lleva un mes sin entrar: de ese solo se sabe por las listas.
        val listed = listOf(WHITELIST, BANS, OPS).flatMap { entries(File(dir, it)).orEmpty() }.filter { isOther(it, onlineMode) }.map(::person)
        val (old, now) = (entries(names).orEmpty() + entries(oldNames).orEmpty() + listed).distinctBy(::key).partition { isOther(it, onlineMode) }
        if (old.isNotEmpty() || oldNames.isFile) write(oldNames, old)
        if (now.isNotEmpty() || names.isFile) write(names, now)

        val accounts = now.filter { versionOf(it) == 4 }.associate { nameOf(it).lowercase(Locale.ROOT) to it.optString("uuid") }
        fun move(entry: JSONObject): JSONObject? {
            if (!isOther(entry, onlineMode)) return entry
            val id = if (onlineMode) accounts[nameOf(entry).lowercase(Locale.ROOT)] else offlineId(nameOf(entry))
            return id?.let { JSONObject(entry.toString()).put("uuid", it) }
        }
        val (former, ops) = entries(File(dir, OPS)).orEmpty().partition { isOther(it, onlineMode) }
        // Nadie sale de un archivo hasta que está en el otro: si se acaba el sitio a medias, la próxima vez se sigue donde se quedó.
        moveList(dir, WHITELIST, onlineMode, if (opsMayEnter) former.map(::person) else emptyList(), ::move)
        moveList(dir, BANS, onlineMode, emptyList(), ::move)
        if (former.isNotEmpty()) write(File(dir, OPS), ops)
    }

    private fun moveList(dir: File, list: String, onlineMode: Boolean, more: List<JSONObject>, move: (JSONObject) -> JSONObject?) {
        // Una que no se entiende se deja como está.
        val here = entries(File(dir, list)) ?: return
        val (settled, left) = entries(File(dir, waitingName(list))).orEmpty().partition { it.optBoolean(SETTLED) }
        val moved = (here + more + left).map { it to move(it) }
        if (more.isEmpty() && left.isEmpty() && settled.isEmpty() && moved.all { (before, after) -> before === after }) return
        if (onlineMode) {
            val kept = settled + moved.filter { (before, after) -> before !== after }.map { (before, after) -> if (after == null) before else settledCopy(before) }
            writeWaiting(dir, list, left + kept)
            write(File(dir, list), moved.mapNotNull { it.second }.distinctBy(::key))
            writeWaiting(dir, list, kept)
        } else {
            // Quien sigue en la lista vuelve como estaba; y si nunca estuvo sin cuenta, con el nombre que tiene en ella.
            val people = moved.flatMap { (before, after) ->
                val was = if (before === after) emptyList() else settled.filter { nameOf(it).equals(nameOf(before), true) }
                was.map { JSONObject(before.toString()).put("uuid", it.optString("uuid")).put("name", nameOf(it)) }.ifEmpty { listOfNotNull(after) }
            }
            write(File(dir, list), people.distinctBy(::key))
            writeWaiting(dir, list, emptyList())
        }
    }

    /** Los que esperan en [list] a que se sepa su cuenta. */
    @Synchronized
    fun waiting(dir: File, list: String): List<Waiting> = entries(File(dir, waitingName(list))).orEmpty().filter { !it.optBoolean(SETTLED) && javaName.matches(nameOf(it)) }
        .map { Waiting(nameOf(it), it.optString("reason").replace(Regex("\\p{Cntrl}"), " ").trim().take(200)) }

    /** El servidor ya ha apuntado a [names] en [list], con sus cuentas. */
    @Synchronized
    fun settle(dir: File, list: String, names: List<String>) {
        val (done, rest) = entries(File(dir, waitingName(list))).orEmpty().partition { entry -> names.any { it.equals(nameOf(entry), true) } }
        if (done.isNotEmpty()) writeWaiting(dir, list, rest + done.map(::settledCopy))
    }

    /** El dueño ha quitado a [name] de [list]: ni se le espera, ni vuelve al apagar el Modo Online. */
    @Synchronized
    fun forget(dir: File, list: String, name: String) {
        val all = entries(File(dir, waitingName(list))).orEmpty()
        val rest = all.filterNot { nameOf(it).equals(name, true) }
        if (rest.size < all.size) writeWaiting(dir, list, rest)
    }

    fun offlineId(name: String): String = UUID.nameUUIDFromBytes("OfflinePlayer:$name".toByteArray()).toString()

    fun waitingName(list: String) = list.removeSuffix(".json") + "-por-pasar.json"

    private fun writeWaiting(dir: File, list: String, entries: List<JSONObject>) = File(dir, waitingName(list)).let { file ->
        if (entries.isEmpty()) file.delete() else write(file, entries.distinctBy(::key))
    }

    private fun entries(file: File): List<JSONObject>? = try {
        if (!file.isFile) emptyList() else foreignJsonArray(file.readText()).let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
    } catch (_: org.json.JSONException) {
        null
    }

    private fun write(file: File, entries: List<JSONObject>) = SafeFiles.writeAtomically(file, JSONArray(entries).toString(), durable = false)

    private fun nameOf(entry: JSONObject): String = entry.optString("name")

    private fun person(entry: JSONObject): JSONObject = JSONObject().put("uuid", entry.optString("uuid")).put("name", nameOf(entry))

    private fun settledCopy(entry: JSONObject): JSONObject = JSONObject(entry.toString()).put(SETTLED, true)

    private fun key(entry: JSONObject) = entry.optString("uuid").ifEmpty { entry.toString() }

    /** Los de Bedrock, que llevan un símbolo delante, son los mismos en los dos modos. */
    private fun isOther(entry: JSONObject, onlineMode: Boolean) = javaName.matches(nameOf(entry)) && versionOf(entry) == if (onlineMode) 3 else 4

    private fun versionOf(entry: JSONObject): Int = try {
        UUID.fromString(entry.optString("uuid")).version()
    } catch (_: IllegalArgumentException) {
        0
    }
}
