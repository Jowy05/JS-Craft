package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.WorldFormat
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.Properties

enum class VanillaGroup(val title: String) {
    PLAYERS("Jugadores"),
    CHAT("Chat y comandos"),
    PRIVACY("Privacidad"),
    NETWORK("Red"),
    PERFORMANCE("Rendimiento y límites"),
    WORLD("Mundo")
}

/** Cuándo se nota un cambio. */
enum class VanillaScope(val label: String) {
    LIVE("Se aplica al momento"),
    RESTART("Se aplica al reiniciar"),
    NEW_WORLD("Solo en mundos nuevos")
}

sealed interface VanillaType {
    object YesNo : VanillaType

    /**
     * De [min] a [max]. [off] es el valor que apaga la opción (0 o -1) y [offLabel] cómo se lee.
     * [clamped]: el motor también recorta a ese rango lo que haya escrito a mano en el fichero.
     */
    class Whole(
        val min: Long,
        val max: Long,
        val unit: String,
        val off: Long? = null,
        val offLabel: String = "",
        val clamped: Boolean = false
    ) : VanillaType

    /** [check] recibe el texto limpio y devuelve el que se guarda, o lanza [IllegalArgumentException]. */
    class Text(val hint: String, val check: (String) -> String) : VanillaType

    /** Valor → etiqueta, en el orden de los identificadores numéricos de Vanilla. */
    class Choice(val options: List<Pair<String, String>>) : VanillaType
}

class VanillaProperty(
    val key: String,
    val name: String,
    val help: String,
    val group: VanillaGroup,
    val type: VanillaType,
    val official: String,
    val scope: VanillaScope = VanillaScope.RESTART
)

/**
 * «Opciones oficiales»: las claves de `server.properties` que la app no gestiona y que el motor usa de
 * verdad (comprobado en su código, no solo en `docs/configuration.md`). El fichero es la única fuente
 * de verdad: [EngineConfigFiles.mergeProperties] conserva estas claves en cada arranque.
 *
 * Fuera del catálogo a propósito:
 * - `enable-rcon`, `rcon.*`, `enable-query`, `query.port`, `management-server-*`: abren otro puerto de
 *   control o de consulta, y la app ya manda por su socket privado. Con RCON o Query el motor no se duerme.
 * - `server-ip`, `server-port`, `level-name`: la app da por hecho dónde escucha y dónde está el mundo.
 * - Las que escribe [ServerRepository] en cada arranque (motd, gamemode, whitelist, distancias…): aquí
 *   se perderían; tienen su pantalla o un valor fijo.
 * - `resource-pack-id`: va con el pack; fijo a mano, los jugadores se quedarían con el pack viejo.
 * - `enable-code-of-conduct`: sin la carpeta `codeofconduct/` el motor no arranca, y la app no la crea.
 * - `broadcast-console-to-ops`: las órdenes de la app entran por el socket, que para el motor es RCON.
 * - `enable-jmx-monitoring`, `use-native-transport`, `status-heartbeat-interval`, `text-filtering-*`:
 *   el motor las lee pero no hace nada con ellas.
 */
object VanillaProperties {
    const val FILE = "server.properties"
    private const val MAX_TEXT = 4000

