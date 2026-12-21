package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.AdminAlertNotifier
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.core.WorldStatsReader
import dev.jowy05.jscraft.model.TelemetrySample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Adversarial security, fuzzing, concurrency, overflow, and corruption regression suite.
 */
class StressAndSecurityTest {

    @Test
    fun serverIdValidationBlocksTraversalAndWeirdChars() {
        val badIds = listOf(
            "", ".", "..", "../etc", "../../shared_prefs", "a/b", "a\\b",
            "Ejemplo", "ejemplo ", " ejemplo", "-start", "_start",
            "ejemplo\u0000", "ejemplo\nstop", "a".repeat(50), "foo;bar", "foo%2fbar"
        )
        for (bad in badIds) {
            assertFalse("Expected invalid serverId: '$bad'", ServerRepository.isValidServerId(bad))
        }
        val goodIds = listOf("a", "ejemplo", "mc-26_4", "server-123", "a".repeat(41))
        for (good in goodIds) {
            assertTrue("Expected valid serverId: '$good'", ServerRepository.isValidServerId(good))
        }
    }

    @Test
    fun zipExtractionBlocksZipSlipVariants() {
        val maliciousNames = listOf(
            "../../evil.txt",
            "..\\..\\evil_win.txt",
            "/etc/passwd",
            "world/../../../escape.txt",
            ".."
        )
        for (entryName in maliciousNames) {
            val zipBytes = buildZipBytes(listOf(entryName to "PWNED".toByteArray()))
            val stage = createTempDir("jscraft_slip_")
            try {
                try {
                    ServerRepository.extractZipSafely(ByteArrayInputStream(zipBytes), stage)
                    fail("Zip-Slip should have been blocked for entry '$entryName'")
                } catch (_: SecurityException) {
                    // Expected
                }
                assertFalse(File(stage.parentFile, "evil.txt").exists())
                assertFalse(File(stage.parentFile, "evil_win.txt").exists())
                assertFalse(File(stage.parentFile, "escape.txt").exists())
            } finally {
                stage.deleteRecursively()
            }
        }
    }

    @Test
    fun zipExtractionBlocksZipBombAndExcessiveFileCount() {
        // 1. Decompression byte bomb: 2 MB of zeroes inside tiny ZIP vs 256 KB cap
        val bombPayload = ByteArray(2 * 1024 * 1024)
        val bombZip = buildZipBytes(listOf("world/bomb.bin" to bombPayload))
        assertTrue("ZIP bomb should compress small", bombZip.size < 20_000)
        val stage1 = createTempDir("jscraft_bomb_")
        try {
            try {
                ServerRepository.extractZipSafely(
                    ByteArrayInputStream(bombZip),
                    stage1,
                    maxBytes = 256L * 1024L,
                    maxFiles = 100
                )
                fail("ZIP bomb should have been rejected by maxBytes cap")
            } catch (e: SecurityException) {
                assertTrue(e.message.orEmpty().contains("límite seguro"))
            }
        } finally {
            stage1.deleteRecursively()
        }

        // 2. File-count / inode exhaustion: 120 tiny files vs 50 cap
        val manyEntries = (1..120).map { "f_$it.txt" to "x".toByteArray() }
        val manyZip = buildZipBytes(manyEntries)
        val stage2 = createTempDir("jscraft_inode_")
        try {
            try {
                ServerRepository.extractZipSafely(
                    ByteArrayInputStream(manyZip),
                    stage2,
                    maxBytes = 10L * 1024L * 1024L,
                    maxFiles = 50
                )
                fail("Excessive file count should have been rejected")
            } catch (e: SecurityException) {
                assertTrue(e.message.orEmpty().contains("demasiados archivos"))
            }
        } finally {
            stage2.deleteRecursively()
        }
    }

    @Test
    fun tomlAndPropertiesSanitizersDefeatCrlfAndBackslashInjection() {
        // Trailing backslash in bedrockPrefix or tunnelName must NEVER break TOML closing quote
        assertEquals("\\\\", ServerRepository.escapeTomlString("\\"))
        assertEquals("foo\\\\\\\"bar", ServerRepository.escapeTomlString("foo\\\"bar"))
        val crlf = ServerRepository.escapeTomlString("name\r\n[evil]\nkey = true")
        assertFalse(crlf.contains('\r'))
        assertFalse(crlf.contains('\n'))

        val propClean = ServerRepository.sanitizeSingleLine("Hola\r\nserver-port=1\u0000")
        assertFalse(propClean.contains('\r'))
        assertFalse(propClean.contains('\n'))
        assertFalse(propClean.contains('\u0000'))

        assertEquals(
            "\\ https\\://host\\:8080/p\\=1\\#2\\!3",
            ServerRepository.escapePropertiesValue(" https://host:8080/p=1#2!3")
        )
    }

