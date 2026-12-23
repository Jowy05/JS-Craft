package dev.jowy05.jscraft.core

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.system.Os
import android.system.OsConstants
import android.system.StructTimeval
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ControlSocketClient(
    private val socketSpec: String,
    private val onEvent: (JSONObject) -> Unit,
    private val onDisconnect: () -> Unit,
    /** Vuelve a contestar después de haber dejado algo sin respuesta: el tiempo es lo que ha durado el parón. */
    private val onLateAnswer: ((waitedMs: Long) -> Unit)? = null
) {
    private var socket: LocalSocket? = null
    private var out: OutputStream? = null
    private var readerThread: Thread? = null
    private val connected = AtomicBoolean(false)
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Waiting>()
    /** Cuándo se envió la petición más antigua que se quedó sin respuesta (0 = no hay ninguna). */
    private val silentSince = AtomicLong(0L)
    private val writeLock = Any()

    /** Una petición enviada. Si se cansa de esperar, [late]: su respuesta ya solo sirve para medir el parón. */
    private class Waiting(val sentAt: Long) {
        val latch = CountDownLatch(1)
        var reply: JSONObject? = null
        var late = false
    }

    fun isConnected(): Boolean = connected.get()

    @Synchronized
    fun connect(): Boolean {
        if (connected.get()) return true
        val isAbstract = socketSpec.startsWith("@")
        if (!isAbstract && !File(socketSpec).exists()) return false
        return try {
            val s = LocalSocket()
            val addr = if (isAbstract) {
                LocalSocketAddress(socketSpec.substring(1), LocalSocketAddress.Namespace.ABSTRACT)
            } else {
                LocalSocketAddress(socketSpec, LocalSocketAddress.Namespace.FILESYSTEM)
            }
            s.connect(addr)
            s.soTimeout = 0
            // Solo para escribir: si el motor se congela, el búfer acaba llenándose y write() no volvería nunca.
            Os.setsockoptTimeval(
                s.fileDescriptor, OsConstants.SOL_SOCKET, OsConstants.SO_SNDTIMEO, StructTimeval.fromMillis(WRITE_TIMEOUT_MS)
            )
            socket = s
            out = s.outputStream
            connected.set(true)
            readerThread = Thread({
                readLoop(s)
            }, "jscraft-sock-reader").apply {
                isDaemon = true
                start()
            }
            true
        } catch (_: Exception) {
            close()
            false
        }
    }

    private fun readLoop(s: LocalSocket) {
        try {
            val reader = BufferedReader(InputStreamReader(s.inputStream, Charsets.UTF_8))
            while (connected.get()) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val obj = try {
                    JSONObject(line)
                } catch (_: Exception) {
                    continue
                }
                if (obj.has("id") && !obj.isNull("id")) {
                    val waiting = pending.remove(obj.optInt("id", -1))
                    if (waiting != null) {
                        synchronized(waiting) {
                            if (!waiting.late) waiting.reply = obj
                        }
                        waiting.latch.countDown()
                        // A los 30 s el motor contesta «no answer in time» sin haber salido del parón.
                        if (obj.optBoolean("ok", false)) endSilence()
                        continue
                    }
                }
                if (obj.has("event")) {
                    onEvent(obj)
                }
            }
        } catch (_: Exception) {
        } finally {
            close()
            onDisconnect()
        }
    }

    /** Resultado de una petición. [TimedOut] significa que el motor la tiene y la ejecutará. */
    sealed class Reply {
        class Answer(val json: JSONObject) : Reply()
        object TimedOut : Reply()
        object NotSent : Reply()
    }

    fun request(op: String, extras: Map<String, Any?> = emptyMap(), timeoutMs: Long = 4000): JSONObject? =
        (send(op, extras, timeoutMs) as? Reply.Answer)?.json

    fun send(op: String, extras: Map<String, Any?> = emptyMap(), timeoutMs: Long = 4000): Reply {
        if (!connected.get() && !connect()) return Reply.NotSent
        val id = nextId.getAndIncrement()
        val payload = JSONObject().apply {
            put("id", id)
            put("op", op)
            for ((k, v) in extras) {
                if (v != null) put(k, v)
            }
        }
        val waiting = Waiting(System.nanoTime())
        pending[id] = waiting
        try {
            try {
                synchronized(writeLock) {
                    val o = out ?: return Reply.NotSent
                    // Sin flush(): en Android 10 el de LocalSocket espera a que el motor lea lo enviado. Con el motor
                    // congelado se quedaba ahí para siempre, y con él el sondeo, las protecciones y «Detener».
                    o.write((payload.toString() + "\n").toByteArray(Charsets.UTF_8))
                }
            } catch (_: Exception) {
                // Pudo quedar media línea escrita: esa conexión ya no sirve. El siguiente envío abre otra.
                close()
                return Reply.NotSent
            }
            waiting.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            synchronized(waiting) {
                waiting.reply?.let { return Reply.Answer(it) }
                waiting.late = true
                if (onLateAnswer != null && connected.get()) silentSince.compareAndSet(0L, waiting.sentAt)
            }
            return Reply.TimedOut
        } catch (_: InterruptedException) {
            return Reply.TimedOut
        } finally {
            // Las que miden parones se quedan apuntadas hasta que llegue su respuesta.
            if (onLateAnswer == null || !waiting.late) pending.remove(id)
        }
    }

    private fun endSilence() {
        val since = silentSince.getAndSet(0L)
        if (since != 0L) onLateAnswer?.invoke((System.nanoTime() - since) / 1_000_000)
    }

    fun close() {
        connected.set(false)
        for (waiting in pending.values) waiting.latch.countDown()
        pending.clear()
        silentSince.set(0L)
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        out = null
        socket = null
    }

    private companion object {
        const val WRITE_TIMEOUT_MS = 2000L
    }
}
