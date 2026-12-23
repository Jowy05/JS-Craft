package dev.jowy05.jscraft.core

/**
 * Lee lo que un mod de Fabric pide de otro: `>=26.4 <26.5`, `~26.4.1`, `26.4.x`… Son las mismas reglas que usa Fabric al
 * arrancar; saberlo antes ahorra esperar un minuto para que el servidor diga que no.
 */
object FabricVersions {
    /** `null`: no se entiende, y entonces que decida Fabric. Entre varias opciones de [any] basta con que valga una. */
    fun matches(any: List<String>, version: String): Boolean? {
        val v = parse(version) ?: return null
        var unknown = false
        for (range in any) {
            val terms = range.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val results = terms.map { term(it, v) }
            if (results.all { it == true }) return true
            if (results.none { it == false }) unknown = true
        }
        return if (unknown || any.isEmpty()) null else false
    }

    private class Version(val parts: List<Int>, val pre: String?) : Comparable<Version> {
        fun part(i: Int) = parts.getOrElse(i) { 0 }

        override fun compareTo(other: Version): Int {
            for (i in 0 until maxOf(parts.size, other.parts.size)) part(i).compareTo(other.part(i)).let { if (it != 0) return it }
            return when {
                pre == other.pre -> 0
                pre == null -> 1
                other.pre == null -> -1
                else -> comparePre(pre, other.pre)
            }
        }

        private fun comparePre(a: String, b: String): Int {
            val x = a.split('.')
            val y = b.split('.')
            for (i in 0 until minOf(x.size, y.size)) {
                val (n, m) = x[i].toIntOrNull() to y[i].toIntOrNull()
                val c = when {
                    n != null && m != null -> n.compareTo(m)
                    n != null -> -1
                    m != null -> 1
                    else -> x[i].compareTo(y[i])
                }
                if (c != 0) return c
            }
            return x.size.compareTo(y.size)
        }
    }

    private fun parse(text: String): Version? {
        val plain = text.substringBefore('+')
        val pre = if ('-' in plain) plain.substringAfter('-') else null
        val parts = plain.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }
        return Version(parts, pre)
    }

    private fun term(term: String, v: Version): Boolean? {
        if (term == "*") return true
        val op = listOf(">=", "<=", ">", "<", "=", "^", "~").firstOrNull { term.startsWith(it) } ?: ""
        val text = term.removePrefix(op)
        val fixed = text.split('.').takeWhile { it != "x" && it != "X" && it != "*" }
        if (fixed.size < text.split('.').size) {
            val want = fixed.map { it.toIntOrNull() ?: return null }
            return want.withIndex().all { (i, n) -> v.part(i) == n }
        }
        val w = parse(text) ?: return null
        return when (op) {
            ">=" -> v >= w
            "<=" -> v <= w
            ">" -> v > w
            "<" -> v < w
            "^" -> v >= w && v.part(0) == w.part(0)
            "~" -> v >= w && v.part(0) == w.part(0) && v.part(1) == w.part(1)
            else -> v.compareTo(w) == 0
        }
    }
}
