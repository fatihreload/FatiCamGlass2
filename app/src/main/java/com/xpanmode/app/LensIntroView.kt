package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Pembuka: bilah diafragma lensa membuka, lalu muncul tulisan FatiCam2. Ketuk untuk melewati. */
class LensIntroView(ctx: Context, private val onDone: () -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var t = 0f          // waktu dalam milidetik
    private var done = false
    private val anim = ValueAnimator.ofFloat(0f, TOTAL).apply {
        duration = TOTAL.toLong()
        interpolator = LinearInterpolator()
        addUpdateListener { t = it.animatedValue as Float; invalidate() }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = finish()
        })
    }

    private fun finish() {
        if (done) return
        done = true
        post(onDone)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start() }
    override fun onDetachedFromWindow() { done = true; anim.cancel(); super.onDetachedFromWindow() }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) anim.end()
        return true
    }

    private fun ease(from: Float, to: Float): Float {
        val x = ((t - from) / (to - from)).coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun circle(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        p.shader = null
        p.style = Paint.Style.FILL
        p.color = color
        c.drawCircle(x, y, r, p)
    }

    private fun ring(c: Canvas, x: Float, y: Float, r: Float, width: Float, color: Int) {
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeWidth = width
        p.color = color
        c.drawCircle(x, y, r, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val dn = resources.displayMetrics.density
        LiquidGlass.wallpaper(c, w, h, false)
        c.drawColor(0x99000000.toInt())

        val cx = w / 2f
        val cy = h * 0.42f
        val appear = ease(0f, 450f)
        val r = min(w, h) * 0.25f * (0.82f + 0.18f * appear)

        // badan lensa berlapis kaca
        circle(c, cx, cy, r * 1.24f, 0x33FFFFFF)
        ring(c, cx, cy, r * 1.24f, 1.5f * dn, 0x99FFFFFF.toInt())
        circle(c, cx, cy, r * 1.12f, 0xFF0B0B10.toInt())
        ring(c, cx, cy, r * 1.05f, 3f * dn, 0xFF33333D.toInt())

        // elemen kaca ungu-biru di dalam lensa
        p.style = Paint.Style.FILL
        p.color = -1
        p.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.35f, r * 1.5f,
            intArrayOf(0xFFC65BFF.toInt(), 0xFF2457E0.toInt(), 0xFF050614.toInt()),
            floatArrayOf(0f, 0.38f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        for (k in 1..3) ring(c, cx, cy, r * (1f - 0.2f * k), 1f * dn, 0x2EFFFFFF)

        // enam bilah diafragma: lubang segi enam membesar sambil berputar
        val open = ease(350f, 1500f)
        val hole = r * 1.2f * open
        if (hole < r) {
            val rot = Math.toRadians((open * 70f).toDouble())
            path.reset()
            path.fillType = Path.FillType.EVEN_ODD
            path.addCircle(cx, cy, r, Path.Direction.CW)
            val xs = FloatArray(6)
            val ys = FloatArray(6)
            for (i in 0..5) {
                val a = rot + i * Math.PI / 3
                xs[i] = cx + hole * cos(a).toFloat()
                ys[i] = cy + hole * sin(a).toFloat()
                if (i == 0) path.moveTo(xs[i], ys[i]) else path.lineTo(xs[i], ys[i])
            }
            path.close()
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = 0xFF17171E.toInt()
            c.drawPath(path, p)
            val save = c.save()
            path.reset()
            path.fillType = Path.FillType.WINDING
            path.addCircle(cx, cy, r, Path.Direction.CW)
            c.clipPath(path)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.5f * dn
            p.color = 0x66FFFFFF
            for (i in 0..5) {
                val a = rot + i * Math.PI / 3 - Math.PI / 6
                val len = r * 2f
                val sx = xs[i]
                val sy = ys[i]
                c.drawLine(sx, sy, sx + len * sin(a).toFloat(), sy - len * cos(a).toFloat(), p)
            }
            c.restoreToCount(save)
        }

        // pantulan cahaya
        circle(c, cx - r * 0.36f, cy - r * 0.40f, r * 0.10f, ((200 * open).toInt() shl 24) or 0xFFFFFF)
        circle(c, cx + r * 0.28f, cy + r * 0.32f, r * 0.05f, ((140 * open).toInt() shl 24) or 0xFFFFFF)

        // tulisan
        val txt = ease(1350f, 1850f)
        if (txt > 0f) {
            p.style = Paint.Style.FILL
            p.shader = null
            p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            p.textAlign = Paint.Align.CENTER
            p.textSize = min(w, h) * 0.11f
            p.letterSpacing = 0.08f + 0.12f * (1f - txt)
            p.color = ((255 * txt).toInt() shl 24) or 0xFFFFFF
            val y = cy + r * 1.24f + p.textSize * 1.35f + (1f - txt) * 14f * dn
            c.drawText("FatiCam2", cx, y, p)
            p.letterSpacing = 0f
        }

        // memudar ke hitam sebelum kamera muncul
        val out = ease(TOTAL - 300f, TOTAL)
        if (out > 0f) c.drawColor((255 * out).toInt() shl 24)
    }

    private companion object { const val TOTAL = 2600f }
}
