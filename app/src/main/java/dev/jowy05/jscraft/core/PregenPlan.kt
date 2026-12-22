package dev.jowy05.jscraft.core

import java.util.Locale

/** Cuánto terreno y cuánto disco pide una pregeneración, con las mismas cuentas que hace el motor. */
object PregenPlan {
    /** Lo que se deja siempre libre: sin sitio, el motor no puede ni guardar el mundo. */
    const val KEEP_FREE_BYTES = 512L * 1024 * 1024

    fun chunks(radiusBlocks: Int, shape: String): Long {
        val r = (radiusBlocks.coerceAtLeast(1) + 15L) / 16
        if (shape != "circle") return (2 * r + 1) * (2 * r + 1)
        return (-r..r).sumOf { x -> 2 * Math.sqrt((r * r - x * x).toDouble()).toLong() + 1 }
    }

    /** Lo que ocupa si está todo por hacer; lo ya generado no se repite. */
    fun bytes(radiusBlocks: Int, shape: String, dimension: String, anvil: Boolean = false): Long {
        val perChunk = (if (dimension.endsWith("the_end")) 1024L else 5 * 1024L) * if (anvil) 2 else 1
        return chunks(radiusBlocks, shape) * perChunk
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
