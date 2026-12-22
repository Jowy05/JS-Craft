package dev.jowy05.jscraft

import dev.jowy05.jscraft.core.DeviceTuning
import dev.jowy05.jscraft.core.EngineConfigFiles
import dev.jowy05.jscraft.core.EngineLog
import dev.jowy05.jscraft.core.LagTracker
import dev.jowy05.jscraft.core.PregenPlan
import dev.jowy05.jscraft.core.ServerManager
import dev.jowy05.jscraft.core.TelemetryHistoryStore
import dev.jowy05.jscraft.model.TelemetrySample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parones que los TPS no enseñan, memoria según el móvil y pregeneración. */
class LagAndMemoryTest {
    private val behind = "Can't keep up! Is the server overloaded? Running 8600ms or 172 ticks behind"
    private val waited = "minecraft:overworld: 7 synchronous chunk loads blocked the tick for 22013 ms in the last minute"

    @Test
    fun leeLosRetrasosDelMotor() {
        assertEquals(8600L, EngineLog.behindMs(behind))
        assertEquals(22_013L, EngineLog.terrainWaitMs(waited))
        assertEquals(40L, EngineLog.terrainWaitMs("mi_mod:otra/dimension: 1 synchronous chunk loads blocked the tick for 40 ms in the last minute"))
        assertNull(EngineLog.behindMs(waited))
        assertNull(EngineLog.terrainWaitMs(behind))
    }

    @Test
    fun unJugadorNoPuedeInventarseUnRetraso() {
        for (fake in listOf(
            "<Luna> $behind", "* Luna $behind", "[Luna] $behind", "[Not Secure] <Luna> $behind", "Luna whispers to you: $behind",
            "$behind.", "Can't keep up! Is the server overloaded? Running 99999999999999ms or 1 ticks behind"
        )) assertNull(fake, EngineLog.behindMs(fake))
        for (fake in listOf("<Luna> $waited", "Luna: $waited", "[Luna: $waited]", "* Luna $waited")) assertNull(fake, EngineLog.terrainWaitMs(fake))
        assertNull(EngineLog.pregenEnded("<Luna> Pregeneration of minecraft:overworld finished: 5 chunks, 5.0 KiB on disk"))
    }

    @Test
    fun loQueSigueAUnSaltoDeLineaNoEsDelMotor() {
        assertTrue(EngineLog.isOwn("[19:05:52] [Server thread/WARN]: $behind"))
        assertTrue(EngineLog.isOwn("[19:13:01] [World minecraft:overworld/INFO]: Luna[127.0.0.1:45129] logged in with entity id 62 at (6.5, 71, 4.5)"))
        assertTrue(EngineLog.isOwn("[19:09:44] [soulshale-net/INFO]: Tunnel online via eu3, 77 ms: players join a.tunnel.soulshale.org (up to 20 at once)"))
        for (fake in listOf("  $behind", behind, "\t$waited", "    [19:05:52] [Server thread/WARN]: $behind", "")) assertFalse(fake, EngineLog.isOwn(fake))
    }

    @Test
    fun leeElAvanceDeLaPregeneracion() {
        val p = EngineLog.pregenProgress("Pregenerating minecraft:overworld: 12.5% (1234/9801 chunks, 120.0 chunks/s, about 1m 11s left, 12.0 MiB on disk)")!!
        assertEquals("minecraft:overworld", p.dimension)
        assertEquals(12.5, p.percent, 0.001)
        assertEquals(71L, p.secondsLeft)
        assertEquals("12.0 MB", p.disk)
        assertEquals(3723L, EngineLog.pregenProgress("Pregenerating minecraft:the_end: 0.1% (1/9801 chunks, 2 not loadable, 3.0 chunks/s, about 1h 2m 3s left, 512 B on disk)")!!.secondsLeft)
        assertNull(EngineLog.pregenProgress("Pregenerating minecraft:the_nether: 0.0% (0/9801 chunks, 0.0 chunks/s, 0 B on disk)")!!.secondsLeft)
        assertEquals("61.0 MB", EngineLog.pregenEnded("Pregeneration of minecraft:overworld finished: 12453 chunks, 61.0 MiB on disk"))
        assertEquals("", EngineLog.pregenEnded("Pregeneration of minecraft:overworld cancelled after 12 of 12453 chunks"))
        assertNull(EngineLog.pregenEnded("Pregeneration of minecraft:overworld: 3 chunks were skipped, they or a chunk they need could not be loaded"))
    }

