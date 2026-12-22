package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.AutoBackupPeriod
import dev.jowy05.jscraft.core.AutoBackupPeriod.DAILY
import dev.jowy05.jscraft.core.AutoBackupPeriod.OFF
import dev.jowy05.jscraft.core.AutoBackupPeriod.WEEKLY
import dev.jowy05.jscraft.core.AutoBackupPlan
import dev.jowy05.jscraft.core.AutoBackupStep
import dev.jowy05.jscraft.model.ServerRuntimeState
import dev.jowy05.jscraft.model.ServerStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copia automática fuera de la app: cuándo toca y cuándo se puede tocar el servidor. */
class AutoBackupTest {
    private val t0 = 1_766_400_000_000L
    private val hour = 3_600_000L
    private val day = 24 * hour

    private fun due(period: AutoBackupPeriod, okAgo: Long? = null, failAgo: Long? = null) =
        AutoBackupPlan.isDue(period, okAgo?.let { t0 - it } ?: 0L, failAgo?.let { t0 - it } ?: 0L, t0)

    private fun step(
        status: ServerStatus = ServerStatus.ONLINE,
        active: Boolean = true,
        busy: Boolean = false,
        change: (ServerRuntimeState) -> ServerRuntimeState = { it }
    ) = AutoBackupPlan.step(active, busy, change(ServerRuntimeState(serverId = "mc", status = status)))

    @Test
    fun offNeverCopies() {
        assertFalse(due(OFF))
        assertFalse(due(OFF, okAgo = 400 * day))
    }

    @Test
    fun dueWhenThePeriodHasPassed() {
        assertTrue("La primera, cuanto antes", due(DAILY))
        assertFalse(due(DAILY, okAgo = day - 1))
        assertTrue(due(DAILY, okAgo = day))
        assertFalse(due(WEEKLY, okAgo = 6 * day))
        assertTrue(due(WEEKLY, okAgo = 7 * day))
        assertTrue("El móvil estuvo apagado", due(WEEKLY, okAgo = 90 * day))
    }

    @Test
    fun afterAFailureItWaitsBeforeTryingAgain() {
        assertFalse(due(DAILY, okAgo = 2 * day, failAgo = hour))
        assertFalse(due(DAILY, failAgo = AutoBackupPlan.RETRY_MS - 1))
        assertTrue(due(DAILY, okAgo = 2 * day, failAgo = AutoBackupPlan.RETRY_MS))
        assertFalse("Un fallo viejo no adelanta la siguiente", due(DAILY, okAgo = hour, failAgo = day))
    }

    @Test
    fun aClockSetBackDoesNotStopTheCopies() {
        assertTrue(due(DAILY, okAgo = -400 * day))
        assertTrue(due(DAILY, okAgo = 2 * day, failAgo = -400 * day))
        assertTrue(AutoBackupPlan.shouldTell(t0 + 400 * day, t0))
    }

    @Test
    fun failuresAreToldOnceADay() {
        assertTrue(AutoBackupPlan.shouldTell(0L, t0))
        assertFalse(AutoBackupPlan.shouldTell(t0 - AutoBackupPlan.RETRY_MS, t0))
        assertTrue(AutoBackupPlan.shouldTell(t0 - day, t0))
    }

    @Test
    fun aStoppedServerIsCopiedAsIs() {
        assertEquals(AutoBackupStep.COPY, step(ServerStatus.STOPPED, active = false))
        assertEquals(AutoBackupStep.COPY, step(ServerStatus.ERROR, active = false))
    }

    @Test
    fun anEmptyServerIsPausedAndAnOccupiedOneIsNot() {
        assertEquals(AutoBackupStep.PAUSE_AND_COPY, step())
        assertEquals(AutoBackupStep.PAUSE_AND_COPY, step(ServerStatus.SLEEPING))
        assertEquals(AutoBackupStep.WAIT, step { it.copy(onlineCount = 1) })
        // El recuento y la lista llegan por caminos distintos: basta con que uno vea a alguien.
        assertEquals(AutoBackupStep.WAIT, step { it.copy(onlinePlayers = listOf("Pepe")) })
    }

    @Test
    fun neverTouchesAServerInTransitionOrInUse() {
        for (status in listOf(ServerStatus.STARTING, ServerStatus.STOPPING, ServerStatus.STOPPED, ServerStatus.ERROR)) {
            assertEquals("$status", AutoBackupStep.WAIT, step(status))
        }
        assertEquals(AutoBackupStep.WAIT, step(busy = true))
        assertEquals(AutoBackupStep.WAIT, step(ServerStatus.STOPPED, active = false, busy = true))
    }

    @Test
    fun aShutdownTimerIsNotLost() {
        assertEquals(AutoBackupStep.WAIT, step { it.copy(shutdownAtMs = t0) })
        assertEquals(AutoBackupStep.WAIT, step { it.copy(idleShutdownMinutes = 15) })
    }
}
