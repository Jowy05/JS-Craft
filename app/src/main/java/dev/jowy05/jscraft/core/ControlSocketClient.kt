package dev.jowy05.jscraft.core

import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ControlSocketClient(
    private val socketSpec: String,
    private val onEvent: (JSONObject) -> Unit,
    private val onDisconnect: () -> Unit
) {
    private var socket: LocalSocket? = null
    private var writer: BufferedWriter? = null
    private var readerThread: Thread? = null
    private val connected = AtomicBoolean(false)
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Pair<CountDownLatch, Array<JSONObject?>>>()
    private val writeLock = Any()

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
            socket = s
            writer = BufferedWriter(OutputStreamWriter(s.outputStream, Charsets.UTF_8))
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
                    val id = obj.optInt("id", -1)
                    val entry = pending.remove(id)
                    if (entry != null) {
                        entry.second[0] = obj
                        entry.first.countDown()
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
        val latch = CountDownLatch(1)
        val box = arrayOfNulls<JSONObject>(1)
        pending[id] = latch to box
        try {
            try {
                synchronized(writeLock) {
                    val w = writer ?: return Reply.NotSent
                    w.write(payload.toString())
                    w.newLine()
                    w.flush()
                }
            } catch (_: Exception) {
                return Reply.NotSent
            }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            return box[0]?.let { Reply.Answer(it) } ?: Reply.TimedOut
        } catch (_: InterruptedException) {
            return Reply.TimedOut
        } finally {
            pending.remove(id)
        }
    }

    fun close() {
        connected.set(false)
        for ((_, pair) in pending) {
            pair.first.countDown()
        }
        pending.clear()
        try {
            writer?.close()
        } catch (_: Exception) {
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        writer = null
        socket = null
    }
}
