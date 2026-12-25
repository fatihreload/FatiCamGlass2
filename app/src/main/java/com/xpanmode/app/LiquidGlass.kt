package com.xpanmode.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable

/** Kilau dan tepi spekular gaya Liquid Glass untuk bentuk apa pun. */
object LiquidGlass {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Isi yang nyaris pekat dibuat sedikit tembus pandang. */
    fun tint(c: Int): Int =
        if (Color.alpha(c) >= 0xE0) Color.argb((Color.alpha(c) * 0.82f).toInt(), Color.red(c), Color.green(c), Color.blue(c)) else c

    fun shine(c: Canvas, path: Path, r: RectF, dn: Float) {
        val save = c.save()
        c.clipPath(path)
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(0f, r.top, 0f, r.bottom,
            intArrayOf(0x2EFFFFFF, 0x08FFFFFF, 0x00FFFFFF, 0x12FFFFFF),
            floatArrayOf(0f, 0.35f, 0.65f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(r, paint)
        // garis tepi: terang di kiri atas dan kanan bawah, pudar di tengah
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * dn // separuh terpotong clip = 1dp
        paint.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(0xB0FFFFFF.toInt(), 0x18FFFFFF, 0x10FFFFFF, 0x70FFFFFF),
            floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(path, paint)
        paint.shader = null
        c.restoreToCount(save)
    }
}

/** Pengganti GradientDrawable: API sama, ditambah tampilan kaca. */
class GlassDrawable : GradientDrawable {
    constructor() : super()
    constructor(o: GradientDrawable.Orientation, colors: IntArray) : super(o, colors)

    private val path = Path()
    private val rect = RectF()
    private var clear = false
    private val dn = android.content.res.Resources.getSystem().displayMetrics.density

    override fun setColor(argb: Int) {
        clear = Color.alpha(argb) == 0
        super.setColor(LiquidGlass.tint(argb))
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        rect.set(bounds)
        // lewati garis, cincin, latar transparan, dan elemen sangat kecil
        if (clear || (shape != GradientDrawable.RECTANGLE && shape != GradientDrawable.OVAL) || rect.width() < 24 * dn || rect.height() < 24 * dn) return
        path.reset()
        if (shape == GradientDrawable.OVAL) {
            path.addOval(rect, Path.Direction.CW)
        } else {
            val radii = runCatching { cornerRadii }.getOrNull()
            if (radii != null) {
                path.addRoundRect(rect, radii, Path.Direction.CW)
            } else {
                val rad = minOf(cornerRadius, rect.width() / 2, rect.height() / 2)
                // latar persegi penuh layar tidak diberi kilau
                if (rad <= 0f) return
                path.addRoundRect(rect, rad, rad, Path.Direction.CW)
            }
        }
        LiquidGlass.shine(canvas, path, rect, dn)
    }
}
