package dev.jowy05.jscraft.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Generador QR puro en Kotlin (Byte Mode, ECC-L, Versiones 1..10, hasta 271 bytes)
 * sin dependencias externas para mantener el APK y la RAM al minimo.
 */
class QrCodeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var matrix: Array<BooleanArray>? = null
    private val darkPaint = Paint().apply { color = 0xFF111111.toInt(); isAntiAlias = false }
    private val lightPaint = Paint().apply { color = 0xFFFFFFFF.toInt(); isAntiAlias = false }

    fun setContent(text: String) {
        matrix = if (text.isBlank()) null else SimpleQrEncoder.encode(text)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, lightPaint)
        val m = matrix ?: return
        val n = m.size
        val quiet = 4
        val total = n + quiet * 2
        val side = minOf(w, h)
        val cell = side / total
        val offX = (w - side) / 2f
        val offY = (h - side) / 2f

        for (y in 0 until n) {
            for (x in 0 until n) {
                if (m[y][x]) {
                    val l = offX + (x + quiet) * cell
                    val t = offY + (y + quiet) * cell
                    canvas.drawRect(l, t, l + cell + 0.4f, t + cell + 0.4f, darkPaint)
                }
            }
        }
    }
}

internal object SimpleQrEncoder {
    // Version 1..10 ECC-L parameters: [totalCodewords, ecCodewordsPerBlock, numBlocks]
    private val VERSION_PARAMS = arrayOf(
        intArrayOf(0, 0, 0),
        intArrayOf(26, 7, 1),    // V1: 19 data bytes
        intArrayOf(44, 10, 1),   // V2: 34 data bytes
        intArrayOf(70, 15, 1),   // V3: 55 data bytes
        intArrayOf(100, 20, 1),  // V4: 80 data bytes
        intArrayOf(134, 26, 1),  // V5: 108 data bytes
        intArrayOf(172, 18, 2),  // V6: 136 data bytes
        intArrayOf(196, 20, 2),  // V7: 156 data bytes
        intArrayOf(242, 24, 2),  // V8: 194 data bytes
        intArrayOf(292, 30, 2),  // V9: 232 data bytes
        intArrayOf(346, 18, 4)   // V10: 274 data bytes
    )

