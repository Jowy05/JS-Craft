package dev.jowy05.jscraft.ui.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import dev.jowy05.jscraft.core.SkinAvatarCache

class PlayerAvatarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var playerName: String = ""
    private var skinBitmap: Bitmap? = null
    private val paint = Paint().apply {
        isAntiAlias = false
        isFilterBitmap = false
    }
    private val dstRect = Rect()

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
        if (playerName == name && skinBitmap != null) return
        playerName = name
        skinBitmap = SkinAvatarCache.getCached(name)
        invalidate()
        if (skinBitmap == null && name.isNotBlank()) {
            val requested = name
            SkinAvatarCache.load(context, requested) { bmp ->
                if (bmp != null && playerName == requested) {
                    skinBitmap = bmp
                    invalidate()
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height)
        if (size <= 0) return

        val bmp = skinBitmap
        if (bmp != null && !bmp.isRecycled) {
            dstRect.set(0, 0, size, size)
            canvas.drawBitmap(bmp, null, dstRect, paint)
            return
        }

        // Procedural fallback while skin loads or if offline/unknown account
        val sz = size.toFloat()
        val cell = sz / 8f
        val hash = safeAvatarHash(playerName)

        val skin = skinTones[hash % skinTones.size]
        val hair = hairColors[(hash / 7) % hairColors.size]
        val eye = eyeColors[(hash / 13) % eyeColors.size]
        val mouth = 0xFF8C5A3C.toInt()
        val white = 0xFFF4F4F4.toInt()

        paint.color = skin
        canvas.drawRect(0f, 0f, sz, sz, paint)

        paint.color = hair
        canvas.drawRect(0f, 0f, sz, cell * 2f, paint)
        canvas.drawRect(0f, cell * 2f, cell, cell * 4f, paint)
        canvas.drawRect(cell * 7f, cell * 2f, sz, cell * 4f, paint)
        if ((hash / 19) % 2 == 0) {
            canvas.drawRect(cell, cell * 2f, cell * 2f, cell * 3f, paint)
            canvas.drawRect(cell * 6f, cell * 2f, cell * 7f, cell * 3f, paint)
        }

        paint.color = white
        canvas.drawRect(cell * 1f, cell * 4f, cell * 2f, cell * 5f, paint)
        canvas.drawRect(cell * 6f, cell * 4f, cell * 7f, cell * 5f, paint)
        paint.color = eye
        canvas.drawRect(cell * 2f, cell * 4f, cell * 3f, cell * 5f, paint)
        canvas.drawRect(cell * 5f, cell * 4f, cell * 6f, cell * 5f, paint)

        paint.color = mouth
        canvas.drawRect(cell * 3f, cell * 6f, cell * 5f, cell * 7f, paint)
    }

    companion object {
        fun safeAvatarHash(name: String): Int = name.lowercase().hashCode() and 0x7FFFFFFF
    }
}
