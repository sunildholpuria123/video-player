package com.powerplayer.app.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Thin vertical meter used for the brightness / volume gestures.
 * The part above [normalMax] (volume boost) is drawn in the accent colour.
 */
class LevelBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var max = 100f
        set(v) { field = v; invalidate() }
    var normalMax = 100f
        set(v) { field = v; invalidate() }
    var value = 0f
        set(v) { field = v.coerceIn(0f, max); invalidate() }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val boost = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = com.powerplayer.app.ui.AppTheme.color(context, com.powerplayer.app.R.attr.ppAccent) }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = w / 2
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, track)
        canvas.save()
        canvas.clipPath(android.graphics.Path().apply { addRoundRect(rect, r, r, android.graphics.Path.Direction.CW) })
        val normalTop = h - h * (minOf(value, normalMax) / max)
        canvas.drawRect(0f, normalTop, w, h, fill)
        if (value > normalMax) {
            val boostTop = h - h * (value / max)
            canvas.drawRect(0f, boostTop, w, normalTop, boost)
        }
        canvas.restore()
    }
}
