package dev.jowy05.jscraft.core

import java.io.File
import java.util.UUID

/**
 * Las direcciones del túnel (`lobo-azul.tunnel.soulshale.org`), que solo tienen los servidores Vanilla. Quien tiene la clave (`tunnel.key`)
 * es el dueño de la dirección. La estrena el motor al encender el servidor; aquí se mira si está libre y se guardan las claves de las que se
 * dejan de usar: sin ellas, la de un servidor borrado no se podría volver a poner.
 */
class TunnelKeys internal constructor(private val filesDir: File, private val hasOwner: (name: String) -> Boolean?) {
    constructor(filesDir: File) : this(filesDir, TunnelDirectory()::hasOwner)

    enum class State {
        FREE,
        /** Es la que ya tiene el servidor que pregunta. */
        OWN,
        /** La tiene otro servidor. */
        TAKEN,
        /** Es de este móvil, de un servidor que ya no está. Si antes se pasó a otro móvil, usarla aquí lo dejaría sin ella. */
        KEPT,
        /** No se ha podido mirar. */
        UNKNOWN
    }

    private val keysDir: File get() = File(filesDir, "tunnel_keys")

    /** ¿Puede usar [name] el servidor de [serverDir]? Mirarlo no la pide: el servicio solo deja estrenar unas pocas al día desde cada red. */
    fun look(name: String, serverDir: File? = null): State = when {
        serverDir != null && nameOfKey(serverDir) == name -> State.OWN
        isKept(name) -> State.KEPT
        else -> when (hasOwner(name)) { true -> State.TAKEN; false -> State.FREE; null -> State.UNKNOWN }
    }

    fun isKept(name: String): Boolean = TunnelNames.isValid(name) && File(keysDir, "$name/$KEY_FILE").isFile

    /** Antes de encender un servidor: si su dirección es una de las guardadas, le pone su clave, y guarda la que tuviera. */
    @Synchronized
    fun equip(serverDir: File, name: String) {
        if (!isKept(name)) return
        if (File(serverDir, KEY_FILE).isFile && nameOfKey(serverDir) != name) keep(serverDir)
        val from = File(keysDir, name)
        moveKey(from, serverDir)
        noteName(serverDir, name)
        SafeFiles.deleteTree(from)
    }

    /** Guarda la clave que lleva un servidor, que se va a borrar o a cambiar de dirección. */
    @Synchronized
    fun keep(serverDir: File) {
        if (!File(serverDir, KEY_FILE).isFile) return
        // Sin saber de cuál es no se puede volver a ella, pero no se tira.
        moveKey(serverDir, File(keysDir, nameOfKey(serverDir) ?: "_${UUID.randomUUID().toString().take(8)}"))
    }

    private fun moveKey(from: File, to: File) {
        to.mkdirs()
        File(to, PASS_FILE).delete()
        for (file in listOf(PASS_FILE, KEY_FILE)) {
            val f = File(from, file)
            if (f.isFile) SafeFiles.moveReplacing(f, File(to, file))
        }
        File(from, NAME_FILE).delete()
    }

    companion object {
        const val KEY_FILE = "tunnel.key"
        const val PASS_FILE = "tunnel.pass"
        /** De qué dirección es la clave que hay al lado. */
        const val NAME_FILE = "tunnel.name"

        /** De qué dirección es la clave que lleva el servidor de [dir]. `null` si no tiene, o no se sabe. */
        fun nameOfKey(dir: File): String? =
            if (!File(dir, KEY_FILE).isFile) null else File(dir, NAME_FILE).takeIf { it.isFile }?.readText()?.takeIf(TunnelNames::isValid)

        /** Apunta con qué dirección ha salido a internet el servidor de [dir]. */
        fun noteName(dir: File, name: String) {
            val file = File(dir, NAME_FILE)
            if (!file.isFile || file.readText() != name) SafeFiles.writeAtomically(file, name)
        }
    }
}
