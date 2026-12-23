package dev.jowy05.jscraft.core

import java.io.File

/** Ajustes de rendimiento recomendados para este móvil. */
data class DeviceTuning(val viewDistance: Int, val simulationDistance: Int, val computeThreads: Int) {
    /** Un Minecraft con mods trabaja bastante más por cada trozo de mundo. Con 4 GB, visión 6 y simulación 4 es lo que se ha medido con 8 jugadores. */
    fun withMods(totalRamMb: Int): DeviceTuning {
        val small = totalRamMb < SMALL_PHONE_MB
        return copy(viewDistance = minOf(if (small) 6 else 8, viewDistance), simulationDistance = minOf(if (small) 4 else 6, simulationDistance))
    }

    companion object {
        val DEFAULT = DeviceTuning(viewDistance = 8, simulationDistance = 6, computeThreads = 3)

        /**
         * Medido en un móvil de gama alta de 2025 con 4 jugadores volando: visión 12 y simulación 8 van a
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

        /**
         * Memoria que se le da al motor: lo que hay libre menos lo que se deja al resto del móvil, con un tope según
         * su tamaño. Con el servidor encendido, el motor baja ese límite si al móvil le va quedando menos.
         * Android 17 cierra la app si entre todos sus servidores pasan de 1, 2, 3 o 4 GB (en móviles de 4, 6, 8 y 12):
         * otro servidor más se queda con lo que falte hasta ahí. [givenMb]: lo que ya tienen los encendidos.
         */
        fun memoryBudgetMb(totalRamMb: Int, freeRamMb: Int, givenMb: Int = 0): Int {
            val small = totalRamMb < SMALL_PHONE_MB
            val cap = when {
                totalRamMb < 3_200 -> 700
                small -> 900
                totalRamMb < 6_800 -> 1_640
                totalRamMb < 9_216 -> 2_460
                else -> 3_072
            }
            return minOf(freeRamMb - if (small) 650 else 800, cap, cap * 5 / 4 - givenMb).coerceAtLeast(256)
        }

        /** El mismo corte que usa el motor (`PHONE_RESERVE`, en el parche). */
        private const val SMALL_PHONE_MB = 4_800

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