    @Test
    fun commandTargetValidationBlocksInjectionAndAllowsValidTargets() {
        val evilTargets = listOf(
            "", "Steve\nstop", "Steve\rstop", "1.2.3.4 op Hacker",
            "Steve;stop", "@a", "$(id)", "a".repeat(60), "foo/bar", "bad\"quote"
        )
        for (bad in evilTargets) {
            assertFalse("Target should be rejected: '$bad'", ServerManager.isValidCommandTarget(bad))
        }
        val goodTargets = listOf("JugaDor05", "_User.1", "192.168.1.99", "2001:db8::1", "Bedrock-Player")
        for (good in goodTargets) {
            assertTrue("Target should be accepted: '$good'", ServerManager.isValidCommandTarget(good))
        }
    }

    @Test
    fun chatLinesCannotSpoofSystemEventsOrWhitelistAlerts() {
        assertTrue(ServerManager.isPlayerChatLogLine("<Troll> FakeGuy joined the game"))
        assertTrue(ServerManager.isPlayerChatLogLine("[VIP] <Troll> https://evil.com/captcha?x=1"))
        assertFalse(ServerManager.isPlayerChatLogLine("JugaDor05[/1.2.3.4:1234] logged in with entity id 1"))
        assertFalse(ServerManager.isPlayerChatLogLine("Done (1.25s)! For help, type \"help\""))

        // Chat spoof attempts MUST NOT trigger whitelist alerts
        assertNull(AdminAlertNotifier.extractWhitelistBlockedName("<Troll> Disconnecting Victim (/1.2.3.4:55123): You are not whitelisted on this server!"))
        assertNull(AdminAlertNotifier.extractWhitelistBlockedName("[Admin] <Troll> Victim: not whitelisted"))

        // Genuine Soulshale disconnect MUST still extract player name
        assertEquals(
            "RealIntruder",
            AdminAlertNotifier.extractWhitelistBlockedName("Disconnecting RealIntruder (/1.2.3.4:55123): You are not whitelisted on this server!")
        )
    }