    val ALL: List<VanillaProperty> = listOf(
        VanillaProperty(
            "allow-flight", "Permitir volar",
            "Si está apagado, el servidor echa a quien flote en supervivencia, por ejemplo con un mod de vuelo.",
            VanillaGroup.PLAYERS, VanillaType.YesNo, "false"
        ),
        VanillaProperty(
            "force-gamemode", "Forzar el modo de juego",
            "Al entrar, cada jugador vuelve al modo de juego del servidor aunque antes tuviera otro.",
            VanillaGroup.PLAYERS, VanillaType.YesNo, "false"
        ),
        VanillaProperty(
            "player-idle-timeout", "Echar a los inactivos",
            "Minutos sin moverse ni hacer nada antes de echar a un jugador.",
            VanillaGroup.PLAYERS, VanillaType.Whole(1, 1440, "min", off = 0, offLabel = "Nunca"), "0", VanillaScope.LIVE
        ),
        VanillaProperty(
            "bug-report-link", "Enlace para avisar de fallos",
            "Dirección web que el juego enseña a los jugadores para informar de un problema del servidor.",
            VanillaGroup.PLAYERS, VanillaType.Text("https://…", ::checkLink), ""
        ),
        VanillaProperty(
            "chat-spam-threshold-seconds", "Límite de spam en el chat",
            "Cada mensaje suma un segundo y el tiempo los va restando; al llegar al límite se echa al jugador (a los operadores no).",
            VanillaGroup.CHAT, VanillaType.Whole(1, 3600, "s", off = 0, offLabel = "Sin límite"), "10"
        ),
        VanillaProperty(
            "command-spam-threshold-seconds", "Límite de spam de comandos",
            "Lo mismo que el del chat, pero contando los comandos.",
            VanillaGroup.CHAT, VanillaType.Whole(1, 3600, "s", off = 0, offLabel = "Sin límite"), "10"
        ),
        VanillaProperty(
            "hide-online-players", "Ocultar quién está jugando",
            "La lista de servidores enseña cuántos hay conectados, pero no sus nombres.",
            VanillaGroup.PRIVACY, VanillaType.YesNo, "false"
        ),
        VanillaProperty(
            "log-ips", "Guardar las IP en el registro",
            "Si está apagado, la consola y el registro esconden las IP de los jugadores.",
            VanillaGroup.PRIVACY, VanillaType.YesNo, "true"
        ),
        VanillaProperty(
            "accepts-transfers", "Aceptar traslados",
            "Deja entrar a jugadores que otro servidor envía a este con el comando /transfer.",
            VanillaGroup.NETWORK, VanillaType.YesNo, "false"
        ),
        VanillaProperty(
            "prevent-proxy-connections", "Bloquear VPN y proxies",
            "Echa a quien entre con una IP distinta de la que vio Mojang; puede echar también a los de tu misma Wi-Fi.",
            VanillaGroup.NETWORK, VanillaType.YesNo, "false"
        ),
        VanillaProperty(
            "network-compression-threshold", "Comprimir paquetes desde",
            "Tamaño a partir del que se comprimen los datos: más bajo gasta menos red y más procesador.",
            VanillaGroup.NETWORK, VanillaType.Whole(0, 65_536, "bytes", off = -1, offLabel = "Sin comprimir"), "256"
        ),
        VanillaProperty(
            // Un jugador normal ya manda decenas de paquetes por segundo: con menos de 100 se echaría a todos.
            "rate-limit", "Límite de paquetes por jugador",
            "Echa a quien envíe más paquetes por segundo que este límite, como hacen algunos clientes tramposos.",
            VanillaGroup.NETWORK, VanillaType.Whole(100, 100_000, "por segundo", off = 0, offLabel = "Sin límite"), "0"
        ),
        VanillaProperty(
            "entity-broadcast-range-percentage", "Distancia a la que se ven las entidades",
            "Si se baja, los mobs y objetos lejanos dejan de verse antes y se ahorra red y procesador.",
            VanillaGroup.PERFORMANCE, VanillaType.Whole(10, 1000, "%", clamped = true), "100"
        ),
        VanillaProperty(
            // Con 0 el motor no propaga ningún cambio de bloque: ni redstone ni agua.
            "max-chained-neighbor-updates", "Reacciones en cadena de bloques",
            "Cuántos bloques seguidos pueden reaccionar a un solo cambio antes de cortar; protege de las máquinas de lag.",
            VanillaGroup.PERFORMANCE,
            VanillaType.Whole(1000, 100_000_000, "bloques", off = -1, offLabel = "Sin límite"), "1000000"
        ),
        VanillaProperty(
            // Un tick puede tardar segundos al generar mundo: con menos de 10 s se apagarían servidores sanos.
            "max-tick-time", "Apagar si se cuelga",
            "Tiempo que puede quedarse atascado un tick antes de que el servidor se apague solo.",
            VanillaGroup.PERFORMANCE, VanillaType.Whole(10_000, 3_600_000, "ms", off = -1, offLabel = "Nunca"), "60000"
        ),
        VanillaProperty(
            "max-world-size", "Tamaño máximo del mundo",
            "Bloques desde el centro hasta el borde: el borde del mundo nunca pasa de aquí.",
            VanillaGroup.WORLD, VanillaType.Whole(1, 29_999_984, "bloques", clamped = true), "29999984"
        ),
        VanillaProperty(
            "region-file-compression", "Compresión de los ficheros del mundo",
            "Cómo se guardan los chunks en formato Anvil: LZ4 es más rápido y ocupa más.",
            VanillaGroup.WORLD,
            VanillaType.Choice(listOf("deflate" to "Deflate", "lz4" to "LZ4", "none" to "Sin comprimir")), "deflate"
        ),
        VanillaProperty(
            "generator-settings", "Capas del mundo plano",
            "Capas y bioma de un mundo superplano, en JSON.",
            VanillaGroup.WORLD,
            VanillaType.Text("""{"layers":[{"block":"stone","height":3}],"biome":"plains"}""", ::checkGenerator),
            "{}", VanillaScope.NEW_WORLD
        ),
        VanillaProperty(
            "initial-enabled-packs", "Datapacks activados al crear el mundo",
            "Separados por comas; aquí se añaden los experimentos: trade_rebalance, redstone_experiments o minecart_improvements.",
            VanillaGroup.WORLD, VanillaType.Text("vanilla,trade_rebalance", ::checkEnabledPacks), "vanilla", VanillaScope.NEW_WORLD
        ),
        VanillaProperty(
            "initial-disabled-packs", "Datapacks desactivados al crear el mundo",
            "Separados por comas; no se activan solos aunque estén en la carpeta del mundo.",
            VanillaGroup.WORLD, VanillaType.Text("file/ejemplo.zip", ::checkDisabledPacks), "", VanillaScope.NEW_WORLD
        )
    )

