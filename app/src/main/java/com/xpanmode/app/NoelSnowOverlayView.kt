package com.xpanmode.app

import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.*
import kotlin.random.Random

/**
 * Công tắc tổng cho phiên bản kỷ niệm Giáng Sinh (Noel Edition).
 * Khi hết sự kiện, chỉ cần đổi ENABLED = false (lệnh 'hidenoel') để quay lại
 * nguyên vẹn hoạt ảnh khởi động LaunchIntroView ban đầu.
 */
object NoelEdition {
    const val ENABLED = false
}

/**
 * Bộ tạo phong cách nút CTA đỏ 3D nổi khối có viền ánh sáng bóng (specular rim)
 * và đổ bóng đỏ ấm, dùng thống nhất trên toàn bộ các nút đỏ khởi động & Nút AI.
 */
object NoelUiStyle {
    fun apply3dRedButton(btn: TextView, cornerRadiusDp: Float = 24f) {
        val d = btn.resources.displayMetrics.density
        val rad = cornerRadiusDp * d
        val strokePx = (1.25f * d).toInt().coerceAtLeast(1)

        val body = GlassDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFFFF5E4D.toInt(), 0xFFE82420.toInt(), 0xFFB00E14.toInt())
        ).apply {
            cornerRadius = rad
            setStroke(strokePx, 0x80FFD6D0.toInt())
        }

        val topGloss = GlassDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x58FFFFFF, 0x18FFFFFF, 0x00FFFFFF)
        ).apply {
            cornerRadius = rad
        }

        val innerRim = GlassDrawable().apply {
            cornerRadius = (rad - 1.5f * d).coerceAtLeast(0f)
            setColor(Color.TRANSPARENT)
            setStroke((1.0f * d).toInt().coerceAtLeast(1), 0x48FFFFFF)
        }

        val layers = LayerDrawable(arrayOf(body, topGloss, innerRim))
        val inset1 = (1.5f * d).toInt().coerceAtLeast(1)
        val insetBotGloss = (13f * d).toInt()
        layers.setLayerInset(1, inset1, inset1, inset1, insetBotGloss)
        layers.setLayerInset(2, inset1, inset1, inset1, inset1)

        btn.background = layers
        btn.setTextColor(Color.WHITE)
        btn.setShadowLayer(2.5f * d, 0f, 1.2f * d, 0x784A0000)
        btn.elevation = 10f * d
        if (Build.VERSION.SDK_INT >= 28) {
            btn.outlineAmbientShadowColor = 0xFFE82828.toInt()
            btn.outlineSpotShadowColor = 0xFFFF3B30.toInt()
        }
    }
}

/**
 * Lớp tuyết vật lý thời gian thực cho LaunchIntroNoelView:
 * - Tuyết phủ đỉnh thẻ/nút và dải tuyết đáy luôn TRẮNG ĐỤC 100%.
 * - Khi nghiêng máy trái/phải: khối tuyết trượt ra ĐẾN MÉP, nhô THỪA RA NGOÀI một đoạn,
 *   hơi võng xuống theo trọng lực rồi GÃY RỜI thành từng mảng tuyết trắng đục đa dạng hình khối
 *   (xoay lật theo mô-men trọng lực + lực cản không khí), chạm đáy bồi thành THÁP TUYẾT và tung BỤI TUYẾT bay lên.
 * - Các nút đỏ CTA 3D nằm SAU lớp tuyết (tuyết rơi và đọng tự nhiên phía trước nút); chỉ ghi chú hướng dẫn nổi nằm trên tuyết.
 * - Tương tác chạm/di tay vào vùng tuyết đọng: xóa/gạt tuyết ngay điểm di kèm bụi tuyết bay nhẹ.
 */
