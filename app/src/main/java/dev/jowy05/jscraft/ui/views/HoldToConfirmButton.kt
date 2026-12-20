package dev.jowy05.jscraft.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

class HoldToConfirmButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var holdDurationMs: Long = 3000L
    var label: String = "Mantén pulsado 3 s"
    var onConfirmed: (() -> Unit)? = null

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var completed = false
    private val density = resources.displayMetrics.density

    private val bgRect = RectF()
    private val ringRect = RectF()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF282334.toInt()
        style = Paint.Style.FILL
    }

    private val fillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x33C7B3E6
        style = Paint.Style.FILL
    }

    private val ringTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF6B5F82.toInt()
        strokeWidth = 2.6f * density
        style = Paint.Style.STROKE
    }

    private val ringProgressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC7B3E6.toInt()
        strokeWidth = 3f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF3ECE2.toInt()
        textSize = 15f * density
        textAlign = Paint.Align.CENTER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (52f * density).toInt()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                completed = false
                startHold()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!completed) cancelHold()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startHold() {
        animator?.cancel()
        val reduced = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        } catch (_: Exception) {
            false
        }
        val duration = if (reduced) 1200L else holdDurationMs
        animator = ValueAnimator.ofFloat(progress, 1f).apply {
            this.duration = duration
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
                if (progress >= 0.999f && !completed) {
                    completed = true
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    onConfirmed?.invoke()
                }
            }
            start()
        }
    }

    private fun cancelHold() {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, 0f).apply {
            duration = 200L
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = h / 2f

        bgRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(bgRect, radius, radius, bgPaint)

        if (progress > 0f) {
            canvas.save()
            canvas.clipRect(0f, 0f, w * progress, h)
            canvas.drawRoundRect(bgRect, radius, radius, fillBgPaint)
            canvas.restore()
        }

        val ringSize = 34f * density
        val left = 9f * density
        val top = (h - ringSize) / 2f
        ringRect.set(left, top, left + ringSize, top + ringSize)
        canvas.drawOval(ringRect, ringTrackPaint)
        canvas.drawArc(ringRect, -90f, 360f * progress, false, ringProgressPaint)

        val textY = h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        val shown = if (progress > 0.05f && !completed) {
            val rem = ((1f - progress) * (holdDurationMs / 1000f)).coerceAtLeast(0.1f)
            String.format("Mantén pulsado %.1f s", rem)
        } else {
            label
        }
        canvas.drawText(shown, w / 2f + 10f * density, textY, textPaint)
    }
}
