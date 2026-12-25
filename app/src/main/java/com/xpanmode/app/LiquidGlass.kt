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

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Path()

    /** Keping kaca: bayangan lembut, isi tembus pandang, kilau dan tepi. */
    fun panel(c: Canvas, r: RectF, rad: Float, dn: Float, color: Int = 0x33FFFFFF, ring: Int = 0) {
        fill.shader = null
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 3f * dn
        fill.color = 0x1A000000
        c.drawRoundRect(r.left, r.top + 2f * dn, r.right, r.bottom + 2f * dn, rad, rad, fill)
        fill.style = Paint.Style.FILL
        fill.color = 0x59101218 // dasar gelap supaya ikon terbaca di atas gambar kamera
        c.drawRoundRect(r, rad, rad, fill)
        fill.color = color
        c.drawRoundRect(r, rad, rad, fill)
        edge.reset()
        edge.addRoundRect(r, rad, rad, Path.Direction.CW)
        shine(c, edge, r, dn)
        if (ring != 0) {
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 1.5f * dn
            fill.color = ring
            c.drawRoundRect(r, rad, rad, fill)
        }
    }

    /** Latar berwarna agar efek kaca terlihat. */
    fun wallpaper(c: Canvas, w: Float, h: Float, light: Boolean) {
        fill.style = Paint.Style.FILL
        fill.color = -1
        fill.shader = LinearGradient(0f, 0f, w, h,
            if (light) intArrayOf(0xFFBFD7FF.toInt(), 0xFFE3D4FF.toInt(), 0xFFFFD9C7.toInt())
            else intArrayOf(0xFF16336B.toInt(), 0xFF52338A.toInt(), 0xFFA8485F.toInt()),
            null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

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

/** Latar pekat: warna wallpaper, gumpalan cahaya lembut, lalu selembar kaca di atasnya. */
class LiquidBackdropView(ctx: android.content.Context) : android.view.View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    private fun blob(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        p.shader = android.graphics.RadialGradient(x, y, r, color, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        LiquidGlass.wallpaper(c, w, h, false)
        blob(c, w * 0.08f, h * 0.15f, h * 0.75f, 0x8829C5F6.toInt())
        blob(c, w * 0.72f, h * 0.95f, h * 0.85f, 0x88FF7A59.toInt())
        blob(c, w * 0.90f, h * 0.10f, h * 0.60f, 0x77B46CFF)
        p.shader = null
        p.color = 0x33101218
        c.drawRect(0f, 0f, w, h, p)
        val dn = resources.displayMetrics.density
        rect.set(4f * dn, 4f * dn, w - 4f * dn, h - 4f * dn)
        path.reset()
        path.addRoundRect(rect, 28f * dn, 28f * dn, Path.Direction.CW)
        LiquidGlass.shine(c, path, rect, dn)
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

/** Bingkai kaca terpisah untuk pratinjau dan tiap kelompok tombol (mode X2D layar penuh). */
class X2dFramesView(ctx: android.content.Context) : android.view.View(ctx) {
    private val preview = RectF()
    private val groups = ArrayList<RectF>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private var dim = false
    var videoMode = false
        set(v) { field = v; invalidate() }

    fun set(view: RectF, boxes: List<RectF>, dimOutside: Boolean = false) {
        dim = dimOutside
        preview.set(view)
        groups.clear()
        groups.addAll(boxes)
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val dn = resources.displayMetrics.density
        if (dim && !videoMode) {
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = 0x73000000
            c.drawRect(0f, 0f, width.toFloat(), preview.top, p)
            c.drawRect(0f, preview.bottom, width.toFloat(), height.toFloat(), p)
        }
        for (r in groups) {
            val rad = minOf(r.width() / 2f, r.height() / 2f, 26f * dn)
            p.shader = null
            p.style = Paint.Style.FILL
            p.color = 0x40101218
            c.drawRoundRect(r, rad, rad, p)
            path.reset()
            path.addRoundRect(r, rad, rad, Path.Direction.CW)
            LiquidGlass.shine(c, path, r, dn)
            border(c, r, rad, dn)
        }
        if (!(dim && videoMode)) border(c, preview, 18f * dn, dn)
    }

    private fun border(c: Canvas, r: RectF, rad: Float, dn: Float) {
        p.style = Paint.Style.STROKE
        // garis gelap tipis di luar agar tepi tetap terlihat di gambar terang
        p.shader = null
        p.strokeWidth = 4f * dn
        p.color = 0x40000000
        c.drawRoundRect(r, rad, rad, p)
        p.color = -1
        p.strokeWidth = 1.8f * dn
        p.shader = LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(0xF2FFFFFF.toInt(), 0x66FFFFFF, 0x55FFFFFF, 0xCCFFFFFF.toInt()),
            floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p)
        p.shader = null
    }
}