    private val ALIGN_POS = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50)
    )

    // Precomputed format info for ECC-L (01) with mask 0..7
    private val FORMAT_INFO_L = intArrayOf(
        0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976
    )

    // Precomputed version info for V7..V10
    private val VERSION_INFO = mapOf(
        7 to 0x07C94,
        8 to 0x085BC,
        9 to 0x09A99,
        10 to 0x0A4D3
    )

    fun encode(text: String): Array<BooleanArray> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var ver = 1
        while (ver <= 10) {
            val p = VERSION_PARAMS[ver]
            val dataCap = p[0] - p[1] * p[2]
            val countBits = if (ver < 10) 8 else 16
            val neededBits = 4 + countBits + bytes.size * 8
            if ((neededBits + 7) / 8 <= dataCap) break
            ver++
        }
        if (ver > 10) ver = 10

        val params = VERSION_PARAMS[ver]
        val totalCw = params[0]
        val ecPerBlock = params[1]
        val blocks = params[2]
        val dataCap = totalCw - ecPerBlock * blocks

        // Bitstream: Byte mode (0100) + length + payload + terminator + padding
        val bits = ArrayList<Int>(dataCap * 8)
        appendBits(bits, 0b0100, 4)
        val maxBytes = dataCap - if (ver < 10) 2 else 3
        val payloadLen = minOf(bytes.size, maxBytes.coerceAtLeast(0))
        appendBits(bits, payloadLen, if (ver < 10) 8 else 16)
        for (i in 0 until payloadLen) appendBits(bits, bytes[i].toInt() and 0xFF, 8)
        val term = minOf(4, dataCap * 8 - bits.size)
        appendBits(bits, 0, term)
        while (bits.size % 8 != 0) bits.add(0)
        val dataCw = IntArray(dataCap)
        var byteIdx = 0
        while (byteIdx * 8 < bits.size && byteIdx < dataCap) {
            var b = 0
            for (k in 0 until 8) b = (b shl 1) or bits[byteIdx * 8 + k]
            dataCw[byteIdx++] = b
        }
        var padToggle = true
        while (byteIdx < dataCap) {
            dataCw[byteIdx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }

        // Split into blocks + Reed-Solomon ECC + interleave
        val shortBlockLen = dataCap / blocks
        val numLongBlocks = dataCap % blocks
        val numShortBlocks = blocks - numLongBlocks
        val dataBlocks = ArrayList<IntArray>(blocks)
        val ecBlocks = ArrayList<IntArray>(blocks)
        val gen = rsGenerator(ecPerBlock)
        var offset = 0
        for (b in 0 until blocks) {
            val len = shortBlockLen + if (b >= numShortBlocks) 1 else 0
            val blk = dataCw.copyOfRange(offset, offset + len)
            offset += len
            dataBlocks.add(blk)
            ecBlocks.add(rsRemainder(blk, gen))
        }

        val finalCw = ArrayList<Int>(totalCw)
        val maxDataLen = shortBlockLen + if (numLongBlocks > 0) 1 else 0
        for (i in 0 until maxDataLen) {
            for (b in 0 until blocks) {
                if (i < dataBlocks[b].size) finalCw.add(dataBlocks[b][i])
            }
        }
        for (i in 0 until ecPerBlock) {
            for (b in 0 until blocks) finalCw.add(ecBlocks[b][i])
        }

        val size = ver * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val isFunc = Array(size) { BooleanArray(size) }

        drawFinder(modules, isFunc, 0, 0)
        drawFinder(modules, isFunc, size - 7, 0)
        drawFinder(modules, isFunc, 0, size - 7)

        // Timing patterns
        for (i in 8 until size - 8) {
            setFunc(modules, isFunc, i, 6, i % 2 == 0)
            setFunc(modules, isFunc, 6, i, i % 2 == 0)
        }

        // Alignment patterns
        val align = ALIGN_POS[ver]
        for (ay in align) {
            for (ax in align) {
                if ((ax == 6 && ay == 6) || (ax == 6 && ay == size - 7) || (ax == size - 7 && ay == 6)) continue
                drawAlignment(modules, isFunc, ax, ay)
            }
        }

        // Reserve format info + dark module
        for (i in 0..8) {
            if (i != 6) {
                reserve(isFunc, 8, i)
                reserve(isFunc, i, 8)
            }
        }
        for (i in size - 8 until size) {
            reserve(isFunc, 8, i)
            reserve(isFunc, i, 8)
        }
        setFunc(modules, isFunc, 8, size - 8, true)

        // Version info (V7..10)
        VERSION_INFO[ver]?.let { vBits ->
            for (i in 0 until 18) {
                val bit = ((vBits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(modules, isFunc, a, b, bit)
                setFunc(modules, isFunc, b, a, bit)
            }
        }

        // Place data bits in zig-zag
        var bitPos = 0
        val totalBits = finalCw.size * 8
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right--
            for (vert in 0 until size) {
                val y = if (((right + 1) and 2) == 0) size - 1 - vert else vert
                for (j in 0 until 2) {
                    val x = right - j
                    if (!isFunc[y][x]) {
                        val dark = if (bitPos < totalBits) {
                            ((finalCw[bitPos ushr 3] ushr (7 - (bitPos and 7))) and 1) != 0
                        } else false
                        bitPos++
                        modules[y][x] = dark
                    }
                }
            }
            right -= 2
        }

        // Apply Mask 0: (x + y) % 2 == 0
        val mask = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!isFunc[y][x] && ((x + y) % 2 == 0)) {
                    modules[y][x] = !modules[y][x]
                }
            }
        }

        // Write format info
        val fmt = FORMAT_INFO_L[mask]
        for (i in 0..5) setFunc(modules, isFunc, 8, i, ((fmt ushr i) and 1) != 0)
        setFunc(modules, isFunc, 8, 7, ((fmt ushr 6) and 1) != 0)
        setFunc(modules, isFunc, 8, 8, ((fmt ushr 7) and 1) != 0)
        setFunc(modules, isFunc, 7, 8, ((fmt ushr 8) and 1) != 0)
        for (i in 9..14) setFunc(modules, isFunc, 14 - i, 8, ((fmt ushr i) and 1) != 0)

        for (i in 0..7) setFunc(modules, isFunc, size - 1 - i, 8, ((fmt ushr i) and 1) != 0)
        for (i in 8..14) setFunc(modules, isFunc, 8, size - 15 + i, ((fmt ushr i) and 1) != 0)

        return modules
    }

    private fun appendBits(bits: MutableList<Int>, value: Int, len: Int) {
        for (i in len - 1 downTo 0) bits.add((value ushr i) and 1)
    }

    private fun setFunc(m: Array<BooleanArray>, f: Array<BooleanArray>, x: Int, y: Int, dark: Boolean) {
        if (y in m.indices && x in m.indices) {
            m[y][x] = dark
            f[y][x] = true
        }
    }

    private fun reserve(f: Array<BooleanArray>, x: Int, y: Int) {
        if (y in f.indices && x in f.indices) f[y][x] = true
    }

    private fun drawFinder(m: Array<BooleanArray>, f: Array<BooleanArray>, ox: Int, oy: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = ox + dx
                val y = oy + dy
                if (x !in m.indices || y !in m.indices) continue
                val dark = dx in 0..6 && dy in 0..6 &&
                    (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4))
                setFunc(m, f, x, y, dark)
            }
        }
    }

    private fun drawAlignment(m: Array<BooleanArray>, f: Array<BooleanArray>, cx: Int, cy: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val dark = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1
                setFunc(m, f, cx + dx, cy + dy, dark)
            }
        }
    }

    private fun gfMul(a: Int, b: Int): Int {
        var r = 0
        var aa = a
        var bb = b
        for (i in 0 until 8) {
            if ((bb and 1) != 0) r = r xor aa
            val hi = aa and 0x80
            aa = (aa shl 1) and 0xFF
            if (hi != 0) aa = aa xor 0x1D
            bb = bb ushr 1
        }
        return r
    }

    private fun rsGenerator(degree: Int): IntArray {
        val result = IntArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = gfMul(result[j], root)
                if (j + 1 < degree) result[j] = result[j] xor result[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        return result
    }

    private fun rsRemainder(data: IntArray, gen: IntArray): IntArray {
        val rem = IntArray(gen.size)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (i in gen.indices) {
                rem[i] = rem[i] xor gfMul(gen[i], factor)
            }
        }
        return rem
    }
}