    private val byKey = ALL.associateBy { it.key }

    // --- Valores -------------------------------------------------------------------------------

    /** El valor tal como se guarda, o [IllegalArgumentException] con el motivo para enseñarlo. */
    fun canonical(p: VanillaProperty, raw: String): String {
        val value = ServerRepository.sanitizeSingleLine(raw)
        return when (val t = p.type) {
            VanillaType.YesNo -> value.also { require(it == "true" || it == "false") { "Tiene que ser sí o no" } }
            is VanillaType.Whole -> {
                val n = value.toLongOrNull()
                require(n != null && (n == t.off || n in t.min..t.max)) {
                    "Escribe un número de ${number(t.min)} a ${number(t.max)}"
                }
                n.toString()
            }
            is VanillaType.Choice -> value.also { v -> require(t.options.any { it.first == v }) { "Elige una de las opciones" } }
            is VanillaType.Text -> {
                require(value.length <= MAX_TEXT) { "Es demasiado largo (máximo $MAX_TEXT caracteres)" }
                t.check(value)
            }
        }
    }

    /** Lo que el motor entiende al leer [raw]: lo que no vale cuenta como el valor oficial. */
    fun effective(p: VanillaProperty, raw: String?): String {
        val value = raw?.trim() ?: return p.official
        return when (val t = p.type) {
            VanillaType.YesNo -> value.equals("true", ignoreCase = true).toString()
            is VanillaType.Whole -> value.toLongOrNull()?.let { if (t.clamped) it.coerceIn(t.min, t.max) else it }?.toString() ?: p.official
            is VanillaType.Choice -> {
                val option = value.toIntOrNull()?.let { t.options.getOrNull(it) } ?: t.options.firstOrNull { it.first.equals(value, ignoreCase = true) }
                option?.first ?: p.official
            }
            is VanillaType.Text -> if (p.key == "generator-settings" && value.isEmpty()) p.official else value
        }
    }

    fun describe(p: VanillaProperty, value: String): String = when (val t = p.type) {
        VanillaType.YesNo -> if (value == "true") "Sí" else "No"
        is VanillaType.Whole -> {
            val n = value.toLongOrNull()
            when {
                n == null -> value
                t.off != null && n <= t.off -> t.offLabel
                else -> "${number(n)} ${t.unit}"
            }
        }
        is VanillaType.Choice -> t.options.firstOrNull { it.first == value }?.second ?: value
        is VanillaType.Text -> value.ifEmpty { "Vacío" }
    }

    /** Aviso cuando, tal como está este servidor, la opción no cambia nada. */
    fun idleNote(p: VanillaProperty, cfg: ServerConfig): String? = when (p.key) {
        "generator-settings" -> "Este servidor no crea mundos superplanos: ahora no tiene efecto."
            .takeIf { cfg.levelType.lowercase(Locale.ROOT).removePrefix("minecraft:") != "flat" }
        "region-file-compression" -> "Tu mundo usa el formato de Soulshale: solo cuenta al exportarlo para Vanilla."
            .takeIf { cfg.worldFormat != WorldFormat.ANVIL }
        "prevent-proxy-connections" -> "Sin verificar las cuentas con Mojang no tiene efecto.".takeIf { !cfg.onlineMode }
        else -> null
    }

    fun number(n: Long): String = String.format(Locale.forLanguageTag("es-ES"), "%,d", n)

