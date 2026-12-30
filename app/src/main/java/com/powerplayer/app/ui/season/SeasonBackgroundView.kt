package com.powerplayer.app.ui.season

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Animated background for the current season, behind the library screens. The season follows the
 * phone's date and the theme changes every day (see [Season]).
 *
 * It draws about 20 frames a second and only while on screen. With battery saver on, or when the
 * user removed animations in Android's accessibility settings, it shows a still picture.
 *
 * Wide screens (TVs, a phone on its side) get a wide version of the scene, always still: it has
 * about four times as much to draw. It is painted once into a bitmap in the background, so that
 * moving through lists stays quick on weak TV boxes.
 */
class SeasonBackgroundView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val scenes = SeasonScenes()
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var season = Season.WINTER
    private var theme = 0
    private var moving = false
    private var nextCheck = 0L

    private val tick = Runnable { invalidate() }

    /** The painted wide scene and what it shows; the key is set as soon as painting starts. */
    private var picture: Bitmap? = null
    private var pictureKey = ""
    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pictureArea = Rect()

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

        if (width > height) { drawWide(canvas); return }

        // Fill the view, keeping the picture's shape (like centerCrop).
        val scale = max(width / SeasonScenes.BASE_W, height / SeasonScenes.H).toFloat()
        canvas.save()
        canvas.translate((width - SeasonScenes.BASE_W.toFloat() * scale) / 2, (height - SeasonScenes.H.toFloat() * scale) / 2)
        canvas.scale(scale, scale)
        scenes.draw(canvas, season, theme, START + if (moving) now % LOOP_MS / 1000.0 else 0.0, dim = true)
        canvas.restore()

        removeCallbacks(tick)
        // While still, look again now and then: a new day, or battery saver switched off.
        if (windowVisibility == VISIBLE) postDelayed(tick, if (moving) FRAME_MS else 30_000)
    }

    private fun drawWide(canvas: Canvas) {
        val key = "$season $theme $width $height"
        if (key != pictureKey) { pictureKey = key; paintWide(key, season, theme, width, height) }
        picture?.let {
            pictureArea.set(0, 0, width, height)
            canvas.drawBitmap(it, null, pictureArea, picturePaint)
        }
        removeCallbacks(tick)
        if (windowVisibility == VISIBLE) postDelayed(tick, 30_000)
    }

    /** Uses its own [SeasonScenes], because this runs next to the drawing of the screen. */
    private fun paintWide(key: String, season: Season, theme: Int, w: Int, h: Int) {
        thread(name = "season-picture") {
            val scale = min(1f, 720f / h) // sharper is wasted on soft shapes behind text
            val bitmap = runCatching {
                Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888).also {
                    val canvas = Canvas(it)
                    val unit = (it.height / SeasonScenes.H).toFloat()
                    canvas.scale(unit, unit)
                    SeasonScenes().draw(canvas, season, theme, START, dim = true, frameWidth = it.width / unit.toDouble())
                }
            }.getOrNull() ?: return@thread
            post { if (key == pictureKey) { picture = bitmap; invalidate() } }
        }
    }

    private fun check() {
        val today = Calendar.getInstance()
        season = Season.of(today)
        theme = Season.themeOf(today.timeInMillis)
        moving = !power.isPowerSaveMode && animationsOn()
    }

    private fun animationsOn() = if (Build.VERSION.SDK_INT >= 26) ValueAnimator.areAnimatorsEnabled()
    else Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

    private companion object {
        const val FRAME_MS = 50L
        const val START = 12.6
        const val LOOP_MS = 6 * 60 * 60 * 1000L
    }
}