    @Test
    fun nanAndInfinityNeverPoisonAlertsThermalOrPowerCost() {
        val now = 10_000_000L
        assertFalse(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, Double.NaN, 120_000L, now, 0L))
        assertFalse(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, Double.NEGATIVE_INFINITY, 120_000L, now, 0L))
        assertFalse(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, Double.POSITIVE_INFINITY, 120_000L, now, 0L))

        assertFalse(AdminAlertNotifier.shouldTriggerHighTempAlert(true, Float.NaN, now, 0L))
        assertFalse(AdminAlertNotifier.shouldTriggerHighTempAlert(true, Float.POSITIVE_INFINITY, now, 0L))
        assertFalse(AdminAlertNotifier.shouldTriggerHighTempAlert(true, Float.NEGATIVE_INFINITY, now, 0L))

        assertEquals("NONE", ServerManager.evaluateThermalAction(true, false, Float.NaN, 44f))
        assertEquals("NONE", ServerManager.evaluateThermalAction(true, true, Float.NaN, 44f))

        val nanPower = ServerManager.computePowerCost(400, Double.NaN, 24, true)
        assertTrue(nanPower.eurPerMonth.isFinite())
        assertEquals(0.0, nanPower.eurPerMonth, 0.0001)

        val infPower = ServerManager.computePowerCost(-9999, Double.POSITIVE_INFINITY, -10, false)
        assertTrue(infPower.eurPerMonth.isFinite())
        assertTrue(infPower.wallWatts.isFinite() && infPower.wallWatts > 0.0)
    }

    @Test
    fun telemetryHistoryRejectsPoisonRowsAndSurvivesConcurrentHammering() {
        assertNull(TelemetryHistoryStore.parseCsvLine("not,enough"))
        assertNull(TelemetryHistoryStore.parseCsvLine("1700000000000,srv,NaN,100,900,1,30.0,80,1,300,2.0"))
        assertNull(TelemetryHistoryStore.parseCsvLine("1700000000000,srv,20.0,100,900,1,Infinity,80,1,300,2.0"))
        assertNull(TelemetryHistoryStore.parseCsvLine("1700000000000,srv,20.0,100,900,1,30.0,80,1,300,-Infinity"))
        assertNull(TelemetryHistoryStore.parseCsvLine("-50,srv,20.0,100,900,1,30.0,80,1,300,2.0"))

        val dirtyLine = TelemetryHistoryStore.formatCsvLine(
            TelemetrySample(
                timestampMs = 1_700_000_000_000L,
                serverId = "bad,id\r\ninject",
                tps = Float.NaN,
                serverRamMb = -5,
                availRamMb = -10,
                players = -1,
                tempC = Float.POSITIVE_INFINITY,
                batteryPct = 250,
                batteryPlugged = true,
                drawMa = -50,
                wallWatts = Float.NaN
            )
        )
        assertFalse(dirtyLine.contains('\n'))
        assertFalse(dirtyLine.contains('\r'))
        val reparsed = TelemetryHistoryStore.parseCsvLine(dirtyLine)
        assertNotNull(reparsed)
        assertEquals(100, reparsed!!.batteryPct)
        assertEquals(0f, reparsed.tps, 0.01f)

        val summary = TelemetryHistoryStore.summarize(listOf(reparsed), Double.NaN)
        assertTrue(summary.estimatedEur.isFinite())
        assertTrue(summary.estimatedWh.isFinite())

        // 8-thread concurrent write/read hammer test
        val tmp = File.createTempFile("jscraft_hist_hammer_", ".csv")
        try {
            val store = TelemetryHistoryStore(tmp)
            val pool = Executors.newFixedThreadPool(8)
            val latch = CountDownLatch(8)
            val err = AtomicReference<Throwable?>(null)
            val baseTs = System.currentTimeMillis()
            for (tid in 0 until 8) {
                pool.execute {
                    try {
                        for (i in 0 until 80) {
                            store.recordNow(
                                TelemetrySample(
                                    timestampMs = baseTs - (80 - i) * 1000L + tid,
                                    serverId = "srv$tid",
                                    tps = 19.5f,
                                    serverRamMb = 200,
                                    availRamMb = 1400,
                                    players = 2,
                                    tempC = 34.0f,
                                    batteryPct = 80,
                                    batteryPlugged = true,
                                    drawMa = 320,
                                    wallWatts = 1.8f
                                )
                            )
                            if (i % 10 == 0) {
                                store.query(24, nowMs = baseTs + 1000L)
                            }
                        }
                    } catch (t: Throwable) {
                        err.compareAndSet(null, t)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
            pool.shutdownNow()
            assertNull("Concurrent history hammer failed: ${err.get()}", err.get())
            val all = store.query(24, nowMs = baseTs + 1000L)
            assertTrue("Expected hundreds of recorded samples, got ${all.size}", all.size >= 600)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun worldStatsReaderSurvivesOverflowsBracesAndCorruptJson() {
        assertNull(WorldStatsReader.parseStatsJson("u1", "P1", ""))
        assertNull(WorldStatsReader.parseStatsJson("u1", "P1", "{{{{broken"))

        // Overflow torture: Long.MAX_VALUE ticks and ores + braced key inside strings
        val hugeJson = """
            {
              "stats": {
                "minecraft:custom": {
                  "weird\":}key": 42,
                  "minecraft:play_time": 9223372036854775807,
                  "minecraft:walk_one_cm": 9223372036854775807,
                  "minecraft:sprint_one_cm": 500000
                },
                "minecraft:mined": {
                  "minecraft:diamond_ore": 9223372036854775807,
                  "minecraft:deepslate_diamond_ore": 999
                }
              }
            }
        """.trimIndent()
        val parsed = WorldStatsReader.parseStatsJson("u2", "RichPlayer", hugeJson)
        assertNotNull(parsed)
        assertEquals(Int.MAX_VALUE, parsed!!.playTimeMinutes)
        assertEquals(Long.MAX_VALUE, parsed.blocksMined)
        assertEquals(Long.MAX_VALUE, parsed.diamondsMined)
        assertTrue(parsed.distanceMeters > 0L)
    }

    @Test
    fun batteryMathFuzzingNeverCrashesOrProducesNegativeValues() {
        val rng = Random(42L)
        repeat(500) {
            val pct = rng.nextInt(201) - 50 // -50..150
            val rawCharge = rng.nextInt(120_000) - 5000
            val design = rng.nextInt(25_000)
            val fullMode = rng.nextBoolean()
            val (rem, full) = ServerManager.resolveBatteryCapacityMah(pct, rawCharge, design, fullMode)
            assertTrue("rem must be >= 0: $rem", rem >= 0)
            assertTrue("full must be >= 1500: $full", full >= 1500)

            val rawCurr = if (it % 10 == 0) Int.MIN_VALUE else rng.nextInt()
            val isUa = ServerManager.isMicroAmpReading(rawCurr)
            val ma = ServerManager.normalizeCurrentToMa(rawCurr, isUa)
            assertTrue("normalized mA must be >= 0: $ma", ma >= 0)
        }
    }

    private fun buildZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun createTempDir(prefix: String): File {
        val f = File.createTempFile(prefix, "")
        f.delete()
        f.mkdirs()
        return f
    }
}
