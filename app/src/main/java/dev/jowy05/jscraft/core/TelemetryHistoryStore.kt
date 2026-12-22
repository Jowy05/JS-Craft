package dev.jowy05.jscraft.core

import dev.jowy05.jscraft.model.HistorySummary
import dev.jowy05.jscraft.model.TelemetrySample
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Lightweight 7-day telemetry ring log (CSV, ~200 KB max) tracking TPS, RAM, temperature,
 * players, battery %, plugged state, draw mA, wall watts and tick stalls every 5 minutes.
 */
class TelemetryHistoryStore(private val file: File) {
    private val lock = Any()
    /** Por servidor: con dos encendidos, uno le quitaba las muestras al otro. */
    private val lastWriteMs = HashMap<String, Long>()

    fun isDue(serverId: String, nowMs: Long, minIntervalMs: Long = SAMPLE_INTERVAL_MS): Boolean = synchronized(lock) {
        val last = lastWriteMs[serverId]
        last == null || (nowMs - last) !in 0 until minIntervalMs
    }

    fun recordIfDue(sample: TelemetrySample, minIntervalMs: Long = SAMPLE_INTERVAL_MS): Boolean {
        synchronized(lock) {
            if (!isDue(sample.serverId, sample.timestampMs, minIntervalMs)) return false
            recordNow(sample)
            return true
        }
    }

    fun recordNow(sample: TelemetrySample) {
        synchronized(lock) {
            lastWriteMs[sample.serverId] = sample.timestampMs
            appendInternal(sample)
        }
    }

