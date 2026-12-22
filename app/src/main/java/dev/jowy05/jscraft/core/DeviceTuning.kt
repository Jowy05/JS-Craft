package dev.jowy05.jscraft.core

import java.io.File

/** Ajustes de rendimiento recomendados para este móvil. */
data class DeviceTuning(val viewDistance: Int, val simulationDistance: Int, val computeThreads: Int) {
    companion object {
        val DEFAULT = DeviceTuning(viewDistance = 8, simulationDistance = 6, computeThreads = 3)

        /**
         * Medido en un Galaxy S25+ (Snapdragon 8 Elite) con 4 jugadores volando: visión 12 y simulación 8 van a
         * ~10 ms por tick. Los hilos se quedan en 3 también en gama alta: con 5 o 6 cada tick tarda un 50 % más y
         * se gasta un 55 % más de CPU, sin cargar el mundo antes. Con la app cerrada Android solo deja usar 6 de
         * los 8 núcleos, y los hilos de más se los quitan al tick.
         */
        fun recommend(cores: Int, maxFreqKhz: Long, totalRamMb: Int): DeviceTuning = when {
            cores >= 8 && maxFreqKhz >= 3_200_000 && totalRamMb >= 7_000 ->
                DeviceTuning(viewDistance = 12, simulationDistance = 8, computeThreads = 3)
            else -> DEFAULT
        }

        fun forThisDevice(totalRamMb: Int): DeviceTuning =
            recommend(Runtime.getRuntime().availableProcessors().coerceAtLeast(coreFreqs.size), coreFreqs.maxOrNull() ?: 0L, totalRamMb)

        private val coreFreqs: List<Long> by lazy {
            (0 until 16).mapNotNull { n ->
                try {
                    File("/sys/devices/system/cpu/cpu$n/cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull()
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}
