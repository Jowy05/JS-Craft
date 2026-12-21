package dev.jowy05.jscraft.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

class HoldToConfirmButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var holdDurationMs: Long = 3000L
    var label: String = "Mantén pulsado 3 s"
    var onConfirmed: (() -> Unit)? = null

    private var progress = 0f
    private var completed = false
    private var holding = false
    private var animStartMs = 0L
    private var animStartProgress = 0f
    private var animDurationMs = 3000L
    private val density = resources.displayMetrics.density

    private val frameTick = object : Runnable {
        override fun run() {
            val elapsed = (SystemClock.uptimeMillis() - animStartMs).coerceAtLeast(0L)
            val t = (elapsed.toFloat() / animDurationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            // Smooth ease-in-out curve even when system ANIMATOR_DURATION_SCALE == 0
            val eased = t * t * (3f - 2f * t)
            if (holding) {
                progress = animStartProgress + (1f - animStartProgress) * eased
                invalidate()
                if (t >= 1f && !completed) {
                    completed = true
                    holding = false
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    onConfirmed?.invoke()
                } else if (holding) {
                    postOnAnimation(this)
                }
            } else {
                progress = animStartProgress * (1f - eased)
                invalidate()
                if (t < 1f && progress > 0.001f) {
                    postOnAnimation(this)
                } else {
                    progress = 0f
                    invalidate()
                }
            }
        }
    }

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
        removeCallbacks(frameTick)
        val reduced = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        } catch (_: Exception) {
            false
        }
        holding = true
        animStartMs = SystemClock.uptimeMillis()
        animStartProgress = progress
        animDurationMs = if (reduced) 1200L else holdDurationMs
        postOnAnimation(frameTick)
    }

    private fun cancelHold() {
        removeCallbacks(frameTick)
        holding = false
        if (progress <= 0.001f) {
            progress = 0f
            invalidate()
            return
        }
        animStartMs = SystemClock.uptimeMillis()
        animStartProgress = progress
        animDurationMs = 200L
        postOnAnimation(frameTick)
    }

    override fun onDetachedFromWindow() {
        holding = false
        removeCallbacks(frameTick)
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