    @Test
    fun losParonesSeguidosSonUnaRacha() {
        val t = LagTracker()
        var now = 1_000_000L
        assertEquals("El servidor se retrasó 2.2 s", LagTracker.title(t.add(2200, 0, now, "19:41")))
        now += 20_000
        t.add(8600, 0, now, "19:42")
        now += 20_000
        val three = t.add(3000, 0, now, "19:42")
        assertEquals("El servidor se retrasó 3 veces", LagTracker.title(three))
        assertEquals("El peor, 8.6 s", LagTracker.detail(three))
        now += 10_000
        val withTerrain = t.add(0, 22_013, now, "19:43")
        assertEquals("El peor, 8.6 s · 22.0 s esperando terreno nuevo", LagTracker.detail(withTerrain))
        assertEquals("19:42", withTerrain.lastTime)
        assertEquals(1_000_000L, withTerrain.sinceMs)
        now += LagTracker.BURST_GAP_MS
        val later = t.add(2500, 0, now, "19:50")
        assertEquals(1, later.count)
        assertEquals("Los jugadores lo notan como un tirón", LagTracker.detail(later))
        assertEquals(4, t.total.count)
        assertEquals(8600L, t.total.worstMs)
        assertEquals(22_013L, t.total.terrainMs)
    }

    @Test
    fun lasEsperasCortasDeTerrenoNoSonUnParon() {
        val t = LagTracker()
        assertEquals(0L, t.add(0, 4_999, 5_000, "10:00").lastAtMs)
        assertEquals("El servidor se paró a esperar terreno", LagTracker.title(t.add(0, 5_500, 6_000, "10:01")))
        assertFalse("esperar terreno no avisa por sí solo", t.alertDue(5, 6_000))
    }

    @Test
    fun unRetrasoNoSeCuentaDosVeces() {
        val t = LagTracker()
        assertFalse(t.lateSince(1))
        t.add(6000, 0, 20_000, "")
        assertTrue("el motor ya lo apuntó mientras se esperaba la respuesta", t.lateSince(14_500))
        assertFalse("ese era otro anterior", t.lateSince(30_000))
        t.add(0, 9000, 40_000, "")
        assertFalse("esperar terreno no es un retraso apuntado", t.lateSince(30_000))
    }

    @Test
    fun laLineaDelMotorQueLlegaTardeNoSumaOtroParon() {
        // El motor lleva menos de 15 s callado: el parón de 6 s se cuenta por la respuesta y él lo escribe después.
        val t = LagTracker()
        assertEquals(1, t.add(6_000, 0, 100_000, "10:00", guessed = true).count)
        val same = t.add(7_300, 0, 112_000, "10:00")
        assertEquals(1, same.count)
        assertEquals("vale la cifra del motor", 7_300L, same.worstMs)
        assertEquals("El servidor se retrasó 7.3 s", LagTracker.title(same))
        assertEquals(1, t.total.count)
        // El siguiente ya es otro, se cuente como se cuente.
        assertEquals(2, t.add(3_000, 0, 125_000, "10:01").count)
        assertEquals(3, t.add(4_000, 0, 140_000, "10:01", guessed = true).count)
        assertEquals("una línea muy posterior no es la de antes", 4, t.add(2_500, 0, 170_000, "10:02").count)
    }

