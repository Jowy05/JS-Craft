package dev.jowy05.jscraft.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Lo mismo que hace Minecraft al enseñar la lista de servidores: llama y pide el estado. */
object McPing {
    /** El JSON con el que contesta, o `null` si no contesta. */
    fun status(host: String, port: Int, timeoutMs: Int = 3000): String? = try {
        Socket().use { s ->
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress(host, port), timeoutMs)
            val name = host.toByteArray()
            val hello = varInt(0) + varInt(PROTOCOL) + varInt(name.size) + name + byteArrayOf((port shr 8).toByte(), port.toByte()) + varInt(1)
            s.getOutputStream().run {
                write(varInt(hello.size) + hello + varInt(1) + varInt(0))
                flush()
            }
            val input = DataInputStream(s.getInputStream())
            readVarInt(input)
            readVarInt(input)
            val length = readVarInt(input).takeIf { it in 1..MAX_ANSWER } ?: return null
            String(ByteArray(length).also { input.readFully(it) })
        }
    } catch (_: Exception) {
        null
    }

    private fun varInt(value: Int): ByteArray {
        val out = ByteArrayOutputStream(5)
        var n = value
        do {
            val low = n and 0x7f
            n = n ushr 7
            out.write(if (n != 0) low or 0x80 else low)
        } while (n != 0)
        return out.toByteArray()
    }

    private fun readVarInt(input: DataInputStream): Int {
        var result = 0
        for (i in 0 until 5) {
            val b = input.readUnsignedByte()
            result = result or ((b and 0x7f) shl (7 * i))
            if (b and 0x80 == 0) break
        }
        return result
    }

    private const val PROTOCOL = 779
    private const val MAX_ANSWER = 1 shl 20
}
