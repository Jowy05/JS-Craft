package dev.jowy05.jscraft.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

class TpsSparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var samples: List<Float> = emptyList()
    private val linePath = Path()
    private val fillPath = Path()

    private val density = resources.displayMetrics.density

    private val bgPaint = Paint().apply {
        color = 0xFF17131F.toInt()
        style = Paint.Style.FILL
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF2D273B.toInt()
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(3f * density, 3f * density), 0f)
    }

    private val borderPaint = Paint().apply {
        color = 0xFF2D273B.toInt()
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFBBA7E8.toInt()
        strokeWidth = 1.6f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setSamples(values: List<Float>) {
        samples = values.map { if (it.isFinite()) it.coerceIn(0f, 20f) else 0f }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            0x36B7A3E3,
            0x0017131F,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Vertical dashed grid lines (like mockup)
        val cols = 6
        for (i in 1 until cols) {
            val x = w * i / cols
            canvas.drawLine(x, 0f, x, h, gridPaint)
        }

        // Top and bottom subtle hairlines
        canvas.drawLine(0f, 0.5f, w, 0.5f, borderPaint)
        canvas.drawLine(0f, h - 0.5f, w, h - 0.5f, borderPaint)

        val pts = if (samples.size >= 2) samples else listOf(20f, 20f)
        val padTop = 6f * density
        val padBottom = 6f * density
        val usableH = (h - padTop - padBottom).coerceAtLeast(4f)

        linePath.reset()
        fillPath.reset()

        val n = pts.size
        for (i in 0 until n) {
            val x = if (n == 1) w else w * i / (n - 1)
            val norm = (pts[i].coerceIn(0f, 20f) / 20f)
            // Keep 20 TPS cleanly in upper band (approx 22% from top) and dips visible below
            val y = padTop + (1f - norm) * usableH * 0.78f + usableH * 0.14f
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, h)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, h)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
    }
}
