package dev.jowy05.jscraft.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import kotlin.random.Random

/**
 * Dice si una dirección del túnel ya tiene dueño sin pedirla: están todas en el servidor de nombres del servicio, también las de los
 * servidores apagados. Se le pregunta a él y no al router, que se quedaría un rato con el «no existe» guardado y luego los amigos no entrarían.
 */
internal class TunnelDirectory(private val servers: List<InetSocketAddress>? = null) {
    /** `null` si no se ha podido mirar. */
    fun hasOwner(name: String): Boolean? {
        for (server in servers ?: SERVERS.map { InetSocketAddress(it, 53) }) if (!server.isUnresolved) ask(server, name)?.let { return it }
        if (servers != null) return null
        // Hay redes que no dejan preguntar fuera.
        if (resolves(TunnelNames.address(name))) return true
        return if (resolves("tunnel.soulshale.org")) false else null
    }

    private fun resolves(host: String): Boolean = try {
        InetAddress.getByName(host)
        true
    } catch (_: UnknownHostException) {
        false
    }

    private fun ask(server: InetSocketAddress, name: String): Boolean? = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = TIMEOUT_MS
            socket.connect(server)
            val id = Random.nextInt(0x10000)
            val question = question(id, TunnelNames.address(name))
            socket.send(DatagramPacket(question, question.size))
            val answer = DatagramPacket(ByteArray(1500), 1500)
            socket.receive(answer)
            understand(answer.data.copyOf(answer.length), id)
        }
    } catch (_: IOException) {
        null
    }

    private fun question(id: Int, host: String): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf((id shr 8).toByte(), id.toByte(), 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (part in host.split('.')) {
            write(part.length)
            write(part.toByteArray(Charsets.US_ASCII))
        }
        write(byteArrayOf(0, 0, 1, 0, 1)) // fin del nombre, tipo A, clase IN
    }.toByteArray()

    /** Solo hacen falta el código y cuántas respuestas trae. */
    private fun understand(answer: ByteArray, id: Int): Boolean? {
        fun short(at: Int) = (answer[at].toInt() and 0xFF shl 8) or (answer[at + 1].toInt() and 0xFF)
        if (answer.size < 12 || short(0) != id || answer[2].toInt() and 0x80 == 0) return null
        return when (answer[3].toInt() and 0x0F) {
            0 -> if (short(6) > 0) true else null
            NOT_FOUND -> false
            else -> null
        }
    }

    private companion object {
        val SERVERS = listOf("ns-eu1.soulshale.org", "ns-eu2.soulshale.org", "ns-eu3.soulshale.org")
        const val TIMEOUT_MS = 2000
        const val NOT_FOUND = 3
    }
}
