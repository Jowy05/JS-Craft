package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.ServerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
