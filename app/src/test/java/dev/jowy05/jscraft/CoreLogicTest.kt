package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.AdminAlertNotifier
import dev.jowy05.jscraft.core.AppExitReason
import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.ModrinthCatalog
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.ServerRepository
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.core.WorldStatsReader
import dev.jowy05.jscraft.model.HealthStatus
import dev.jowy05.jscraft.model.ServerConfig
import dev.jowy05.jscraft.model.ServerStatus
import dev.jowy05.jscraft.model.TelemetrySample
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    @Test
    fun xiaomiStuckChargeCounterComputesRemainingByPercentage() {
        // Real Redmi Note 8T (willow) reports Charge counter = 3963 mAh at 90%, 95%, and 96%
        val (rem96, full96) = ServerManager.resolveBatteryCapacityMah(
            pct = 96,
            rawChargeMah = 3963,
            designCapacityMah = 4000,
            chargeCounterIsFullCapacity = false
        )
        assertEquals(3963, full96)
        assertEquals(3804, rem96)

        val (rem50, full50) = ServerManager.resolveBatteryCapacityMah(
            pct = 50,
            rawChargeMah = 3963,
            designCapacityMah = 4000,
            chargeCounterIsFullCapacity = true
        )
        assertEquals(3963, full50)
        assertEquals(1981, rem50)

        val (rem10, full10) = ServerManager.resolveBatteryCapacityMah(
            pct = 10,
            rawChargeMah = 3963,
            designCapacityMah = 4000,
            chargeCounterIsFullCapacity = true
        )
        assertEquals(3963, full10)
        assertEquals(396, rem10)
    }

    @Test
    fun compliantDeviceChargeCounterIsUsedDirectly() {
        val (rem50, full50) = ServerManager.resolveBatteryCapacityMah(
            pct = 50,
            rawChargeMah = 2000,
            designCapacityMah = 4000,
            chargeCounterIsFullCapacity = false
        )
        assertEquals(2000, rem50)
        assertEquals(4000, full50)
    }

    @Test
    fun microAmpDetectionPreventsTrickleMisread() {
        assertTrue(ServerManager.isMicroAmpReading(-380_000))
        assertTrue(ServerManager.isMicroAmpReading(1_250_000))
        assertFalse(ServerManager.isMicroAmpReading(450))

        // Once µA is detected, 5000 µA MUST become 5 mA, NOT 5000 mA
        assertEquals(380, ServerManager.normalizeCurrentToMa(-380_000, detectedMicroAmps = true))
        assertEquals(5, ServerManager.normalizeCurrentToMa(5_000, detectedMicroAmps = true))
        assertEquals(0, ServerManager.normalizeCurrentToMa(Int.MIN_VALUE, detectedMicroAmps = true))
    }

    @Test
    fun trimmedMeanRejectsBriefCurrentSpikes() {
        val samples = listOf(300, 310, 305, 320, 315, 290, 1400, 310, 305, 300)
        val mean = ServerManager.trimmedMeanMa(samples)
        assertTrue("Expected trimmed mean ~308 mA, got $mean", mean in 300..315)
    }

    @Test
    fun electricityCostCalculationMatches2026SpainAverage() {
        // 320 mA * 4.0 V = 1.28 W phone -> 1.28/0.80 + 0.20 = 1.80 W wall
        // 1.80 W * 24h * 30d / 1000 = 1.296 kWh/month * 0.204 EUR/kWh = 0.264384 EUR/month
        val dimmed = ServerManager.computePowerCost(320, 0.204, 24, isCalibrated = false)
        assertEquals(1.28, dimmed.phoneWatts, 0.001)
        assertEquals(1.80, dimmed.wallWatts, 0.001)
        assertEquals(1.296, dimmed.kwhPerMonth, 0.001)
        assertEquals(0.264, dimmed.eurPerMonth, 0.002)

        // Half hours = exact half cost
        val halfDay = ServerManager.computePowerCost(320, 0.204, 12, isCalibrated = false)
        assertEquals(dimmed.eurPerMonth / 2.0, halfDay.eurPerMonth, 0.001)
    }

    @Test
    fun lowBatteryGuardTriggersOnlyBelow10PctUnpluggedEvery10Min() {
        val t0 = 1_000_000L
        val fiveMin = 5 * 60 * 1000L
        val tenMin = 10 * 60 * 1000L

        assertFalse(ServerManager.shouldTriggerLowBatteryGuard(true, true, false, 10, t0, 0L))
        assertFalse(ServerManager.shouldTriggerLowBatteryGuard(true, true, true, 8, t0, 0L))
        assertFalse(ServerManager.shouldTriggerLowBatteryGuard(false, true, false, 8, t0, 0L))
        assertFalse(ServerManager.shouldTriggerLowBatteryGuard(true, false, false, 8, t0, 0L))
        assertFalse(ServerManager.shouldTriggerLowBatteryGuard(true, true, false, 0, t0, 0L))

        assertTrue(ServerManager.shouldTriggerLowBatteryGuard(true, true, false, 9, t0, 0L))
        assertFalse(ServerManager.shouldTriggerLowBatteryGuard(true, true, false, 9, t0 + fiveMin, t0))
        assertTrue(ServerManager.shouldTriggerLowBatteryGuard(true, true, false, 8, t0 + tenMin, t0))
    }

    @Test
    fun commandFeedbackTranslatesSoulshaleResponses() {
        val (ok1, msg1) = ServerManager.translateCommandFeedback(
            "op JugaDor05",
            listOf("Made JugaDor05 a server operator")
        )
        assertTrue(ok1)
        assertEquals("JugaDor05 ahora es operador (nivel 4)", msg1)

        val (ok2, msg2) = ServerManager.translateCommandFeedback(
            "op Ghost",
            listOf("That player does not exist")
        )
        assertFalse(ok2)
        assertTrue(msg2.contains("Jugador no encontrado"))

        val (ok3, msg3) = ServerManager.translateCommandFeedback(
            "op Test",
            listOf("Error: El servidor está detenido")
        )
        assertFalse(ok3)
        assertTrue(msg3.contains("detenido"))
    }

    @Test
    fun criticalBatteryShutdownRespectsThresholdAndPluggedState() {
        assertFalse(ServerManager.shouldTriggerCriticalShutdown(4, true, false, 5))
        assertFalse(ServerManager.shouldTriggerCriticalShutdown(4, true, true, 3))
        assertFalse(ServerManager.shouldTriggerCriticalShutdown(0, true, false, 2))
        assertFalse(ServerManager.shouldTriggerCriticalShutdown(4, false, false, 2))
        assertTrue(ServerManager.shouldTriggerCriticalShutdown(4, true, false, 4))
        assertTrue(ServerManager.shouldTriggerCriticalShutdown(4, true, false, 2))
    }

    @Test
    fun thermalProtectionAppliesHysteresisCorrectly() {
        assertEquals("NONE", ServerManager.evaluateThermalAction(true, false, 43.5f, 44.0f))
        assertEquals("THROTTLE", ServerManager.evaluateThermalAction(true, false, 44.2f, 44.0f))
        // Hysteresis: stay throttled at 41.5 C until it cools down to <= 40.0 C
        assertEquals("NONE", ServerManager.evaluateThermalAction(true, true, 41.5f, 44.0f))
        assertEquals("RESTORE", ServerManager.evaluateThermalAction(true, true, 39.8f, 44.0f))
        // If disabled while throttled, restore immediately
        assertEquals("RESTORE", ServerManager.evaluateThermalAction(false, true, 45.0f, 44.0f))
    }

    @Test
    fun watchdogHonorsManualStopEmergencyAndMaxRetries() {
        assertFalse(ServerManager.shouldWatchdogRestart(0, false, false, true, 1))
        assertFalse(ServerManager.shouldWatchdogRestart(137, true, false, true, 1))
        assertFalse(ServerManager.shouldWatchdogRestart(137, false, true, true, 1))
        assertFalse(ServerManager.shouldWatchdogRestart(137, false, false, false, 1))
        assertTrue(ServerManager.shouldWatchdogRestart(137, false, false, true, 1))
        assertTrue(ServerManager.shouldWatchdogRestart(137, false, false, true, 3))
        assertFalse(ServerManager.shouldWatchdogRestart(137, false, false, true, 4))
    }

    @Test
    fun parsesSoulshalePlayersPingVersionAndDimension() {
        val lines = listOf(
            "Players online: 2/8",
            "• JugaDor05 · 24 ms · 26.4.1 · overworld",
            "• Alex_01 · 58 ms · 1.21.4 · the_nether"
        )
        val parsed = ServerManager.parseSoulshalePlayersOutput(lines)
        assertEquals(2, parsed.size)
        val g = parsed["jugador05"]!!
        assertEquals(24, g.first)
        assertEquals("26.4.1", g.second)
        assertEquals("overworld", g.third)
        val a = parsed["alex_01"]!!
        assertEquals(58, a.first)
        assertEquals("the_nether", a.third)
    }

    @Test
    fun parsesVanillaEntityPosForLive2DRadar() {
        val pos = ServerManager.parseEntityPosOutput(
            listOf("JugaDor05 has the following entity data: [-142.5d, 71.0d, 388.25d]")
        )
        assertNotNull(pos)
        assertEquals(-142.5, pos!!.first, 0.001)
        assertEquals(71.0, pos.second, 0.001)
        assertEquals(388.25, pos.third, 0.001)

        val sci = ServerManager.parseEntityPosOutput(
            listOf("Alex has the following entity data: [1.5E-2d, 64.0d, -0.0d]")
        )
        assertNotNull(sci)
        assertEquals(0.015, sci!!.first, 0.0001)

        assertNull(ServerManager.parseEntityPosOutput(listOf("No entity was found")))
    }

    @Test
    fun tuningRaisesDistancesOnlyOnHighEndPhonesAndNeverThreads() {
        val s25 = DeviceTuning.recommend(cores = 8, maxFreqKhz = 4_473_600, totalRamMb = 11_113)
        assertEquals(DeviceTuning(12, 8, 3), s25)
        // Redmi Note 8T: 8 núcleos, pero lentos y con 4 GB
        assertEquals(DeviceTuning.DEFAULT, DeviceTuning.recommend(8, 2_016_000, 3_700))
        // Sin permiso para leer la frecuencia: lo prudente
        assertEquals(DeviceTuning.DEFAULT, DeviceTuning.recommend(8, 0, 11_113))
    }

    @Test
    fun chipThrottlingReducesDistancesBeforeTheBatteryGetsHot() {
        assertEquals("NONE", ServerManager.evaluateThermalAction(true, false, 37f, 44f, 2))
        assertEquals("THROTTLE", ServerManager.evaluateThermalAction(true, false, 37f, 44f, 3))
        assertEquals("NONE", ServerManager.evaluateThermalAction(true, true, 37f, 44f, 2))
        assertEquals("RESTORE", ServerManager.evaluateThermalAction(true, true, 37f, 44f, 1))
        assertEquals("NONE", ServerManager.evaluateThermalAction(false, false, 37f, 44f, 4))
    }

    @Test
    fun weakChargerCountsAsBatteryOnlyWhenPercentageReallyDrops() {
        assertFalse(ServerManager.isDrainingWhilePlugged(true, 5, 5))
        assertFalse(ServerManager.isDrainingWhilePlugged(true, 5, 4))
        assertTrue(ServerManager.isDrainingWhilePlugged(true, 6, 4))
        assertFalse(ServerManager.isDrainingWhilePlugged(false, 6, 4))
    }

    @Test
    fun resumeNeedsChargerOrEnoughBattery() {
        assertFalse(ServerManager.hasBatteryToResume(false, 4, 4))
        assertFalse(ServerManager.hasBatteryToResume(false, 14, 4))
        assertTrue(ServerManager.hasBatteryToResume(false, 15, 4))
        assertFalse(ServerManager.hasBatteryToResume(false, 20, 20))
        assertTrue(ServerManager.hasBatteryToResume(true, 3, 4))
    }

    @Test
    fun hungEngineIsKilledOnlyAfterLongSilenceOnceOnline() {
        val n = ServerManager.HUNG_ENGINE_POLLS
        assertFalse(ServerManager.shouldKillHungEngine(n - 1, true, false, true))
        assertTrue(ServerManager.shouldKillHungEngine(n, true, false, true))
        assertFalse(ServerManager.shouldKillHungEngine(n, false, false, true))
        assertFalse(ServerManager.shouldKillHungEngine(n, true, true, true))
        assertFalse(ServerManager.shouldKillHungEngine(n, true, false, false))
        assertTrue(ServerManager.exitReason(137, true).contains("dejó de responder"))
        assertTrue(ServerManager.exitReason(137, false).contains("Android"))
    }

    @Test
    fun autoResumeTriggersOnlyWhenServerWasAlreadyRunningBeforeOutage() {
        // Must NOT auto-resume if user stopped server manually (wasRunningServerId == null)
        assertFalse(ServerManager.shouldAutoResumeAfterOutage(true, null, false, true))
        assertFalse(ServerManager.shouldAutoResumeAfterOutage(true, "", false, true))
        // Must NOT auto-resume if feature is disabled or already running or server deleted
        assertFalse(ServerManager.shouldAutoResumeAfterOutage(false, "ejemplo", false, true))
        assertFalse(ServerManager.shouldAutoResumeAfterOutage(true, "ejemplo", true, true))
        assertFalse(ServerManager.shouldAutoResumeAfterOutage(true, "ejemplo", false, false))
        // Must auto-resume when enabled, previously running, currently stopped, and server exists
        assertTrue(ServerManager.shouldAutoResumeAfterOutage(true, "ejemplo", false, true))
    }

    @Test
    fun modrinthTop10CatalogAndCuratedSeedsAreValid() {
        val packs = ModrinthCatalog.TOP_10_PACKS
        assertEquals(10, packs.size)
        assertEquals(10, packs.map { it.slug }.distinct().size)
        assertEquals(10, packs.map { it.fileName }.distinct().size)
        for ((idx, p) in packs.withIndex()) {
            assertEquals(idx + 1, p.rank)
            assertTrue("Fallback URL must be Modrinth CDN HTTPS: ${p.slug}", p.fallbackUrl.startsWith("https://cdn.modrinth.com/"))
            assertTrue("File must end with .zip: ${p.fileName}", p.fileName.endsWith(".zip"))
        }
        assertTrue(ModrinthCatalog.CURATED_SEEDS.size >= 5)
        assertTrue(ModrinthCatalog.CURATED_SEEDS.all { it.seed.isNotBlank() && it.name.isNotBlank() })
    }

    @Test
    fun newServerConfigEnablesExternalNetworkByDefault() {
        val cfg = ServerConfig(id = "prueba", name = "Prueba")
        assertTrue("External tunnel should be enabled by default", cfg.tunnelEnabled)
    }

    @Test
    fun healthSeverityEvaluationMapsTrafficLightStates() {
        assertEquals(HealthStatus.OK, ServerManager.evaluateHealthSeverity(35.0, { it in 1.0..90.0 }, { it in 90.0..220.0 }))
        assertEquals(HealthStatus.WARN, ServerManager.evaluateHealthSeverity(140.0, { it in 1.0..90.0 }, { it in 90.0..220.0 }))
        assertEquals(HealthStatus.ERROR, ServerManager.evaluateHealthSeverity(-1.0, { it in 1.0..90.0 }, { it in 90.0..220.0 }))
    }

    @Test
    fun parsesVanillaAndSoulshalePlayerStatsJson() {
        val sampleJson = """
            {
              "stats": {
                "minecraft:custom": {
                  "minecraft:play_time": 180000,
                  "minecraft:mob_kills": 42,
                  "minecraft:deaths": 3,
                  "minecraft:walk_one_cm": 150000,
                  "minecraft:sprint_one_cm": 200000
                },
                "minecraft:mined": {
                  "minecraft:stone": 400,
                  "minecraft:diamond_ore": 6,
                  "minecraft:deepslate_diamond_ore": 11
                }
              }
            }
        """.trimIndent()
        val e = WorldStatsReader.parseStatsJson("abc-123", "JugaDor05", sampleJson)
        assertNotNull(e)
        assertEquals(150, e!!.playTimeMinutes) // 180000 / 1200 = 150 min (2h 30m)
        assertEquals("2h 30m", WorldStatsReader.formatPlayTime(e.playTimeMinutes))
        assertEquals(417L, e.blocksMined)
        assertEquals(17L, e.diamondsMined)
        assertEquals(42L, e.mobKills)
        assertEquals(3L, e.deaths)
        assertEquals(3500L, e.distanceMeters)
        assertEquals("3.5 km", WorldStatsReader.formatDistance(e.distanceMeters))
    }

    @Test
    fun nightModeEntersOnlyWhenEmptyAndImmediatelyExitsWhenPlayerJoins() {
        // Same-day window 02:00..10:00
        assertTrue(ServerManager.isHourInNightWindow(3, 2, 10))
        assertFalse(ServerManager.isHourInNightWindow(10, 2, 10))
        assertFalse(ServerManager.isHourInNightWindow(22, 2, 10))
        // Midnight wrap window 23:00..07:00
        assertTrue(ServerManager.isHourInNightWindow(23, 23, 7))
        assertTrue(ServerManager.isHourInNightWindow(4, 23, 7))
        assertFalse(ServerManager.isHourInNightWindow(12, 23, 7))

        // Behavior: enter only when enabled + in window + 0 players
        assertEquals("ENTER", ServerManager.evaluateNightModeAction(true, true, 0, false))
        assertEquals("NONE", ServerManager.evaluateNightModeAction(true, true, 1, false))
        // If active and a player joins -> IMMEDIATELY EXIT back to normal!
        assertEquals("EXIT", ServerManager.evaluateNightModeAction(true, true, 1, true))
        // If window ends -> EXIT
        assertEquals("EXIT", ServerManager.evaluateNightModeAction(true, false, 0, true))
        // If disabled while active -> EXIT
        assertEquals("EXIT", ServerManager.evaluateNightModeAction(false, true, 0, true))
    }

    @Test
    fun telemetryHistoryCsvRoundTripAndEnergyIntegrationWork() {
        val t0 = 1_700_000_000_000L
        val s1 = TelemetrySample(t0, "ejemplo", 20.0f, 180, 1400, 2, 34.5f, 85, true, 320, 1.80f)
        val s2 = TelemetrySample(t0 + 10 * 60_000L, "ejemplo", 19.6f, 210, 1350, 3, 36.5f, 80, false, 400, 2.20f)
        val line = TelemetryHistoryStore.formatCsvLine(s1)
        val parsed = TelemetryHistoryStore.parseCsvLine(line)
        assertNotNull(parsed)
        assertEquals(s1.timestampMs, parsed!!.timestampMs)
        assertEquals(s1.batteryPct, parsed.batteryPct)
        assertEquals(s1.drawMa, parsed.drawMa)
        assertEquals(s1.wallWatts, parsed.wallWatts, 0.01f)

        // 10 min at average 2.00 W = 2.00 * (10/60) = 0.3333 Wh
        val summary = TelemetryHistoryStore.summarize(listOf(s1, s2), 0.204)
        assertEquals(2, summary.sampleCount)
        assertEquals(19.8f, summary.avgTps, 0.05f)
        assertEquals(3, summary.maxPlayers)
        assertEquals(36.5f, summary.maxTempC, 0.05f)
        assertEquals(80, summary.minBatteryPct)
        assertEquals(360, summary.avgDrawMa)
        assertEquals(0.333, summary.estimatedWh, 0.01)
    }

    @Test
    fun defaultWelcomeGreetingAndInviteCardMatchExactSpec() {
        val cfg = ServerConfig(id = "ejemplo", name = "Ejemplo", bedrockEnabled = true, whitelist = true)
        assertEquals("Bienvenido al server gracias por confiar en JS-Servers", cfg.welcomeGreetingText)
        assertTrue(cfg.welcomeGreetingEnabled)

        val invite = ServerRepository.formatServerInvite(
            cfg = cfg,
            tunnelAddress = "ejemplo.tunnel.soulshale.org",
            localIp = "192.168.1.50",
            onlineCount = 3,
            isOnline = true,
            datapackNames = listOf("towns-and-towers", "nullscape")
        )
        assertTrue(invite.contains("ejemplo.tunnel.soulshale.org"))
        assertTrue(invite.contains("19132"))
        assertTrue(invite.contains("towns-and-towers"))
        assertTrue(invite.contains("3/8"))
    }

    @Test
    fun adminAlertNotifierRespectsThresholdsGracePeriodsAndCooldowns() {
        val t0 = 10_000_000L
        // Low TPS ignores startup warmup (< 30s) and healthy TPS (>= 15)
        assertFalse(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, 12.0, 10_000L, t0, 0L))
        assertFalse(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, 16.5, 60_000L, t0, 0L))
        assertTrue(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, 13.2, 60_000L, t0, 0L))
        // Cooldown of 5 min prevents spam
        assertFalse(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, 12.0, 90_000L, t0 + 60_000L, t0))
        assertTrue(AdminAlertNotifier.shouldTriggerLowTpsAlert(true, 12.0, 400_000L, t0 + 5 * 60_000L, t0))

        // High temp (>= 42 C) with 10 min cooldown
        assertFalse(AdminAlertNotifier.shouldTriggerHighTempAlert(true, 41.5f, t0, 0L))
        assertTrue(AdminAlertNotifier.shouldTriggerHighTempAlert(true, 42.3f, t0, 0L))
        assertFalse(AdminAlertNotifier.shouldTriggerHighTempAlert(true, 43.0f, t0 + 2 * 60_000L, t0))
        assertTrue(AdminAlertNotifier.shouldTriggerHighTempAlert(true, 43.0f, t0 + 10 * 60_000L, t0))
    }

    @Test
    fun resourcePackEscapingSha1AndBanIpFeedbackWork() {
        assertEquals("https\\://example.com/pack.zip", ServerRepository.escapePropertiesValue("https://example.com/pack.zip"))
        val tmp = File.createTempFile("jscraft_sha1_", ".tmp")
        try {
            tmp.writeText("abc")
            assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", ServerRepository.computeSha1Hex(tmp))
        } finally {
            tmp.delete()
        }
        val (okBan, msgBan) = ServerManager.translateCommandFeedback("ban-ip 1.2.3.4", listOf("Banned IP 1.2.3.4: grief"))
        assertTrue(okBan)
        assertTrue(msgBan.contains("baneada"))
        val (okPardon, msgPardon) = ServerManager.translateCommandFeedback("pardon-ip 1.2.3.4", listOf("Unbanned IP 1.2.3.4"))
        assertTrue(okPardon)
        assertTrue(msgPardon.contains("desbaneada"))
    }

    @Test
    fun sondeaDespacioSoloCuandoNadieMiraNiJuega() {
        fun d(st: ServerStatus, players: Int = 0, watched: Boolean = false, urgent: Boolean = false) =
            ServerManager.pollIntervalMs(st, players, watched, urgent)
        assertEquals(15_000L, d(ServerStatus.ONLINE))
        assertEquals(15_000L, d(ServerStatus.SLEEPING))
        assertEquals(5_000L, d(ServerStatus.ONLINE, players = 1))
        assertEquals(2_500L, d(ServerStatus.ONLINE, watched = true))
        // Un motor que no contesta se vigila deprisa: si no, tardaría minutos en darse por colgado.
        assertEquals(2_500L, d(ServerStatus.ONLINE, urgent = true))
        assertEquals(2_500L, d(ServerStatus.STARTING))
        assertEquals(2_500L, d(ServerStatus.STOPPING))
    }

    @Test
    fun pocaMemoriaFrenaConDosLecturasYVuelveConCalma() {
        assertEquals("NONE", ServerManager.evaluateMemoryAction(false, 1, 0))
        assertEquals("THROTTLE", ServerManager.evaluateMemoryAction(false, 2, 0))
        assertEquals("NONE", ServerManager.evaluateMemoryAction(true, 3, 0))
        assertEquals("NONE", ServerManager.evaluateMemoryAction(true, 0, 60_000))
        assertEquals("RESTORE", ServerManager.evaluateMemoryAction(true, 0, ServerManager.MEMORY_RECOVERY_MS))
        assertEquals("NONE", ServerManager.evaluateMemoryAction(false, 0, Long.MAX_VALUE))
    }

    @Test
    fun motivoDelCierreAnterior() {
        assertTrue(AppExitReason.describe(3)!!.contains("memoria"))
        assertTrue(AppExitReason.describe(2, 9)!!.contains("de golpe"))
        assertNull(AppExitReason.describe(1))
    }
}
