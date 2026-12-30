package com.powerplayer.app.ui.season

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws the 24 season backgrounds from the design canvas on a 390 × 844 frame, or a wider one for
 * TVs. Every scene is a pure function of time, so any moment can be drawn on its own and nothing
 * has to be simulated.
 *
 * Wide frames keep every object's size. Skies, hills and fields run on by themselves; [many]
 * scales the number of particles and plants; single objects are placed with [sx] (same relative
 * place), [mid] or [right] (moved as a group). At the phone width all of these change nothing.
 */
class SeasonScenes {

    private lateinit var c: Canvas
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()
    private var scene = 0
    /** Frame width; [BASE_W] on phones. */
    private var W = BASE_W
    private val spread get() = W / BASE_W
    private val wide get() = W > BASE_W
    private val mid get() = (W - BASE_W) / 2
    private val right get() = W - BASE_W
    /** How many phone-wide tiles cover the frame. */
    private val tiles get() = ceil(spread - 0.01).toInt()
    private fun many(n: Int) = (n * spread).roundToInt()
    private fun sx(x: Double) = x * spread
    private val skies = HashMap<Int, Shader>()
    private val glows = HashMap<Int, Shader>()
    private val bands = HashMap<Int, Shader>()

    /**
     * @param t seconds
     * @param dim adds the dark layer that keeps text on top readable
     * @param frameWidth width of the frame when its height is [H]
     */
    fun draw(canvas: Canvas, season: Season, theme: Int, t: Double, dim: Boolean, frameWidth: Double = BASE_W) {
        c = canvas
        W = frameWidth
        scene = season.ordinal * Season.THEMES + theme
        when (scene) {
            0 -> snowfall(t); 1 -> foggyMorning(t); 2 -> kites(t)
            3 -> bonfire(t); 4 -> pineStars(t); 5 -> mustard(t)
            6 -> dunes(t); 7 -> mango(t); 8 -> gulmohar(t)
            9 -> beach(t); 10 -> holi(t); 11 -> fireflies(t)
            12 -> cityRain(t); 13 -> thunder(t); 14 -> lotus(t)
            15 -> mistyHills(t); 16 -> rainOnGlass(t); 17 -> paperBoats(t)
            18 -> diyas(t); 19 -> fireworks(t); 20 -> lanterns(t)
            21 -> kaash(t); 22 -> harvestMoon(t); else -> fallingLeaves(t)
        }
        if (dim) box(0.0, 0.0, W, H, rgba(0x0A0A0E, VEIL[scene]))
    }

    // ------------------------------------------------------------------ drawing helpers

    private fun rgb(k: Int) = k or 0xFF000000.toInt()
    private fun rgba(k: Int, a: Double) = ((a.coerceIn(0.0, 1.0) * 255).roundToInt() shl 24) or k
    private fun wrap(v: Double, n: Double) = ((v % n) + n) % n

