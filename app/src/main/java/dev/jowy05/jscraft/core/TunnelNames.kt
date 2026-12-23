package dev.jowy05.jscraft.core

import java.text.Normalizer
import java.util.Locale
import kotlin.random.Random

/** El nombre que se elige para la dirección pública de un servidor: `lobo-azul.tunnel.soulshale.org`. */
object TunnelNames {
    /** Lo pone el servicio del túnel y no se puede cambiar: es lo que lleva a los jugadores hasta el móvil. */
    const val SUFFIX = ".tunnel.soulshale.org"
    const val MIN = 3
    const val MAX = 32

    private val validRegex = Regex("^[a-z0-9](?:[a-z0-9-]{1,30}[a-z0-9])$")
    private val marks = Regex("\\p{M}+")
    private val others = Regex("[^a-z0-9]+")
    private val ipInside = Regex("""(?:^|-)\d{1,3}(?:-\d{1,3}){3}(?:-|$)""")
    private val directSuffix = Regex("""\.\d{1,3}(?:-\d{1,3}){3}\.sslip\.io(?::\d+)?$""")

    fun isValid(name: String): Boolean = validRegex.matches(name)

    /** sslip.io se queda con la primera IP que encuentra: con una dentro del nombre, los amigos irían a parar a otra casa. */
    fun hidesAnIp(name: String): Boolean = ipInside.containsMatchIn(name)

    /** El nombre como se le pide al motor. Vacío si no vale: entonces lo inventa el servicio. */
    fun forEngine(name: String): String = name.trim().lowercase(Locale.ROOT).takeIf(::isValid).orEmpty()

    fun address(name: String): String = name + SUFFIX

    /** Lo contrario de [address]. `null` si no es una dirección de este servicio. */
    fun ofAddress(address: String): String? = address.removeSuffix(SUFFIX).takeIf { it != address && isValid(it) }

    /**
     * Lo que se escribe, convertido en algo que valga: «El Mundo de Íñigo» → «el-mundo-de-inigo». También sirve si se
     * pega la dirección entera. Con [typing] deja el guion del final, porque puede venir otra palabra detrás.
     */
    fun clean(raw: String, typing: Boolean = false): String {
        val plain = Normalizer.normalize(raw.trimStart().lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")
        val name = plain.substringAfter("://").trimEnd().removeSuffix(SUFFIX).replace(directSuffix, "")
            .let { if (typing && plain.endsWith(" ")) "$it " else it }
            .replace(others, "-").trimStart('-').take(MAX)
        return if (typing) name else name.trimEnd('-')
    }

    /** Dos palabras fáciles de decir y de escribir. Al tercer intento lleva también un número: alguna tiene que estar libre. */
    fun random(attempt: Int = 0, rnd: Random = Random.Default): String {
        val masculine = rnd.nextInt(MASCULINE.size + FEMININE.size) < MASCULINE.size
        val noun = if (masculine) MASCULINE.random(rnd) else FEMININE.random(rnd)
        val (m, f) = ADJECTIVES.random(rnd)
        val name = "$noun-${if (masculine) m else f}"
        return if (attempt < 3) name else "$name-${rnd.nextInt(2, 100)}"
    }

    private val MASCULINE = listOf(
        "lobo", "bosque", "castillo", "faro", "dragon", "cuervo", "volcan", "zorro", "reino", "rio", "valle", "puerto", "molino",
        "ciervo", "trueno", "cometa", "glaciar", "desierto", "roble", "tesoro", "buho", "lince", "portal", "pantano", "barco"
    )
    private val FEMININE = listOf(
        "cueva", "torre", "aldea", "isla", "mina", "selva", "luna", "estrella", "fogata", "laguna", "abeja", "muralla", "antorcha",
        "cascada", "forja", "llanura", "tormenta", "aurora", "brujula", "corona", "nube", "colina", "ballena", "tortuga"
    )
    private val ADJECTIVES = listOf(
        "azul" to "azul", "dorado" to "dorada", "perdido" to "perdida", "secreto" to "secreta", "helado" to "helada", "salvaje" to "salvaje",
        "antiguo" to "antigua", "oscuro" to "oscura", "rojo" to "roja", "valiente" to "valiente", "eterno" to "eterna", "lejano" to "lejana",
        "violeta" to "violeta", "veloz" to "veloz", "gigante" to "gigante", "escondido" to "escondida", "brillante" to "brillante",
        "tranquilo" to "tranquila", "rebelde" to "rebelde", "magico" to "magica", "nevado" to "nevada", "esmeralda" to "esmeralda"
    )
}
