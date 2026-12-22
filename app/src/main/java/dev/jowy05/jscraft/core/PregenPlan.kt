package dev.jowy05.jscraft.core

import java.util.Locale

/** Cuánto terreno y cuánto disco pide una pregeneración. */
object PregenPlan {
    /** Lo que se deja siempre libre: sin sitio, el motor no puede ni guardar el mundo. */
    const val KEEP_FREE_BYTES = 512L * 1024 * 1024

    /** Alrededor de lo pedido queda guardado un borde de trozos a medio hacer. */
    private const val BORDER_BLOCKS = 144

    /** Los mismos trozos que cuenta el motor. */
    fun chunks(radiusBlocks: Int, shape: String): Long {
        val r = (radiusBlocks.coerceAtLeast(1) + 15L) / 16
        if (shape != "circle") return (2 * r + 1) * (2 * r + 1)
        return (-r..r).sumOf { x -> 2 * Math.sqrt((r * r - x * x).toDouble()).toLong() + 1 }
    }

    /**
     * Lo que ocupa si está todo por hacer; lo ya generado no se repite. Medido en un móvil con 500, 1.000 y 2.500 bloques:
     * el motor calcula la mitad de lo que luego ocupa el mundo normal.
     */
    fun bytes(radiusBlocks: Int, shape: String, dimension: String, anvil: Boolean = false): Long {
        val perChunk = when {
            dimension.endsWith("the_end") -> 640L
            dimension.endsWith("the_nether") -> 4 * 1024L
            else -> 8 * 1024L
        }
        val bytes = chunks(radiusBlocks + BORDER_BLOCKS, shape) * perChunk
        return if (anvil) bytes * 8 / 5 else bytes
    }

    fun timeText(seconds: Long): String = when {
        seconds >= 3600 -> "${seconds / 3600} h ${seconds / 60 % 60} min"
        seconds >= 60 -> "${seconds / 60} min ${seconds % 60} s"
        else -> "$seconds s"
    }

    fun sizeText(bytes: Long): String {
        val mb = bytes / 1_048_576.0
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024) else "${Math.ceil(mb).toLong()} MB"
    }
}