class NoelSnowOverlayView(
    ctx: Context,
    private val hostRoot: ViewGroup
) : View(ctx), SensorEventListener {

    private val dn = resources.displayMetrics.density
    private fun dpf(v: Float) = v * dn

    private val rng = Random(SystemClock.uptimeMillis())

    // --- Cảm biến gia tốc nghiêng máy trái/phải ---
    private val sensorManager = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var sensorRegistered = false
    private var targetTiltX = 0f   // -1 (nghiêng trái) .. +1 (nghiêng phải)
    private var tiltX = 0f
    var onTiltListener: ((Float) -> Unit)? = null
    fun currentTiltX(): Float = tiltX

    // Ẩn tạm tuyết phủ thẻ khi lớp blur hướng dẫn nghiêng máy đang hiển thị
    var suppressUiCaps = false

    // --- Trạng thái hoạt động & kết thúc mượt ---
    private var snowActive = false
    private var running = false
    private var lastFrameMs = 0L
    private var fadingOut = false
    private var fadeStartMs = 0L
    private var fadeDurationMs = 1750L
    private var onFadeOutFinished: (() -> Unit)? = null

    // --- Bảng sprite tuyết dựng sẵn cho hiệu năng 60-120fps ---
    private val crystalBitmaps = ArrayList<Bitmap>(3)
    private val clumpBitmaps = ArrayList<Bitmap>(7)
    private var plumeBitmap: Bitmap? = null

    // --- Mảng tuyết trắng mịn bay lên lúc đập đáy ---
    private class SnowPlume {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var r = 0f
        var growRate = 0f
        var alpha = 0f
        var age = 0f
        var life = 1f
        var rot = 0f
        var rotVel = 0f
    }
    private val plumes = ArrayList<SnowPlume>(32)

    // --- Mảng tuyết trắng đục gãy rời từ phần nhô thừa ở mép hộp & nút bấm (7 hình khối đa dạng) ---
    private class SnowClump {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var widthPx = 0f
        var heightPx = 0f
        var mirror = 1f
        var rot = 0f
        var rotVel = 0f
        var drag = 1.0f
        var mass = 1f
        var flutterPhase = 0f
        var flutterAmp = 0f
        var shapeIdx = 0
        var crumbleTimer = 0f
        var active = false
    }
    private val clumps = Array(96) { SnowClump() }

    // --- Bụi tuyết trắng mịn bay lên khi mảng tuyết chạm đáy hoặc tại vết gãy ---
    private class SnowDust {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var r = 0f
        var growRate = 0f
        var alpha = 0f
        var age = 0f
        var life = 0.5f
        var isCloud = false
        var active = false
    }
    private val dustParticles = Array(220) { SnowDust() }

    // --- Hạt tuyết li ti & bông tuyết rơi liên tục ---
    private class SnowFlake {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var size = 0f
        var alpha = 1f
        var phase = 0f
        var swayAmp = 0f
        var swayFreq = 1f
        var rot = 0f
        var rotVel = 0f
        var spriteIdx = -1 // -1: hạt tròn mềm, 0..2: bông tuyết 6 cánh
        var burstMode = false
        var active = false
    }
    private val flakes = Array(280) { SnowFlake() }
    private var spawnCarry = 0f

    // --- Trường độ cao tuyết tích tụ dưới cạnh đáy ngang (96 cột mịn) ---
    private val bins = 96
    private val snowH = FloatArray(bins)
    private val snowBackH = FloatArray(bins)
    private val tmpH = FloatArray(bins)

    // --- Lưu vị trí chạm trước để nội suy đường di tay mượt không bị đứt đoạn ---
    private var lastTouchX = -1f
    private var lastTouchY = -1f

    // --- Theo dõi các thẻ / thanh / nút có phủ tuyết sẵn trên đỉnh ---
    private data class CapTarget(
        val view: View,
        val kind: Int, // 0: card, 1: pill, 2: button
        val rect: RectF,
        val alpha: Float,
        val seed: Int
    )
    private class CapState(
        var fill: Float = 1f,          // 1.0 = phủ đầy, chỉ giảm theo từng khúc đúng lúc mảng tuyết gãy rơi
        var slideOffsetPx: Float = 0f, // Độ trượt thực tế (px) dọc theo cạnh trên của thẻ
        var overhangPx: Float = 0f,    // Đoạn tuyết đang nhô thừa ra ngoài mép thẻ (>0 bên phải, <0 bên trái)
        var breakLenPx: Float = 24f    // Chiều dài giới hạn trước khi mảng nhô thừa gãy rơi theo vật lý
    )
    private val capTargets = ArrayList<CapTarget>(16)
    private val capStates = HashMap<Int, CapState>()

    // --- Vùng các nút đỏ CTA / ghi chú nổi cần nằm TRÊN lớp tuyết ---
    private val aboveSnowRects = ArrayList<RectF>(8)
    private val aboveSnowPath = Path()

    private val hostLoc = IntArray(2)
    private val viewLoc = IntArray(2)

    // --- Paint & Path dùng lại ---
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bankPath = Path()
    private val backBankPath = Path()
    private val rimPath = Path()
    private val capPath = Path()
    private val capHighlightPath = Path()
    private val capShadowPath = Path()
    private val spriteMatrix = Matrix()

    init {
        isClickable = false
        isFocusable = false
        elevation = dpf(24f)
        buildSprites()
    }

    private fun buildSprites() {
        val sz = (dpf(18f)).toInt().coerceIn(24, 56)
        for (variant in 0..2) {
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val cc = Canvas(bmp)
            val cx = sz * 0.5f
            val cy = sz * 0.5f
            val r = sz * 0.42f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = (sz * (if (variant == 0) 0.055f else 0.048f)).coerceAtLeast(1.1f)
            }
            for (k in 0 until 6) {
                val ang = k * (PI / 3.0)
                val cosA = cos(ang).toFloat()
                val sinA = sin(ang).toFloat()
                cc.drawLine(cx, cy, cx + cosA * r, cy + sinA * r, p)
                val b1 = r * 0.52f
                val bLen1 = r * (if (variant == 1) 0.34f else 0.28f)
                val px1 = cx + cosA * b1
                val py1 = cy + sinA * b1
                for (side in intArrayOf(-1, 1)) {
                    val ba = ang + side * (PI / 3.2)
                    cc.drawLine(px1, py1, px1 + cos(ba).toFloat() * bLen1, py1 + sin(ba).toFloat() * bLen1, p)
                }
                if (variant != 2) {
                    val b2 = r * 0.78f
                    val bLen2 = r * 0.18f
                    val px2 = cx + cosA * b2
                    val py2 = cy + sinA * b2
                    for (side in intArrayOf(-1, 1)) {
                        val ba = ang + side * (PI / 3.0)
                        cc.drawLine(px2, py2, px2 + cos(ba).toFloat() * bLen2, py2 + sin(ba).toFloat() * bLen2, p)
                    }
                }
            }
            p.style = Paint.Style.FILL
            cc.drawCircle(cx, cy, r * 0.13f, p)
            crystalBitmaps.add(bmp)
        }

        buildClumpSprites()

        val psz = 96
        val pb = Bitmap.createBitmap(psz, psz, Bitmap.Config.ARGB_8888)
        val pc = Canvas(pb)
        val pp = Paint(Paint.ANTI_ALIAS_FLAG)
        pp.shader = RadialGradient(
            psz * 0.5f, psz * 0.5f, psz * 0.5f,
            intArrayOf(0xF0FFFFFF.toInt(), 0xB8F2F8FF.toInt(), 0x48DCEEFF, 0x00DCEEFF),
            floatArrayOf(0f, 0.38f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        pc.drawCircle(psz * 0.5f, psz * 0.5f, psz * 0.5f, pp)
        plumeBitmap = pb
    }

    /**
     * Dựng 7 hình khối mảng tuyết TRẮNG ĐỤC 100% (tỉ lệ dẹt ngang tự nhiên như miếng tuyết gãy từ mép hộp):
     * 0: Mảng dẹt gãy góc, 1: Vạt tuyết cong mép, 2: Cụm tuyết 3 thùy xốp, 3: Mảnh nêm vát,
     * 4: Mảng tuyết đôi thắt eo, 5: Khối tuyết dày phồng, 6: Lát tuyết dài mảnh.
     */
    private fun buildClumpSprites() {
        val bw = 84
        val bh = 48
        val cx = bw * 0.5f
        val cy = bh * 0.5f
        val rx = bw * 0.44f
        val ry = bh * 0.38f

        fun makeSmoothPoly(pts: Array<Pair<Float, Float>>): Path {
            val path = Path()
            val n = pts.size
            val last = pts[n - 1]
            val first = pts[0]
            path.moveTo((last.first + first.first) * 0.5f, (last.second + first.second) * 0.5f)
            for (i in 0 until n) {
                val cur = pts[i]
                val nxt = pts[(i + 1) % n]
                path.quadTo(cur.first, cur.second, (cur.first + nxt.first) * 0.5f, (cur.second + nxt.second) * 0.5f)
            }
            path.close()
            return path
        }

        for (shape in 0 until 7) {
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val cc = Canvas(bmp)
            val path = when (shape) {
                0 -> makeSmoothPoly(arrayOf(
                    cx - rx * 0.98f to cy - ry * 0.18f,
                    cx - rx * 0.52f to cy - ry * 0.86f,
                    cx + rx * 0.18f to cy - ry * 0.72f,
                    cx + rx * 0.88f to cy - ry * 0.46f,
                    cx + rx * 0.98f to cy + ry * 0.32f,
                    cx + rx * 0.36f to cy + ry * 0.68f,
                    cx - rx * 0.44f to cy + ry * 0.78f,
                    cx - rx * 0.94f to cy + ry * 0.42f
                ))
                1 -> makeSmoothPoly(arrayOf(
                    cx - rx * 0.96f to cy + ry * 0.25f,
                    cx - rx * 0.36f to cy - ry * 0.88f,
                    cx + rx * 0.44f to cy - ry * 0.82f,
                    cx + rx * 0.98f to cy - ry * 0.05f,
                    cx + rx * 0.42f to cy + ry * 0.28f,
                    cx - rx * 0.28f to cy + ry * 0.52f
                ))
                2 -> Path().apply {
                    addOval(RectF(cx - rx * 0.92f, cy - ry * 0.55f, cx - rx * 0.02f, cy + ry * 0.72f), Path.Direction.CW)
                    addOval(RectF(cx - rx * 0.28f, cy - ry * 0.92f, cx + rx * 0.52f, cy + ry * 0.55f), Path.Direction.CW)
                    addOval(RectF(cx + rx * 0.10f, cy - ry * 0.42f, cx + rx * 0.92f, cy + ry * 0.74f), Path.Direction.CW)
                }
                3 -> makeSmoothPoly(arrayOf(
                    cx - rx * 0.94f to cy - ry * 0.52f,
                    cx + rx * 0.24f to cy - ry * 0.88f,
                    cx + rx * 0.96f to cy - ry * 0.12f,
                    cx + rx * 0.62f to cy + ry * 0.72f,
                    cx - rx * 0.38f to cy + ry * 0.82f,
                    cx - rx * 0.92f to cy + ry * 0.24f
                ))
                4 -> Path().apply {
                    addOval(RectF(cx - rx * 0.96f, cy - ry * 0.68f, cx + rx * 0.12f, cy + ry * 0.68f), Path.Direction.CW)
                    addOval(RectF(cx - rx * 0.08f, cy - ry * 0.54f, cx + rx * 0.96f, cy + ry * 0.72f), Path.Direction.CW)
                }
                5 -> makeSmoothPoly(arrayOf(
                    cx - rx * 0.84f to cy - ry * 0.38f,
                    cx - rx * 0.34f to cy - ry * 0.94f,
                    cx + rx * 0.42f to cy - ry * 0.86f,
                    cx + rx * 0.86f to cy - ry * 0.18f,
                    cx + rx * 0.68f to cy + ry * 0.80f,
                    cx - rx * 0.20f to cy + ry * 0.90f,
                    cx - rx * 0.82f to cy + ry * 0.54f
                ))
                else -> makeSmoothPoly(arrayOf(
                    cx - rx * 1.00f to cy - ry * 0.08f,
                    cx - rx * 0.32f to cy - ry * 0.62f,
                    cx + rx * 0.48f to cy - ry * 0.52f,
                    cx + rx * 1.00f to cy + ry * 0.18f,
                    cx + rx * 0.34f to cy + ry * 0.56f,
                    cx - rx * 0.52f to cy + ry * 0.48f
                ))
            }

            // QUAN TRỌNG: luôn giữ alpha = 255 để mảng tuyết TRẮNG ĐỤC 100%, đồng màu với mũ tuyết & đống tuyết đáy
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                alpha = 255
                shader = LinearGradient(
                    0f, cy - ry, 0f, cy + ry,
                    intArrayOf(0xFFFFFFFF.toInt(), 0xFFF7FBFF.toInt(), 0xFFE3EEF9.toInt()),
                    floatArrayOf(0f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            cc.drawPath(path, p)
            clumpBitmaps.add(bmp)
        }
    }

    /** Nhận sự kiện di tay từ LaunchIntroNoelView (không chặn chạm nút) để gạt/xóa tuyết đọng tại điểm tay di qua. */
    fun onHostTouch(x: Float, y: Float, action: Int) {
        if (!snowActive || fadingOut || suppressUiCaps) return
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                eraseSnowAt(x, y, 0f, 0f)
                lastTouchX = x
                lastTouchY = y
            }
            MotionEvent.ACTION_MOVE -> {
                val px = if (lastTouchX >= 0f) lastTouchX else x
                val py = if (lastTouchY >= 0f) lastTouchY else y
                val dx = x - px
                val dy = y - py
                val dist = hypot(dx, dy)
                val step = dpf(10f)
                val steps = max(1, (dist / step).toInt().coerceAtMost(8))
                for (s in 1..steps) {
                    val f = s.toFloat() / steps
                    eraseSnowAt(px + dx * f, py + dy * f, dx, dy)
                }
                lastTouchX = x
                lastTouchY = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastTouchX = -1f
                lastTouchY = -1f
            }
        }
    }

    private fun eraseSnowAt(tx: Float, ty: Float, vxHint: Float, vyHint: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val brushR = dpf(28f)
        val centerBin = ((tx / w) * (bins - 1)).roundToInt().coerceIn(0, bins - 1)
        val binSpan = max(2, ((brushR / w) * bins).roundToInt())
        var erasedAny = false
        for (i in max(0, centerBin - binSpan)..min(bins - 1, centerBin + binSpan)) {
            val bx = (i.toFloat() / (bins - 1)) * w
            val distX = abs(bx - tx)
            if (distX > brushR) continue
            val surfaceY = h - snowH[i]
            if (snowH[i] > 0.5f && ty >= surfaceY - brushR * 0.85f) {
                val u = 1f - (distX / brushR)
                val smooth = u * u * (3f - 2f * u)
                val targetH = max(0f, (h - ty - brushR * 0.35f)).coerceAtMost(snowH[i])
                val newH = snowH[i] * (1f - smooth) + targetH * smooth
                if (newH < snowH[i] - 0.3f) {
                    erasedAny = true
                    snowH[i] = max(0f, newH)
                    snowBackH[i] = min(snowBackH[i], snowH[i] * 0.92f)
                }
            }
        }
        if (erasedAny) {
            spawnSwipeDust(tx, ty, vxHint, vyHint)
            for (k in 0..2) {
                for (f in flakes) {
                    if (!f.active) {
                        spawnFallingFlake(f, w, fromTop = false, startX = tx + (rng.nextFloat() - 0.5f) * dpf(14f), startY = ty)
                        f.burstMode = true
                        f.vx = (vxHint * 6f).coerceIn(-dpf(180f), dpf(180f)) + (rng.nextFloat() - 0.5f) * dpf(110f)
                        f.vy = -dpf(75f + rng.nextFloat() * 95f) + (vyHint * 2f).coerceIn(-dpf(80f), dpf(40f))
                        f.spriteIdx = -1
                        f.size = dpf(1.3f + rng.nextFloat() * 1.6f)
                        f.alpha = 0.92f
                        break
                    }
                }
            }
        }

        for (t in capTargets) {
            val r = t.rect
            if (tx >= r.left - dpf(8f) && tx <= r.right + dpf(8f) &&
                ty >= r.top - dpf(18f) && ty <= r.top + dpf(16f)
            ) {
                val st = capStates[t.seed] ?: continue
                if (st.fill > 0.04f) {
                    st.fill = (st.fill - 0.22f).coerceAtLeast(0f)
                    st.overhangPx *= 0.4f
                    spawnSwipeDust(tx, r.top, vxHint, vyHint)
                    for (k in 0..1) {
                        for (f in flakes) {
                            if (!f.active) {
                                spawnFallingFlake(f, w, fromTop = false, startX = tx, startY = r.top)
                                f.burstMode = true
                                f.vx = (vxHint * 5f).coerceIn(-dpf(160f), dpf(160f)) + (rng.nextFloat() - 0.5f) * dpf(80f)
                                f.vy = -dpf(45f + rng.nextFloat() * 65f)
                                f.spriteIdx = -1
                                f.size = dpf(1.3f + rng.nextFloat() * 1.5f)
                                f.alpha = 0.92f
                                break
                            }
                        }
                    }
                }
            }
        }
    }

    /** Kích hoạt bùng nổ mảng tuyết trắng mịn + hạt tuyết li ti + bông tuyết khi quả cầu Noel đập đáy. */
    fun triggerImpactBurst(impactX: Float, impactY: Float) {
        val w = width.toFloat().coerceAtLeast(1f)
        snowActive = true
        fadingOut = false
        registerTiltSensor()

        plumes.clear()
        for (i in 0 until 22) {
            val spread = (rng.nextFloat() - 0.5f) * 2f
            val pl = SnowPlume().apply {
                x = impactX + spread * w * 0.16f
                y = impactY - rng.nextFloat() * dpf(14f)
                vx = spread * dpf(210f + rng.nextFloat() * 240f)
                vy = -dpf(290f + rng.nextFloat() * 340f)
                r = dpf(24f + rng.nextFloat() * 34f)
                growRate = dpf(48f + rng.nextFloat() * 44f)
                alpha = 0.58f + rng.nextFloat() * 0.34f
                age = 0f
                life = 0.95f + rng.nextFloat() * 0.75f
                rot = rng.nextFloat() * 360f
                rotVel = (rng.nextFloat() - 0.5f) * 55f
            }
            plumes.add(pl)
        }

        var idx = 0
        for (i in 0 until 92) {
            if (idx >= flakes.size) break
            val f = flakes[idx++]
            val spread = (rng.nextFloat() - 0.5f) * 2f
            f.active = true
            f.burstMode = true
            f.x = impactX + spread * w * 0.18f
            f.y = impactY - rng.nextFloat() * dpf(12f)
            f.vx = spread * dpf(180f + rng.nextFloat() * 320f)
            f.vy = -dpf(320f + rng.nextFloat() * 460f)
            f.size = dpf(1.2f + rng.nextFloat() * 2.1f)
            f.alpha = 0.75f + rng.nextFloat() * 0.25f
            f.phase = rng.nextFloat() * 6.283f
            f.swayAmp = dpf(14f + rng.nextFloat() * 20f)
            f.swayFreq = 1.4f + rng.nextFloat() * 1.4f
            f.rot = rng.nextFloat() * 360f
            f.rotVel = (rng.nextFloat() - 0.5f) * 90f
            f.spriteIdx = -1
        }
        for (i in 0 until 30) {
            if (idx >= flakes.size) break
            val f = flakes[idx++]
            val spread = (rng.nextFloat() - 0.5f) * 2f
            f.active = true
            f.burstMode = true
            f.x = impactX + spread * w * 0.22f
            f.y = impactY - rng.nextFloat() * dpf(16f)
            f.vx = spread * dpf(150f + rng.nextFloat() * 260f)
            f.vy = -dpf(260f + rng.nextFloat() * 380f)
            f.size = dpf(5.4f + rng.nextFloat() * 5.8f)
            f.alpha = 0.80f + rng.nextFloat() * 0.20f
            f.phase = rng.nextFloat() * 6.283f
            f.swayAmp = dpf(20f + rng.nextFloat() * 24f)
            f.swayFreq = 1.1f + rng.nextFloat() * 1.1f
            f.rot = rng.nextFloat() * 360f
            f.rotVel = (rng.nextFloat() - 0.5f) * 85f
            f.spriteIdx = rng.nextInt(3)
        }

        for (i in 0 until bins) {
            val u = i.toFloat() / (bins - 1)
            val wave = 0.75f + 0.25f * sin(u * PI.toFloat() * 3f + 0.5f)
            snowH[i] = max(snowH[i], dpf(6.5f) * wave)
            snowBackH[i] = max(snowBackH[i], dpf(4.8f) * wave)
        }
        depositSnow(impactX, w, dpf(11.0f), sharpPeak = false)

        if (!running) {
            running = true
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    /** Kết thúc mượt mà: tuyết rơi ít dần, lớp tuyết tan dần rồi tắt hẳn khi hết hoạt ảnh khởi động. */
    fun beginGentleFadeOut(durationMs: Long = 1750L, onFinished: (() -> Unit)? = null) {
        if (!snowActive) {
            onFinished?.invoke()
            return
        }
        fadingOut = true
        fadeStartMs = SystemClock.uptimeMillis()
        fadeDurationMs = durationMs.coerceAtLeast(400L)
        onFadeOutFinished = onFinished
        if (!running) {
            running = true
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    private fun spawnFallingFlake(f: SnowFlake, w: Float, fromTop: Boolean, startX: Float = -1f, startY: Float = -1f) {
        val isCrystal = rng.nextFloat() < 0.25f
        val depth = rng.nextFloat()
        f.active = true
        f.burstMode = false
        f.x = if (startX >= 0f) startX else (-w * 0.14f + rng.nextFloat() * w * 1.28f)
        f.y = if (startY >= 0f) startY else if (fromTop) (-dpf(10f) - rng.nextFloat() * dpf(28f)) else rng.nextFloat() * height
        f.vx = (rng.nextFloat() - 0.5f) * dpf(14f)
        f.vy = dpf(44f + depth * 64f + rng.nextFloat() * 20f)
        if (isCrystal) {
            f.spriteIdx = rng.nextInt(3)
            f.size = dpf(4.5f + depth * 5.6f)
            f.alpha = 0.62f + depth * 0.38f
        } else {
            f.spriteIdx = -1
            f.size = dpf(1.1f + depth * 2.0f)
            f.alpha = 0.55f + depth * 0.45f
        }
        f.phase = rng.nextFloat() * 6.283f
        f.swayAmp = dpf(12f + rng.nextFloat() * 18f)
        f.swayFreq = 1.0f + rng.nextFloat() * 1.3f
        f.rot = rng.nextFloat() * 360f
        f.rotVel = (rng.nextFloat() - 0.5f) * 62f
    }

    /**
     * Sinh đúng MẢNG TUYẾT vừa gãy rời từ phần nhô thừa ngoài mép thẻ/nút:
     * - Khớp chiều rộng & độ dày của đoạn tuyết vừa gãy, có góc nghiêng ban đầu theo độ võng trọng lực.
     * - Kèm 1-2 mảnh vụn nhỏ + bụi tuyết trắng bay nhẹ tại vết gãy cho thật tự nhiên.
     */
    private fun spawnBrokenSlab(
        snapCenterX: Float,
        snapCenterY: Float,
        slabWidthPx: Float,
        slabHeightPx: Float,
        tiltDir: Float,
        tiltMag: Float,
        initialDroopDeg: Float,
        isCrumb: Boolean = false
    ) {
        for (cl in clumps) {
            if (!cl.active) {
                cl.active = true
                if (isCrumb) {
                    cl.widthPx = dpf(4.2f + rng.nextFloat() * 3.4f)
                    cl.heightPx = dpf(2.8f + rng.nextFloat() * 2.4f)
                    cl.mass = 0.38f + rng.nextFloat() * 0.22f
                    cl.drag = 1.85f + rng.nextFloat() * 0.55f
                    cl.vx = tiltDir * dpf(10f + tiltMag * 28f) + (rng.nextFloat() - 0.5f) * dpf(26f)
                    cl.vy = dpf(10f + rng.nextFloat() * 24f)
                    cl.rot = rng.nextFloat() * 360f
                    cl.rotVel = tiltDir * (140f + rng.nextFloat() * 210f)
                    cl.flutterAmp = dpf(18f)
                } else {
                    cl.widthPx = slabWidthPx.coerceIn(dpf(12f), dpf(30f))
                    cl.heightPx = (slabHeightPx * (0.85f + rng.nextFloat() * 0.35f)).coerceIn(dpf(5.5f), dpf(13.5f))
                    cl.mass = (cl.widthPx / dpf(18f)).coerceIn(0.75f, 1.85f)
                    cl.drag = (1.15f / cl.mass).coerceIn(0.55f, 1.35f)
                    cl.vx = tiltDir * dpf(16f + tiltMag * 34f)
                    cl.vy = dpf(22f + tiltMag * 26f)
                    cl.rot = initialDroopDeg
                    // Mô-men xoay khi mảng tuyết bật gãy khỏi mép hộp
                    cl.rotVel = tiltDir * (110f + rng.nextFloat() * 145f)
                    cl.flutterAmp = dpf(8f)
                }
                cl.shapeIdx = rng.nextInt(max(1, clumpBitmaps.size))
                cl.mirror = if (rng.nextBoolean()) 1f else -1f
                cl.x = snapCenterX
                cl.y = snapCenterY
                cl.flutterPhase = rng.nextFloat() * 6.283f
                cl.crumbleTimer = 0.08f + rng.nextFloat() * 0.14f

                if (!isCrumb) {
                    // Vết gãy tung 1-2 mảnh tuyết nhỏ + bụi tuyết mịn ngay tại mép vừa tách
                    val fractureX = snapCenterX - tiltDir * slabWidthPx * 0.45f
                    val crumbs = 1 + rng.nextInt(2)
                    for (cIdx in 0 until crumbs) {
                        spawnBrokenSlab(
                            fractureX + (rng.nextFloat() - 0.5f) * dpf(4f),
                            snapCenterY + rng.nextFloat() * dpf(2f),
                            0f, 0f, tiltDir, tiltMag, 0f, isCrumb = true
                        )
                    }
                    for (k in 0..2) {
                        spawnCrumbleSpeck(fractureX, snapCenterY, tiltDir * dpf(14f), -dpf(14f))
                    }
                }
                break
            }
        }
    }

    /** Bụi tuyết nhỏ rơi rụng nhẹ từ mảng tuyết đang lật trên không hoặc tại vết gãy. */
    private fun spawnCrumbleSpeck(x: Float, y: Float, vxBase: Float, vyBase: Float) {
        for (d in dustParticles) {
            if (!d.active) {
                d.active = true
                d.isCloud = false
                d.x = x + (rng.nextFloat() - 0.5f) * dpf(5f)
                d.y = y + (rng.nextFloat() - 0.5f) * dpf(4f)
                d.vx = vxBase + (rng.nextFloat() - 0.5f) * dpf(28f)
                d.vy = vyBase + (rng.nextFloat() - 0.5f) * dpf(20f)
                d.r = dpf(0.95f + rng.nextFloat() * 1.15f)
                d.growRate = 0f
                d.alpha = 0.68f + rng.nextFloat() * 0.24f
                d.age = 0f
                d.life = 0.30f + rng.nextFloat() * 0.26f
                break
            }
        }
    }

    /** Tung bụi tuyết (làn khói tuyết mịn + các hạt bột tuyết bay ngược lên) khi mảng tuyết rơi chạm đáy. */
    private fun spawnImpactDust(x: Float, y: Float, mass: Float, impactVy: Float) {
        val energy = ((impactVy / dpf(250f)).coerceIn(0.50f, 1.50f)) * mass.coerceIn(0.6f, 1.7f)
        val cloudCount = if (mass >= 1.1f) 3 else 2
        var spawnedClouds = 0
        for (d in dustParticles) {
            if (!d.active) {
                d.active = true
                d.isCloud = true
                val spread = (rng.nextFloat() - 0.5f) * 2f
                d.x = x + spread * dpf(6f)
                d.y = y - dpf(1.5f)
                d.vx = spread * dpf(24f + rng.nextFloat() * 48f) * energy
                d.vy = -dpf(28f + rng.nextFloat() * 44f) * energy
                d.r = dpf(7.0f + rng.nextFloat() * 6.0f) * mass.coerceIn(0.8f, 1.4f)
                d.growRate = dpf(18f + rng.nextFloat() * 14f)
                d.alpha = 0.48f + rng.nextFloat() * 0.24f
                d.age = 0f
                d.life = 0.44f + rng.nextFloat() * 0.30f
                spawnedClouds++
                if (spawnedClouds >= cloudCount) break
            }
        }

        val speckCount = (7 + (mass * 5.0f).toInt()).coerceIn(7, 15)
        var spawnedSpecks = 0
        for (d in dustParticles) {
            if (!d.active) {
                d.active = true
                d.isCloud = false
                val spread = (rng.nextFloat() - 0.5f) * 2f
                d.x = x + spread * dpf(5f)
                d.y = y - rng.nextFloat() * dpf(2.5f)
                d.vx = spread * dpf(34f + rng.nextFloat() * 102f) * energy
                d.vy = -dpf(50f + rng.nextFloat() * 112f) * energy
                d.r = dpf(1.0f + rng.nextFloat() * 1.45f)
                d.growRate = 0f
                d.alpha = 0.76f + rng.nextFloat() * 0.24f
                d.age = 0f
                d.life = 0.45f + rng.nextFloat() * 0.42f
                spawnedSpecks++
                if (spawnedSpecks >= speckCount) break
            }
        }
    }

    private fun spawnSwipeDust(x: Float, y: Float, vxHint: Float, vyHint: Float) {
        for (k in 0..1) {
            for (d in dustParticles) {
                if (!d.active) {
                    d.active = true
                    d.isCloud = true
                    d.x = x + (rng.nextFloat() - 0.5f) * dpf(10f)
                    d.y = y + (rng.nextFloat() - 0.5f) * dpf(6f)
                    d.vx = (vxHint * 3.5f).coerceIn(-dpf(90f), dpf(90f)) + (rng.nextFloat() - 0.5f) * dpf(30f)
                    d.vy = -dpf(22f + rng.nextFloat() * 34f) + (vyHint * 1.2f).coerceIn(-dpf(40f), dpf(20f))
                    d.r = dpf(6f + rng.nextFloat() * 5f)
                    d.growRate = dpf(12f)
                    d.alpha = 0.36f
                    d.age = 0f
                    d.life = 0.35f + rng.nextFloat() * 0.20f
                    break
                }
            }
        }
    }

    private fun depositSnow(x: Float, w: Float, amount: Float, sharpPeak: Boolean) {
        if (w <= 1f) return
        val maxCap = min(height * 0.30f, dpf(108f))
        val pos = ((x / w) * (bins - 1)).coerceIn(0f, (bins - 1).toFloat())
        val center = pos.roundToInt()
        if (sharpPeak) {
            for (o in -2..2) {
                val idx = center + o
                if (idx in 0 until bins) {
                    val wt = when (abs(o)) {
                        0 -> 0.56f
                        1 -> 0.19f
                        else -> 0.03f
                    }
                    val cur = snowH[idx]
                    val damp = (1f - (cur / maxCap).coerceIn(0f, 0.90f))
                    snowH[idx] = (cur + amount * wt * damp).coerceAtMost(maxCap)
                    snowBackH[idx] = (snowBackH[idx] + amount * wt * 0.52f * damp).coerceAtMost(maxCap * 0.90f)
                }
            }
        } else {
            for (o in -2..2) {
                val idx = center + o
                if (idx in 0 until bins) {
                    val wt = when (abs(o)) {
                        0 -> 0.44f
                        1 -> 0.22f
                        else -> 0.06f
                    }
                    val cur = snowH[idx]
                    val damp = (1f - (cur / maxCap).coerceIn(0f, 0.94f))
                    snowH[idx] = (cur + amount * wt * damp).coerceAtMost(maxCap)
                    snowBackH[idx] = (snowBackH[idx] + amount * wt * 0.65f * damp).coerceAtMost(maxCap * 0.88f)
                }
            }
        }
    }

    private fun registerTiltSensor() {
        if (sensorRegistered || accelSensor == null) return
        try {
            sensorManager?.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME)
            sensorRegistered = true
        } catch (_: Throwable) {}
    }

    fun stopAndRelease() {
        running = false
        snowActive = false
        onFadeOutFinished = null
        onTiltListener = null
        if (sensorRegistered) {
            try { sensorManager?.unregisterListener(this) } catch (_: Throwable) {}
            sensorRegistered = false
        }
        for (b in crystalBitmaps) {
            if (!b.isRecycled) b.recycle()
        }
        crystalBitmaps.clear()
        for (b in clumpBitmaps) {
            if (!b.isRecycled) b.recycle()
        }
        clumpBitmaps.clear()
        plumeBitmap?.let { if (!it.isRecycled) it.recycle() }
        plumeBitmap = null
    }

    override fun onDetachedFromWindow() {
        stopAndRelease()
        super.onDetachedFromWindow()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val rot = try {
            if (Build.VERSION.SDK_INT >= 30) {
                display?.rotation ?: Surface.ROTATION_90
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_90
            }
        } catch (_: Throwable) {
            Surface.ROTATION_90
        }
        val screenGravityX = when (rot) {
            Surface.ROTATION_90 -> ay
            Surface.ROTATION_270 -> -ay
            Surface.ROTATION_180 -> ax
            else -> -ax
        }
        targetTiltX = (screenGravityX / 5.8f).coerceIn(-1f, 1f)
    }

    private fun collectTargets() {
        capTargets.clear()
        aboveSnowRects.clear()
        hostRoot.getLocationInWindow(hostLoc)
        val hx = hostLoc[0].toFloat()
        val hy = hostLoc[1].toFloat()
        walkView(hostRoot, 1f, hx, hy)
    }

    private fun walkView(v: View, parentAlpha: Float, hx: Float, hy: Float) {
        if (v === this || v.visibility != VISIBLE) return
        val effAlpha = parentAlpha * v.alpha
        if (effAlpha <= 0.03f) return

        val t = v.tag as? String
        if (t != null) {
            val isCap = t.startsWith("noel_snow_cap_")
            // Các nút đỏ CTA (noel_red_cta / noel_snow_cap_btn) nằm SAU lớp tuyết; chỉ giữ ghi chú nổi (noel_above_snow) trên lớp tuyết
            val isAboveSnow = (t == "noel_above_snow")
            if (isCap || isAboveSnow) {
                val w = v.width
                val h = v.height
                if (w > 20 && h > 14) {
                    v.getLocationInWindow(viewLoc)
                    val left = viewLoc[0] - hx
                    val top = viewLoc[1] - hy
                    val right = left + w * v.scaleX
                    val bottom = top + h * v.scaleY
                    if (right > 0f && left < width && bottom > 0f && top < height) {
                        val rect = RectF(left, top, right, bottom)
                        if (isCap && !suppressUiCaps) {
                            val kind = when (t) {
                                "noel_snow_cap_pill" -> 1
                                "noel_snow_cap_btn" -> 2
                                else -> 0
                            }
                            capTargets.add(
                                CapTarget(
                                    view = v,
                                    kind = kind,
                                    rect = rect,
                                    alpha = effAlpha.coerceIn(0f, 1f),
                                    seed = System.identityHashCode(v)
                                )
                            )
                        }
                        if (isAboveSnow && effAlpha > 0.45f) {
                            aboveSnowRects.add(rect)
                        }
                    }
                }
            }
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                walkView(v.getChildAt(i), effAlpha, hx, hy)
            }
        }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!snowActive) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
        lastFrameMs = now

        var flakeMasterAlpha = 1f
        var bankMasterAlpha = 1f
        var spawnFactor = 1f
        if (fadingOut) {
            val u = ((now - fadeStartMs).toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
            spawnFactor = (1f - u / 0.35f).coerceIn(0f, 1f)
            val bankU = (u / 0.55f).coerceIn(0f, 1f)
            bankMasterAlpha = (1f - bankU) * (1f - bankU)
            val flakeU = ((u - 0.18f) / 0.82f).coerceIn(0f, 1f)
            flakeMasterAlpha = 1f - flakeU * flakeU * (3f - 2f * flakeU)
            if (u >= 1f) {
                snowActive = false
                running = false
                val cb = onFadeOutFinished
                onFadeOutFinished = null
                cb?.invoke()
                return
            }
        }

        tiltX += (targetTiltX - tiltX) * min(1f, dt * 7.2f)
        onTiltListener?.invoke(tiltX)
        val tiltWind = tiltX * dpf(160f)

        if (bankMasterAlpha > 0.01f) {
            collectTargets()
        } else {
            capTargets.clear()
            aboveSnowRects.clear()
        }

        val hasCutout = aboveSnowRects.isNotEmpty()
        if (hasCutout) {
            aboveSnowPath.reset()
            for (r in aboveSnowRects) {
                val rad = min(dpf(24f), r.height() * 0.5f)
                aboveSnowPath.addRoundRect(r, rad, rad, Path.Direction.CW)
            }
        }

        val savedLayer = if (hasCutout) {
            val sc = c.save()
            c.clipOutPath(aboveSnowPath)
            sc
        } else -1

        // 1. Cập nhật & vẽ CÁC MẢNG TUYẾT GÃY RƠI THEO VẬT LÝ -> chạm đáy bồi thành THÁP TUYẾT + tung BỤI TUYẾT
        val clumpGravY = dpf(490f)
        val clumpGravX = tiltX * dpf(210f)
        val clumpAlpha = (flakeMasterAlpha * 255f).toInt().coerceIn(0, 255)
        for (cl in clumps) {
            if (!cl.active) continue
            val airDrag = exp((-cl.drag * dt).toDouble()).toFloat()
            cl.flutterPhase += dt * (4.0f + cl.drag * 1.2f)
            val flutterAx = cos(cl.flutterPhase) * cl.flutterAmp * 2.4f
            cl.vx = cl.vx * airDrag + (clumpGravX + flutterAx) * dt
            cl.vy = cl.vy * (0.55f + 0.45f * airDrag) + clumpGravY * dt
            cl.x += cl.vx * dt
            cl.y += cl.vy * dt
            cl.rot += cl.rotVel * dt
            cl.rotVel *= exp((-0.45f * dt).toDouble()).toFloat()

            cl.crumbleTimer -= dt
            if (cl.crumbleTimer <= 0f) {
                cl.crumbleTimer = 0.09f + rng.nextFloat() * 0.14f
                if (cl.mass >= 0.75f && rng.nextFloat() < 0.50f) {
                    spawnCrumbleSpeck(cl.x, cl.y, cl.vx * 0.30f, cl.vy * 0.18f)
                }
            }

            if (cl.x < -dpf(42f) || cl.x > w + dpf(42f)) {
                cl.active = false
                continue
            }
            val binIdx = ((cl.x / w) * (bins - 1)).roundToInt().coerceIn(0, bins - 1)
            val groundY = h - snowH[binIdx] * 0.92f
            if (cl.y + cl.heightPx * 0.35f >= groundY) {
                if (!fadingOut) {
                    val depositAmt = dpf(6.8f) * cl.mass
                    depositSnow(cl.x, w, depositAmt, sharpPeak = true)
                    spawnImpactDust(cl.x, groundY, cl.mass, cl.vy)
                }
                cl.active = false
                continue
            }

            if (clumpAlpha > 4 && cl.shapeIdx in 0 until clumpBitmaps.size) {
                val bmp = clumpBitmaps[cl.shapeIdx]
                if (!bmp.isRecycled) {
                    spritePaint.alpha = clumpAlpha
                    val sx = (cl.widthPx / bmp.width) * cl.mirror
                    val sy = (cl.heightPx / bmp.height)
                    spriteMatrix.reset()
                    spriteMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
                    spriteMatrix.postScale(sx, sy)
                    spriteMatrix.postRotate(cl.rot)
                    spriteMatrix.postTranslate(cl.x, cl.y)
                    c.drawBitmap(bmp, spriteMatrix, spritePaint)
                }
            }
        }

        // 2. Mảng tuyết trắng mịn bay lên lúc đập đáy
        if (plumes.isNotEmpty()) {
            val pb = plumeBitmap
            var i = plumes.size - 1
            while (i >= 0) {
                val pl = plumes[i]
                pl.age += dt
                if (pl.age >= pl.life) {
                    plumes.removeAt(i)
                    i--
                    continue
                }
                val drag = exp(-dt * 2.15)
                pl.vx = (pl.vx * drag + tiltWind * dt * 0.45f).toFloat()
                pl.vy = (pl.vy * drag + dpf(145f) * dt).toFloat()
                pl.x += pl.vx * dt
                pl.y += pl.vy * dt
                pl.r += pl.growRate * dt
                pl.rot += pl.rotVel * dt

                val p = (pl.age / pl.life).coerceIn(0f, 1f)
                val env = (1f - p) * (1f - p) * flakeMasterAlpha
                val a = (pl.alpha * env * 255f).toInt().coerceIn(0, 255)
                if (a > 3 && pb != null && !pb.isRecycled) {
                    spritePaint.alpha = a
                    val sc = (pl.r * 2f) / pb.width
                    spriteMatrix.reset()
                    spriteMatrix.postTranslate(-pb.width * 0.5f, -pb.height * 0.5f)
                    spriteMatrix.postScale(sc, sc)
                    spriteMatrix.postRotate(pl.rot)
                    spriteMatrix.postTranslate(pl.x, pl.y)
                    c.drawBitmap(pb, spriteMatrix, spritePaint)
                }
                i--
            }
        }

        // 3. Sinh thêm tuyết rơi
        if (spawnFactor > 0.01f) {
            spawnCarry += dt * 48f * spawnFactor
            while (spawnCarry >= 1f) {
                spawnCarry -= 1f
                for (f in flakes) {
                    if (!f.active) {
                        spawnFallingFlake(f, w, fromTop = true)
                        break
                    }
                }
            }
        }

        // 4. Cập nhật & vẽ các hạt tuyết li ti + bông tuyết rơi
        paint.style = Paint.Style.FILL
        paint.shader = null
        for (f in flakes) {
            if (!f.active) continue
            if (f.burstMode) {
                val drag = exp(-dt * 2.4)
                f.vx = (f.vx * drag + tiltWind * dt * 0.8f).toFloat()
                f.vy = (f.vy * drag + dpf(480f) * dt).toFloat()
                if (f.vy > dpf(42f)) {
                    f.burstMode = false
                    f.vy = dpf(48f + rng.nextFloat() * 48f)
                }
            } else {
                f.phase += f.swayFreq * dt
                val swayVx = cos(f.phase) * f.swayAmp
                f.vx += ((tiltWind + swayVx) - f.vx) * min(1f, dt * 3.8f)
            }
            f.x += f.vx * dt
            f.y += f.vy * dt
            f.rot += f.rotVel * dt

            if (f.x < -w * 0.16f) f.x += w * 1.32f
            else if (f.x > w * 1.16f) f.x -= w * 1.32f

            val binIdx = ((f.x / w) * (bins - 1)).roundToInt().coerceIn(0, bins - 1)
            val groundY = h - snowH[binIdx] * 0.88f
            if (f.y >= groundY && !f.burstMode) {
                if (!fadingOut) {
                    val add = if (f.spriteIdx >= 0) dpf(2.55f) else dpf(1.45f)
                    depositSnow(f.x, w, add, sharpPeak = false)
                    spawnFallingFlake(f, w, fromTop = true)
                } else {
                    f.active = false
                }
                continue
            }

            if (f.y > h + dpf(16f)) {
                f.active = false
                continue
            }

            val a = (f.alpha * flakeMasterAlpha * 255f).toInt().coerceIn(0, 255)
            if (a <= 2) continue
            if (f.spriteIdx in 0 until crystalBitmaps.size) {
                val bmp = crystalBitmaps[f.spriteIdx]
                if (!bmp.isRecycled) {
                    spritePaint.alpha = a
                    val sc = (f.size * 2f) / bmp.width
                    spriteMatrix.reset()
                    spriteMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
                    spriteMatrix.postScale(sc, sc)
                    spriteMatrix.postRotate(f.rot)
                    spriteMatrix.postTranslate(f.x, f.y)
                    c.drawBitmap(bmp, spriteMatrix, spritePaint)
                }
            } else {
                paint.color = (a shl 24) or 0xFFFFFF
                c.drawCircle(f.x, f.y, f.size, paint)
            }
        }

        // 5. Vật lý góc nghỉ giữ các THÁP TUYẾT rõ nét + giữ vết tay gạt
        updateBottomSnowPhysics(dt, h)
        if (bankMasterAlpha > 0.01f) {
            drawBottomSnowBank(c, w, h, bankMasterAlpha)
        }

        // 6. Vẽ BỤI TUYẾT bay lên ngay trên mặt đống tuyết khi mảng tuyết chạm đáy
        val pb = plumeBitmap
        paint.style = Paint.Style.FILL
        paint.shader = null
        for (d in dustParticles) {
            if (!d.active) continue
            d.age += dt
            if (d.age >= d.life) {
                d.active = false
                continue
            }
            val drag = exp((-dt * if (d.isCloud) 3.6 else 4.6)).toFloat()
            d.vx = d.vx * drag + tiltWind * dt * 0.32f
            d.vy = d.vy * drag + dpf(if (d.isCloud) 42f else 185f) * dt
            d.x += d.vx * dt
            d.y += d.vy * dt
            d.r += d.growRate * dt

            val p = (d.age / d.life).coerceIn(0f, 1f)
            val env = (1f - p) * (1f - p) * flakeMasterAlpha
            val a = (d.alpha * env * 255f).toInt().coerceIn(0, 255)
            if (a <= 3) continue
            if (d.isCloud) {
                if (pb != null && !pb.isRecycled) {
                    spritePaint.alpha = a
                    val sc = (d.r * 2f) / pb.width
                    spriteMatrix.reset()
                    spriteMatrix.postTranslate(-pb.width * 0.5f, -pb.height * 0.5f)
                    spriteMatrix.postScale(sc, sc)
                    spriteMatrix.postTranslate(d.x, d.y)
                    c.drawBitmap(pb, spriteMatrix, spritePaint)
                }
            } else {
                paint.color = (a shl 24) or 0xFFFFFF
                c.drawCircle(d.x, d.y, d.r, paint)
            }
        }

        if (savedLayer >= 0) {
            c.restoreToCount(savedLayer)
        }

        // 7. Vẽ lớp tuyết phủ trên đỉnh thẻ/nút: trượt tới mép -> nhô thừa & võng xuống -> GÃY RỜI từng mảng
        if (!suppressUiCaps && bankMasterAlpha > 0.01f) {
            drawUiSnowCaps(c, dt, bankMasterAlpha)
        }

        if (running) {
            postInvalidateOnAnimation()
        }
    }

    private fun updateBottomSnowPhysics(dt: Float, h: Float) {
        val maxEdgeCap = min(h * 0.30f, dpf(108f))
        val reposeSlope = dpf(5.2f)
        val relaxRate = min(0.32f, (2.4f + abs(tiltX) * 4.5f) * dt)
        val tiltDrive = tiltX * dpf(2.2f)

        System.arraycopy(snowH, 0, tmpH, 0, bins)
        for (i in 0 until bins - 1) {
            val diff = (snowH[i] - snowH[i + 1]) + tiltDrive
            val excess = when {
                diff > reposeSlope -> diff - reposeSlope
                diff < -reposeSlope -> diff + reposeSlope
                else -> 0f
            }
            if (excess != 0f) {
                val flow = (excess * relaxRate * 0.5f).coerceIn(-snowH[i + 1] * 0.42f, snowH[i] * 0.42f)
                tmpH[i] -= flow
                tmpH[i + 1] += flow
            }
        }
        for (i in 0 until bins) {
            snowH[i] = tmpH[i].coerceIn(0f, maxEdgeCap)
        }

        System.arraycopy(snowBackH, 0, tmpH, 0, bins)
        val backDrive = tiltX * dpf(1.7f)
        for (i in 0 until bins - 1) {
            val diff = (snowBackH[i] - snowBackH[i + 1]) + backDrive
            val excess = when {
                diff > reposeSlope * 0.78f -> diff - reposeSlope * 0.78f
                diff < -reposeSlope * 0.78f -> diff + reposeSlope * 0.78f
                else -> 0f
            }
            if (excess != 0f) {
                val flow = (excess * relaxRate * 0.35f).coerceIn(-snowBackH[i + 1] * 0.42f, snowBackH[i] * 0.42f)
                tmpH[i] -= flow
                tmpH[i + 1] += flow
            }
        }
        for (i in 0 until bins) {
            snowBackH[i] = tmpH[i].coerceIn(0f, maxEdgeCap * 0.90f)
        }
    }

    private fun drawBottomSnowBank(c: Canvas, w: Float, h: Float, masterAlpha: Float) {
        var maxH = 0f
        for (i in 0 until bins) if (snowH[i] > maxH) maxH = snowH[i]
        if (maxH < 0.6f) return

        val stepX = w / (bins - 1)
        val ma = (masterAlpha * 255f).toInt().coerceIn(0, 255)

        backBankPath.reset()
        backBankPath.moveTo(0f, h)
        var prevX = 0f
        var prevY = h - snowBackH[0] * 1.12f - dpf(1.0f)
        backBankPath.lineTo(prevX, prevY)
        for (i in 1 until bins) {
            val x = i * stepX
            val wave = sin(i * 0.34f + 1.1f) * dpf(1.3f) * min(1f, snowBackH[i] / dpf(6f))
            val y = h - snowBackH[i] * 1.12f - dpf(0.8f) - wave
            val midX = (prevX + x) * 0.5f
            val midY = (prevY + y) * 0.5f
            backBankPath.quadTo(prevX, prevY, midX, midY)
            prevX = x; prevY = y
        }
        backBankPath.lineTo(w, prevY)
        backBankPath.lineTo(w, h)
        backBankPath.close()

        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.shader = LinearGradient(
            0f, h - maxH * 1.2f, 0f, h,
            intArrayOf((ma shl 24) or 0xDDEAF8, (ma shl 24) or 0xC6DAF0),
            null, Shader.TileMode.CLAMP
        )
        c.drawPath(backBankPath, paint)

        bankPath.reset()
        rimPath.reset()
        bankPath.moveTo(0f, h)
        prevX = 0f
        prevY = h - snowH[0]
        bankPath.lineTo(prevX, prevY)
        rimPath.moveTo(prevX, prevY)
        for (i in 1 until bins) {
            val x = i * stepX
            val y = h - snowH[i]
            val midX = (prevX + x) * 0.5f
            val midY = (prevY + y) * 0.5f
            bankPath.quadTo(prevX, prevY, midX, midY)
            rimPath.quadTo(prevX, prevY, midX, midY)
            prevX = x; prevY = y
        }
        bankPath.lineTo(w, prevY)
        rimPath.lineTo(w, prevY)
        bankPath.lineTo(w, h)
        bankPath.close()

        paint.alpha = 255
        paint.shader = LinearGradient(
            0f, h - maxH, 0f, h,
            intArrayOf((ma shl 24) or 0xFFFFFF, (ma shl 24) or 0xF5F9FF, (ma shl 24) or 0xE6EFFA),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawPath(bankPath, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(1.3f)
        paint.color = (ma shl 24) or 0xFFFFFF
        c.drawPath(rimPath, paint)
        paint.style = Paint.Style.FILL
    }

    /**
     * Phủ lớp tuyết TRẮNG ĐỤC 100% trên đỉnh thẻ/nút với cơ chế GÃY MẢNG THẬT:
     * 1. Khi nghiêng máy, mảng tuyết trượt dọc tới sát mép hộp.
     * 2. Chạm mép rồi tuyết tiếp tục NHÔ THỪA RA NGOÀI mép một đoạn và hơi VÕNG XUỐNG theo trọng lực.
     * 3. Khi phần nhô thừa đạt ngưỡng chịu lực -> GÃY RỜI dứt khoát (phần mũ tuyết ngắn lại đúng đoạn vừa gãy)
     *    và mảng tuyết trắng đục rơi tự do + xoay lật theo vật lý xuống đáy!
     */
    private fun drawUiSnowCaps(c: Canvas, dt: Float, masterAlpha: Float) {
        if (capTargets.isEmpty()) return

        for (t in capTargets) {
            val st = capStates.getOrPut(t.seed) {
                CapState(
                    fill = 1f,
                    slideOffsetPx = 0f,
                    overhangPx = 0f,
                    breakLenPx = dpf(16f + rng.nextFloat() * 14f)
                )
            }
            val r = t.rect
            val w = r.width()
            if (w < dpf(24f)) continue

            val inset = when (t.kind) {
                1 -> min(dpf(18f), w * 0.07f)
                2 -> min(dpf(10f), w * 0.12f)
                else -> min(dpf(8f), w * 0.05f)
            }
            val edgeLeft = r.left + inset * 0.25f
            val edgeRight = r.right - inset * 0.25f
            val fullSpan = (w - inset * 1.6f).coerceAtLeast(dpf(14f))
            val activeSpan = (fullSpan * st.fill).coerceAtLeast(dpf(10f))
            val baseCenter = (r.left + r.right) * 0.5f
            val maxSlideLeft = edgeLeft - (baseCenter - activeSpan * 0.5f)   // <= 0
            val maxSlideRight = edgeRight - (baseCenter + activeSpan * 0.5f) // >= 0

            val tilting = !fadingOut && abs(tiltX) > 0.14f && t.alpha > 0.35f
            val topY = r.top + dpf(1.0f)

            val baseThick = when (t.kind) {
                1 -> dpf(8.8f)
                2 -> dpf(7.8f)
                else -> dpf(8.0f)
            } * (0.55f + 0.45f * st.fill)

            if (tilting && st.fill > 0.05f) {
                val intensity = ((abs(tiltX) - 0.14f) / 0.86f).coerceIn(0.20f, 1f)
                val dir = sign(tiltX)
                val slideSpeed = dpf(108f) * intensity
                val desiredSlide = st.slideOffsetPx + dir * slideSpeed * dt

                // Nếu đổi hướng nghiêng, kéo phần nhô thừa bên cũ về trước
                if (st.overhangPx * dir < 0f) {
                    val retract = min(abs(st.overhangPx), slideSpeed * dt * 1.3f)
                    st.overhangPx += dir * retract
                } else if (dir > 0f && desiredSlide >= maxSlideRight) {
                    st.slideOffsetPx = maxSlideRight
                    // Tuyết bắt đầu nhô thừa ra ngoài mép phải
                    val overhangSpeed = dpf(38f + 36f * intensity)
                    st.overhangPx += overhangSpeed * dt
                } else if (dir < 0f && desiredSlide <= maxSlideLeft) {
                    st.slideOffsetPx = maxSlideLeft
                    // Tuyết bắt đầu nhô thừa ra ngoài mép trái
                    val overhangSpeed = dpf(38f + 36f * intensity)
                    st.overhangPx -= overhangSpeed * dt
                } else {
                    st.slideOffsetPx = desiredSlide.coerceIn(maxSlideLeft, maxSlideRight)
                    st.overhangPx *= max(0f, 1f - dt * 5f)
                }

                // Kiểm tra ngưỡng GÃY MẢNG: phần nhô thừa vượt quá breakLenPx (hoặc hết tuyết trên hộp)
                val maxPossibleBreak = min(st.breakLenPx, activeSpan * 0.85f).coerceAtLeast(dpf(12f))
                if (abs(st.overhangPx) >= maxPossibleBreak) {
                    val snapDir = sign(st.overhangPx)
                    val snapLen = abs(st.overhangPx)
                    val edgeX = if (snapDir > 0f) edgeRight else edgeLeft
                    val snapCenterX = edgeX + snapDir * (snapLen * 0.52f)
                    val snapCenterY = topY + dpf(2.2f)
                    val droopDeg = snapDir * (12f + rng.nextFloat() * 8f)

                    spawnBrokenSlab(
                        snapCenterX = snapCenterX,
                        snapCenterY = snapCenterY,
                        slabWidthPx = snapLen,
                        slabHeightPx = baseThick * 1.05f,
                        tiltDir = snapDir,
                        tiltMag = intensity,
                        initialDroopDeg = droopDeg,
                        isCrumb = false
                    )

                    // Cắt ngắn mũ tuyết đi ĐÚNG bằng chiều dài khúc tuyết vừa gãy rơi!
                    val cutFraction = (snapLen / fullSpan).coerceIn(0.10f, 0.34f)
                    st.fill = (st.fill - cutFraction).coerceAtLeast(0f)
                    st.overhangPx = 0f
                    st.breakLenPx = dpf(15f + rng.nextFloat() * 15f)
                    // Giữ mép tuyết mới vừa gãy nằm sát đúng cạnh hộp để chuẩn bị trượt ra tiếp
                    val newSpan = (fullSpan * st.fill).coerceAtLeast(dpf(10f))
                    st.slideOffsetPx = if (snapDir > 0f) {
                        edgeRight - (baseCenter + newSpan * 0.5f)
                    } else {
                        edgeLeft - (baseCenter - newSpan * 0.5f)
                    }
                }
            } else if (!tilting) {
                // Dựng thẳng -> phần nhô thừa rút nhẹ và tuyết rơi hồi phục dần
                st.overhangPx += (0f - st.overhangPx) * min(1f, dt * 4.5f)
                st.slideOffsetPx += (0f - st.slideOffsetPx) * min(1f, dt * 2.2f)
                st.fill = (st.fill + dt * 0.18f).coerceAtMost(1f)
            }

            if (st.fill <= 0.04f) continue

            val effA = t.alpha * masterAlpha
            if (effA <= 0.02f) continue

            val curSpan = (fullSpan * st.fill).coerceAtLeast(dpf(10f))
            val center = baseCenter + st.slideOffsetPx + st.overhangPx
            val x0 = center - curSpan * 0.5f
            val x1 = center + curSpan * 0.5f
            val span = (x1 - x0).coerceAtLeast(dpf(10f))

            val segs = when {
                span > dpf(300f) -> 20
                span > dpf(150f) -> 14
                else -> 10
            }
            val s0 = (t.seed and 0xFF) * 0.13f
            val s1 = ((t.seed shr 8) and 0xFF) * 0.17f
            val normSlide = if (maxSlideRight > 1f) (st.slideOffsetPx / maxSlideRight).coerceIn(-1f, 1f) else 0f
            val maxOverhang = max(dpf(12f), st.breakLenPx)

            capPath.reset()
            capHighlightPath.reset()
            capShadowPath.reset()

            val topPtsX = FloatArray(segs + 1)
            val topPtsY = FloatArray(segs + 1)
            val botPtsY = FloatArray(segs + 1)
            for (i in 0..segs) {
                val u = i.toFloat() / segs
                val px = x0 + span * u
                val sinU = sin(u * PI.toFloat()).coerceAtLeast(0f)
                val taper = sinU.pow(0.36f)
                val mound = 0.68f + 0.32f * sin(u * 11.0f + s0) * cos(u * 4.5f + s1)
                val tiltWeight = (1f + normSlide * (u - 0.5f) * 0.45f).coerceIn(0.55f, 1.40f)
                val rise = baseThick * taper * mound * tiltWeight
                val drape = baseThick * 0.46f * taper * (0.72f + 0.28f * cos(u * 13.5f + s1))

                // Phần tuyết nhô thừa ra ngoài mép hộp sẽ võng xuống theo trọng lực (cantilever sag)
                val outDist = when {
                    px > edgeRight -> (px - edgeRight)
                    px < edgeLeft -> (edgeLeft - px)
                    else -> 0f
                }
                val sagRatio = (outDist / maxOverhang).coerceIn(0f, 1.2f)
                val sagY = sagRatio * sagRatio * dpf(7.5f)

                topPtsX[i] = px
                topPtsY[i] = topY - rise + sagY
                botPtsY[i] = topY + drape + sagY
            }

            capPath.moveTo(topPtsX[0], topPtsY[0] + (botPtsY[0] - topPtsY[0]) * 0.55f)
            capHighlightPath.moveTo(topPtsX[0], topPtsY[0] + (botPtsY[0] - topPtsY[0]) * 0.35f)
            for (i in 0 until segs) {
                val mx = (topPtsX[i] + topPtsX[i + 1]) * 0.5f
                val my = (topPtsY[i] + topPtsY[i + 1]) * 0.5f
                capPath.quadTo(topPtsX[i], topPtsY[i], mx, my)
                capHighlightPath.quadTo(topPtsX[i], topPtsY[i], mx, my)
            }
            capPath.lineTo(topPtsX[segs], topPtsY[segs] + (botPtsY[segs] - topPtsY[segs]) * 0.55f)
            capHighlightPath.lineTo(topPtsX[segs], topPtsY[segs] + (botPtsY[segs] - topPtsY[segs]) * 0.35f)

            for (i in segs downTo 1) {
                val mx = (topPtsX[i] + topPtsX[i - 1]) * 0.5f
                val my = (botPtsY[i] + botPtsY[i - 1]) * 0.5f
                capPath.quadTo(topPtsX[i], botPtsY[i], mx, my)
            }
            capPath.close()

            capShadowPath.set(capPath)
            capShadowPath.offset(0f, dpf(1.4f))
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = ((effA * 46f).toInt().coerceIn(0, 255) shl 24) or 0x000000
            c.drawPath(capShadowPath, paint)

            val aSolid = (effA * 255f).toInt().coerceIn(0, 255)
            paint.alpha = 255
            paint.shader = LinearGradient(
                0f, topY - baseThick, 0f, topY + baseThick * 0.8f,
                intArrayOf((aSolid shl 24) or 0xFFFFFF, (aSolid shl 24) or 0xEFF6FF),
                null, Shader.TileMode.CLAMP
            )
            c.drawPath(capPath, paint)
            paint.shader = null

            // Vết nứt mảnh ngay mép hộp khi đoạn tuyết nhô thừa sắp gãy
            val stress = (abs(st.overhangPx) / maxOverhang).coerceIn(0f, 1f)
            if (stress > 0.55f) {
                val crackX = if (st.overhangPx > 0f) edgeRight else edgeLeft
                val crackA = ((stress - 0.55f) / 0.45f * effA * 180f).toInt().coerceIn(0, 200)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dpf(1.1f)
                paint.color = (crackA shl 24) or 0x9CB8D8
                c.drawLine(crackX, topY - baseThick * 0.65f, crackX + sign(st.overhangPx) * dpf(1.5f), topY + baseThick * 0.35f, paint)
            }

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.0f)
            paint.color = (aSolid shl 24) or 0xFFFFFF
            c.drawPath(capHighlightPath, paint)
            paint.style = Paint.Style.FILL
        }
    }
}

/**
 * Lớp phủ mờ (frosted blur) xuất hiện ngay khi vào màn chọn ngôn ngữ, hiển thị biểu tượng
 * điện thoại xoay ngang lắc nhẹ trái/phải kèm mũi tên động chỉ dẫn nghiêng máy.
 * Tự ẩn mượt khi phát hiện nghiêng máy hoặc khi người dùng chạm bất kỳ chỗ trống nào.
 */
class NoelTiltHintView(
    ctx: Context,
    private val hasBackdropBlur: Boolean,
    private val onDismiss: () -> Unit
) : View(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dpf(v: Float) = v * dn

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val arcRect = RectF()
    private var startMs = SystemClock.uptimeMillis()
    private var running = true

    init {
        isClickable = true
        isFocusable = true
        elevation = dpf(32f)
        setOnClickListener { onDismiss() }
    }

    fun stop() {
        running = false
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val t = (SystemClock.uptimeMillis() - startMs) / 1000f
        val cx = w * 0.5f
        val cy = h * 0.5f

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = if (hasBackdropBlur) 0x7A06080E else 0xB806080E.toInt()
        c.drawRect(0f, 0f, w, h, paint)

        val haloR = dpf(126f)
        paint.alpha = 255
        paint.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(0x36DCEEFF, 0x16FFE4A8, 0x00000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, haloR, paint)
        paint.shader = null

        val swing = sin(t * 2.5f)
        val angleDeg = swing * 18.5f
        val leftActive = (-swing).coerceIn(0f, 1f)
        val rightActive = swing.coerceIn(0f, 1f)

        val arcR = dpf(66f)
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        for (side in intArrayOf(-1, 1)) {
            val active = if (side < 0) leftActive else rightActive
            val arcAlpha = (85 + active * 155).toInt().coerceIn(0, 255)
            val arcCol = if (active > 0.35f) 0xFFE6A8 else 0xFFFFFF
            paint.strokeWidth = dpf(2.2f + active * 0.8f)
            paint.color = (arcAlpha shl 24) or arcCol
            val startAng = if (side < 0) 150f else -30f
            c.drawArc(arcRect, startAng, 60f, false, paint)

            val slide = ((t * 1.45f) % 1f)
            val baseDist = dpf(54f)
            for (k in 0..1) {
                val ph = (slide + k * 0.45f) % 1f
                val dist = baseDist + dpf(14f) * ph + active * dpf(4f)
                val fade = sin(ph * PI.toFloat()).coerceAtLeast(0f)
                val chevA = ((0.35f + 0.65f * active) * fade * 240f).toInt().coerceIn(0, 255)
                if (chevA > 8) {
                    val tipX = cx + side * dist
                    val tipY = cy
                    val arm = dpf(6.5f)
                    paint.strokeWidth = dpf(2.3f)
                    paint.color = (chevA shl 24) or arcCol
                    c.drawLine(tipX - side * arm, tipY - arm * 0.92f, tipX, tipY, paint)
                    c.drawLine(tipX - side * arm, tipY + arm * 0.92f, tipX, tipY, paint)
                }
            }
        }

        val pw = dpf(76f)
        val ph = dpf(44f)
        val cr = dpf(9f)
        c.save()
        c.translate(cx, cy)
        c.rotate(angleDeg)

        paint.style = Paint.Style.FILL
        paint.color = 0xCC12151E.toInt()
        rect.set(-pw * 0.5f, -ph * 0.5f, pw * 0.5f, ph * 0.5f)
        c.drawRoundRect(rect, cr, cr, paint)

        paint.alpha = 255
        paint.shader = LinearGradient(
            -pw * 0.45f, -ph * 0.45f, pw * 0.35f, ph * 0.45f,
            intArrayOf(0x36FFFFFF, 0x08FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRoundRect(rect, cr, cr, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(2.2f)
        paint.color = 0xF2FFFFFF.toInt()
        c.drawRoundRect(rect, cr, cr, paint)

        paint.style = Paint.Style.FILL
        paint.color = 0xE8FFFFFF.toInt()
        c.drawCircle(-pw * 0.38f, 0f, dpf(2.2f), paint)
        rect.set(pw * 0.37f, -dpf(7f), pw * 0.37f + dpf(2.2f), dpf(7f))
        c.drawRoundRect(rect, dpf(1.1f), dpf(1.1f), paint)

        paint.color = 0xEEFFE6A8.toInt()
        c.drawCircle(swing * pw * 0.18f, ph * 0.22f, dpf(2.6f), paint)

        c.restore()
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER

        if (running) {
            postInvalidateOnAnimation()
        }
    }
}
