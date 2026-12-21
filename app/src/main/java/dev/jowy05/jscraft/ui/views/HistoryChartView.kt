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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var points: List<Pair<Long, Float>> = emptyList()
    private var fixedMin: Float? = null
    private var fixedMax: Float? = null
    private var unitSuffix: String = ""
    private var lineColor: Int = 0xFFBBA7E8.toInt()
    private val linePath = Path()
    private val fillPath = Path()
    private val density = resources.displayMetrics.density
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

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
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF312B40.toInt()
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8C82A0.toInt()
        textSize = 10.5f * density
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setData(
        samples: List<Pair<Long, Float>>,
        color: Int,
        unit: String,
        minOverride: Float? = null,
        maxOverride: Float? = null
    ) {
        points = samples.filter { it.second.isFinite() }
        lineColor = color
        unitSuffix = unit
        fixedMin = minOverride?.takeIf { it.isFinite() }
        fixedMax = maxOverride?.takeIf { it.isFinite() }
        linePaint.color = color
        updateFillShader()
        invalidate()
    }

    private fun updateFillShader() {
        val h = height.toFloat().coerceAtLeast(1f)
        val topAlpha = (lineColor and 0x00FFFFFF) or 0x42000000
        fillPaint.shader = LinearGradient(0f, 0f, 0f, h, topAlpha, 0x0017131F, Shader.TileMode.CLAMP)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateFillShader()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)
        canvas.drawRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, borderPaint)

        if (points.size < 2) {
            labelPaint.textAlign = Paint.Align.CENTER
            labelPaint.textSize = 12f * density
            canvas.drawText("Aún no hay suficientes muestras (cada 5 min)", w / 2f, h / 2f + 4f * density, labelPaint)
            labelPaint.textSize = 10.5f * density
            return
        }

        val padL = 48f * density
        val padR = 14f * density
        val padT = 16f * density
        val padB = 22f * density
        val pw = (w - padL - padR).coerceAtLeast(10f)
        val ph = (h - padT - padB).coerceAtLeast(10f)

        var minV = fixedMin ?: points.minOf { it.second }
        var maxV = fixedMax ?: points.maxOf { it.second }
        if (maxV - minV < 0.5f) {
            minV = (minV - 1f).coerceAtLeast(0f)
            maxV = minV + 2f
        }

        // Horizontal grid & Y labels
        labelPaint.textAlign = Paint.Align.RIGHT
        for (i in 0..3) {
            val y = padT + ph * (i / 3f)
            canvas.drawLine(padL, y, w - padR, y, gridPaint)
            val v = maxV - (maxV - minV) * (i / 3f)
            val txt = if (unitSuffix == "W") String.format(Locale.US, "%.1f", v) else String.format(Locale.US, "%.0f", v)
            canvas.drawText(txt, padL - 6f * density, y + 3.5f * density, labelPaint)
        }

        // X time labels (start, mid, end)
        labelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(timeFmt.format(Date(points.first().first)), padL, h - 5f * density, labelPaint)
        labelPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(timeFmt.format(Date(points[points.size / 2].first)), padL + pw / 2f, h - 5f * density, labelPaint)
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(timeFmt.format(Date(points.last().first)), w - padR, h - 5f * density, labelPaint)

        // Line + gradient fill
        linePath.reset()
        fillPath.reset()
        val n = points.size
        for (i in 0 until n) {
            val x = padL + (i.toFloat() / (n - 1).toFloat()) * pw
            val norm = ((points[i].second - minV) / (maxV - minV)).coerceIn(0f, 1f)
            val y = padT + (1f - norm) * ph
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, padT + ph)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(padL + pw, padT + ph)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
    }
}
