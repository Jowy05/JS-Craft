package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.DiscordWebhook
import dev.jowy05.jscraft.core.EngineLog
import dev.jowy05.jscraft.core.PhoneAlertState
import dev.jowy05.jscraft.core.WebhookAlerts
import dev.jowy05.jscraft.core.WebhookEvent
import dev.jowy05.jscraft.core.WebhookQueue
import dev.jowy05.jscraft.core.WebhookResult
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Avisos a Discord contra un servidor HTTP local: aquí nunca se habla con Discord. */
class WebhookAlertsTest {
    private val token = "aB3_-".repeat(13)
    private val good = "https://discord.com/api/webhooks/123456789012345678/$token"

    private class Request(val head: String, val body: String)

    /** Contesta lo que toque de [replies] (código + cabeceras y cuerpo) y luego siempre 204. */
    private class FakeDiscord(vararg replies: String) {
        private val pending = LinkedBlockingQueue(replies.toList())
        val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}/hook"

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val s = try { server.accept() } catch (_: Exception) { break }
                    s.use(::answer)
                }
            }
        }

        private fun answer(s: Socket) {
            val input = s.getInputStream()
            val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) {
                val b = input.read()
                if (b < 0) return
                head.append(b.toChar())
            }
            val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            requests.add(Request(head.toString(), String(input.readNBytes(length), Charsets.UTF_8)))
            s.getOutputStream().write((pending.poll() ?: "204 No Content\r\n\r\n").let { "HTTP/1.1 $it".toByteArray() })
        }

        fun close() = server.close()
    }

    private var discord: FakeDiscord? = null
    private val slept: MutableList<Long> = Collections.synchronizedList(ArrayList())
    @Volatile private var clock = 0L

    private fun discord(vararg replies: String) = FakeDiscord(*replies).also { discord = it }

    /** Con reloj falso: esperar no cuesta tiempo de verdad. */
    private fun queue() = WebhookQueue(sleep = { slept.add(it); clock += it }, now = { clock })

    private fun WebhookQueue.send(text: String, target: () -> String?): WebhookResult {
        val done = LinkedBlockingQueue<WebhookResult>()
        offer(target, text) { done.add(it) }
        return done.poll(20, TimeUnit.SECONDS) ?: error("sin respuesta")
    }

    private fun reply(status: String, body: String = "", headers: String = "") =
        "$status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n$headers\r\n$body"

    @After
    fun close() {
        discord?.close()
    }

    @Test
    fun onlyRealDiscordWebhooksAreAccepted() {
        assertEquals(good, DiscordWebhook.parseUrl("  $good/ \n"))
        assertEquals(good.replace("discord.com", "discordapp.com"), DiscordWebhook.parseUrl(good.replace("discord.com", "discordapp.com")))
        val bad = listOf(
            null, "", "hola", "http" + good.removePrefix("https"),
            good.replace("discord.com", "evil.com"),
            good.replace("discord.com", "discord.com.evil.com"),
            good.replace("discord.com", "evildiscord.com"),
            good.replace("discord.com", "evil.com/discord.com"),
            good.replace("discord.com", "discord.com@evil.com"),
            good.replace("discord.com", "discord.com:8443"),
            good.replace("https://", "https://user:pass@"),
            good.replace("/webhooks/", "/users/"),
            "$good/../../users", "$good?wait=true", "$good#x", "$good\n$good",
            "https://discord.com/api/webhooks/123456789012345678"
        )
        for (url in bad) assertNull("$url", DiscordWebhook.parseUrl(url))
    }

    @Test
    fun theScreenNeverShowsTheToken() {
        val masked = DiscordWebhook.masked(good)
        assertTrue(masked, "5678" in masked)
        for (i in 0..token.length - 5) assertFalse(masked, token.substring(i, i + 5) in masked)
        assertFalse("123456789012345678" in masked)
    }

    @Test
    fun namesCannotMentionOrFormat() {
        val server = discord()
        val text = WebhookAlerts.closedText("@everyone **x** <@1>", planned = true, restarting = false, criticalBattery = false, reason = "")
        assertEquals("**\\@everyone \\*\\*x\\*\\* \\<\\@1\\>** se ha apagado.", text)
        assertEquals(WebhookResult.SENT, queue().send(text) { server.url })
        val request = server.requests.single()
        assertTrue(request.head.startsWith("POST /hook "))
        assertTrue("User-Agent: JS-Craft\r\n" in request.head)
        val json = JSONObject(request.body)
        assertEquals(text, json.getString("content"))
        assertEquals(0, json.getJSONObject("allowed_mentions").getJSONArray("parse").length())
        assertEquals(1, json.getJSONObject("allowed_mentions").length())
    }

    @Test
    fun longMessagesFitInDiscord() {
        assertTrue(JSONObject(DiscordWebhook.payload("ñ".repeat(9000))).getString("content").length <= 2000)
    }

    @Test
    fun rateLimitIsRespectedAndThenSent() {
        val server = discord(reply("429 Too Many Requests", """{"retry_after": 2.5, "global": false}"""))
        assertEquals(WebhookResult.SENT, queue().send("hola") { server.url })
        assertEquals(2, server.requests.size)
        assertEquals(listOf(2550L), slept)
    }

    @Test
    fun aLongRateLimitDropsMessagesWithoutTouchingDiscord() {
        val server = discord(reply("429 Too Many Requests", headers = "Retry-After: 3600\r\n"))
        val q = queue()
        assertEquals(WebhookResult.RATE_LIMITED, q.send("uno") { server.url })
        assertEquals(WebhookResult.RATE_LIMITED, q.send("dos") { server.url })
        assertEquals("Solo se llamó una vez", 1, server.requests.size)
        assertTrue(slept.isEmpty())
        clock += 3_600_100
        assertEquals(WebhookResult.SENT, q.send("tres") { server.url })
    }

    @Test
    fun lastAllowedMessageMakesTheNextOneWait() {
        val server = discord(reply("204 No Content", headers = "X-RateLimit-Remaining: 0\r\nX-RateLimit-Reset-After: 1.0\r\n"))
        val q = queue()
        assertEquals(WebhookResult.SENT, q.send("uno") { server.url })
        assertEquals(WebhookResult.SENT, q.send("dos") { server.url })
        assertEquals(listOf(1050L), slept)
    }

    @Test
    fun neverRetriesForever() {
        val limited = reply("429 Too Many Requests", headers = "Retry-After: 1\r\n")
        val server = discord(*Array(10) { limited })
        assertEquals(WebhookResult.RATE_LIMITED, queue().send("hola") { server.url })
        assertEquals(WebhookQueue.MAX_ATTEMPTS, server.requests.size)
    }

    @Test
    fun serverErrorsAreRetriedAndClientErrorsAreNot() {
        val broken = discord(reply("503 Service Unavailable"), reply("502 Bad Gateway"))
        assertEquals(WebhookResult.SENT, queue().send("hola") { broken.url })
        assertEquals(3, broken.requests.size)
        broken.close()
        for ((status, expected) in mapOf(
            "404 Not Found" to WebhookResult.REJECTED,
            "401 Unauthorized" to WebhookResult.REJECTED,
            "400 Bad Request" to WebhookResult.FAILED
        )) {
            val server = discord(reply(status))
            assertEquals(status, expected, queue().send("hola") { server.url })
            assertEquals(status, 1, server.requests.size)
            server.close()
        }
    }

    @Test
    fun redirectsAreNotFollowed() {
        val other = FakeDiscord()
        val server = discord(reply("302 Found", headers = "Location: ${other.url}\r\n"))
        assertEquals(WebhookResult.FAILED, queue().send("hola") { server.url })
        assertTrue(other.requests.isEmpty())
        other.close()
    }

    @Test
    fun withoutNetworkItGivesUpQuietly() {
        val dead = FakeDiscord().also { it.close() }
        assertEquals(WebhookResult.NO_NETWORK, queue().send("hola") { dead.url })
        assertEquals(WebhookQueue.MAX_ATTEMPTS - 1, slept.size)
    }

    @Test
    fun removingTheWebhookCancelsWhatWasWaiting() {
        val server = discord()
        assertEquals(WebhookResult.DROPPED, queue().send("hola") { null })
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun aStuckDiscordNeverBlocksNorPilesUp() {
        val release = CountDownLatch(1)
        val q = WebhookQueue()
        val dropped = Collections.synchronizedList(ArrayList<Int>())
        val started = System.nanoTime()
        for (i in 0 until 100) q.offer({ release.await(); null }, "m$i", minor = i < 50) { if (it == WebhookResult.DROPPED) dropped.add(i) }
        assertTrue("Apuntar no espera", System.nanoTime() - started < 2_000_000_000L)
        val before = dropped.toList()
        release.countDown()
        assertEquals("1 enviándose + cola llena", 100 - 1 - WebhookQueue.CAPACITY, before.size)
        assertTrue("Las entradas y salidas dejan sitio a lo importante", before.count { it >= 50 } < 50)
        assertTrue((50 until 60).none { it in before })
    }

    @Test
    fun batteryIsToldOncePerDischarge() {
        val s = PhoneAlertState()
        fun battery(pct: Int, powered: Boolean = false) = WebhookEvent.BATTERY in s.check(pct, powered, 30f, 0L)
        assertFalse(battery(10))
        assertTrue(battery(9))
        assertFalse(battery(8))
        assertFalse("Baila en el límite", battery(10))
        assertFalse(battery(9))
        assertFalse(battery(9, powered = true))
        assertTrue("Otra descarga", battery(9))
        assertFalse("0 % es una lectura fallida", PhoneAlertState().check(0, false, 30f, 0L).isNotEmpty())
    }

    @Test
    fun heatIsToldAtMostEveryTenMinutes() {
        val s = PhoneAlertState()
        val t0 = 1_766_400_000_000L
        assertTrue(s.check(80, true, 41.9f, t0).isEmpty())
        assertEquals(listOf(WebhookEvent.HEAT), s.check(80, true, 43f, t0))
        assertTrue(s.check(80, true, 44f, t0 + 60_000).isEmpty())
        assertEquals(listOf(WebhookEvent.HEAT), s.check(80, true, 44f, t0 + 600_000))
        assertTrue(s.check(80, true, Float.NaN, t0 + 6_000_000).isEmpty())
    }

    @Test
    fun closingMessagesSayWhatHappened() {
        fun text(planned: Boolean, restarting: Boolean, battery: Boolean = false) =
            WebhookAlerts.closedText("mc", planned, restarting, battery, "código 1")
        assertEquals("**mc** se ha apagado.", text(planned = true, restarting = false))
        assertEquals("**mc** se está reiniciando.", text(planned = true, restarting = true))
        assertTrue("código 1" in text(planned = false, restarting = true))
        assertTrue("no se va a reiniciar" in text(planned = false, restarting = false))
        assertTrue("batería" in text(planned = true, restarting = false, battery = true))
        assertFalse("Los jugadores, solo si se pide", WebhookEvent.PLAYERS.onByDefault)
    }

    @Test
    fun playersCannotFakeAFailedBackup() {
        assertEquals("No space left on device", EngineLog.backupFailure("Backup of level 'world' failed: No space left on device"))
        assertNull(EngineLog.backupFailure("<Pepe> Backup of level 'world' failed: x"))
        assertNull(EngineLog.backupFailure("* Pepe Backup of level 'world' failed: x"))
    }
}