    @Test
    fun avisaSoloCuandoSeNota() {
        val t = LagTracker()
        t.add(2200, 0, 10_000, "")
        assertFalse("uno corto no avisa", t.alertDue(4, 10_000))
        t.add(2100, 0, 40_000, "")
        t.add(2100, 0, 70_000, "")
        assertFalse("sin nadie dentro no molesta", t.alertDue(0, 70_000))
        assertTrue("tres seguidos sí", t.alertDue(4, 70_000))
        t.add(9000, 0, 100_000, "")
        assertFalse("una vez cada 10 minutos", t.alertDue(4, 100_000))
        t.add(9000, 0, 100_000 + LagTracker.ALERT_COOLDOWN_MS, "")
        assertTrue(t.alertDue(4, 100_000 + LagTracker.ALERT_COOLDOWN_MS))
    }

    @Test
    fun elHistoricoGuardaLosRetrasosYLeeLasMuestrasAntiguas() {
        val sample = TelemetrySample(1_700_000_000_000L, "a", 19.9f, 300, 1500, 4, 31.5f, 80, true, 420, 2.1f, lags = 3, worstLagMs = 8600)
        assertEquals(sample, TelemetryHistoryStore.parseCsvLine(TelemetryHistoryStore.formatCsvLine(sample)))
        val old = TelemetryHistoryStore.parseCsvLine("1700000000000,a,20.00,300,1500,4,31.5,80,1,420,2.10")!!
        assertEquals("no se sabe", -1, old.lags)
        assertEquals(0L, old.worstLagMs)
        val sum = TelemetryHistoryStore.summarize(listOf(old, sample, sample.copy(lags = 1, worstLagMs = 2500)), 0.2)
        assertEquals(4, sum.lags)
        assertEquals(8600L, sum.worstLagMs)
        assertEquals("4, el peor 8.6 s", LagTracker.summary(sum.lags, sum.worstLagMs))
        assertEquals("sin datos", LagTracker.summary(TelemetryHistoryStore.summarize(listOf(old, old), 0.2).lags, 0))
        assertEquals("ninguno", LagTracker.summary(0, 0))
        val t = LagTracker()
        t.add(2500, 0, 1_000, "")
        t.add(4000, 0, 2_000, "")
        assertTrue(t.hasPending())
        assertEquals(2 to 4000L, t.takeSample())
        assertFalse(t.hasPending())
        assertEquals(0 to 0L, t.takeSample())
    }

    @Test
    fun memoriaSegunElMovil() {
        fun mb(total: Int, free: Int, given: Int = 0) = DeviceTuning.memoryBudgetMb(total, free, given)
        assertEquals("3 GB casi lleno", 256, mb(2_800, 900))
        assertEquals("3 GB", 550, mb(2_800, 1_200))
        assertEquals("Redmi Note 8T", 900, mb(3_644, 1_810))
        assertEquals("4 GB justo", 450, mb(3_644, 1_100))
        assertEquals("6 GB", 1_640, mb(5_600, 2_500))
        assertEquals("8 GB con poco libre", 1_700, mb(7_500, 2_500))
        assertEquals("8 GB", 2_460, mb(7_500, 5_000))
        assertEquals("el de la incidencia 10", 2_256, mb(11_113, 3_056))
        assertEquals("12 GB", 3_072, mb(11_113, 6_000))
        assertEquals("el segundo servidor", 615, mb(7_500, 4_000, given = 2_460))
        assertEquals("el segundo en 4 GB", 256, mb(3_644, 1_500, given = 900))
        // Entre los dos no pasan de lo que Android 17 deja a una app: 1, 2, 3 y 4 GB.
        for ((total, limit) in listOf(5_600 to 2_048 + 50, 7_500 to 3_072 + 50, 11_113 to 4_096)) {
            val first = mb(total, total); assertTrue("$total", first + mb(total, total, given = first) <= limit)
        }
        // Nunca se queda con lo que el móvil necesita, salvo el mínimo para arrancar.
        for (total in listOf(2_000, 2_800, 3_644, 4_700, 5_600, 7_500, 11_113, 15_500)) {
            for (free in 0..total step 100) {
                val b = mb(total, free)
                assertTrue("$total/$free -> $b", b == 256 || free - b >= 650)
            }
        }
    }