    private fun appendInternal(sample: TelemetrySample) {
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).bufferedWriter().use { w ->
                w.write(formatCsvLine(sample))
                w.newLine()
            }
            if (file.length() > MAX_FILE_BYTES) {
                pruneOldEntries(sample.timestampMs)
            }
        } catch (_: Exception) {
        }
    }

    private fun pruneOldEntries(nowMs: Long) {
        try {
            if (!file.exists()) return
            val cutoff = nowMs - SEVEN_DAYS_MS
            val kept = file.readLines()
                .mapNotNull { parseCsvLine(it) }
                .filter { it.timestampMs >= cutoff }
                .takeLast(MAX_SAMPLES)
            SafeFiles.writeAtomically(file, kept.joinToString("\n") { formatCsvLine(it) } + if (kept.isNotEmpty()) "\n" else "")
        } catch (_: Exception) {
        }
    }

    fun query(windowHours: Int, serverIdFilter: String? = null, nowMs: Long = System.currentTimeMillis()): List<TelemetrySample> {
        synchronized(lock) {
            if (!file.exists()) return emptyList()
            val cutoff = nowMs - windowHours.coerceIn(1, 168) * 3_600_000L
            return try {
                file.readLines()
                    .mapNotNull { parseCsvLine(it) }
                    .filter { it.timestampMs >= cutoff && (serverIdFilter.isNullOrEmpty() || it.serverId == serverIdFilter || it.serverId.isEmpty()) }
                    .sortedBy { it.timestampMs }
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    /** Borra el histórico de un servidor (o todo, con `null`). */
    fun clear(serverId: String? = null) {
        synchronized(lock) {
            try {
                if (serverId == null) {
                    file.delete()
                    lastWriteMs.clear()
                } else if (file.exists()) {
                    val kept = file.readLines().filter { l -> parseCsvLine(l)?.let { it.serverId != serverId } == true }
                    SafeFiles.writeAtomically(file, kept.joinToString("\n") + if (kept.isNotEmpty()) "\n" else "")
                    lastWriteMs.remove(serverId)
                }
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        const val SAMPLE_INTERVAL_MS = 5 * 60 * 1000L
        private const val SEVEN_DAYS_MS = 7L * 24L * 3_600_000L
        private const val MAX_SAMPLES = 2400
        private const val MAX_FILE_BYTES = 220 * 1024L

        fun formatCsvLine(s: TelemetrySample): String {
            val cleanId = s.serverId.replace(",", "_").replace("\r", "").replace("\n", "")
            val tps = if (s.tps.isFinite()) s.tps.coerceIn(0f, 100f) else 0f
            val tempC = if (s.tempC.isFinite()) s.tempC.coerceIn(-40f, 150f) else 0f
            val wallW = if (s.wallWatts.isFinite()) s.wallWatts.coerceIn(0f, 200f) else 0f
            return String.format(
                Locale.US,
                "%d,%s,%.2f,%d,%d,%d,%.1f,%d,%d,%d,%.2f,%d,%d",
                s.timestampMs,
                cleanId,
                tps,
                s.serverRamMb.coerceAtLeast(0),
                s.availRamMb.coerceAtLeast(0),
                s.players.coerceAtLeast(0),
                tempC,
                s.batteryPct.coerceIn(0, 100),
                if (s.batteryPlugged) 1 else 0,
                s.drawMa.coerceAtLeast(0),
                wallW,
                s.lags.coerceAtLeast(-1),
                s.worstLagMs.coerceAtLeast(0L)
            )
        }

        fun parseCsvLine(line: String): TelemetrySample? {
            val parts = line.trim().split(',')
            if (parts.size < 11) return null
            return try {
                val ts = parts[0].toLong()
                val tps = parts[2].toFloat()
                val tempC = parts[6].toFloat()
                val wallW = parts[10].toFloat()
                if (ts <= 0L || !tps.isFinite() || !tempC.isFinite() || !wallW.isFinite()) return null
                TelemetrySample(
                    timestampMs = ts,
                    serverId = parts[1],
                    tps = tps.coerceIn(0f, 100f),
                    serverRamMb = parts[3].toInt().coerceAtLeast(0),
                    availRamMb = parts[4].toInt().coerceAtLeast(0),
                    players = parts[5].toInt().coerceAtLeast(0),
                    tempC = tempC.coerceIn(-40f, 150f),
                    batteryPct = parts[7].toInt().coerceIn(0, 100),
                    batteryPlugged = parts[8] == "1",
                    drawMa = parts[9].toInt().coerceAtLeast(0),
                    wallWatts = wallW.coerceIn(0f, 200f),
                    // Las muestras de antes de la 0.6.3 no llevan estas dos.
                    lags = parts.getOrNull(11)?.toIntOrNull()?.coerceAtLeast(-1) ?: -1,
                    worstLagMs = parts.getOrNull(12)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                )
            } catch (_: Exception) {
                null
            }
        }

        fun summarize(samples: List<TelemetrySample>, priceEurKwh: Double): HistorySummary {
            if (samples.isEmpty()) return HistorySummary()
            val tpsOnline = samples.filter { it.tps > 0.1f }
            val avgTps = if (tpsOnline.isNotEmpty()) tpsOnline.map { it.tps }.average().toFloat() else 0f
            val minTps = if (tpsOnline.isNotEmpty()) tpsOnline.minOf { it.tps } else 0f
            val maxPlayers = samples.maxOf { it.players }
            val ramOnline = samples.filter { it.serverRamMb > 0 }
            val avgRam = if (ramOnline.isNotEmpty()) ramOnline.map { it.serverRamMb }.average().toInt() else 0
            val maxRam = samples.maxOf { it.serverRamMb }
            val validTemp = samples.filter { it.tempC > 0f }
            val avgTemp = if (validTemp.isNotEmpty()) validTemp.map { it.tempC }.average().toFloat() else 0f
            val maxTemp = if (validTemp.isNotEmpty()) validTemp.maxOf { it.tempC } else 0f
            val avgBatt = samples.map { it.batteryPct }.average().toInt()
            val minBatt = samples.minOf { it.batteryPct }
            val validDraw = samples.filter { it.drawMa > 0 }
            val avgDraw = if (validDraw.isNotEmpty()) validDraw.map { it.drawMa }.average().toInt() else 0
            val avgWatts = samples.map { it.wallWatts }.average().toFloat()

            // Integrate Wh across adjacent sample intervals (capped at 15 min per gap so offline hours don't inflate Wh)
            var totalWh = 0.0
            if (samples.size == 1) {
                totalWh = samples[0].wallWatts * (5.0 / 60.0)
            } else {
                for (i in 1 until samples.size) {
                    val dtHours = ((samples[i].timestampMs - samples[i - 1].timestampMs)
                        .coerceIn(0L, 15 * 60 * 1000L)) / 3_600_000.0
                    val w = (samples[i].wallWatts + samples[i - 1].wallWatts) / 2.0
                    totalWh += w * dtHours
                }
            }
            val safePrice = if (priceEurKwh.isFinite()) priceEurKwh.coerceIn(0.0, 5.0) else 0.0
            val estEur = (totalWh / 1000.0) * safePrice
            return HistorySummary(
                sampleCount = samples.size,
                avgTps = avgTps,
                minTps = minTps,
                maxPlayers = maxPlayers,
                avgRamMb = avgRam,
                maxRamMb = maxRam,
                avgTempC = avgTemp,
                maxTempC = maxTemp,
                avgBatteryPct = avgBatt,
                minBatteryPct = minBatt,
                avgDrawMa = avgDraw,
                avgWallWatts = avgWatts,
                estimatedWh = totalWh,
                estimatedEur = estEur,
                lags = samples.filter { it.lags >= 0 }.let { known -> if (known.isEmpty()) -1 else known.sumOf { it.lags } },
                worstLagMs = samples.maxOf { it.worstLagMs }
            )
        }
    }
}
