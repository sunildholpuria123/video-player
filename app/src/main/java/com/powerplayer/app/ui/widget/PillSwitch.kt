package com.powerplayer.app.ui.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.powerplayer.app.R
import com.powerplayer.app.ui.AppTheme

/** The 44×26 switch from the Settings design: accent track when on, grey when off, white knob. */
class PillSwitch @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val onColor = AppTheme.color(context, R.attr.ppAccent)
    private val offColor = Color.parseColor("#52525B")
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rect = RectF()
    private var fraction = 0f

    var isChecked = false
        set(v) {
            if (field == v) return
            field = v
            ValueAnimator.ofFloat(fraction, if (v) 1f else 0f).apply {
                duration = 150
                addUpdateListener { fraction = it.animatedValue as Float; invalidate() }
            }.start()
        }

    fun setCheckedNow(v: Boolean) {
        isChecked = v
        fraction = if (v) 1f else 0f
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension((44 * d).toInt(), (26 * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val h = height.toFloat()
        rect.set(0f, 0f, width.toFloat(), h)
        track.color = ColorUtils.blendARGB(offColor, onColor, fraction)
        canvas.drawRoundRect(rect, h / 2, h / 2, track)
        val pad = 3 * d
        val r = (h - 2 * pad) / 2
        val x = pad + r + fraction * (width - 2 * pad - 2 * r)
        canvas.drawCircle(x, h / 2, r, knob)
    }
}
