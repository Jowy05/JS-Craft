package dev.jowy05.jscraft.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

class PlayerAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var playerName: String = ""
    private val paint = Paint().apply { isAntiAlias = false }

    private val skinTones = intArrayOf(
        0xFFE4B48C.toInt(),
        0xFFD6A076.toInt(),
        0xFFF0C9A4.toInt(),
        0xFFC0865E.toInt(),
        0xFFE8BF99.toInt()
    )

    private val hairColors = intArrayOf(
        0xFF3A2416.toInt(),
        0xFFD4A359.toInt(),
        0xFFC55B27.toInt(),
        0xFF2B2638.toInt(),
        0xFF6B3E26.toInt(),
        0xFF8B4C39.toInt()
    )

    private val eyeColors = intArrayOf(
        0xFF3E6BC9.toInt(),
        0xFF3D9956.toInt(),
        0xFF4B3728.toInt(),
        0xFF7B57C9.toInt(),
        0xFF2E86AB.toInt()
    )

    fun setPlayerName(name: String) {
        playerName = name
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val cell = size / 8f
        val hash = abs(playerName.lowercase().hashCode())

        val skin = skinTones[hash % skinTones.size]
        val hair = hairColors[(hash / 7) % hairColors.size]
        val eye = eyeColors[(hash / 13) % eyeColors.size]
        val mouth = 0xFF8C5A3C.toInt()
        val white = 0xFFF4F4F4.toInt()

        // Base skin 8x8
        paint.color = skin
        canvas.drawRect(0f, 0f, size, size, paint)

        // Hair top (rows 0..1) + side bangs
        paint.color = hair
        canvas.drawRect(0f, 0f, size, cell * 2f, paint)
        canvas.drawRect(0f, cell * 2f, cell, cell * 4f, paint)
        canvas.drawRect(cell * 7f, cell * 2f, size, cell * 4f, paint)
        if ((hash / 19) % 2 == 0) {
            canvas.drawRect(cell, cell * 2f, cell * 2f, cell * 3f, paint)
            canvas.drawRect(cell * 6f, cell * 2f, cell * 7f, cell * 3f, paint)
        }

        // Eyes (row 4)
        paint.color = white
        canvas.drawRect(cell * 1f, cell * 4f, cell * 2f, cell * 5f, paint)
        canvas.drawRect(cell * 6f, cell * 4f, cell * 7f, cell * 5f, paint)
        paint.color = eye
        canvas.drawRect(cell * 2f, cell * 4f, cell * 3f, cell * 5f, paint)
        canvas.drawRect(cell * 5f, cell * 4f, cell * 6f, cell * 5f, paint)

        // Mouth / beard hint (rows 6..7)
        paint.color = mouth
        canvas.drawRect(cell * 3f, cell * 6f, cell * 5f, cell * 7f, paint)
    }
}