    @Test
    fun cuentasDeLaPregeneracion() {
        // Los mismos trozos que calcula el motor para un círculo de 1.000, 2.500, 5.000 y 10.000 bloques.
        assertEquals(12_453L, PregenPlan.chunks(1_000, "circle"))
        assertEquals(77_401L, PregenPlan.chunks(2_500, "circle"))
        assertEquals(307_713L, PregenPlan.chunks(5_000, "circle"))
        assertEquals(1_227_105L, PregenPlan.chunks(10_000, "circle"))
        assertEquals(127L * 127, PregenPlan.chunks(1_000, "square"))
        // Frente a lo que ocupó de verdad en un móvil.
        fun mb(radius: Int, dimension: String = "overworld", anvil: Boolean = false) = PregenPlan.bytes(radius, "circle", "minecraft:$dimension", anvil) / 1_048_576.0
        for ((real, estimated) in listOf(36.2 to mb(500), 133.0 to mb(1_000), 658.7 to mb(2_500), 206.2 to mb(1_000, anvil = true), 63.4 to mb(1_000, "the_nether"), 9.2 to mb(1_000, "the_end"))) {
            assertEquals(real, estimated, real * 0.15)
        }
        assertEquals("127 MB", PregenPlan.sizeText(PregenPlan.bytes(1_000, "circle", "minecraft:overworld")))
        assertEquals("15.4 GB", PregenPlan.sizeText(PregenPlan.bytes(10_000, "circle", "minecraft:overworld", anvil = true)))
    }

    @Test
    fun losAjustesDeMemoriaDelUsuarioSeRespetan() {
        val ours = linkedMapOf("memory-percent" to "85", "min-view-distance" to "4")
        fun missing(toml: String?) = EngineConfigFiles.missing(toml, "performance.overload", ours)
        assertEquals(ours, missing(null))
        assertEquals(ours, missing("[performance.distances]\nview-distance = 4\n"))
        assertEquals(mapOf("min-view-distance" to "4"), missing("[performance.overload]\nmemory-percent = 95 # mío\n"))
        assertEquals(emptyMap<String, String>(), missing("[performance.overload]\nmemory-percent = 95\nmin-view-distance = 6\n"))
        assertEquals("en línea", emptyMap<String, String>(), missing("[performance]\noverload = { memory-percent = 95 }\n"))
        assertEquals("con puntos", emptyMap<String, String>(), missing("[performance]\noverload.tick-millis = 40\n"))
        val merged = EngineConfigFiles.mergeToml("[performance.overload]\nmemory-percent = 95\n", mapOf("performance.overload" to missing("[performance.overload]\nmemory-percent = 95\n")))
        assertEquals(1, Regex("memory-percent").findAll(merged).count())
        assertTrue(merged.contains("memory-percent = 95") && merged.contains("min-view-distance = 4"))
    }

    @Test
    fun laPregeneracionCalladaEstaEnPausa() {
        val p = EngineLog.pregenProgress("Pregenerating minecraft:overworld: 4.2% (4771/111009 chunks, 139.1 chunks/s, about 9m 28s left, 0 B on disk)")!!.copy(atMs = 1_000_000)
        assertFalse("el motor escribe cada 30 s", p.isPaused(1_035_000))
        assertTrue(p.isPaused(1_080_000))
    }

    @Test
    fun textoSinRespuesta() {
        assertEquals("Sin respuesta desde hace 6 s", ServerManager.silentText(1_000, 7_900))
        assertEquals("Sin respuesta desde hace 1 s", ServerManager.silentText(1_000, 1_000))
        assertEquals("1 min 5 s", LagTracker.seconds(65_400))
        assertEquals(listOf("45 s", "1 min 11 s", "2 h 3 min"), listOf(45L, 71L, 7_400L).map(PregenPlan::timeText))
    }
}
