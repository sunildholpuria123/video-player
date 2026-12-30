package com.powerplayer.app.ui.season

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import com.powerplayer.app.ui.Tv
import java.util.Calendar
import kotlin.math.max

/**
 * Animated background for the current season, behind the library screens. The season follows the
 * phone's date and the theme changes every day (see [Season]).
 *
 * It draws about 20 frames a second and only while on screen. With battery saver on, or when the
 * user removed animations in Android's accessibility settings, it shows a still picture.
 */
class SeasonBackgroundView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val scenes = SeasonScenes()
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val tv = Tv.isTv(context)
    private var season = Season.WINTER
    private var theme = 0
    private var moving = false
    private var nextCheck = 0L

    private val tick = Runnable { invalidate() }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        removeCallbacks(tick)
        if (visibility == VISIBLE) { nextCheck = 0; invalidate() }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        val now = SystemClock.uptimeMillis()
        if (now >= nextCheck) { check(); nextCheck = now + 5_000 }

        // Fill the view, keeping the picture's shape (like centerCrop).
        val scale = max(width / SeasonScenes.W, height / SeasonScenes.H).toFloat()
        canvas.save()
        canvas.translate((width - SeasonScenes.W.toFloat() * scale) / 2, (height - SeasonScenes.H.toFloat() * scale) / 2)
        canvas.scale(scale, scale)
        scenes.draw(canvas, season, theme, START + if (moving) now % LOOP_MS / 1000.0 else 0.0, dim = true)
        canvas.restore()

        removeCallbacks(tick)
        // While still, look again now and then: a new day, or battery saver switched off.
        if (windowVisibility == VISIBLE) postDelayed(tick, if (moving) FRAME_MS else 30_000)
    }

    private fun check() {
        val today = Calendar.getInstance()
        season = Season.of(today)
        theme = Season.themeOf(today.timeInMillis)
        // TV boxes have weak graphics chips: a still picture keeps the remote quick there.
        moving = !tv && !power.isPowerSaveMode && animationsOn()
    }

    private fun animationsOn() = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
    else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

    private companion object {
        const val FRAME_MS = 50L
        const val START = 12.6
        const val LOOP_MS = 6 * 60 * 60 * 1000L
    }
}
