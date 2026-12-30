package com.powerplayer.app.ui

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.appcompat.app.AppCompatActivity

/** Android TV, TV boxes and remote controls. */
object Tv {
    /**
     * True on Android TV and on boxes that run ordinary Android. Those often claim to have a
     * touchscreen, but unlike every phone they have no motion sensor, so the picture can't turn.
     */
    fun isTv(context: Context): Boolean {
        val pm = context.packageManager
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) ||
            !pm.hasSystemFeature(PackageManager.FEATURE_SENSOR_ACCELEROMETER)
    }

    /**
     * On TVs everything is sized so that the screen is [HEIGHT_DP] dp high: about 1.2 times the
     * normal TV size, readable from the sofa. It goes by the real pixels, as many cheap boxes
     * report a wrong screen density and would show tiny or huge text.
     */
    fun sized(base: Context): Context {
        if (!isTv(base)) return base
        val metrics = base.resources.displayMetrics
        val height = minOf(metrics.widthPixels, metrics.heightPixels)
        if (height <= 0) return base
        val config = Configuration(base.resources.configuration)
        config.densityDpi = height * 160 / HEIGHT_DP
        config.screenWidthDp = metrics.widthPixels * 160 / config.densityDpi
        config.screenHeightDp = metrics.heightPixels * 160 / config.densityDpi
        config.smallestScreenWidthDp = minOf(config.screenWidthDp, config.screenHeightDp)
        return base.createConfigurationContext(config)
    }

    private const val HEIGHT_DP = 450

    fun isOk(keyCode: Int) = keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
        keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
}

/** Every screen of the app: bigger on TVs (see [Tv.sized]). */
abstract class BaseActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Tv.sized(newBase))
}

/** Limits a held arrow key to a few seeks a second. */
class KeyRepeat(private val everyMs: Long = 250) {
    private var last = 0L

    fun accept(event: KeyEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        if (event.repeatCount > 0 && now - last < everyMs) return false
        last = now
        return true
    }
}

/**
 * Draws a ring round whatever the remote or keyboard has selected, on top of any screen. It is
 * hidden while the screen is touched, so phones look the same as before.
 */
class FocusRing private constructor(private val activity: Activity) : Drawable(),
    ViewTreeObserver.OnPreDrawListener, ViewTreeObserver.OnGlobalLayoutListener {

    private val decor = activity.window.decorView as ViewGroup
    private val dp = activity.resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val now = Rect()

    override fun onPreDraw(): Boolean {
        val view = activity.currentFocus?.takeIf { !it.isInTouchMode && it.isShown }
        // A focused view that fills the screen is a list or page, not something to press.
        val show = view != null && view.getGlobalVisibleRect(now) && now.height() < decor.height * 0.7f
        if (show) {
            val gap = (2 * dp).toInt()
            // Rows without side padding (Settings): keep the ring off the first letter.
            val side = if (view is ViewGroup && view.paddingLeft < 6 * dp && now.width() > 5 * now.height()) (10 * dp).toInt() else gap
            now.inset(-side, -gap)
            now.intersect(0, 0, decor.width, decor.height)
        }
        else now.setEmpty()
        if (now != bounds) { bounds = now; decor.invalidate() }
        return true
    }

    /** Android 7: views with a click listener don't become reachable by remote on their own. */
    override fun onGlobalLayout() {
        if (Build.VERSION.SDK_INT < 26 && !decor.isInTouchMode) makeReachable(decor)
    }

    private fun makeReachable(view: View) {
        if (view.isClickable && !view.isFocusable && view.javaClass != View::class.java) view.isFocusable = true
        if (view is ViewGroup) for (i in 0 until view.childCount) makeReachable(view.getChildAt(i))
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        ring(canvas, 5 * dp, 0xB3000000.toInt())
        ring(canvas, 3 * dp, 0xFFFFFFFF.toInt())
    }

    private fun ring(canvas: Canvas, width: Float, color: Int) {
        val inset = 2.5f * dp
        // Square views here are round buttons.
        val round = kotlin.math.abs(bounds.width() - bounds.height()) < 4 * dp
        val radius = if (round) bounds.height() / 2f else minOf(14 * dp, bounds.height() / 2f)
        line.strokeWidth = width
        line.color = color
        canvas.drawRoundRect(
            bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset, radius, radius, line
        )
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(filter: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** Call once, after setContentView(). */
        fun attach(activity: Activity) {
            val ring = FocusRing(activity)
            ring.decor.overlay.add(ring)
            ring.decor.viewTreeObserver.addOnPreDrawListener(ring)
            ring.decor.viewTreeObserver.addOnGlobalLayoutListener(ring)
        }
    }
}