    /** Todas las palabras de [query], en cualquier orden y sin mirar tildes ni mayúsculas. */
    fun matches(p: VanillaProperty, query: String): Boolean {
        val text = fold("${p.name} ${p.key} ${p.help} ${p.group.title}")
        return fold(query).split(' ').all { it in text }
    }

    private fun fold(s: String) =
        Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").trim()

    // --- Fichero -------------------------------------------------------------------------------

    /** Valor en uso de cada opción. Un fichero que aún no existe tiene los oficiales. */
    fun read(file: File): Map<String, String> {
        val text = if (file.exists()) file.readText() else ""
        return ALL.associate { p -> p.key to effective(p, EngineConfigFiles.readProperty(text, p.key)?.let(::unescape)) }
    }

    /** `readProperty` devuelve el valor con los escapes de Java con que lo escribe el motor. */
    private fun unescape(raw: String): String = try {
        Properties().apply { load("v=$raw".reader()) }.getProperty("v") ?: raw
    } catch (_: IllegalArgumentException) {
        raw
    }

    /** Fichero con [changes] aplicados y todo lo demás como estaba, también las claves que la app no conoce. */
    fun withChanges(existing: String?, changes: Map<String, String>): String =
        EngineConfigFiles.mergeProperties(existing, changes.mapValues { (key, value) ->
            canonical(requireNotNull(byKey[key]) { "«$key» no se puede cambiar aquí" }, value)
        })

    /**
     * Se puede llamar con el servidor en marcha: el motor solo reescribe el fichero al arrancar y, después,
     * cambia una clave suelta releyéndolo entero (`whitelist on`, `setidletimeout`).
     */
    fun write(file: File, changes: Map<String, String>) {
        val existing = if (file.exists()) file.readText() else null
        SafeFiles.writeAtomically(file, withChanges(existing, changes))
    }

    /** Comando que aplica ya el cambio en un servidor en marcha, o `null` si hay que reiniciar. */
    fun liveCommand(key: String, value: String): String? = if (key == "player-idle-timeout") "setidletimeout $value" else null

    /** [active]: el motor está en marcha. [online]: además acepta comandos. */
    fun savedMessage(changed: Collection<String>, active: Boolean, online: Boolean): String {
        val scopes = changed.mapNotNull { byKey[it]?.scope }.toSet()
        return when {
            scopes == setOf(VanillaScope.NEW_WORLD) -> "Guardado · se usará al crear un mundo nuevo"
            active && (VanillaScope.RESTART in scopes || !online) -> "Guardado · reinicia el servidor para aplicarlo"
            else -> "Opciones guardadas"
        }
    }

    // --- Comprobaciones de texto ---------------------------------------------------------------

    /** Las mismas condiciones que pone el motor; si no se cumplen, no enseña el enlace. */
    private fun checkLink(v: String): String {
        val ok = Regex("^https?://[^/].*", RegexOption.IGNORE_CASE).matches(v) && v.none { it.isWhitespace() || it.isISOControl() }
        require(v.isEmpty() || ok) { "Tiene que empezar por http:// o https:// y no llevar espacios" }
        return v
    }

    /**
     * Con un JSON mal escrito el motor no arranca, y su lector es más estricto que el de Android: se guarda
     * reescrito, no como lo tecleó el usuario.
     */
    private fun checkGenerator(v: String): String {
        if (v.isEmpty()) return "{}"
        val json = try {
            val reader = JSONTokener(v)
            (reader.nextValue() as? JSONObject)?.takeIf { reader.nextClean() == '\u0000' }?.let { it to ServerRepository.mcJson(it) }
        } catch (_: Exception) {
            null
        }
        requireNotNull(json) { "No es un JSON válido: tiene que ser un objeto entre llaves { }" }
        require(json.first.length() == 0 || json.first.optJSONArray("layers") != null) { "Falta la lista de capas: \"layers\":[…]" }
        return json.second
    }

    private fun checkEnabledPacks(v: String): String {
        val packs = packList(v)
        require("vanilla" in packs) { "Tiene que incluir «vanilla»: sin él no hay recetas, botín ni biomas" }
        return packs.joinToString(",")
    }

    private fun checkDisabledPacks(v: String): String {
        val packs = packList(v)
        require("vanilla" !in packs) { "«vanilla» no se puede desactivar: sin él no hay recetas, botín ni biomas" }
        return packs.joinToString(",")
    }

    private fun packList(v: String): List<String> = v.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}