    private fun sky(vararg stops: Pair<Double, Int>) {
        fill.shader = skies.getOrPut(scene) { linear(0.0, 0.0, 0.0, H, *stops) }
        fill.alpha = 255
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), fill)
        fill.shader = null
    }

    /** Stops carry full ARGB colours. */
    private fun linear(x0: Double, y0: Double, x1: Double, y1: Double, vararg stops: Pair<Double, Int>) = LinearGradient(
        x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(),
        IntArray(stops.size) { stops[it].second }, FloatArray(stops.size) { stops[it].first.toFloat() }, Shader.TileMode.CLAMP
    )

    private inline fun shaded(shader: Shader, draw: () -> Unit) {
        fill.shader = shader; fill.alpha = 255; draw(); fill.shader = null
    }

    /** Soft light. One gradient per colour is kept and scaled, so nothing is created per frame. */
    private fun glow(x: Double, y: Double, r: Double, k: Int, a: Double) {
        val alpha = (a.coerceIn(0.0, 1.0) * 255).roundToInt()
        if (alpha == 0 || r <= 0) return
        fill.shader = glows.getOrPut(k) {
            RadialGradient(0f, 0f, 100f, intArrayOf(rgb(k), rgba(k, 0.35), k), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        }
        fill.color = 0xFF000000.toInt(); fill.alpha = alpha
        c.save(); c.translate(x.toFloat(), y.toFloat()); c.scale((r / 100).toFloat(), (r / 100).toFloat())
        c.drawCircle(0f, 0f, 100f, fill)
        c.restore(); fill.shader = null
    }

    private fun disc(x: Double, y: Double, r: Double, k: Int) {
        if (r <= 0) return
        fill.color = k; c.drawCircle(x.toFloat(), y.toFloat(), r.toFloat(), fill)
    }

    private fun oval(x: Double, y: Double, a: Double, b: Double, k: Int, rot: Double = 0.0) {
        fill.color = k
        rect.set((x - a).toFloat(), (y - b).toFloat(), (x + a).toFloat(), (y + b).toFloat())
        if (rot == 0.0) { c.drawOval(rect, fill); return }
        c.save(); c.rotate(deg(rot), x.toFloat(), y.toFloat()); c.drawOval(rect, fill); c.restore()
    }

    private fun ring(x: Double, y: Double, a: Double, b: Double, k: Int, w: Double) {
        pen.color = k; pen.strokeWidth = w.toFloat()
        rect.set((x - a).toFloat(), (y - b).toFloat(), (x + a).toFloat(), (y + b).toFloat())
        c.drawOval(rect, pen)
    }

    private fun box(x: Double, y: Double, w: Double, h: Double, k: Int) {
        fill.color = k; c.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), fill)
    }

    private fun line(x1: Double, y1: Double, x2: Double, y2: Double, k: Int, w: Double) {
        pen.color = k; pen.strokeWidth = w.toFloat()
        c.drawLine(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), pen)
    }

    private fun move(x: Double, y: Double) = path.moveTo(x.toFloat(), y.toFloat())
    private fun to(x: Double, y: Double) = path.lineTo(x.toFloat(), y.toFloat())
    private fun curve(a: Double, b: Double, x: Double, y: Double) = path.quadTo(a.toFloat(), b.toFloat(), x.toFloat(), y.toFloat())
    private fun cubic(a: Double, b: Double, d: Double, e: Double, x: Double, y: Double) =
        path.cubicTo(a.toFloat(), b.toFloat(), d.toFloat(), e.toFloat(), x.toFloat(), y.toFloat())

    private inline fun filled(k: Int, build: () -> Unit) {
        path.rewind(); build(); path.close(); fill.color = k; c.drawPath(path, fill)
    }

    private inline fun stroked(k: Int, w: Double, build: () -> Unit) {
        path.rewind(); build(); pen.color = k; pen.strokeWidth = w.toFloat(); c.drawPath(path, pen)
    }

    private fun poly(k: Int, vararg p: Double) = filled(k) {
        for (i in p.indices step 2) if (i == 0) move(p[0], p[1]) else to(p[i], p[i + 1])
    }

    private inline fun shifted(dx: Double, draw: () -> Unit) {
        c.save(); c.translate(dx.toFloat(), 0f); draw(); c.restore()
    }

    private fun deg(rad: Double) = (rad * 180 / PI).toFloat()

    private inline fun at(x: Double, y: Double, rot: Double, s: Double, draw: () -> Unit) {
        c.save(); c.translate(x.toFloat(), y.toFloat()); c.rotate(deg(rot)); c.scale(s.toFloat(), s.toFloat())
        draw(); c.restore()
    }

    private fun hillY(x: Double, y: Double, amp: Double, f: Double, p: Double) =
        y + sin(x * f + p) * amp + sin(x * f * 2.3 + p * 1.7) * amp * 0.35

    /** Smooth hill line, filled to the bottom. */
    private fun hill(y: Double, amp: Double, f: Double, p: Double, k: Int) = filled(rgb(k)) {
        move(0.0, H)
        var x = 0.0
        while (x <= W) { to(x, hillY(x, y, amp, f, p)); x += 6 }
        to(W, H)
    }

    private fun peak(x: Double, y: Double, w: Double, base: Double, k: Int, snow: Int) {
        poly(rgb(k), x - w, base, x, y, x + w, base)
        val h = (base - y) * 0.3
        val s = w * 0.3
        poly(rgb(snow), x, y, x + s, y + h, x + s * 0.45, y + h * 0.78, x + s * 0.1, y + h * 1.12, x - s * 0.35, y + h * 0.75, x - s, y + h)
    }

    private fun stars(t: Double, n: Int, maxY: Double, seed: Int) {
        val r = SeasonRandom(seed)
        for (i in 0 until many(n)) {
            val x = r.next() * W; val y = r.next() * maxY
            val s = 0.5 + r.next() * 1.1; val p = r.next() * TAU; val v = 0.6 + r.next() * 1.4
            disc(x, y, s, rgba(WHITE, 0.35 + 0.4 * (0.5 + 0.5 * sin(t * v + p))))
        }
    }

    /** [n] particles moving at vx/vy and wrapping round the frame; k = size/speed, p = phase, q = random. */
    private inline fun drift(
        t: Double, n: Int, seed: Int, vx: Double, vy: Double,
        draw: (x: Double, y: Double, k: Double, p: Double, q: Double, i: Int) -> Unit,
    ) {
        val r = SeasonRandom(seed)
        val m = 30.0
        for (i in 0 until many(n)) {
            val x0 = r.next() * (W + 2 * m); val y0 = r.next() * (H + 2 * m)
            val k = 0.55 + r.next() * 0.9; val p = r.next() * TAU; val q = r.next()
            draw(wrap(x0 + vx * k * t, W + 2 * m) - m, wrap(y0 + vy * k * t, H + 2 * m) - m, k, p, q, i)
        }
    }

    private fun cloud(x: Double, y: Double, s: Double, k: Int, a: Double) {
        path.rewind()
        for (i in CLOUD.indices step 3) {
            val rx = CLOUD[i + 2] * s * 1.25; val ry = CLOUD[i + 2] * s * 0.8
            val cx = x + CLOUD[i] * s; val cy = y + CLOUD[i + 1] * s
            rect.set((cx - rx).toFloat(), (cy - ry).toFloat(), (cx + rx).toFloat(), (cy + ry).toFloat())
            path.addOval(rect, Path.Direction.CW)
        }
        fill.color = rgba(k, a); c.drawPath(path, fill)
    }

    private fun fog(t: Double, y: Double, h: Double, k: Int, a: Double, v: Double, p: Double) {
        for (i in 0 until ((W + 380) / 190).toInt()) {
            c.save()
            c.translate((wrap(i * 190 + t * v + p, W + 380) - 190).toFloat(), (y + sin(t * 0.2 + i) * 8).toFloat())
            c.scale(2.6f, 1f); glow(0.0, 0.0, h, k, a); c.restore()
        }
    }

    private fun rain(t: Double, n: Int, seed: Int, len: Double, speed: Double, slant: Double, a: Double, w: Double = 1.1) =
        drift(t, n, seed, slant * speed, speed) { x, y, k, _, _, _ ->
            line(x, y, x - slant * len * k, y - len * k, rgba(0xC8DCF0, a * k), w * k)
        }

    private fun pine(x: Double, y: Double, h: Double, k: Int) {
        for (i in 0 until 4) {
            val w = h * (0.16 + i * 0.065); val top = y - h + i * h * 0.2
            poly(rgb(k), x, top, x + w, top + h * 0.36, x - w, top + h * 0.36)
        }
        box(x - h * 0.03, y - h * 0.1, h * 0.06, h * 0.14, rgb(k))
    }

    private fun palm(x: Double, y: Double, h: Double, lean: Double, t: Double, k: Int) {
        val tx = x + lean; val ty = y - h
        stroked(rgb(k), 8.0) { move(x, y); curve(x + lean * 0.2, y - h * 0.6, tx, ty) }
        for (i in 0 until 8) {
            val a = -2.9 + i * 0.37 + sin(t * 0.9 + i) * 0.05
            val l = h * 0.4; val ex = tx + cos(a) * l; val ey = ty + sin(a) * l * 0.55 + l * 0.34
            filled(rgb(k)) {
                move(tx, ty)
                curve(tx + cos(a) * l * 0.6, ty + sin(a) * l * 0.8 - 8, ex, ey)
                curve(tx + cos(a) * l * 0.5, ty + sin(a) * l * 0.55 + 7, tx, ty)
            }
        }
    }

    private fun leaf(l: Double, w: Double, k: Int) = filled(rgb(k)) {
        move(0.0, 0.0); curve(w, l * 0.4, 0.0, l); curve(-w, l * 0.4, 0.0, 0.0)
    }

    private fun s(p: Double, k: Int) = p to rgb(k)

    // ------------------------------------------------------------------ winter

    private fun snowfall(t: Double) {
        sky(s(0.0, 0x0B1730), s(0.55, 0x24406B), s(1.0, 0x5E7FA6))
        stars(t, 50, 330.0, 1)
        glow(sx(300.0), 130.0, 120.0, 0xD6E4FF, 0.4); disc(sx(300.0), 130.0, 24.0, rgb(0xEAF1FF))
        for (k in 0 until tiles) shifted(k * 390.0) {
            val up = k * 53 % 90.0 // so the ranges don't repeat
            peak(70.0, 400.0 + up, 190.0, 700.0, 0x2F4C78, 0xC9DAF2); peak(230.0, 340.0 + up, 230.0, 700.0, 0x2F4C78, 0xC9DAF2); peak(370.0, 420.0 - up, 170.0, 700.0, 0x2F4C78, 0xC9DAF2)
        }
        for (k in 0 until tiles) shifted(k * 390.0) {
            val up = k * 37 % 60.0
            peak(10.0, 520.0 + up, 170.0, 760.0, 0x1E3459, 0x9DB6D8); peak(170.0, 500.0 - up, 180.0, 760.0, 0x1E3459, 0x9DB6D8); peak(330.0, 530.0 + up, 190.0, 760.0, 0x1E3459, 0x9DB6D8)
        }
        hill(700.0, 16.0, 0.013, 1.0, 0xB9CCE6); hill(752.0, 12.0, 0.017, 3.0, 0xDCE7F6)
        for (k in 0 until tiles) shifted(k * 390.0 + k % 2 * 60) {
            pine(44.0, 742.0, 84.0, 0x17294A); pine(84.0, 752.0, 60.0, 0x17294A); pine(330.0, 748.0, 96.0, 0x17294A); pine(292.0, 756.0, 64.0, 0x17294A)
        }
        drift(t, 90, 4, 7.0, 42.0) { x, y, k, p, _, _ -> disc(x + sin(t * 0.8 + p) * 10, y, 1 + k * 1.5, rgba(WHITE, 0.35 + k * 0.35)) }
    }

    private fun foggyMorning(t: Double) {
        sky(s(0.0, 0x4F6076), s(0.5, 0x94948F), s(1.0, 0x6B6558))
        glow(sx(260.0), 290.0, 190.0, 0xFFE2B2, 0.55); disc(sx(260.0), 290.0, 30.0, rgba(0xFFECCC, 0.9))
        hill(520.0, 14.0, 0.012, 2.0, 0x7C8083)
        for (n in 0 until 3 * tiles) {
            val i = n % 3; val x = TREES[i * 2] + n / 3 * 430; val y = TREES[i * 2 + 1]
            box(x - 2, y - 40, 4.0, 50.0, rgb(0x6A6F73)); oval(x, y - 56, 30.0 - i * 4, 32.0, rgb(0x6A6F73))
        }
        fog(t, 540.0, 90.0, 0xDEDED8, 0.55, 9.0, 0.0)
        hill(620.0, 10.0, 0.016, 5.0, 0x55574F)
        val dark = rgb(0x3E4039)
        shifted(right * 0.8) {
        box(300.0, 470.0, 5.0, 290.0, dark)
        oval(302.0, 470.0, 34.0, 30.0, dark); oval(276.0, 490.0, 34.0, 30.0, dark); oval(326.0, 480.0, 34.0, 30.0, dark); oval(304.0, 444.0, 34.0, 30.0, dark)
        }
        fog(t, 650.0, 100.0, 0xD6D4CA, 0.5, -13.0, 120.0)
        hill(740.0, 8.0, 0.02, 1.0, 0x33352D)
        fog(t, 770.0, 70.0, 0xC8C6BC, 0.35, 17.0, 60.0)
        for (i in 0 until 5) {
            val x = wrap(t * 16 + i * 26 + mid, W + 200) - 100
            val y = 210 + (if (i % 2 == 1) i * 9 else -i * 4) + sin(t + i) * 4
            val f = sin(t * 5 + i) * 5
            stroked(rgba(0x30343A, 0.7), 1.8) { move(x - 9, y - f); curve(x - 4, y - 3, x, y); curve(x + 4, y - 3, x + 9, y - f) }
        }
    }

    private fun kites(t: Double) {
        sky(s(0.0, 0x27336B), s(0.5, 0xB4577A), s(0.8, 0xF0965C), s(1.0, 0x7A3B45))
        glow(sx(110.0), 610.0, 220.0, 0xFFCE82, 0.6); disc(sx(110.0), 610.0, 34.0, rgb(0xFFE0A3))
        cloud(sx(300.0) + sin(t * 0.05) * 20, 190.0, 0.8, 0xFFBEBE, 0.16); cloud(sx(70.0) + sin(t * 0.04) * 20, 330.0, 1.0, 0xFFBEAA, 0.14)
        for (n in 0 until if (wide) 10 else 5) {
            val i = n % 5; val far = n / 5
            val a = rgb(KITE_COLORS[i * 2]); val b = rgb(KITE_COLORS[i * 2 + 1])
            val x = wrap(sx(KITES[i * 3]) + far * W * 0.43, W) + sin(t * 0.7 + i * 2) * 18; val y = KITES[i * 3 + 1] + far * 70 + cos(t * 0.9 + i) * 12
            stroked(rgba(WHITE, 0.3), 0.8) { move(x, y); curve(x + 10, y + 200, if (wide) x + 120 - i * 50 else 60.0 + i * 66, 740.0) }
            at(x, y, 0.35 * sin(t * 0.8 + i) + (if (i % 2 == 1) 0.25 else -0.2), KITES[i * 3 + 2] * (1 - far * 0.25)) {
                poly(a, 0.0, -34.0, 28.0, 0.0, 0.0, 34.0, -28.0, 0.0)
                poly(b, 0.0, -34.0, 28.0, 0.0, 0.0, 0.0); poly(b, 0.0, 34.0, -28.0, 0.0, 0.0, 0.0)
                line(0.0, -34.0, 0.0, 34.0, rgba(0, 0.25), 1.0)
                poly(a, 0.0, 32.0, 9.0, 48.0, -9.0, 48.0)
                for (j in 1 until 5) disc(sin(t * 3 + j + i) * 4, 48.0 + j * 9, 2.0, b)
            }
        }
        val r = SeasonRandom(9)
        var x = -10.0
        while (x < W) {
            val w = 34 + r.next() * 40; val h = 56 + r.next() * 70
            box(x, H - h, w + 1, h, rgb(0x2A1730))
            if (r.next() > 0.5) box(x + w * 0.3, H - h - 14, 14.0, 16.0, rgb(0x2A1730))
            if (r.next() > 0.4) box(x + w * 0.35, H - h + 18, 7.0, 9.0, rgba(0xFFC878, 0.65))
            x += w
        }
    }

    private fun bonfire(t: Double) {
        sky(s(0.0, 0x0A0D1F), s(0.65, 0x1C1A33), s(1.0, 0x2B1620))
        stars(t, 90, 520.0, 6)
        hill(640.0, 12.0, 0.012, 1.0, 0x120F1E)
        val f = 0.85 + 0.1 * sin(t * 7) + 0.05 * sin(t * 13)
        glow(195 + mid, 700.0, 330.0, 0xFF8228, 0.5 * f)
        hill(730.0, 6.0, 0.014, 4.0, 0x1A0E12)
        glow(195 + mid, 740.0, 150.0, 0xFFAA46, 0.45 * f)
        shifted(mid) {
        for (i in LOGS.indices step 2) at(195 + LOGS[i] * 0.4, 752.0, LOGS[i + 1], 1.0) { box(-52.0, -7.0, 104.0, 13.0, rgb(0x4A2614)) }
        for (i in 0 until 4) {
            val w = FLAMES[i * 2]; val sw = sin(t * (5 + i) + i) * 7
            val h = FLAMES[i * 2 + 1] * (0.92 + 0.1 * sin(t * 6 + i * 2))
            filled(rgb(FLAME_COLORS[i])) {
                move(195 - w, 744.0)
                curve(195 - w * 1.15, 744 - h * 0.45, 195 - w * 0.35 + sw, 744 - h * 0.62)
                curve(195 - w * 0.1, 744 - h * 0.8, 195 + sw, 744 - h)
                curve(195 + w * 0.25, 744 - h * 0.7, 195 + w * 0.5 + sw * 0.5, 744 - h * 0.55)
                curve(195 + w * 1.2, 744 - h * 0.4, 195 + w, 744.0)
            }
        }
        val r = SeasonRandom(3)
        for (i in 0 until 46) {
            val start = r.next()
            val p = wrap(start + t * (0.06 + r.next() * 0.08), 1.0); val sp = (r.next() - 0.5) * 90
            disc(195 + sp * (0.3 + p * 1.9) + sin(t * 2 + i) * 10 * p, 700 - p * 640, 2.2 * (1 - p * 0.6), rgba(0xFFAA50, (1 - p) * 0.95))
        }
        }
    }

    private fun pineStars(t: Double) {
        sky(s(0.0, 0x060B1E), s(0.6, 0x123049), s(1.0, 0x2D6A73))
        for (b in 0 until 3) {
            val k = AURORA[b]
            fill.shader = bands.getOrPut(k) {
                LinearGradient(0f, 0f, 0f, 100f, intArrayOf(k, rgba(k, 0.17), k), floatArrayOf(0f, 0.8f, 1f), Shader.TileMode.CLAMP)
            }
            fill.alpha = 255
            var x = 0.0
            while (x < W) {
                val y = 210 + b * 46 + sin(x * 0.012 + t * 0.25 + b) * 38 + sin(x * 0.03 - t * 0.18) * 12
                val h = 120 + 40 * sin(x * 0.02 + t * 0.4 + b * 2)
                c.save(); c.translate(x.toFloat(), (y - h).toFloat()); c.scale(1f, ((h + 20) / 100).toFloat())
                c.drawRect(0f, 0f, 5f, 100f, fill); c.restore()
                x += 5
            }
            fill.shader = null
        }
        stars(t, 110, 560.0, 12)
        val p = wrap(t, 7.0) / 0.9
        if (p < 1) {
            val x = sx(60.0) + p * 230; val y = 110 + p * 100
            pen.shader = linear(x, y, x - 70, y - 30, 0.0 to rgba(WHITE, 0.9 * (1 - p)), 1.0 to WHITE)
            line(x, y, x - 70, y - 30, rgb(WHITE), 2.0); pen.shader = null
        }
        hill(640.0, 20.0, 0.011, 2.0, 0x16384A)
        var r = SeasonRandom(5)
        for (i in 0 until many(15)) pine(i * 28 + r.next() * 12, 690 + r.next() * 16, 90 + r.next() * 60, 0x0F2A3A)
        hill(690.0, 10.0, 0.013, 4.0, 0x0F2A3A)
        r = SeasonRandom(8)
        for (i in 0 until many(9)) pine(i * 50 + r.next() * 18 - 10, 800 + r.next() * 20, 150 + r.next() * 80, 0x07161F)
        hill(790.0, 8.0, 0.02, 1.0, 0x07161F)
    }

    private fun mustard(t: Double) {
        sky(s(0.0, 0x355C7D), s(0.5, 0x9DB4B8), s(0.64, 0xE8D9A0), s(1.0, 0x8A6A12))
        glow(sx(90.0), 420.0, 200.0, 0xFFF0BE, 0.6); disc(sx(90.0), 420.0, 26.0, rgb(0xFFF3CF))
        cloud(wrap(t * 5 + mid, W + 230) - 110, 190.0, 0.9, WHITE, 0.2); cloud(wrap(t * 3 + sx(300.0), W + 230) - 110, 280.0, 0.7, WHITE, 0.16)
        hill(520.0, 8.0, 0.02, 1.0, 0x6C8570); hill(545.0, 6.0, 0.014, 3.0, 0xB8961F)
        val r = SeasonRandom(2)
        for (row in 0 until 9) {
            val y = 566 + row * row * 3.6 + row * 6; val s = 0.35 + row * 0.13
            val n = many(floor(46 - row * 3.4 + 0.5).toInt())
            hill(y + 4, 3.0, 0.02, row.toDouble(), if (row % 2 == 0) 0xA98618 else 0x96780F)
            val k = rgb(if (row % 2 == 1) 0xF6CF2E else 0xFFE05A)
            for (i in 0 until n) {
                val x = (i + r.next()) * W / n; val sw = sin(t * 1.2 + x * 0.02 + row) * 7 * s; val h = (26 + r.next() * 16) * s
                line(x, y + 24 * s, x + sw, y - h, rgb(0x4F6B22), 1.5 * s)
                for (j in PETALS.indices step 2) disc(x + sw + PETALS[j] * s, y - h + PETALS[j + 1] * s, 3 * s, k)
            }
        }
    }

    // ------------------------------------------------------------------ summer

    private fun dunes(t: Double) {
        sky(s(0.0, 0x5B2A4E), s(0.4, 0xD0603F), s(0.62, 0xF6B25E), s(1.0, 0x8C4A22))
        glow(sx(250.0), 400.0, 260.0, 0xFFE096, 0.6); disc(sx(250.0), 400.0, 46.0, rgb(0xFFE9B5))
        hill(540.0, 18.0, 0.011, 1.0, 0xC9763C); hill(600.0, 26.0, 0.009, 3.4, 0xA9592B)
        val k = rgb(0x5A2A1A)
        for (i in 0 until 3) {
            val x = wrap(t * 5 + i * 52 + mid, W + 260) - 130
            at(x, hillY(x, 600.0, 26.0, 0.009, 3.4) + sin(t * 3 + i), 0.0, 0.62) {
                oval(0.0, -30.0, 24.0, 11.0, k); oval(-2.0, -42.0, 11.0, 10.0, k)
                stroked(k, 7.0) { move(20.0, -32.0); curve(38.0, -24.0, 38.0, -54.0) }
                oval(44.0, -56.0, 9.0, 5.0, k)
                for (j in LEGS.indices) line(LEGS[j], -24.0, LEGS[j] + sin(t * 3 + j * 1.8 + i) * 5, 2.0, k, 4.0)
            }
        }
        hill(680.0, 24.0, 0.012, 5.0, 0x7E3E1E); hill(765.0, 18.0, 0.01, 2.0, 0x52260F)
        drift(t, 70, 5, 60.0, 3.0) { x, y, z, p, _, _ ->
            if (y > 430) { val yy = y + sin(t + p) * 4; line(x, yy, x - 14 * z, yy, rgba(0xFFDCAA, 0.22 * z), 1.2) }
        }
    }

    private fun mango(t: Double) {
        sky(s(0.0, 0x1E5B4A), s(0.5, 0x5F9A4C), s(1.0, 0xC9A83E))
        glow(sx(330.0), 60.0, 340.0, 0xFFF0A0, 0.55)
        drift(t, 26, 9, 4.0, -5.0) { x, y, k, p, _, _ -> disc(x, y, 10 + k * 16, rgba(0xFFFABE, 0.05 + 0.04 * sin(t * 0.6 + p))) }
        mangoBranch(t)
        // Wide: a second branch reaches in from the right.
        if (wide) { c.save(); c.translate(W.toFloat(), 0f); c.scale(-1f, 1f); mangoBranch(t + 1); c.restore() }
        hill(770.0, 10.0, 0.014, 2.0, 0x3C6B2C); hill(806.0, 8.0, 0.02, 4.0, 0x28501F)
        drift(t, 7, 21, 9.0, 26.0) { x, y, _, p, _, _ -> at(x, y, t * 0.8 + p, 0.45) { leaf(60.0, 15.0, 0x4E9A45) } }
    }

    private fun mangoBranch(t: Double) {
        stroked(rgb(0x3B2414), 15.0) { move(-10.0, 60.0); curve(150.0, 40.0, 270.0, 130.0) }
        stroked(rgb(0x3B2414), 8.0) { move(130.0, 66.0); curve(210.0, 30.0, 400.0, 60.0) }
        val r = SeasonRandom(14)
        for (i in 0 until 46) {
            val u = r.next(); val top = r.next() > 0.5
            val x = if (top) 130 + u * 270 else u * 280
            val y = if (top) 66 - 30 * sin(u * 3) else 60 - 20 * u + 90 * u * u
            val rot = (r.next() - 0.5) * 1.9 + sin(t * 0.9 + i) * 0.07
            at(x, y, rot, 0.8 + r.next() * 0.5) { leaf(74.0, 17.0, MANGO_LEAVES[i % 3]); line(0.0, 4.0, 0.0, 62.0, rgba(0xD2F0AA, 0.28), 1.0) }
        }
        for (i in 0 until 9) at(236.0 + i * 5, 106.0 + i * 4, -1.3 + i * 0.28 + sin(t * 0.9 + i) * 0.07, 1.0) { leaf(72.0, 16.0, MANGO_LEAVES[i % 3]) }
        val skin = bands.getOrPut(1) { linear(-24.0, 0.0, 26.0, 66.0, s(0.0, 0xFFD54A), s(0.6, 0xF79A2A), s(1.0, 0xD9502B)) }
        for (i in 0 until 6) {
            val l = MANGOES[i * 4 + 2]
            at(MANGOES[i * 4], MANGOES[i * 4 + 1], sin(t * 0.8 + i * 1.3) * 0.07, 1.0) {
                line(0.0, 0.0, 0.0, l, rgb(0x5B7A2A), 2.4)
                at(0.0, l, 0.12, MANGOES[i * 4 + 3]) {
                    path.rewind(); move(0.0, 0.0); cubic(34.0, 0.0, 36.0, 44.0, 10.0, 64.0); cubic(-2.0, 72.0, -26.0, 58.0, -27.0, 34.0); cubic(-28.0, 12.0, -16.0, 0.0, 0.0, 0.0)
                    fill.color = 0xFF000000.toInt(); shaded(skin) { c.drawPath(path, fill) }
                    oval(-11.0, 22.0, 4.5, 11.0, rgba(WHITE, 0.35), 0.3)
                }
            }
        }
    }

    private fun branch(x: Double, y: Double, a: Double, l: Double, w: Double) {
        if (w < 1.4) return
        val x2 = x + cos(a) * l; val y2 = y + sin(a) * l
        line(x, y, x2, y2, rgb(0x2C1622), w)
        branch(x2, y2, a - 0.42, l * 0.76, w * 0.66); branch(x2, y2, a + 0.38, l * 0.78, w * 0.66)
    }

    private fun gulmohar(t: Double) {
        sky(s(0.0, 0x3B2B63), s(0.5, 0xC65C63), s(1.0, 0xF2A968))
        glow(sx(80.0), 520.0, 280.0, 0xFFD696, 0.45)
        hill(690.0, 14.0, 0.012, 1.0, 0x7A3A4C)
        val r = SeasonRandom(31)
        shifted(right * 0.85) {
        branch(320.0, 860.0, -1.68, 150.0, 24.0)
        for (i in 0 until 420) {
            val a = r.next() * TAU; val d = sqrt(r.next())
            disc(262 + cos(a) * d * 268, 462 + sin(a) * d * 142 + sin(t * 0.8 + i) * 1.8, 7 + r.next() * 9, rgb(GULMOHAR[i % 4]))
        }
        for (i in 0 until 70) { val a = r.next() * TAU; val d = sqrt(r.next()); disc(262 + cos(a) * d * 250, 450 + sin(a) * d * 125, 3.0, rgb(0xFFC46B)) }
        }
        hill(800.0, 8.0, 0.018, 3.0, 0x3A1A28)
        for (i in 0 until many(60)) oval(r.next() * W, 806 + r.next() * 34, 6.0, 2.6, rgb(if (i % 2 == 0) 0xD8372A else 0xF26A35))
        drift(t, 40, 17, -12.0, 30.0) { x, y, k, p, q, _ ->
            at(x + sin(t + p) * 16, y, t * 1.1 + p, 0.5 + k * 0.45) {
                c.scale(1f, (0.55 + 0.4 * sin(t * 2 + p)).toFloat()); leaf(20.0, 11.0, if (q > 0.5) 0xF2502E else 0xFF8A4A)
            }
        }
    }

    private fun beach(t: Double) {
        sky(s(0.0, 0x2A3F7A), s(0.36, 0xE06B5E), s(0.56, 0xFFC57A), s(1.0, 0x13344F))
        glow(195 + mid, 440.0, 240.0, 0xFFE2A0, 0.65); disc(195 + mid, 440.0, 48.0, rgb(0xFFEFC4))
        shaded(bands.getOrPut(2) { linear(0.0, 474.0, 0.0, 730.0, s(0.0, 0xE98F6A), s(0.35, 0x3F6E8E), s(1.0, 0x174A6B)) }) { c.drawRect(0f, 474f, W.toFloat(), 774f, fill) }
        val r = SeasonRandom(6)
        for (i in 0 until 60) {
            val v = r.next(); val y = 480 + v * v * 220; val w = (16 + v * 46) * (0.5 + 0.5 * sin(t * 1.4 + i))
            val x = 195 + mid + (r.next() - 0.5) * (70 + v * 210)
            line(x - w / 2, y, x + w / 2, y, rgba(0xFFE8B4, 0.5 * (1 - v * 0.6)), 1.4 + v * 1.6)
        }
        at(wrap(t * 4 + right * 0.3, W + 130) - 60, 470 + sin(t) * 1.5, sin(t * 0.8) * 0.03, 0.8) {
            poly(rgb(0x33202C), -24.0, 0.0, 24.0, 0.0, 16.0, 10.0, -17.0, 10.0)
            poly(rgb(0xFFF1D8), 0.0, -46.0, 0.0, -3.0, 24.0, -3.0); poly(rgb(0xF0C9A0), -3.0, -38.0, -3.0, -3.0, -20.0, -3.0)
        }
        for (w in 0 until 3) shore(706 + w * 24 + sin(t * 0.7 + w) * 9, t + w * 2, SEA[w])
        shore(762 + sin(t * 0.7 + 2) * 7, t + 4, 0xD9A867)
        palm(352 + right, 830.0, 330.0, -70.0, t, 0x1F1A2A); palm(396 + right, 840.0, 240.0, -36.0, t + 2, 0x1F1A2A)
    }

    private fun shore(y: Double, p: Double, k: Int) = filled(rgb(k)) {
        move(0.0, H)
        var x = 0.0
        while (x <= W) { to(x, y + sin(x * 0.03 + p) * 5); x += 8 }
        to(W, H)
    }

    private fun holi(t: Double) {
        sky(s(0.0, 0x241B4B), s(0.6, 0x4B2A6B), s(1.0, 0x7A3565))
        val r = SeasonRandom(44)
        val life = 7.0
        for (i in 0 until if (wide) 20 else 9) {
            val off = r.next() * life; val x = 30 + r.next() * (W - 60); val y = 120 + r.next() * 600
            val n = floor((t + off) / life).toInt(); val p = wrap(t + off, life) / life
            val k = HOLI[(i + n) % 6]; val a = min(1.0, p * 5) * (1 - p) * 0.62; val size = 50 + p * 150
            for (j in 0 until 5) { val an = j * 1.26 + i; val d = size * 0.42; glow(x + cos(an) * d, y + sin(an) * d * 0.8 - p * 26, size * 0.8, k, a * 0.62) }
            val q = SeasonRandom(i * 91 + n)
            for (j in 0 until 26) {
                val an = q.next() * TAU; val d = size * (0.3 + q.next())
                disc(x + cos(an) * d, y + sin(an) * d * 0.85 + p * p * 60, 1 + q.next() * 2, rgba(k, a * 1.5))
            }
        }
        drift(t, 60, 12, 6.0, 12.0) { x, y, k, p, _, i -> disc(x + sin(t * 0.7 + p) * 12, y, 1 + k, rgba(HOLI[i % 6], 0.7)) }
    }

    private fun fireflies(t: Double) {
        sky(s(0.0, 0x081A2C), s(0.55, 0x12403F), s(1.0, 0x1D4A2C))
        stars(t, 60, 380.0, 22)
        shifted(right * 0.15) {
            glow(100.0, 170.0, 170.0, 0xFFF4C8, 0.4); disc(100.0, 170.0, 34.0, rgb(0xFFF3CC))
            disc(90.0, 162.0, 6.0, rgba(0xD2BE8C, 0.35)); disc(112.0, 180.0, 8.0, rgba(0xD2BE8C, 0.3))
        }
        hill(560.0, 22.0, 0.012, 1.0, 0x0F3433); hill(630.0, 16.0, 0.016, 3.0, 0x0B2827)
        val k = rgb(0x071C1B)
        shifted(right * 0.85) {
        box(296.0, 420.0, 16.0, 260.0, k)
        oval(304.0, 410.0, 70.0, 56.0, k); oval(252.0, 436.0, 50.0, 40.0, k); oval(352.0, 432.0, 54.0, 43.2, k); oval(304.0, 366.0, 52.0, 41.6, k)
        }
        hill(690.0, 10.0, 0.02, 2.0, 0x071C1B)
        val r = SeasonRandom(4)
        for (i in 0 until many(110)) {
            val x = r.next() * W; val h = 40 + r.next() * 90; val sw = sin(t * 0.9 + x * 0.03) * 8
            val w = 1.6 + r.next() * 1.6; val tip = x + sw + (r.next() - 0.5) * 20
            stroked(rgb(if (i % 3 != 0) 0x061514 else 0x0E2E22), w) { move(x, H); curve(x, H - h * 0.6, tip, H - h) }
        }
        for (i in 0 until many(34)) {
            val a = r.next() * TAU; val x = r.next() * W + sin(t * 0.35 + a) * 34; val y = 430 + r.next() * 370 + cos(t * 0.45 + a * 2) * 26
            val b = max(0.0, sin(t * (0.9 + r.next()) + a))
            glow(x, y, 15.0, 0xD6FF6E, b * 0.75); disc(x, y, 1.7, rgba(0xF4FFBE, b))
        }
    }

    // ------------------------------------------------------------------ monsoon

    private fun cityRain(t: Double) {
        sky(s(0.0, 0x141C2B), s(0.6, 0x2C3E55), s(1.0, 0x1A2432))
        cloud(sx(90.0) + sin(t * 0.06) * 20, 90.0, 1.9, 0x46566C, 0.4); cloud(sx(310.0) + cos(t * 0.05) * 20, 130.0, 1.7, 0x3C4C62, 0.4)
        var r = SeasonRandom(7)
        for (front in 0 until 2) {
            var x = -10.0
            while (x < W) {
                val w = 36 + r.next() * 40; val h = (if (front == 1) 150 else 260) + r.next() * 130; val y = 660 - h
                box(x, y, w, h, rgb(if (front == 1) 0x0E1622 else 0x1D2A3C))
                var a = x + 7
                while (a < x + w - 8) {
                    var b = y + 12
                    while (b < 640) {
                        val v = r.next()
                        if (v > 0.62) box(a, b, 5.0, 7.0, rgba(if (v > 0.9) 0x96D2FF else 0xFFC878, (if (front == 1) 0.75 else 0.35) * (if (v > 0.97) 0.6 + 0.4 * sin(t + a) else 1.0)))
                        b += 17
                    }
                    a += 11
                }
                x += w + 3
            }
        }
        shaded(bands.getOrPut(3) { linear(0.0, 656.0, 0.0, H, s(0.0, 0x1B2735), s(1.0, 0x0B1119)) }) { c.drawRect(0f, 656f, W.toFloat(), 856f, fill) }
        r = SeasonRandom(15)
        for (i in 0 until many(15)) {
            val x = r.next() * W; val k = if (r.next() > 0.4) 0xFFBE6E else 0x82C8FF
            for (j in 0 until 9) { val w = 12 + r.next() * 14; box(x - w / 2 + sin(t * 1.6 + j + i) * 4, 664.0 + j * 19, w, 9.0, rgba(k, 0.2 * (1 - j / 9.0))) }
        }
        for (i in 0 until many(34)) {
            val p = wrap(r.next() + t * 0.9, 1.0); val x = r.next() * W; val y = 676 + r.next() * 160
            ring(x, y, p * 16, p * 4.5, rgba(0xC8DCF0, 0.45 * (1 - p)), 1.0)
        }
        rain(t, 130, 3, 30.0, 620.0, -0.14, 0.32)
    }

    /** A soft flash every nine seconds: slow on purpose, never a strobe. */
    private fun thunder(t: Double) {
        val p = wrap(t, 9.0); val flash = if (p < 0.9) sin(p / 0.9 * PI).pow(2) else 0.0
        sky(s(0.0, 0x12131F), s(0.5, 0x2B3048), s(1.0, 0x3C4254))
        val r = SeasonRandom(floor(t / 9).toInt() * 17 + 3); val lx = sx(90 + r.next() * 210)
        if (flash > 0) glow(lx, 230.0, 330.0, 0xBEC8FF, 0.42 * flash)
        for (i in 0 until many(9)) cloud(wrap(i * 137 + t * (3 + i % 3 * 2), W + 260) - 130, 60.0 + i % 9 * 26, 1.5 + (i % 3) * 0.35, STORM[i % 3], STORM_A[i % 3])
        if (flash > 0) {
            var x = lx; var y = 270.0; var n = 0; var bx = 0.0; var by = 0.0
            stroked(rgba(0xE8ECFF, 0.8 * flash), 2.4) {
                move(x, y)
                while (y < 610) { x += (r.next() - 0.5) * 46; y += 20 + r.next() * 24; to(x, y); if (n++ == 4) { bx = x; by = y } }
            }
            stroked(rgba(0xE8ECFF, 0.8 * flash), 1.3) { move(bx, by); to(bx + 34, by + 44); to(bx + 28, by + 80); to(bx + 56, by + 120) }
        }
        hill(620.0, 22.0, 0.012, 1.0, 0x1E2434); hill(690.0, 14.0, 0.015, 4.0, 0x151A27); hill(766.0, 10.0, 0.02, 2.0, 0x0C1019)
        rain(t, 110, 8, 34.0, 700.0, -0.24, 0.26)
    }

    private fun lotus(t: Double) {
        sky(s(0.0, 0x0F3B40), s(0.5, 0x17595A), s(1.0, 0x0B2D33))
        drift(t, 10, 5, 3.0, 1.0) { x, y, k, _, _, _ -> glow(x, y, 90 * k, 0x78DCC8, 0.07) }
        val r = SeasonRandom(27)
        for (i in 0 until many(24)) {
            val per = 2.4 + r.next() * 2; val p = wrap(t + r.next() * per, per) / per; val x = r.next() * W; val y = r.next() * H
            for (j in 0 until 2) { val q = p - j * 0.16; if (q > 0) ring(x, y, q * 46, q * 26, rgba(0xC8F5EB, 0.42 * (1 - q)), 1.2) }
        }
        for (k in 0 until tiles) shifted(k * 390.0) { pads(t, k * 150 % 400.0) }
        for (k in 0 until tiles) shifted(k * 390.0) {
            val dy = k * 150 % 400.0
            flower(286.0, wrap(548 + dy, H), 1.25, 1, t); flower(112.0, wrap(648 + dy, H), 1.5, 2, t); flower(52.0, wrap(408 + dy, H), 0.9, 3, t); flower(338.0, wrap(100 + dy, H), 0.85, 4, t)
        }
        rain(t, 34, 6, 22.0, 520.0, -0.05, 0.22)
    }

    /** @param dy moves the leaves down (and round again), so that wide ponds don't repeat. */
    private fun pads(t: Double, dy: Double) {
        for (i in 0 until 9) {
            at(PADS[i * 4] + sin(t * 0.3 + i) * 3, wrap(PADS[i * 4 + 1] + dy, H) + cos(t * 0.35 + i) * 2, PADS[i * 4 + 3], PADS[i * 4 + 2]) {
                c.scale(1f, 0.62f)
                disc(3.0, 9.0, 46.0, rgba(0x001418, 0.3))
                rect.set(-46f, -46f, 46f, 46f)
                filled(rgb(PAD_COLORS[i % 3])) { move(0.0, 0.0); path.arcTo(rect, deg(0.22), deg(TAU - 0.44)) }
                for (j in 1 until 9) line(0.0, 0.0, cos(j * 0.68) * 41, sin(j * 0.68) * 41, rgba(0xBEF0BE, 0.25), 1.2)
            }
        }
    }

    private fun flower(x: Double, y: Double, s: Double, i: Int, t: Double) = at(x, y + sin(t * 0.7 + i) * 2, 0.0, s) {
        petals(5, 40.0, 0xC94F86, false); petals(5, 34.0, 0xE873A5, true); petals(3, 26.0, 0xFFB3CF, false)
        disc(0.0, -5.0, 5.0, rgb(0xFFD766))
    }

    private fun petals(n: Int, l: Double, k: Int, alternate: Boolean) {
        for (q in -n..n) if (!alternate || q % 2 == 0) at(0.0, 0.0, PI + q * (1.25 / n), 1.0) { leaf(l, 11.0, k) }
    }

    private fun mistyHills(t: Double) {
        sky(s(0.0, 0x5F7C86), s(0.45, 0x87A296), s(1.0, 0x1C4A2E))
        cloud(sx(80.0) + sin(t * 0.05) * 30, 110.0, 1.8, 0xE1EBEB, 0.22); cloud(sx(300.0) - sin(t * 0.04) * 30, 170.0, 1.5, 0xE1EBEB, 0.2)
        hill(330.0, 46.0, 0.012, 1.0, 0x6E9385); fog(t, 390.0, 80.0, 0xE1ECE6, 0.5, 7.0, 0.0); hill(430.0, 52.0, 0.013, 3.6, 0x4B7D62)
        val wx = sx(236.0); val wy = hillY(wx, 430.0, 52.0, 0.013, 3.6) + 6
        for (i in 0 until 26) {
            val x = wx - 7 + (i % 7) * 2.4; val o = wrap(i * 41 + t * 130, 170.0)
            line(x, wy + o, x + 0.5, min(wy + o + 40, wy + 190), rgba(0xEEF8F8, 0.55), 2.0)
        }
        glow(wx, wy + 180, 46.0, 0xF0F8F8, 0.6)
        fog(t, 520.0, 70.0, 0xDCEAE2, 0.4, -10.0, 90.0); hill(560.0, 40.0, 0.012, 5.2, 0x2F6845)
        fog(t, 630.0, 70.0, 0xD2E4D8, 0.32, 13.0, 200.0); hill(660.0, 30.0, 0.014, 1.2, 0x1F5234)
        val r = SeasonRandom(10)
        for (i in 0 until many(40)) { val x = r.next() * W; oval(x, hillY(x, 720.0, 18.0, 0.016, 2.0), 14 + r.next() * 14, 12 + r.next() * 14, rgb(if (i % 2 == 0) 0x143F27 else 0x19492D)) }
        hill(724.0, 18.0, 0.016, 2.0, 0x143F27); hill(790.0, 10.0, 0.02, 4.0, 0x0C2C1B)
        rain(t, 60, 9, 20.0, 430.0, -0.1, 0.24, 0.9)
    }

    private fun drop(x: Double, y: Double, s: Double) {
        oval(x, y, s, s * 1.2, rgba(0xAAC8E6, 0.3)); oval(x, y + s * 0.3, s * 0.72, s * 0.75, rgba(0x0C1424, 0.35))
        disc(x - s * 0.32, y - s * 0.45, s * 0.24, rgba(WHITE, 0.8))
    }

    private fun rainOnGlass(t: Double) {
        sky(s(0.0, 0x10182A), s(1.0, 0x1C1B30))
        var r = SeasonRandom(19)
        for (i in 0 until many(26)) {
            val x = r.next() * W; val y = 200 + r.next() * 560; val s = 20 + r.next() * 42
            disc(x + sin(t * 0.15 + i) * 10, y, s, rgba(BOKEH[i % 5], 0.1 + 0.07 * (0.5 + 0.5 * sin(t * 0.5 + i))))
        }
        box(0.0, 0.0, W, H, rgba(0x8CA5C8, 0.07))
        r = SeasonRandom(23)
        for (i in 0 until many(150)) { val x = r.next() * W; val y = r.next() * H; drop(x, y, 1 + r.next() * r.next() * 5) }
        val trail = bands.getOrPut(4) { linear(0.0, -170.0, 0.0, 0.0, 0.0 to 0xAAC8E6, 1.0 to rgba(0xAAC8E6, 0.26)) }
        for (i in 0 until many(13)) {
            val x0 = r.next() * W; val sp = 26 + r.next() * 50; val off = r.next() * 1200; val s = 4.5 + r.next() * 3.5
            val y = wrap(off + t * sp + sin(t * 1.3 + i) * 14, H + 260) - 60
            c.save(); c.translate(0f, y.toFloat()); pen.shader = trail
            stroked(0xFF000000.toInt(), s * 1.2) {
                for (q in 0..170 step 10) { val x = x0 + sin((y - q) * 0.021 + i) * 5; if (q == 0) move(x, 0.0) else to(x, -q.toDouble()) }
            }
            pen.shader = null; c.restore()
            drop(x0 + sin(y * 0.021 + i) * 5, y, s)
        }
    }

    private fun paperBoats(t: Double) {
        sky(s(0.0, 0x33506A), s(0.42, 0x5D8296), s(0.5, 0x3E6C80), s(1.0, 0x143243))
        cloud(sx(100.0) + sin(t * 0.06) * 24, 110.0, 1.6, 0xD2E1EB, 0.2); cloud(sx(320.0), 180.0, 1.2, 0xD2E1EB, 0.16)
        hill(366.0, 12.0, 0.014, 2.0, 0x2F5A55)
        shaded(bands.getOrPut(5) { linear(0.0, 380.0, 0.0, H, s(0.0, 0x5D8C9A), s(1.0, 0x143243)) }) { c.drawRect(0f, 384f, W.toFloat(), H.toFloat(), fill) }
        val r = SeasonRandom(33)
        for (i in 0 until many(36)) {
            val v = r.next(); val y = 396 + v * 440; val w = 14 + v * 40; val x = wrap(r.next() * W + t * (3 + v * 6), W + 80) - 40
            line(x, y, x + w, y, rgba(0xDCF0F5, 0.13), 1.5)
        }
        for (i in 0 until many(26)) {
            val p = wrap(r.next() + t * 0.5, 1.0); val v = r.next(); val x = r.next() * W; val y = 400 + v * 430
            ring(x, y, p * (12 + v * 26), p * (4 + v * 8), rgba(0xE1F0F5, 0.45 * (1 - p)), 1.1)
        }
        for (n in 0 until if (wide) 8 else 4) {
            val i = if (wide) n / 2 else n; val copy = if (wide) n % 2 else 0
            val a = rgb(BOAT_COLORS[(i + copy) % 4 * 2]); val b = rgb(BOAT_COLORS[(i + copy) % 4 * 2 + 1])
            at(wrap(sx(BOATS[i * 4]) + copy * W * 0.47 + t * BOATS[i * 4 + 3], W + 180) - 90, BOATS[i * 4 + 1] + sin(t * 1.3 + i * 2) * 4, sin(t * 1.1 + i) * 0.07, BOATS[i * 4 + 2]) {
                oval(0.0, 14.0, 44.0, 6.0, rgba(0x081E2A, 0.35))
                poly(a, -15.0, 0.0, 0.0, -34.0, 15.0, 0.0); poly(b, 0.0, -34.0, 15.0, 0.0, 0.0, 0.0)
                poly(a, -46.0, -10.0, -14.0, 0.0, 14.0, 0.0, 46.0, -10.0, 26.0, 14.0, -26.0, 14.0); poly(b, -46.0, -10.0, -26.0, 14.0, 0.0, 14.0, -10.0, 1.0)
            }
        }
        rain(t, 70, 2, 24.0, 540.0, -0.1, 0.28)
    }

    // ------------------------------------------------------------------ post-monsoon

    private fun garland(x: Double, row: Int) = 40 + row * 44 + 46 * sin((x + row * 65) / 130 * PI % PI)

    private fun diyas(t: Double) {
        sky(s(0.0, 0x1A0F2E), s(0.6, 0x40193F), s(1.0, 0x5A2530))
        val r = SeasonRandom(40)
        for (i in 0 until many(24)) disc(r.next() * W, 60 + r.next() * 480, 9 + r.next() * 24, rgba(DIYA_BOKEH[i % 3], 0.07 + 0.07 * (0.5 + 0.5 * sin(t * 0.8 + i * 1.7))))
        for (row in 0 until 3) {
            stroked(rgba(0x3C1E28, 0.9), 1.4) { for (x in 0..W.toInt() step 10) if (x == 0) move(0.0, garland(0.0, row)) else to(x.toDouble(), garland(x.toDouble(), row)) }
            for (x in 8 until W.toInt() step 22) {
                val y = garland(x.toDouble(), row); val k = BULBS[(x + row) % 4]; val a = 0.55 + 0.45 * sin(t * 1.5 + x + row)
                glow(x.toDouble(), y + 5, 12.0, k, 0.6 * a); disc(x.toDouble(), y + 5, 2.6, rgba(k, 0.55 + 0.45 * a))
            }
        }
        shaded(bands.getOrPut(6) { linear(0.0, 600.0, 0.0, H, 0.0 to 0x3A1626, s(0.2, 0x3A1626), s(1.0, 0x1D0A14)) }) { c.drawRect(0f, 600f, W.toFloat(), 850f, fill) }
        at(195 + mid, 740.0, 0.0, 1.0) {
            c.scale(1f, 0.4f)
            for (j in 0 until 4) {
                val size = RANGOLI[j * 2].toDouble(); val n = RANGOLI[j * 2 + 1]
                for (i in 0 until n) at(cos(i * TAU / n) * size * 0.72, sin(i * TAU / n) * size * 0.72, i * TAU / n - PI / 2, 1.0) { leaf(size * 0.36, size * 0.13, RANGOLI_COLORS[j]) }
            }
        }
        val side = ceil(mid / 390).toInt()
        for (i in 0 until 9) for (k in -side..side) diya(DIYAS[i * 3] + mid + k * 390, DIYAS[i * 3 + 1], DIYAS[i * 3 + 2], i, t)
    }

    private fun diya(x: Double, y: Double, s: Double, i: Int, t: Double) {
        val f = 0.88 + 0.08 * sin(t * 8 + i * 3) + 0.05 * sin(t * 13 + i)
        glow(x, y - 16 * s, 96 * s, 0xFFAA46, 0.5 * f)
        at(x, y, 0.0, s) {
            oval(0.0, 14.0, 34.0, 6.0, rgba(0, 0.3))
            filled(rgb(0xA4492A)) { move(-32.0, -4.0); curve(-20.0, 18.0, 0.0, 18.0); curve(22.0, 18.0, 38.0, -7.0) }
            oval(1.0, -4.0, 33.0, 7.0, rgb(0xC9683C)); oval(1.0, -4.0, 27.0, 4.6, rgb(0xF0B050))
            val w = sin(t * 5 + i) * 2.6
            wick(9.0, 34.0, 0xFF8A2A, w, f); wick(6.0, 25.0, 0xFFD35A, w, f); wick(3.0, 14.0, 0xFFF7D6, w, f)
        }
    }

    private fun wick(a: Double, h: Double, k: Int, w: Double, f: Double) = filled(rgb(k)) {
        move(20 - a, -10.0); curve(20 - a, -10 - h * 0.5, 20 + w, -10 - h * f); curve(20 + a, -10 - h * 0.5, 20 + a, -10.0); curve(20.0, -4.0, 20 - a, -10.0)
    }

    private fun fireworks(t: Double) {
        sky(s(0.0, 0x070A1E), s(0.7, 0x1B1840), s(1.0, 0x33204A))
        stars(t, 60, 600.0, 50)
        val life = 5.2
        val shells = if (wide) 14 else 6
        for (i in 0 until shells) {
            val time = t + i * life / shells + 1.9; val n = floor(time / life).toInt(); val p = wrap(time, life) / life
            val r = SeasonRandom(n * 31 + i * 7 + 1)
            val x = 50 + r.next() * (W - 100); val y = 120 + r.next() * 300; val k = SPARKS[(r.next() * 6).toInt()]; val size = 80 + r.next() * 60
            if (p < 0.26) {
                val u = p / 0.26; val yy = 760 - (760 - y) * (1 - (1 - u) * (1 - u))
                pen.shader = linear(0.0, yy, 0.0, yy + 46, 0.0 to rgba(0xFFE6B4, 0.9), 1.0 to 0xFFC878)
                line(x, yy, x, yy + 46, rgb(WHITE), 2.0); pen.shader = null
                continue
            }
            val u = (p - 0.26) / 0.74; val e = 1 - (1 - u).pow(3); val a = (1 - u).pow(1.3)
            if (u < 0.3) glow(x, y, size * 1.5, k, 0.35 * (1 - u / 0.3))
            for (inner in 0 until 2) for (j in 0 until 30) {
                val an = j * TAU / 30 + inner * 0.1; val d = size * e * (if (inner == 1) 0.6 else 1.0) * (0.92 + 0.12 * sin(j * 5.0)); val g = u * u * 50
                val px = x + cos(an) * d; val py = y + sin(an) * d + g; val col = if (inner == 1) 0xFFF5DC else k
                line(px, py, x + cos(an) * d * 0.8, y + sin(an) * d * 0.8 + g * 0.8, rgba(col, a * 0.6), 1.5); disc(px, py, 1.8, rgba(col, a))
            }
        }
        val r = SeasonRandom(9)
        var x = -8.0
        while (x < W) {
            val w = 30 + r.next() * 44; val h = 60 + r.next() * 90
            box(x, H - h, w + 1, h, rgb(0x0D0A1C))
            var a = x + 6
            while (a < x + w - 6) { if (r.next() > 0.45) disc(a, H - h + 3, 1.7, rgba(0xFFC864, 0.6 + 0.4 * sin(t * 2 + a))); a += 11 }
            if (r.next() > 0.4) box(x + w * 0.4, H - h + 20, 7.0, 10.0, rgba(0xFFBE6E, 0.7))
            x += w
        }
    }

    private fun lanterns(t: Double) {
        sky(s(0.0, 0x0E1433), s(0.6, 0x3A2B5C), s(1.0, 0x8A4A55))
        stars(t, 80, 520.0, 61)
        hill(650.0, 26.0, 0.012, 1.0, 0x33244C); hill(700.0, 12.0, 0.016, 3.0, 0x251A3A)
        shaded(bands.getOrPut(7) { linear(0.0, 720.0, 0.0, H, s(0.0, 0x4A3158), s(1.0, 0x1A1430)) }) { c.drawRect(0f, 724f, W.toFloat(), 854f, fill) }
        val paper = bands.getOrPut(8) { linear(0.0, -34.0, 0.0, 28.0, s(0.0, 0xD9652B), s(0.6, 0xFFA544), s(1.0, 0xFFE7A6)) }
        val r = SeasonRandom(71)
        val count = many(22)
        for (i in 0 until count) {
            val x0 = r.next() * W; val y0 = r.next() * 1000; val s = 0.22 + (i / count.toDouble()).pow(1.8) * 1.05; val p = r.next() * TAU
            val x = x0 + sin(t * 0.3 + p) * 14; val y = 860 - wrap(y0 + t * (7 + s * 14), 1000.0)
            glow(x, y + 8 * s, 70 * s, 0xFFA046, 0.5 * (0.9 + 0.1 * sin(t * 5 + p)))
            at(x, y, sin(t * 0.6 + p) * 0.06, s) {
                path.rewind(); move(-16.0, 28.0); curve(-30.0, -6.0, -20.0, -26.0); curve(0.0, -40.0, 20.0, -26.0); curve(30.0, -6.0, 16.0, 28.0); path.close()
                fill.color = 0xFF000000.toInt(); shaded(paper) { c.drawPath(path, fill) }
                line(-7.0, 27.0, -10.0, -28.0, rgba(0x963C14, 0.25), 1.0); line(7.0, 27.0, 10.0, -28.0, rgba(0x963C14, 0.25), 1.0)
                oval(0.0, 28.0, 16.0, 4.0, rgb(0xFFF4CC))
            }
            if (y < 700 && s > 0.4) for (j in 0 until 4) box(x - 8 + sin(t * 1.5 + j) * 3, 740.0 + j * 22, 16.0, 5.0, rgba(0xFFB45A, 0.1))
        }
    }

    private fun kaash(t: Double) {
        sky(s(0.0, 0x2F5C8F), s(0.55, 0xA9BCC8), s(0.75, 0xF0CFA0), s(1.0, 0x6B7A4A))
        glow(sx(300.0), 560.0, 230.0, 0xFFE6B4, 0.6)
        for (i in 0 until 4) {
            val x = wrap(sx(KAASH_CLOUDS[i * 4]) + t * KAASH_CLOUDS[i * 4 + 3], W + 250) - 120; val y = KAASH_CLOUDS[i * 4 + 1]; val s = KAASH_CLOUDS[i * 4 + 2]
            cloud(x, y + 5 * s, s, 0x7896B9, 0.35); cloud(x, y, s, WHITE, 0.5)
        }
        hill(610.0, 10.0, 0.014, 2.0, 0x6E8A6A); hill(650.0, 8.0, 0.018, 1.0, 0x54713F)
        val r = SeasonRandom(80)
        for (row in 0 until 4) {
            hill(690.0 + row * 44, 6.0, 0.02, row.toDouble(), KAASH_HILLS[row])
            val n = many(24 - row * 3); val s = 0.55 + row * 0.24; val base = 710.0 + row * 46
            for (i in 0 until n) {
                val x = (i + r.next()) * W / n; val h = (120 + r.next() * 60) * s
                val w = (sin(t * 0.9 + x * 0.012 + row * 0.6) * 0.5 + 0.7) * 34 * s; val ty = base - h
                stroked(rgb(0x7E8B4F), 1.5 * s) { move(x, base + 20); curve(x, base - h * 0.6, x + w, ty) }
                for (j in 0 until 9) {
                    val u = j / 8.0
                    oval(x + w * (1 - u * 0.5) + u * 5 * s, ty + u * 44 * s, (3 + sin(u * 3) * 5) * s, 8 * s, rgba(0xFFFAF0, 0.42), 0.5 - u * 0.2)
                }
            }
        }
        drift(t, 28, 13, 24.0, -5.0) { x, y, k, p, _, _ -> disc(x, y + sin(t + p) * 8, 1 + k * 0.7, rgba(0xFFFCF0, 0.6)) }
    }

    private fun harvestMoon(t: Double) {
        sky(s(0.0, 0x0D1B36), s(0.5, 0x2B4668), s(0.75, 0x7A6A5A), s(1.0, 0x2A2412))
        stars(t, 60, 420.0, 91)
        shifted(mid) {
        glow(195.0, 300.0, 260.0, 0xFFE2A0, 0.5); disc(195.0, 300.0, 74.0, rgb(0xFFE9B8))
        val spot = rgba(0xDEBA78, 0.35)
        disc(170.0, 280.0, 14.0, spot); disc(220.0, 320.0, 19.0, spot); disc(205.0, 262.0, 8.0, spot); disc(160.0, 326.0, 9.0, spot)
        }
        cloud(wrap(t * 4 + 120 + mid, W + 250) - 120, 326.0, 1.0, 0x1E304C, 0.45); cloud(wrap(t * 3 + 430 + mid, W + 250) - 120, 250.0, 0.7, 0x1E304C, 0.35)
        hill(590.0, 12.0, 0.012, 1.0, 0x33404A)
        shifted(right * 0.2) {
        box(58.0, 566.0, 60.0, 46.0, rgb(0x1B1E22)); poly(rgb(0x1B1E22), 44.0, 570.0, 88.0, 534.0, 132.0, 570.0)
        box(80.0, 582.0, 14.0, 16.0, rgb(0xFFC46B)); glow(87.0, 590.0, 40.0, 0xFFBE64, 0.45)
        }
        hill(622.0, 6.0, 0.018, 2.0, 0x4A4326)
        val r = SeasonRandom(66)
        for (row in 0 until 7) {
            val y = 650.0 + row * 30; val s = 0.4 + row * 0.13; val n = many(34 - row * 2)
            hill(y, 3.0, 0.02, row.toDouble(), if (row % 2 == 0) 0x6B5B26 else 0x5A4B1C)
            for (i in 0 until n) {
                val x = (i + r.next()) * W / n; val h = (30 + r.next() * 14) * s; val w = (sin(t + x * 0.015 + row * 0.5) * 0.5 + 0.6) * 16 * s
                stroked(rgb(0x8E7A32), 1.5 * s) { move(x, y + 14 * s); curve(x, y - h, x + w, y - h + 3 * s) }
                for (j in 0 until 4) oval(x + w * (0.55 + j * 0.16), y - h * (0.98 - j * 0.03) + j * 2.4 * s, 3.2 * s, 1.9 * s, rgb(0xE3C055), 0.7)
            }
        }
    }

    private fun fallingLeaves(t: Double) {
        sky(s(0.0, 0x3A2A3F), s(0.5, 0xA5563A), s(1.0, 0xE0A050))
        glow(sx(120.0), 250.0, 290.0, 0xFFDC96, 0.5)
        hill(560.0, 34.0, 0.011, 1.0, 0x8E4A33); hill(630.0, 22.0, 0.014, 3.0, 0x6E3528)
        val r = SeasonRandom(52)
        for (i in 0 until many(34)) { val x = r.next() * W; oval(x, hillY(x, 636.0, 22.0, 0.014, 3.0) - 10, 13 + r.next() * 12, 17 + r.next() * 16, rgb(BUSHES[i % 4])) }
        hill(636.0, 22.0, 0.014, 3.0, 0x6E3528); hill(690.0, 12.0, 0.016, 5.0, 0x4A241F)
        val bark = rgb(0x2B1518)
        shifted(right * 0.88) {
        poly(bark, 318.0, H, 330.0, 330.0, 352.0, 330.0, 384.0, H)
        for (i in BRANCHES.indices step 5) stroked(bark, BRANCHES[i + 4]) {
            move(BRANCHES[i], BRANCHES[i + 1]); curve((BRANCHES[i] + BRANCHES[i + 2]) / 2, BRANCHES[i + 1] - 20, BRANCHES[i + 2], BRANCHES[i + 3])
        }
        for (i in 0 until 150) {
            val a = r.next() * TAU; val d = sqrt(r.next()); val rot = r.next() * TAU + sin(t * 0.9 + i) * 0.12
            at(312 + cos(a) * d * 170, 270 + sin(a) * d * 150 + sin(t + i) * 1.5, rot, 0.7 + r.next() * 0.5) { leaf(28.0, 11.0, LEAVES[i % 4]) }
        }
        }
        hill(780.0, 8.0, 0.02, 2.0, 0x3A1A18)
        for (i in 0 until many(90)) at(r.next() * W, 788 + r.next() * 50, r.next() * TAU, 0.6) { leaf(26.0, 10.0, LEAVES[i % 3]) }
        drift(t, 34, 77, -16.0, 34.0) { x, y, k, p, _, i ->
            at(x + sin(t * 0.9 + p) * 22, y, sin(t * 0.8 + p) * 1.4 + p, 0.6 + k * 0.5) { c.scale((0.4 + 0.6 * abs(cos(t * 1.1 + p))).toFloat(), 1f); leaf(28.0, 11.0, FALLING[i % 3]) }
        }
    }

    companion object {
        const val BASE_W = 390.0
        const val H = 844.0
        private const val TAU = PI * 2
        private const val WHITE = 0xFFFFFF

        /**
         * Dark layer per theme (winter, summer, monsoon, post-monsoon), measured over each moving
         * scene so that light text (#E4E4E7 and the soft accents) always has at least 4.5:1 contrast.
         */
        private val VEIL = doubleArrayOf(
            0.70, 0.67, 0.70, 0.68, 0.41, 0.68, 0.67, 0.64, 0.62, 0.68, 0.55, 0.68,
            0.54, 0.56, 0.64, 0.62, 0.60, 0.69, 0.68, 0.68, 0.68, 0.69, 0.67, 0.60,
        )

        // Fixed shapes and colours of the scenes; repeated groups of x, y, size... as noted.
        private val CLOUD = doubleArrayOf(-46.0, 6.0, 26.0, -18.0, -8.0, 34.0, 18.0, -14.0, 38.0, 50.0, 4.0, 28.0, 0.0, 12.0, 40.0)
        private val TREES = doubleArrayOf(40.0, 520.0, 96.0, 528.0, 336.0, 522.0)
        private val KITES = doubleArrayOf(270.0, 150.0, 1.3, 110.0, 220.0, 1.05, 315.0, 330.0, 0.9, 185.0, 390.0, 0.75, 62.0, 430.0, 0.62)
        private val KITE_COLORS = intArrayOf(0xFFC145, 0xE4572E, 0x4ECDC4, 0x1B6F8A, 0xFF6B8B, 0xFFD6E0, 0xB8E060, 0x3E8E41, 0xFFFFFF, 0x6C63FF)
        private val LOGS = doubleArrayOf(-46.0, 0.35, 44.0, -0.35, -22.0, 0.9, 22.0, -0.9)
        private val FLAMES = doubleArrayOf(62.0, 150.0, 46.0, 118.0, 30.0, 84.0, 15.0, 48.0)
        private val FLAME_COLORS = intArrayOf(0xC8330F, 0xF2701D, 0xFFB637, 0xFFF0B0)
        private val AURORA = intArrayOf(0x5AF0BE, 0x6EC8FF, 0xAA82FF)
        private val PETALS = doubleArrayOf(0.0, 0.0, -4.0, 5.0, 4.0, 4.0, -2.0, -5.0, 3.0, -4.0)
        private val LEGS = doubleArrayOf(-16.0, -9.0, 11.0, 18.0)
        private val MANGO_LEAVES = intArrayOf(0x1F5B2C, 0x2D7A38, 0x3F9445)
        private val MANGOES = doubleArrayOf(70.0, 80.0, 80.0, 1.0, 130.0, 84.0, 130.0, 1.15, 215.0, 104.0, 90.0, 0.95, 262.0, 132.0, 140.0, 1.2, 320.0, 58.0, 110.0, 1.0, 365.0, 60.0, 190.0, 0.85)
        private val GULMOHAR = intArrayOf(0xC8231F, 0xE8432A, 0xF56A34, 0xA81A22)
        private val SEA = intArrayOf(0x2E7896, 0x6FB4BE, 0xE7F2EA)
        private val HOLI = intArrayOf(0xFF4081, 0xFFC107, 0x00C8AA, 0x4078FF, 0xFF7028, 0xA050FF)
        private val STORM = intArrayOf(0x3A3E58, 0x2A2D44, 0x4C5270)
        private val STORM_A = doubleArrayOf(0.75, 0.8, 0.5)
        private val PADS = doubleArrayOf(
            60.0, 170.0, 0.9, 0.4, 330.0, 110.0, 1.1, 2.0, 350.0, 330.0, 0.8, 4.0, 40.0, 420.0, 1.15, 1.0, 300.0, 560.0, 1.3, 3.0,
            96.0, 660.0, 1.4, 5.2, 210.0, 770.0, 1.1, 2.5, 372.0, 740.0, 0.9, 0.2, 180.0, 60.0, 0.6, 1.2,
        )
        private val PAD_COLORS = intArrayOf(0x2F8A55, 0x3C9C5E, 0x26774B)
        private val BOKEH = intArrayOf(0xFFAA50, 0xFF5A5A, 0x5ABEFF, 0xFFDC96, 0x78E6BE)
        private val BOATS = doubleArrayOf(40.0, 452.0, 0.62, 5.0, 230.0, 540.0, 0.95, 7.0, 70.0, 640.0, 1.25, 9.0, 290.0, 752.0, 1.6, 11.0)
        private val BOAT_COLORS = intArrayOf(0xFFF6E2, 0xD9C7A2, 0xFFD166, 0xD99A2B, 0xFF8FA3, 0xC95468, 0x9BE3D0, 0x4FA08C)
        private val DIYA_BOKEH = intArrayOf(0xFFBE5A, 0xFF7850, 0xFFDC96)
        private val BULBS = intArrayOf(0xFFCD6E, 0xFF7878, 0x78DCBE, 0xA096FF)
        private val RANGOLI = intArrayOf(150, 16, 118, 12, 86, 10, 56, 8)
        private val RANGOLI_COLORS = intArrayOf(0xF2A33A, 0xE4572E, 0xFFF1D0, 0xD6336C)
        private val DIYAS = doubleArrayOf(
            60.0, 650.0, 0.62, 150.0, 640.0, 0.56, 245.0, 640.0, 0.56, 334.0, 650.0, 0.62, 36.0, 724.0, 0.86,
            352.0, 724.0, 0.86, 96.0, 796.0, 1.1, 290.0, 796.0, 1.1, 193.0, 742.0, 0.95,
        )
        private val SPARKS = intArrayOf(0xFFBE50, 0xFF5F7D, 0x6ED7FF, 0xAAFF96, 0xD28CFF, 0xFFF0C8)
        private val KAASH_CLOUDS = doubleArrayOf(60.0, 120.0, 1.25, 4.0, 280.0, 210.0, 1.0, 3.0, 150.0, 320.0, 0.8, 2.4, 360.0, 80.0, 0.7, 2.0)
        private val KAASH_HILLS = intArrayOf(0x5F7C45, 0x4F6D39, 0x3F5A2D, 0x2F4722)
        private val BUSHES = intArrayOf(0x9A4A2B, 0xB0652C, 0x8F3A28, 0xA8752C)
        private val BRANCHES = doubleArrayOf(340.0, 420.0, 190.0, 330.0, 9.0, 342.0, 380.0, 270.0, 230.0, 8.0, 346.0, 360.0, 420.0, 240.0, 9.0, 340.0, 500.0, 230.0, 440.0, 7.0)
        private val LEAVES = intArrayOf(0xC8452A, 0xE47A2C, 0xF0A93A, 0x9C3227)
        private val FALLING = intArrayOf(0xD8502C, 0xF08A32, 0xF7BC4C)
    }
}
