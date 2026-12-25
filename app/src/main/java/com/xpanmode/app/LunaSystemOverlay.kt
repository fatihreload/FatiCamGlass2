package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import android.os.Build
import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.*

/**
 * Bảng màu đồng bộ giao diện Leica của camera mặc định Xiaomi 14 (HyperOS):
 * - Nền tròn/viên thuốc phẳng trong suốt tối (không viền dày, không đổ bóng).
 * - Nét vector mảnh trắng tinh khiết + điểm nhấn đỏ Leica (#ED2927).
 * - Xanh ngọc dịu (#34D399) chỉ dùng cho trạng thái đã căn chuẩn / đã chuyển tiêu cự.
 */
private object XiaomiCamStyle {
    const val DISC_IDLE_BG = 0x6B000000
    const val DISC_ACTIVE_BG = 0x8F101012.toInt()
    const val PILL_BG = 0x7A000000
    const val PILL_STRONG_BG = 0x8C0D0D0F.toInt()
    const val LEICA_RED = 0xFFED2927.toInt()
    const val LEICA_RED_SOFT = 0xBBED2927.toInt()
    const val LEICA_RED_GLOW = 0x66ED2927
    const val ALIGNED_GREEN = 0xFF34D399.toInt()
    const val HAIRLINE_WHITE = 0x33FFFFFF
}

/**
 * Biểu tượng vector nét mảnh chuẩn giao diện camera Xiaomi 14 (stroke ~1.6dp, đầu bo tròn).
 */
private class XiaomiGlyphView(ctx: Context, var kind: Int) : View(ctx) {
    companion object {
        const val CLOSE = 0
        const val REFRAME = 1
        const val KEEP_PORTRAIT = 2
        const val KEEP_LANDSCAPE = 3
        const val CHECK = 4
        const val ROTATE_CW = 5
        const val ROTATE_CCW = 6
        const val ARROW_UP = 7
        const val ARROW_DOWN = 8
        const val LEVEL = 9
    }

    private val dn = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    var tintColor: Int = Color.WHITE
        set(value) {
            field = value
            paint.color = value
            invalidate()
        }
    var strokeDp: Float = 1.65f
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        val r = min(w, h) * 0.32f
        paint.color = tintColor
        paint.strokeWidth = (strokeDp * dn).coerceAtLeast(1.2f)

        when (kind) {
            CLOSE -> {
                c.drawLine(cx - r, cy - r, cx + r, cy + r, paint)
                c.drawLine(cx + r, cy - r, cx - r, cy + r, paint)
            }
            REFRAME -> {
                val s = min(w, h) * 0.38f
                val arm = s * 0.62f
                c.drawLine(cx - s, cy - s, cx - s + arm, cy - s, paint)
                c.drawLine(cx - s, cy - s, cx - s, cy - s + arm, paint)
                c.drawLine(cx + s - arm, cy - s, cx + s, cy - s, paint)
                c.drawLine(cx + s, cy - s, cx + s, cy - s + arm, paint)
                c.drawLine(cx - s, cy + s - arm, cx - s, cy + s, paint)
                c.drawLine(cx - s, cy + s, cx - s + arm, cy + s, paint)
                c.drawLine(cx + s - arm, cy + s, cx + s, cy + s, paint)
                c.drawLine(cx + s, cy + s - arm, cx + s, cy + s, paint)
            }
            KEEP_PORTRAIT -> {
                val pw = min(w, h) * 0.27f
                val ph = min(w, h) * 0.42f
                c.drawRoundRect(cx - pw, cy - ph, cx + pw, cy + ph, 2f * dn, 2f * dn, paint)
            }
            KEEP_LANDSCAPE -> {
                val pw = min(w, h) * 0.42f
                val ph = min(w, h) * 0.27f
                c.drawRoundRect(cx - pw, cy - ph, cx + pw, cy + ph, 2f * dn, 2f * dn, paint)
            }
            CHECK -> {
                c.drawLine(cx - r * 0.9f, cy + r * 0.05f, cx - r * 0.2f, cy + r * 0.72f, paint)
                c.drawLine(cx - r * 0.2f, cy + r * 0.72f, cx + r * 0.95f, cy - r * 0.58f, paint)
            }
            ROTATE_CW -> {
                val arc = RectF(cx - r, cy - r, cx + r, cy + r)
                c.drawArc(arc, -150f, 250f, false, paint)
                val tipX = cx + r * cos(Math.toRadians(100.0)).toFloat()
                val tipY = cy + r * sin(Math.toRadians(100.0)).toFloat()
                c.drawLine(tipX, tipY, tipX + r * 0.42f, tipY - r * 0.22f, paint)
                c.drawLine(tipX, tipY, tipX + r * 0.25f, tipY + r * 0.36f, paint)
            }
            ROTATE_CCW -> {
                val arc = RectF(cx - r, cy - r, cx + r, cy + r)
                c.drawArc(arc, -30f, -250f, false, paint)
                val tipX = cx + r * cos(Math.toRadians(80.0)).toFloat()
                val tipY = cy + r * sin(Math.toRadians(80.0)).toFloat()
                c.drawLine(tipX, tipY, tipX - r * 0.42f, tipY - r * 0.22f, paint)
                c.drawLine(tipX, tipY, tipX - r * 0.25f, tipY + r * 0.36f, paint)
            }
            ARROW_UP -> {
                c.drawLine(cx, cy + r, cx, cy - r * 0.8f, paint)
                c.drawLine(cx - r * 0.55f, cy - r * 0.25f, cx, cy - r * 0.85f, paint)
                c.drawLine(cx + r * 0.55f, cy - r * 0.25f, cx, cy - r * 0.85f, paint)
            }
            ARROW_DOWN -> {
                c.drawLine(cx, cy - r, cx, cy + r * 0.8f, paint)
                c.drawLine(cx - r * 0.55f, cy + r * 0.25f, cx, cy + r * 0.85f, paint)
                c.drawLine(cx + r * 0.55f, cy + r * 0.25f, cx, cy + r * 0.85f, paint)
            }
            LEVEL -> {
                c.drawLine(cx - r, cy, cx - r * 0.32f, cy, paint)
                c.drawLine(cx + r * 0.32f, cy, cx + r, cy, paint)
                c.drawCircle(cx, cy, r * 0.22f, paint)
            }
        }
    }
}

/**
 * Khung chứa hỗ trợ xoay 0° / +90° / -90° tự động hoán đổi kích thước đo (width ↔ height)
 * để `WindowManager` cấp đúng khung bao cho `actionPill` mà không bao giờ bị cắt mép khi cầm ngang.
 */
private class RotatedPillSlot(ctx: Context) : ViewGroup(ctx) {
    var rotDeg: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val child = if (childCount > 0) getChildAt(0) else null
        if (child == null || child.visibility == GONE) {
            setMeasuredDimension(0, 0)
            return
        }
        val unspec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        child.measure(unspec, unspec)
        val cw = child.measuredWidth
        val ch = child.measuredHeight
        if (abs(rotDeg) > 45f) {
            setMeasuredDimension(ch, cw)
        } else {
            setMeasuredDimension(cw, ch)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = if (childCount > 0) getChildAt(0) else null
        if (child == null || child.visibility == GONE) return
        val cw = child.measuredWidth
        val ch = child.measuredHeight
        val pw = r - l
        val ph = b - t
        val left = (pw - cw) / 2
        val top = (ph - ch) / 2
        child.layout(left, top, left + cw, top + ch)
        child.pivotX = cw * 0.5f
        child.pivotY = ch * 0.5f
        child.rotation = rotDeg
    }
}

/**
 * Tiện ích kiểm tra & mở nhanh các quyền cần thiết cho lớp phủ LUNA.FR trên máy ảnh mặc định Xiaomi 14 / HyperOS.
 */
object LunaOverlayHelper {

    fun isOverlayPermissionGranted(ctx: Context): Boolean =
        try { Settings.canDrawOverlays(ctx) } catch (_: Throwable) { false }

    fun isAccessibilityEnabled(ctx: Context): Boolean {
        if (LunaCameraAccessibilityService.isRunning()) return true
        // Kiểm tra liên tiến trình qua AccessibilityManager (phản ánh chính xác trạng thái chạy thật trên HyperOS)
        try {
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            val runningList = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            if (runningList != null) {
                val pkg = ctx.packageName
                val hit = runningList.any { info ->
                    val si = info.resolveInfo?.serviceInfo
                    si != null && si.packageName == pkg && si.name.endsWith("LunaCameraAccessibilityService")
                }
                if (hit) return true
            }
        } catch (_: Throwable) {}
        return try {
            val enabled = Settings.Secure.getString(
                ctx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val expected = ComponentName(ctx, LunaCameraAccessibilityService::class.java).flattenToString()
            val expectedShort = ComponentName(ctx, LunaCameraAccessibilityService::class.java).flattenToShortString()
            enabled.split(':').any { it.equals(expected, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true) }
        } catch (_: Throwable) {
            false
        }
    }

    fun isIgnoringBatteryOptimizations(ctx: Context): Boolean = try {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    } catch (_: Throwable) {
        false
    }

    fun openBatteryOptimizationSettings(ctx: Context) {
        // 1. Hộp thoại gốc Android "Cho phép bỏ qua tối ưu pin" (1 chạm)
        if (!isIgnoringBatteryOptimizations(ctx)) {
            try {
                val req = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${ctx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(req)
                return
            } catch (_: Throwable) {}
        }
        // 2. Trang Tiết kiệm pin ứng dụng riêng của Xiaomi / HyperOS (PowerKeeper)
        try {
            val miui = Intent().apply {
                component = ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                putExtra("package_name", ctx.packageName)
                putExtra("package_label", "FatiCam2")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(miui)
            return
        } catch (_: Throwable) {}
        // 3. Dự phòng: danh sách tối ưu pin hệ thống
        try {
            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            openAppDetailsSettings(ctx)
        }
    }

    fun openXiaomiAutostartSettings(ctx: Context) {
        val candidates = listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity"))
                .putExtra("extra_pkgname", ctx.packageName)
        )
        for (i in candidates) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(i)
                return
            } catch (_: Throwable) {}
        }
        openAppDetailsSettings(ctx)
    }

    fun openOverlaySettings(ctx: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${ctx.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            openAppDetailsSettings(ctx)
        }
    }

    fun openAccessibilitySettings(ctx: Context) {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            openAppDetailsSettings(ctx)
        }
    }

    fun openAppDetailsSettings(ctx: Context) {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${ctx.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (_: Throwable) {}
    }

    fun launchDefaultCamera(ctx: Context): Boolean {
        val pm = ctx.packageManager
        for (pkg in LunaCameraAccessibilityService.CAMERA_PACKAGES) {
            try {
                val launch = pm.getLaunchIntentForPackage(pkg)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(launch)
                    return true
                }
            } catch (_: Throwable) {}
        }
        return try {
            val intent = Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Độ mờ an toàn để Android 12–15+ (HyperOS) luôn cho chạm xuyên qua lớp lưới xuống camera Xiaomi. */
    fun safePassThroughAlpha(ctx: Context): Float {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val im = ctx.getSystemService(Context.INPUT_SERVICE) as? InputManager
                if (im != null) {
                    val maxOp = im.maximumObscuringOpacityForTouch
                    return (maxOp - 0.02f).coerceIn(0.55f, 0.78f)
                }
            } catch (_: Throwable) {}
        }
        return 0.78f
    }
}

/**
 * Bộ điều khiển lớp phủ LUNA.FR thiết kế riêng cho **Xiaomi 14 (HyperOS / Leica 4:3)**:
 * - **Window 1 (`visualView`):** Phủ đúng khung ngắm 4:3, xuyên chạm 100% (`FLAG_NOT_TOUCHABLE`, `alpha <= 0.78f`).
 *   Tự động xoay & hoán đổi vị trí toàn bộ chỉ báo mượt mà giữa cầm dọc (`0°`), cầm ngang trái (`+90°`) và cầm ngang phải (`-90°`),
 *   giống hệt cơ chế xoay chỉ báo trong ứng dụng FatiCam2
 * - **Window 2 (`controlView`):** Neo cố định bằng `Gravity.BOTTOM | Gravity.END` để nút tròn logo `luna.` (căn quang học chính tâm)
 *   nằm chuẩn 1:1 cột & đường kính của nút Làm đẹp & Bộ lọc Xiaomi 14; khi xoay ngang, icon & pill `Tái cấu trúc` tự xoay `±90°`
 *   mở lên trên nút tròn mà không bao giờ lệch vị trí hay cắt viền.
 * - **Tự động chuyển tiêu cự (`LunaXiaomi14ZoomNet` V3):** 500 trường hợp ưu tiên tele `2× (46mm)` & `3.2× (75mm)` cho chủ thể ở xa.
 */
class LunaOverlayController(private val service: LunaCameraAccessibilityService) {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val sensorManager = service.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val main = Handler(Looper.getMainLooper())
    private fun cfg(): LunaOverlayConfig = LunaOverlayConfigStore.load(service)
    private val dn = service.resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()

    private var visualView: LunaOverlayVisualView? = null
    private var visualLp: WindowManager.LayoutParams? = null
    private var controlHost: FrameLayout? = null
    private var controlView: LunaOverlayControlView? = null
    private var controlLp: WindowManager.LayoutParams? = null
    private var lastTargetLogicalX: Int = Int.MIN_VALUE
    private var lastTargetLogicalY: Int = Int.MIN_VALUE
    private var lastDockedLeft: Boolean = false
    private var smartGripLeftEdge: Boolean = false
    private var smartGripCandidateLeft: Boolean? = null
    private var smartGripCandidateSinceMs: Long = 0L
    private var smartGripLastSwitchMs: Long = 0L
    private val controlEdgePadPx: Int get() = dp(64f)
    private val controlVertPadPx: Int get() = dp(12f)
    private var shutterHost: FrameLayout? = null
    private var shutterView: LeicaRedShutterOverlayView? = null
    private var shutterDotView: LeicaShutterDotView? = null
    private var shutterLp: WindowManager.LayoutParams? = null
    private var controlMoveAnim: ValueAnimator? = null
    private val moveEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    var isShowing: Boolean = false
        private set
    private var isHiding: Boolean = false
    private var activeCamMode: XiaomiCamMode = XiaomiCamMode.PHOTO
    private var activePhotoAspect: XiaomiPhotoAspect = XiaomiPhotoAspect.RATIO_4_3
    private var lensPanelOpen: Boolean = false
    private var detectedRightUpperBtn: Boolean = false
    private var detectedLeftUpperBtn: Boolean = false
    private var detectedRightColTopNorm: Float = 1f
    private var detectedLeftColTopNorm: Float = 1f

    // Thông số màn hình & khung ngắm 4:3 chuẩn Xiaomi 14 (1200×2670)
    private var screenW = 1200
    private var screenH = 2670
    private var vfLeftPx = 0
    private var vfWidthPx = 1080
    private var vfTopPx = 398
    private var vfHeightPx = 1600
    private var circleBtnDiamPx = 107

    // Âm thanh & rung đồng bộ MainActivity
    private var soundPool: SoundPool? = null
    private var sfxScanId = 0
    private var sfxScanLoaded = false
    private var sfxScanStream = 0
    private var sfxLockId = 0
    private var sfxLockLoaded = false
    private var sfxLockStream = 0
    private var hapticActiveUntilMs = 0L

    // Cảm biến trọng lực + con quay hồi chuyển + gia tốc tuyến tính (lắc ngang đổi cạnh 1 tay)
    private var levelOn = false
    private var gyroOn = false
    private var flickOn = false
    private var lvInit = false
    private var lvX = 0f; private var lvY = 0f; private var lvZ = 0f
    private var lvTrueRoll = 0f
    private var lvTruePitch = 0f
    private var lvTruePortrait = true
    private var lvUprightCwDeg = 0
    private var currentUiRotDeg = 0f
    private var lvLastDrawMs = 0L

    private var lfLastNs = 0L
    private var lfHFovRad = 1.05f
    private var lfVFovRad = 1.32f
    private var lfRemPanRad = 0f
    private var lfRemTiltRad = 0f

    // Trạng thái phiên quét & tự điều chỉnh tiêu cự Xiaomi 14
    private var scanToken = 0
    private var candidateOffset = 0
    private var orientTargetPortrait = true
    private var orientHoldRunnable: Runnable? = null
    private var lastCaptured43: Bitmap? = null
    private var lastDetectedStopIdx = 1
    private var pendingFocalAdvice: Xiaomi14FocalAdvice? = null
    private var pendingPortraitAdvice: Xiaomi14PortraitAdvice? = null
    private var autoZoomAppliedThisPass = false

    init {
        initSoundPool()
    }

    private fun initSoundPool() {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(attrs).build()
            pool.setOnLoadCompleteListener { _, id, status ->
                if (status == 0) {
                    if (id == sfxScanId) sfxScanLoaded = true
                    else if (id == sfxLockId) sfxLockLoaded = true
                }
            }
            sfxScanId = pool.load(service, R.raw.luna_frame_ai, 1)
            sfxLockId = pool.load(service, R.raw.luna_frame_locked, 1)
            soundPool = pool
        } catch (_: Throwable) {}
    }

    private fun computeMetrics() {
        val dm = DisplayMetrics()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            screenW = bounds.width().coerceAtLeast(320)
            screenH = bounds.height().coerceAtLeast(640)
        } else {
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            screenW = dm.widthPixels.coerceAtLeast(320)
            screenH = dm.heightPixels.coerceAtLeast(640)
        }
        val minSide = min(screenW, screenH)
        val maxSide = max(screenW, screenH)
        val offsetPx = dp(cfg().offsetDp.toFloat())
        vfLeftPx = 0
        vfWidthPx = screenW
        if (activeCamMode == XiaomiCamMode.FASTSHOT) {
            vfHeightPx = (minSide * 4 / 3).coerceAtMost((maxSide * 0.589f).toInt())
            val baseTop = (maxSide * 0.091f).toInt()
            vfTopPx = (baseTop + offsetPx).coerceIn(dp(28f), max(dp(28f), maxSide - vfHeightPx - dp(60f)))
        } else if (activeCamMode == XiaomiCamMode.PHOTO) {
            when (activePhotoAspect) {
                XiaomiPhotoAspect.RATIO_1_1 -> {
                    vfHeightPx = minSide.coerceAtMost((maxSide * 0.50f).toInt())
                    val baseTop = (maxSide * 0.2303f).roundToInt()
                    vfTopPx = (baseTop + offsetPx).coerceIn(dp(44f), max(dp(44f), maxSide - vfHeightPx - dp(60f)))
                }
                XiaomiPhotoAspect.RATIO_9_16 -> {
                    vfHeightPx = (maxSide * 0.7989f).roundToInt().coerceAtMost(maxSide - dp(44f))
                    val baseTop = (maxSide * 0.1255f).roundToInt()
                    vfTopPx = (baseTop + offsetPx).coerceIn(0, max(0, maxSide - vfHeightPx))
                }
                XiaomiPhotoAspect.RATIO_FULL -> {
                    vfTopPx = 0
                    vfHeightPx = maxSide
                }
                XiaomiPhotoAspect.RATIO_MOVIE -> {
                    vfLeftPx = (screenW * 0.1275f).roundToInt()
                    vfWidthPx = (screenW * 0.7450f).roundToInt().coerceAtLeast(dp(180f))
                    vfHeightPx = (maxSide * 0.7989f).roundToInt().coerceAtMost(maxSide - dp(44f))
                    val baseTop = (maxSide * 0.1255f).roundToInt()
                    vfTopPx = (baseTop + offsetPx).coerceIn(0, max(0, maxSide - vfHeightPx))
                }
                XiaomiPhotoAspect.RATIO_4_3 -> {
                    vfHeightPx = (minSide * 4 / 3).coerceAtMost((maxSide * 0.72f).toInt())
                    val baseTop = (maxSide * 0.149f).toInt()
                    vfTopPx = (baseTop + offsetPx).coerceIn(dp(44f), max(dp(44f), maxSide - vfHeightPx - dp(60f)))
                }
            }
        } else {
            vfHeightPx = (minSide * 4 / 3).coerceAtMost((maxSide * 0.72f).toInt())
            val baseTop = (maxSide * 0.149f).toInt()
            vfTopPx = (baseTop + offsetPx).coerceIn(dp(44f), max(dp(44f), maxSide - vfHeightPx - dp(60f)))
        }
        // Đường kính nút tròn khớp 1:1 với nút Làm đẹp & Bộ lọc trên Xiaomi 14 (0.0890 * W)
        circleBtnDiamPx = (minSide * LunaXiaomi14ZoomNet.CIRCLE_BTN_DIAM_W_RATIO).roundToInt().coerceIn(dp(34f), dp(48f))
    }

    private fun defaultControlRightMarginPx(): Int {
        val centerFromRight = screenW * (1f - LunaXiaomi14ZoomNet.RIGHT_COL_CX_NORM)
        return (centerFromRight - circleBtnDiamPx * 0.5f).roundToInt().coerceAtLeast(dp(4f))
    }

    /**
     * Độ cao chuẩn theo từng chế độ khi cầm DỌC (cột phải):
     * - PHOTO / PORTRAIT / PRO: có 2 tầng nút bên phải -> đặt luna. ở 0.5757H.
     * - FASTSHOT / ULTRA_HD: chỉ có 1 nút Bộ lọc ở 0.7153H -> hạ mượt luna. xuống 0.6455H (cách đều 1 nhịp!).
     */
    private fun defaultControlBottomMarginPx(): Int {
        val needUpperSlot = detectedRightUpperBtn ||
            activeCamMode == XiaomiCamMode.PHOTO ||
            activeCamMode == XiaomiCamMode.PRO
        val baseCyNorm = when {
            lensPanelOpen -> 0.560f // Khi mở bảng "Hệ thống Ống kính chuyên nghiệp" -> sát gọn phía trên tiêu đề, tách hẳn pill trạng thái
            activeCamMode == XiaomiCamMode.FASTSHOT -> 0.640f            // Chụp nhanh: căn cân giữa phía trên dải 28/35/50/75mm & nút Bộ lọc (tránh chạm đường viền dưới 0.680H)
            activeCamMode == XiaomiCamMode.PHOTO && activePhotoAspect == XiaomiPhotoAspect.RATIO_1_1 -> 0.5082f // Khung 1:1: nút Làm đẹp nâng cao hơn -> đặt luna. ở 0.5082H không đè!
            needUpperSlot -> LunaXiaomi14ZoomNet.LUNA_BTN_CY_NORM        // 0.5767H (1 nhịp chuẩn trên nút Làm đẹp / AF)
            else -> LunaXiaomi14ZoomNet.BEAUTY_BTN_CY_NORM               // 0.6452H (1 nhịp chuẩn trên nút Bộ lọc)
        }
        // Cơ chế chủ động né nút ngữ cảnh (Chụp đêm / Macro / Tài liệu...): luôn cách mép trên nút cao nhất đúng 1 nhịp chuẩn (0.0480H)!
        val dynamicSafeCyNorm = if (detectedRightColTopNorm < 0.90f && !lensPanelOpen) {
            (detectedRightColTopNorm - 0.0480f).coerceIn(0.360f, baseCyNorm)
        } else baseCyNorm
        val cyNorm = min(baseCyNorm, dynamicSafeCyNorm)
        val cy = screenH * cyNorm + dp(cfg().offsetDp.toFloat())
        val btnBottom = cy + circleBtnDiamPx * 0.5f
        return (screenH - btnBottom).roundToInt().coerceIn(dp(48f), (screenH - circleBtnDiamPx - dp(48f)).coerceAtLeast(dp(48f)))
    }

    /** Margin tính từ cạnh TRÁI (Gravity.START) để neo nút tròn thẳng hàng cột nút EV ± (0.1021W). */
    private fun leftEdgeLeftMarginPx(): Int {
        val evColCx = screenW * 0.1021f
        return (evColCx - circleBtnDiamPx * 0.5f).roundToInt().coerceAtLeast(dp(6f))
    }

    /**
     * Độ cao chuẩn cho CỘT TRÁI (khi xoay ngang HOẶC cầm 1 tay trái ở chế độ dọc):
     * - PHOTO / FASTSHOT / ULTRA_HD: cạnh trái có 1 nút EV (0.7137H) -> đặt luna. ở 0.6452H.
     * - PORTRAIT (EV + khẩu độ f/) & PRO (Reset + Preset): cạnh trái có 2 nút -> đặt luna. ở 0.5767H!
     */
    private fun landscapeControlBottomMarginPx(): Int {
        val needUpperSlot = detectedLeftUpperBtn ||
            activeCamMode == XiaomiCamMode.PORTRAIT ||
            activeCamMode == XiaomiCamMode.PRO
        val baseCyNorm = when {
            lensPanelOpen -> 0.560f // Mở bảng Ống kính chuyên nghiệp -> luôn nằm thoáng trên tiêu đề
            activeCamMode == XiaomiCamMode.FASTSHOT -> 0.640f // Chụp nhanh ngang: 1 nhịp gọn trên nút -0.3
            activeCamMode == XiaomiCamMode.PHOTO && activePhotoAspect == XiaomiPhotoAspect.RATIO_1_1 ->
                if (detectedLeftUpperBtn) 0.5082f else LunaXiaomi14ZoomNet.LUNA_BTN_CY_NORM // Khung 1:1 ngang: tránh EV & nút [T]
            needUpperSlot -> LunaXiaomi14ZoomNet.LUNA_BTN_CY_NORM   // 0.5767H (trên nút f/ / 35-90mm / Preset / [T])
            else -> LunaXiaomi14ZoomNet.BEAUTY_BTN_CY_NORM          // 0.6452H (1 nhịp trên nút EV)
        }
        // Chủ động né nút ngữ cảnh cột trái khi xoay ngang (vd: nút Chụp đêm hình mặt trăng, Macro, [T]...)!
        val dynamicSafeCyNorm = if (detectedLeftColTopNorm < 0.90f) {
            (detectedLeftColTopNorm - 0.0480f).coerceIn(0.360f, baseCyNorm)
        } else baseCyNorm
        val cyNorm = min(baseCyNorm, dynamicSafeCyNorm)
        val cy = screenH * cyNorm + dp(cfg().offsetDp.toFloat())
        val btnBottom = cy + circleBtnDiamPx * 0.5f
        return (screenH - btnBottom).roundToInt().coerceIn(dp(48f), (screenH - circleBtnDiamPx - dp(48f)).coerceAtLeast(dp(48f)))
    }

    private fun shouldShowRedShutter(): Boolean =
        isShowing && !isHiding && cfg().shutterStyle != 0 &&
            activeCamMode != XiaomiCamMode.FASTSHOT && activeCamMode != XiaomiCamMode.HIDDEN

    private fun shouldShowShutterDot(): Boolean =
        isShowing && !isHiding && cfg().shutterDot && activeCamMode != XiaomiCamMode.HIDDEN

    private fun syncRedShutterVisibility(animated: Boolean) {
        val host = shutterHost ?: return
        val sv = shutterView ?: return
        val dv = shutterDotView
        val curCfg = cfg()
        sv.shutterStyle = curCfg.shutterStyle
        val wantBtn = shouldShowRedShutter()
        val wantDot = shouldShowShutterDot()
        val wantAny = wantBtn || wantDot

        sv.animate().cancel()
        dv?.animate()?.cancel()

        if (wantAny) {
            host.visibility = View.VISIBLE
        }

        // 1) Nút chụp kim loại phủ lên nút gốc
        if (wantBtn) {
            val wasHidden = sv.visibility != View.VISIBLE || sv.alpha < 0.05f
            sv.visibility = View.VISIBLE
            if (animated && wasHidden) {
                sv.alpha = 0f
                sv.scaleX = 0.78f
                sv.scaleY = 0.78f
                sv.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(260L).setInterpolator(moveEase).start()
            } else if (animated) {
                sv.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(200L).setInterpolator(moveEase).start()
            } else {
                sv.alpha = 1f; sv.scaleX = 1f; sv.scaleY = 1f
            }
        } else if (sv.visibility == View.VISIBLE) {
            if (animated) {
                sv.animate().withLayer().alpha(0f).scaleX(0.78f).scaleY(0.78f)
                    .setDuration(210L).setInterpolator(moveEase)
                    .withEndAction {
                        if (!shouldShowRedShutter()) sv.visibility = View.INVISIBLE
                        if (!shouldShowRedShutter() && !shouldShowShutterDot()) host.visibility = View.GONE
                    }.start()
            } else {
                sv.alpha = 0f
                sv.visibility = View.INVISIBLE
            }
        }

        // 2) Chấm đỏ Leica nhỏ phía trên nút chụp (animation trượt nhẹ + nở mượt 60-120 FPS)
        if (dv != null) {
            if (wantDot) {
                val wasHidden = dv.visibility != View.VISIBLE || dv.alpha < 0.05f
                dv.visibility = View.VISIBLE
                if (animated && wasHidden) {
                    dv.alpha = 0f
                    dv.scaleX = 0.35f
                    dv.scaleY = 0.35f
                    dv.translationY = dp(5f).toFloat()
                    dv.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                        .setDuration(260L).setInterpolator(moveEase).start()
                } else if (animated) {
                    dv.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f)
                        .setDuration(200L).setInterpolator(moveEase).start()
                } else {
                    dv.alpha = 1f; dv.scaleX = 1f; dv.scaleY = 1f; dv.translationY = 0f
                }
            } else if (dv.visibility == View.VISIBLE) {
                if (animated) {
                    dv.animate().withLayer().alpha(0f).scaleX(0.35f).scaleY(0.35f).translationY(dp(5f).toFloat())
                        .setDuration(200L).setInterpolator(moveEase)
                        .withEndAction {
                            if (!shouldShowShutterDot()) dv.visibility = View.INVISIBLE
                            if (!shouldShowRedShutter() && !shouldShowShutterDot()) host.visibility = View.GONE
                        }.start()
                } else {
                    dv.alpha = 0f
                    dv.visibility = View.INVISIBLE
                }
            }
        }

        if (!wantAny && !animated) {
            host.visibility = View.GONE
        }
    }

    fun setDetectedButtonOccupancy(
        hasRightUpper: Boolean,
        hasLeftUpper: Boolean,
        rightColTopNorm: Float = 1f,
        leftColTopNorm: Float = 1f
    ) {
        main.post {
            val changed = detectedRightUpperBtn != hasRightUpper ||
                detectedLeftUpperBtn != hasLeftUpper ||
                abs(detectedRightColTopNorm - rightColTopNorm) > 0.012f ||
                abs(detectedLeftColTopNorm - leftColTopNorm) > 0.012f
            if (!changed) return@post
            detectedRightUpperBtn = hasRightUpper
            detectedLeftUpperBtn = hasLeftUpper
            detectedRightColTopNorm = rightColTopNorm
            detectedLeftColTopNorm = leftColTopNorm
            visualView?.setDynamicColumnClearance(rightColTopNorm, leftColTopNorm, animate = isShowing)
            if (isShowing) {
                animateControlWindowForRotation(currentUiRotDeg, animate = true)
            }
        }
    }

    fun setCameraMode(mode: XiaomiCamMode) {
        main.post {
            if (activeCamMode == mode) return@post
            activeCamMode = mode
            visualView?.setFastshotMode(mode == XiaomiCamMode.FASTSHOT, animate = isShowing)
            visualView?.setPhotoAspect(if (mode == XiaomiCamMode.PHOTO) activePhotoAspect else XiaomiPhotoAspect.RATIO_4_3, animate = isShowing)
            if (isShowing) {
                // Cập nhật ngay khung ngắm visualView theo chế độ mới (vd: Chụp nhanh 0.091H vs Ảnh 0.149H)
                computeMetrics()
                val vView = visualView
                val vLp = visualLp
                if (vView != null && vLp != null && vView.isAttachedToWindow) {
                    vLp.x = vfLeftPx
                    vLp.width = vfWidthPx
                    vLp.height = vfHeightPx
                    vLp.y = vfTopPx
                    try { wm.updateViewLayout(vView, vLp) } catch (_: Throwable) {}
                }
                // Nếu đang hiện chỉ báo/xoay máy/khóa từ chế độ cũ -> tự reset gọn về IDLE khi đổi chế độ!
                if (visualView?.phase != LunaOverlayVisualView.Phase.IDLE) {
                    resetToIdle()
                }
                animateControlWindowForRotation(currentUiRotDeg, animate = true)
                syncRedShutterVisibility(animated = true)
            }
        }
    }

    fun setPhotoAspect(aspect: XiaomiPhotoAspect) {
        main.post {
            if (activePhotoAspect == aspect) return@post
            activePhotoAspect = aspect
            visualView?.setPhotoAspect(aspect, animate = isShowing)
            if (isShowing && activeCamMode == XiaomiCamMode.PHOTO) {
                computeMetrics()
                val vView = visualView
                val vLp = visualLp
                if (vView != null && vLp != null && vView.isAttachedToWindow) {
                    vLp.x = vfLeftPx
                    vLp.width = vfWidthPx
                    vLp.height = vfHeightPx
                    vLp.y = vfTopPx
                    try { wm.updateViewLayout(vView, vLp) } catch (_: Throwable) {}
                }
                animateControlWindowForRotation(currentUiRotDeg, animate = true)
            }
        }
    }

    fun setLensPanelOpen(open: Boolean) {
        main.post {
            if (lensPanelOpen == open) return@post
            lensPanelOpen = open
            visualView?.setLensPanelOpen(open, animate = true)
            if (isShowing) {
                animateControlWindowForRotation(currentUiRotDeg, animate = true)
            }
        }
    }

    /** Áp dụng đệm 64dp về phía mép ngoài màn hình + 12dp trên/dưới để nút trượt ngang/dọc KHÔNG BAO GIỜ bị cắt cạnh! */
    private fun applyHostEdgePadding(host: FrameLayout, isDockedLeft: Boolean, logicalEdgeMargin: Int): Int {
        val pad = controlEdgePadPx
        val vPad = controlVertPadPx
        if (isDockedLeft) {
            host.setPadding(pad, vPad, 0, vPad)
        } else {
            host.setPadding(0, vPad, pad, vPad)
        }
        return logicalEdgeMargin - pad
    }

    /** Di chuyển mượt cửa sổ nút nổi (X + Tái cấu trúc / luna.) giữa cạnh phải (dọc) và dưới cạnh trái (ngang). */
    private fun animateControlWindowForRotation(rotDeg: Float, animate: Boolean) {
        val host = controlHost ?: return
        val cView = controlView ?: return
        val cLp = controlLp ?: return
        if (!host.isAttachedToWindow) return

        val isLand = abs(rotDeg) > 45f
        val curCfg = cfg()
        val isDockedLeft = isLand || (curCfg.smartGrip && smartGripLeftEdge)
        val logicalTargetX = if (isDockedLeft) leftEdgeLeftMarginPx() else defaultControlRightMarginPx()
        val targetY = if (isDockedLeft) landscapeControlBottomMarginPx() else defaultControlBottomMarginPx()

        // Chống kích hoạt lặp 2 lần khi cả cạnh neo lẫn tọa độ đích đều không đổi!
        if (animate && isDockedLeft == lastDockedLeft &&
            abs(logicalTargetX - lastTargetLogicalX) <= 2 && abs(targetY - lastTargetLogicalY) <= 2
        ) {
            return
        }
        val prevDockedLeft = lastDockedLeft
        val isCrossEdge = (isDockedLeft != prevDockedLeft)
        lastDockedLeft = isDockedLeft
        lastTargetLogicalX = logicalTargetX
        lastTargetLogicalY = targetY

        controlMoveAnim?.cancel()
        controlMoveAnim = null
        val vPad = controlVertPadPx
        val curLogicalX = cLp.x + (if (prevDockedLeft) host.paddingLeft else host.paddingRight)
        val curLogicalY = cLp.y + host.paddingBottom
        val targetGravity = Gravity.BOTTOM or (if (isDockedLeft) Gravity.START else Gravity.END)
        if (!animate || (!isCrossEdge && abs(curLogicalX - logicalTargetX) <= 2 && abs(curLogicalY - targetY) <= 2)) {
            cLp.gravity = targetGravity
            cView.setDockedLeft(isDockedLeft)
            cLp.x = applyHostEdgePadding(host, isDockedLeft, logicalTargetX)
            cLp.y = targetY - vPad
            cView.animate().cancel()
            cView.translationX = 0f
            cView.translationY = 0f
            cView.alpha = 1f
            cView.scaleX = 1f
            cView.scaleY = 1f
            try { wm.updateViewLayout(host, cLp) } catch (_: Throwable) {}
            return
        }

        // Chuyển cảnh thuần GPU 60-120 FPS bên trong `controlHost` (KHÔNG thay đổi kích thước cửa sổ -> 0 giật, 0 lặp!):
        cView.animate().cancel()
        if (isCrossEdge) {
            val slideDist = (controlEdgePadPx - dp(2f)).toFloat()
            val exitTx = if (isDockedLeft) slideDist else -slideDist
            val enterTx = if (isDockedLeft) -slideDist else slideDist
            cView.animate()
                .withLayer()
                .alpha(0f)
                .translationX(exitTx)
                .translationY(0f)
                .setDuration(230L)
                .setInterpolator(moveEase)
                .withEndAction {
                    val h = controlHost
                    val v = controlView
                    val lp = controlLp
                    if (h != null && v != null && lp != null && h.isAttachedToWindow) {
                        lp.gravity = targetGravity
                        v.setDockedLeft(isDockedLeft)
                        lp.x = applyHostEdgePadding(h, isDockedLeft, logicalTargetX)
                        lp.y = targetY - controlVertPadPx
                        try { wm.updateViewLayout(h, lp) } catch (_: Throwable) {}
                        v.translationX = enterTx
                        v.translationY = 0f
                        v.alpha = 0f
                        v.animate()
                            .withLayer()
                            .alpha(1f)
                            .translationX(0f)
                            .translationY(0f)
                            .setDuration(310L)
                            .setInterpolator(moveEase)
                            .start()
                    }
                }
                .start()
            return
        }

        // Dịch chuyển dọc cùng 1 cạnh (đổi chế độ / mở-đóng bảng ống kính / đổi khung 1:1):
        val movingUp = targetY > curLogicalY
        val vSlide = dp(10f).toFloat()
        val exitTy = if (movingUp) -vSlide else vSlide
        val enterTy = if (movingUp) vSlide else -vSlide
        cView.animate()
            .withLayer()
            .alpha(0f)
            .scaleX(0.90f)
            .scaleY(0.90f)
            .translationY(exitTy)
            .setDuration(130L)
            .setInterpolator(moveEase)
            .withEndAction {
                val h = controlHost
                val v = controlView
                val lp = controlLp
                if (h != null && v != null && lp != null && h.isAttachedToWindow) {
                    lp.gravity = targetGravity
                    v.setDockedLeft(isDockedLeft)
                    lp.x = applyHostEdgePadding(h, isDockedLeft, logicalTargetX)
                    lp.y = targetY - controlVertPadPx
                    try { wm.updateViewLayout(h, lp) } catch (_: Throwable) {}
                    v.translationX = 0f
                    v.translationY = enterTy
                    v.alpha = 0f
                    v.scaleX = 0.90f
                    v.scaleY = 0.90f
                    v.animate()
                        .withLayer()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setDuration(240L)
                        .setInterpolator(moveEase)
                        .start()
                }
            }
            .start()
    }

    fun showOverlay(animated: Boolean = true) {
        main.post {
            val curCfg = cfg()
            if (!curCfg.enabled || !LunaOverlayHelper.isOverlayPermissionGranted(service)) return@post
            computeMetrics()
            // Nếu đang chạy animation ẩn giữa chừng mà người dùng quay lại chế độ hỗ trợ -> mượt mà hiện lại!
            if (isHiding && visualView != null && controlView != null) {
                isHiding = false
                isShowing = true
                visualView?.animate()?.cancel()
                controlView?.animate()?.cancel()
                visualView?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)?.setDuration(220L)?.setInterpolator(moveEase)?.start()
                controlView?.animate()?.alpha(1f)?.scaleX(1f)?.scaleY(1f)?.setDuration(220L)?.setInterpolator(moveEase)?.start()
                syncRedShutterVisibility(animated = true)
                startLevelSensor()
                return@post
            }
            if (isShowing) {
                return@post
            }
            isHiding = false
            isShowing = true
            lensPanelOpen = false
            currentUiRotDeg = 0f

            val vView = LunaOverlayVisualView(service).apply {
                onLocked = { prop -> onOverlayLocked(prop) }
            }
            val vLp = WindowManager.LayoutParams(
                vfWidthPx,
                vfHeightPx,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = vfLeftPx
                y = vfTopPx
                alpha = LunaOverlayHelper.safePassThroughAlpha(service)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            val cView = LunaOverlayControlView(service, circleBtnDiamPx).apply {
                onStartScan = { startScan(reframe = false) }
                onCancel = { cancelScan() }
                onKeepOrientation = { keepOrientationAndAnalyze() }
                onReframe = { startScan(reframe = true) }
                onResetToIdle = { resetToIdle() }
                onDragged = { nRight, nBottom -> updateControlPosition(nRight, nBottom, persist = false) }
                onDragFinished = { nRight, nBottom -> updateControlPosition(nRight, nBottom, persist = true) }
            }
            val cHost = FrameLayout(service).apply {
                clipChildren = false
                clipToPadding = false
                addView(cView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            val cLp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                // Neo BOTTOM | END mặc định với vùng đệm 64dp ra mép ngoài màn hình để trượt cạnh không bị cắt!
                smartGripLeftEdge = false
                smartGripCandidateLeft = null
                smartGripCandidateSinceMs = 0L
                lastDockedLeft = false
                lastTargetLogicalX = Int.MIN_VALUE
                lastTargetLogicalY = Int.MIN_VALUE
                cView.setDockedLeft(false)
                gravity = Gravity.BOTTOM or Gravity.END
                val initLogicalX = defaultControlRightMarginPx()
                val initLogicalY = defaultControlBottomMarginPx()
                x = applyHostEdgePadding(cHost, isDockedLeft = false, logicalEdgeMargin = initLogicalX)
                y = initLogicalY - controlVertPadPx
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            // Window 3: Nút chụp đỏ Leica (giống chế độ Chụp nhanh) phủ khớp nút chụp trắng gốc ở Ảnh/Ultra HD/Chân dung/Pro.
            // Dùng TYPE_ACCESSIBILITY_OVERLAY + FLAG_NOT_TOUCHABLE để vừa đậm sắc 100% (alpha=1.0f) vừa xuyên chạm tuyệt đối!
            val shutterDiam = (min(screenW, screenH) * 0.186f).roundToInt().coerceIn(dp(64f), dp(90f))
            val hostPad = dp(6f)
            val dotBandH = dp(18f)
            val dotSize = dp(10f)
            val hostW = shutterDiam + hostPad * 2
            val hostH = shutterDiam + hostPad * 2 + dotBandH
            val sView = LeicaRedShutterOverlayView(service, curCfg.shutterStyle).apply {
                alpha = 0f
                visibility = View.INVISIBLE
            }
            val dView = LeicaShutterDotView(service).apply {
                alpha = 0f
                visibility = View.INVISIBLE
            }
            val sHost = FrameLayout(service).apply {
                clipChildren = false
                clipToPadding = false
                visibility = View.GONE
                // Chấm đỏ Leica nằm ngay phía trên nút chụp, căn chính giữa
                addView(dView, FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = dp(4f)
                })
                // Nút chụp kim loại nằm đúng tâm 0.8700H (khớp 1:1 nút chụp gốc)
                addView(sView, FrameLayout.LayoutParams(shutterDiam, shutterDiam, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = hostPad
                })
            }
            val sLp = WindowManager.LayoutParams(
                hostW,
                hostH,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (screenW * 0.50f - hostW * 0.5f).roundToInt()
                y = (screenH * 0.8700f - shutterDiam * 0.5f - hostPad - dotBandH).roundToInt()
                alpha = 1.0f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            try {
                if (animated) {
                    vView.alpha = 0f
                    cView.alpha = 0f
                    cView.scaleX = 0.84f
                    cView.scaleY = 0.84f
                }
                wm.addView(vView, vLp)
                wm.addView(cHost, cLp)
                try {
                    wm.addView(sHost, sLp)
                    shutterHost = sHost
                    shutterView = sView
                    shutterDotView = dView
                    shutterLp = sLp
                } catch (_: Throwable) {
                    shutterHost = null
                    shutterView = null
                    shutterDotView = null
                    shutterLp = null
                }
                visualView = vView
                visualLp = vLp
                controlHost = cHost
                controlView = cView
                controlLp = cLp
                vView.showIdle()
                cView.showIdle(animate = false)
                if (animated) {
                    vView.animate().alpha(1f).setDuration(240L).setInterpolator(moveEase).start()
                    cView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(250L).setInterpolator(moveEase).start()
                }
                syncRedShutterVisibility(animated = animated)
                startLevelSensor()
            } catch (_: Throwable) {
                isShowing = false
                try { wm.removeViewImmediate(vView) } catch (_: Throwable) {}
                try { wm.removeViewImmediate(cHost) } catch (_: Throwable) {}
                try { wm.removeViewImmediate(sHost) } catch (_: Throwable) {}
                visualView = null
                controlHost = null
                controlView = null
                shutterHost = null
                shutterView = null
                shutterDotView = null
                shutterLp = null
            }
        }
    }

    fun refreshLayoutMetrics() {
        main.post {
            if (!isShowing) return@post
            computeMetrics()
            val vView = visualView
            val vLp = visualLp
            if (vView != null && vLp != null && vView.isAttachedToWindow) {
                vLp.x = vfLeftPx
                vLp.width = vfWidthPx
                vLp.height = vfHeightPx
                vLp.y = vfTopPx
                vLp.alpha = LunaOverlayHelper.safePassThroughAlpha(service)
                try { wm.updateViewLayout(vView, vLp) } catch (_: Throwable) {}
            }
            if (!cfg().smartGrip && smartGripLeftEdge) {
                smartGripLeftEdge = false
                smartGripCandidateLeft = null
            }
            if (controlMoveAnim?.isRunning != true) {
                animateControlWindowForRotation(currentUiRotDeg, animate = true)
            }
            syncRedShutterVisibility(animated = true)
        }
    }

    private fun updateControlPosition(newRightMargin: Int, newBottomMargin: Int, persist: Boolean) {
        controlMoveAnim?.cancel()
        controlMoveAnim = null
        val host = controlHost ?: return
        val cView = controlView ?: return
        val cLp = controlLp ?: return
        val wv = cView.width.coerceAtLeast(circleBtnDiamPx)
        val hv = cView.height.coerceAtLeast(circleBtnDiamPx)
        val cx = newRightMargin.coerceIn(dp(4f), (screenW - wv - dp(4f)).coerceAtLeast(dp(4f)))
        val cy = newBottomMargin.coerceIn(dp(24f), (screenH - hv - dp(44f)).coerceAtLeast(dp(24f)))
        cLp.x = applyHostEdgePadding(host, lastDockedLeft, cx)
        cLp.y = cy - controlVertPadPx
        try { if (host.isAttachedToWindow) wm.updateViewLayout(host, cLp) } catch (_: Throwable) {}
        if (persist && screenW > 0 && screenH > 0) {
            LunaOverlayConfigStore.saveButtonPosition(
                service,
                cx.toFloat() / screenW.toFloat(),
                cy.toFloat() / screenH.toFloat()
            )
        }
    }

    fun hideOverlay(animated: Boolean = true) {
        main.post {
            controlMoveAnim?.cancel()
            controlMoveAnim = null
            scanToken++
            orientHoldRunnable?.let { main.removeCallbacks(it) }
            orientHoldRunnable = null
            stopGyroSensor()
            stopLevelSensor()
            stopLunaHaptic()
            pendingFocalAdvice = null
            pendingPortraitAdvice = null
            lensPanelOpen = false

            val v = visualView
            val c = controlView
            if (v == null && c == null) {
                isShowing = false
                isHiding = false
                recycleLastCapture()
                return@post
            }
            if (isHiding && animated) return@post
            isShowing = false

            if (!animated) {
                isHiding = false
                recycleLastCapture()
                v?.let {
                    it.animate().cancel()
                    it.stopAnimations()
                    try { if (it.isAttachedToWindow) wm.removeViewImmediate(it) } catch (_: Throwable) {}
                }
                c?.animate()?.cancel()
                controlHost?.let { ch ->
                    try { if (ch.isAttachedToWindow) wm.removeViewImmediate(ch) } catch (_: Throwable) {}
                }
                shutterView?.animate()?.cancel()
                shutterDotView?.animate()?.cancel()
                shutterHost?.let { sh ->
                    try { if (sh.isAttachedToWindow) wm.removeViewImmediate(sh) } catch (_: Throwable) {}
                }
                visualView = null; visualLp = null
                controlHost = null; controlView = null; controlLp = null
                lastTargetLogicalX = Int.MIN_VALUE; lastTargetLogicalY = Int.MIN_VALUE
                shutterHost = null; shutterView = null; shutterDotView = null; shutterLp = null
                return@post
            }

            // Animation biến mất mượt mà (fade + thu nhẹ 210ms) rồi mới gỡ cửa sổ khỏi WindowManager
            isHiding = true
            v?.animate()?.cancel()
            c?.animate()?.cancel()
            shutterView?.animate()?.cancel()
            shutterDotView?.animate()?.cancel()
            shutterView?.animate()?.withLayer()?.alpha(0f)?.scaleX(0.78f)?.scaleY(0.78f)?.setDuration(200L)?.setInterpolator(moveEase)?.start()
            shutterDotView?.animate()?.withLayer()?.alpha(0f)?.scaleX(0.35f)?.scaleY(0.35f)?.translationY(dp(5f).toFloat())?.setDuration(190L)?.setInterpolator(moveEase)?.start()
            v?.animate()
                ?.alpha(0f)
                ?.scaleX(0.96f)
                ?.scaleY(0.96f)
                ?.setDuration(200L)
                ?.setInterpolator(moveEase)
                ?.start()
            val finisher = Runnable {
                if (!isHiding) return@Runnable
                isHiding = false
                recycleLastCapture()
                visualView?.let { vw ->
                    vw.stopAnimations()
                    try { if (vw.isAttachedToWindow) wm.removeViewImmediate(vw) } catch (_: Throwable) {}
                }
                controlHost?.let { ch ->
                    try { if (ch.isAttachedToWindow) wm.removeViewImmediate(ch) } catch (_: Throwable) {}
                }
                shutterHost?.let { sh ->
                    try { if (sh.isAttachedToWindow) wm.removeViewImmediate(sh) } catch (_: Throwable) {}
                }
                visualView = null; visualLp = null
                controlHost = null; controlView = null; controlLp = null
                lastTargetLogicalX = Int.MIN_VALUE; lastTargetLogicalY = Int.MIN_VALUE
                shutterHost = null; shutterView = null; shutterDotView = null; shutterLp = null
            }
            if (c != null) {
                c.animate()
                    .alpha(0f)
                    .scaleX(0.82f)
                    .scaleY(0.82f)
                    .setDuration(200L)
                    .setInterpolator(moveEase)
                    .withEndAction(finisher)
                    .start()
            } else {
                main.postDelayed(finisher, 205L)
            }
        }
    }

    fun release() {
        hideOverlay(animated = false)
        try { soundPool?.release() } catch (_: Throwable) {}
        soundPool = null
    }

    private fun recycleLastCapture() {
        val prev = lastCaptured43
        lastCaptured43 = null
        visualView?.clearMiniPreview()
        if (prev != null && !prev.isRecycled) {
            try { prev.recycle() } catch (_: Throwable) {}
        }
    }

    // ------------------------------------------------------------------ Luồng quét, AI 500 trường hợp ưu tiên tele & tự chỉnh tiêu cự

    private fun startScan(reframe: Boolean) {
        if (!isShowing) return
        if (reframe) candidateOffset++ else candidateOffset = 0
        autoZoomAppliedThisPass = false
        playLunaScanSfx()
        playLunaHaptic()
        captureAndAnalyze(skipOrientCheck = reframe)
    }

    private fun keepOrientationAndAnalyze() {
        if (!isShowing) return
        orientHoldRunnable?.let { main.removeCallbacks(it) }
        orientHoldRunnable = null
        playLunaScanSfx()
        playLunaHaptic()
        captureAndAnalyze(skipOrientCheck = true)
    }

    private fun cancelScan() {
        scanToken++
        orientHoldRunnable?.let { main.removeCallbacks(it) }
        orientHoldRunnable = null
        stopGyroSensor()
        stopLunaHaptic()
        recycleLastCapture()
        pendingFocalAdvice = null
        pendingPortraitAdvice = null
        setLensPanelOpen(false)
        visualView?.showIdle()
        controlView?.showIdle(animate = true)
    }

    private fun resetToIdle() {
        scanToken++
        orientHoldRunnable?.let { main.removeCallbacks(it) }
        orientHoldRunnable = null
        stopGyroSensor()
        recycleLastCapture()
        pendingFocalAdvice = null
        pendingPortraitAdvice = null
        setLensPanelOpen(false)
        visualView?.animateResetToIdle()
        controlView?.animateResetToIdle()
    }

    private fun captureAndAnalyze(skipOrientCheck: Boolean) {
        val token = ++scanToken
        stopGyroSensor()
        orientHoldRunnable?.let { main.removeCallbacks(it) }
        orientHoldRunnable = null

        val vView = visualView ?: return
        val cView = controlView ?: return

        val liveMode = service.detectCurrentModeNow()
        if (liveMode != null && liveMode != XiaomiCamMode.HIDDEN) {
            activeCamMode = liveMode
        }
        val curMode = activeCamMode
        val uiZoomStop = service.detectActiveZoomStopFromUi(screenH, curMode)

        // Ẩn nhanh các cửa sổ lớp phủ trong ~55ms để khung hình chụp màn hình sạch 100%
        val shutterWasVisible = shutterHost?.visibility == View.VISIBLE
        vView.visibility = View.INVISIBLE
        cView.visibility = View.INVISIBLE
        if (shutterWasVisible) shutterHost?.visibility = View.INVISIBLE

        main.postDelayed({
            if (token != scanToken || !isShowing) {
                vView.visibility = View.VISIBLE
                cView.visibility = View.VISIBLE
                if (shutterWasVisible) syncRedShutterVisibility(animated = false)
                return@postDelayed
            }
            service.captureScreenFrame { fullShot ->
                vView.visibility = View.VISIBLE
                cView.visibility = View.VISIBLE
                if (shutterWasVisible) syncRedShutterVisibility(animated = false)
                if (token != scanToken || !isShowing) {
                    try { fullShot?.recycle() } catch (_: Throwable) {}
                    return@captureScreenFrame
                }
                if (fullShot == null) {
                    Toast.makeText(
                        service,
                        tr("Không đọc được khung hình — hãy bật quyền Trợ năng cho FatiCam2."),
                        Toast.LENGTH_SHORT
                    ).show()
                    vView.showIdle()
                    cView.showIdle(animate = true)
                    return@captureScreenFrame
                }

                vView.startScanning()
                cView.showScanning()
                val startMs = SystemClock.uptimeMillis()
                val snapRoll = lvTrueRoll
                val snapPitch = lvTruePitch
                val snapPortrait = lvTruePortrait
                val snapUprightDeg = lvUprightCwDeg
                val candOff = candidateOffset
                val apiKey = cfg().geminiApiKey
                val langCode = I18n.LANGUAGES.firstOrNull { it.id == I18n.activeLang }?.code?.lowercase() ?: "vi"
                // Tự động nhận diện tỷ lệ khung hình (4:3 / 1:1 / 9:16 / Full / Khung phim) trong chế độ Ảnh
                if (activeCamMode == XiaomiCamMode.PHOTO) {
                    val detectedAspect = XiaomiCameraModeDetector.detectPhotoAspectFromScreenshot(fullShot)
                    if (detectedAspect != activePhotoAspect) {
                        activePhotoAspect = detectedAspect
                        computeMetrics()
                        visualView?.setPhotoAspect(detectedAspect, animate = true)
                        val vv = visualView
                        val vlp = visualLp
                        if (vv != null && vlp != null && vv.isAttachedToWindow) {
                            vlp.x = vfLeftPx
                            vlp.width = vfWidthPx
                            vlp.height = vfHeightPx
                            vlp.y = vfTopPx
                            try { wm.updateViewLayout(vv, vlp) } catch (_: Throwable) {}
                        }
                        animateControlWindowForRotation(currentUiRotDeg, animate = true)
                    }
                }
                val cropLeft = vfLeftPx
                val cropTop = vfTopPx
                val cropH = vfHeightPx
                val cropW = vfWidthPx

                Thread {
                    var vf43Bmp: Bitmap? = null
                    var cleanForAi: Bitmap? = null
                    // Tầng 2: xác thực lại chế độ trực quan từ ảnh chụp màn hình (vd: nút chụp đỏ của Chụp nhanh)
                    val visualMode = try {
                        XiaomiCameraModeDetector.detectFromScreenshot(fullShot)?.mode
                    } catch (_: Throwable) { null }
                    val effectiveMode = if (visualMode != null && visualMode != XiaomiCamMode.HIDDEN) visualMode else curMode
                    if (effectiveMode != curMode) {
                        setCameraMode(effectiveMode)
                    }
                    val curStopIdx = uiZoomStop ?: try {
                        LunaXiaomi14ZoomNet.detectActiveStopFromScreenshot(fullShot)
                    } catch (_: Throwable) { 1 }
                    val curZoomVal = LunaXiaomi14ZoomNet.STOP_MULTS[curStopIdx]
                    val curEqMm = LunaXiaomi14ZoomNet.STOP_EQ_MM[curStopIdx].toFloat()

                    try {
                        val sw = fullShot.width
                        val sh = fullShot.height
                        val scaleY = sh.toFloat() / screenH.coerceAtLeast(1).toFloat()
                        val scaleX = sw.toFloat() / screenW.coerceAtLeast(1).toFloat()
                        val cy0 = (cropTop * scaleY).toInt().coerceIn(0, (sh - 64).coerceAtLeast(0))
                        val ch = (cropH * scaleY).toInt().coerceIn(64, sh - cy0)
                        val cw = (cropW * scaleX).toInt().coerceIn(64, sw)
                        val cx0 = (cropLeft * scaleX).toInt().coerceIn(0, (sw - cw).coerceAtLeast(0))

                        val raw43 = Bitmap.createBitmap(fullShot, cx0, cy0, cw, ch)
                        val miniSc = 360f / max(raw43.width, raw43.height).coerceAtLeast(1)
                        vf43Bmp = Bitmap.createScaledBitmap(
                            raw43,
                            (raw43.width * miniSc).toInt().coerceAtLeast(64),
                            (raw43.height * miniSc).toInt().coerceAtLeast(64),
                            true
                        )

                        // Tỉa 14% mép đáy nơi chứa dải zoom 0.6/1×/2/3.2 và nút Làm đẹp/Bộ lọc Xiaomi 14
                        val aiH = (raw43.height * 0.86f).toInt().coerceAtLeast(64)
                        val trimmed = Bitmap.createBitmap(raw43, 0, 0, raw43.width, aiH)
                        if (raw43 !== trimmed) raw43.recycle()
                        val aiSc = 480f / max(trimmed.width, trimmed.height).coerceAtLeast(1)
                        cleanForAi = Bitmap.createScaledBitmap(
                            trimmed,
                            (trimmed.width * aiSc).toInt().coerceAtLeast(64),
                            (trimmed.height * aiSc).toInt().coerceAtLeast(64),
                            true
                        )
                        if (trimmed !== cleanForAi) trimmed.recycle()
                    } catch (_: Throwable) {
                    } finally {
                        try { fullShot.recycle() } catch (_: Throwable) {}
                    }

                    val aiBmp = cleanForAi
                    if (aiBmp == null) {
                        main.post {
                            try { vf43Bmp?.recycle() } catch (_: Throwable) {}
                            if (token == scanToken && isShowing) {
                                visualView?.showIdle()
                                controlView?.showIdle(animate = true)
                            }
                        }
                        return@Thread
                    }

                    if (!skipOrientCheck && candOff == 0) {
                        val advice = try {
                            LunaFrameEngine.analyzeOrientation(aiBmp, snapPitch, snapUprightDeg)
                        } catch (_: Throwable) { null }
                        if (advice != null && advice.confidence >= 0.68f && advice.recommendPortrait != snapPortrait) {
                            try { aiBmp.recycle() } catch (_: Throwable) {}
                            try { vf43Bmp?.recycle() } catch (_: Throwable) {}
                            val waitO = (420L - (SystemClock.uptimeMillis() - startMs)).coerceAtLeast(0L)
                            main.postDelayed({
                                if (token != scanToken || !isShowing) return@postDelayed
                                orientTargetPortrait = advice.recommendPortrait
                                visualView?.startOrienting(advice.recommendPortrait, advice.reason)
                                controlView?.showOrienting(keepPortrait = !advice.recommendPortrait)
                            }, waitO)
                            return@Thread
                        }
                    }

                    // Bước 1: Chạy LunaFrameEngine lấy đề xuất bố cục 3 lớp (cropScale, zoomMul, normCx/Cy)
                    val proposals = try {
                        LunaFrameEngine.analyze(
                            bmp = aiBmp,
                            currentZoom = curZoomVal,
                            maxZoom = 3.2f,
                            currentEq35Mm = curEqMm,
                            geminiApiKey = apiKey,
                            langCode = langCode,
                            candidateOffset = candOff,
                            rollDeg = snapRoll,
                            pitchDeg = snapPitch,
                            uprightCwDeg = snapUprightDeg,
                            allowRecon = false,
                            hasTele = true,
                            teleBaseEqMm = 75f
                        )
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    val firstProp = proposals.firstOrNull()

                    // Bước 2: Chạy mạng 500 trường hợp riêng cho Chế độ Chân dung (PORTRAIT) hoặc mạng Tele 500 trường hợp (PHOTO / FASTSHOT)
                    val portraitAdvice: Xiaomi14PortraitAdvice? = if (effectiveMode == XiaomiCamMode.PORTRAIT) {
                        try {
                            LunaXiaomi14PortraitNet.predict(aiBmp, snapPitch, snapPortrait, candOff)
                        } catch (_: Throwable) { null }
                    } else null

                    val focalAdvice = try {
                        LunaXiaomi14ZoomNet.predict(aiBmp, curStopIdx, snapPitch, firstProp, if (effectiveMode == XiaomiCamMode.PHOTO) activePhotoAspect.ordinal else 0)
                    } catch (_: Throwable) {
                        Xiaomi14FocalAdvice(curStopIdx, curZoomVal, LunaXiaomi14ZoomNet.STOP_LABELS[curStopIdx], curEqMm.toInt(), 0.7f, tr("Tiêu cự 23mm cân bằng, tự nhiên"), false)
                    } finally {
                        try { aiBmp.recycle() } catch (_: Throwable) {}
                    }

                    val wait = (740L - (SystemClock.uptimeMillis() - startMs)).coerceAtLeast(0L)
                    main.postDelayed({
                        if (token != scanToken || !isShowing) {
                            try { vf43Bmp?.recycle() } catch (_: Throwable) {}
                            return@postDelayed
                        }
                        if (firstProp == null) {
                            try { vf43Bmp?.recycle() } catch (_: Throwable) {}
                            visualView?.showIdle()
                            controlView?.showIdle(animate = true)
                            return@postDelayed
                        }

                        recycleLastCapture()
                        lastCaptured43 = vf43Bmp
                        lastDetectedStopIdx = curStopIdx
                        pendingFocalAdvice = focalAdvice
                        pendingPortraitAdvice = portraitAdvice

                        // Đồng bộ chặt lời khuyên chỉ báo với đúng bối cảnh & tiêu cự thực tế (tránh mâu thuẫn giữa chữ và mức zoom!)
                        val effectiveProp = if (portraitAdvice != null) {
                            firstProp.copy(
                                caption = "${portraitAdvice.sceneLabel} · ${portraitAdvice.poseTip}",
                                rollMode = portraitAdvice.rollMode,
                                targetRollDeg = portraitAdvice.targetRollDeg,
                                elevMode = portraitAdvice.elevMode,
                                poseHint = portraitAdvice.angleTip
                            )
                        } else {
                            firstProp.copy(
                                caption = focalAdvice.reason.ifBlank { firstProp.caption.trim() }
                            )
                        }
                        val miniBadgeLabel = if (portraitAdvice != null) {
                            "${portraitAdvice.eqMm}mm ${portraitAdvice.apertureLabel}"
                        } else {
                            focalAdvice.label
                        }

                        if (firstProp.alreadyOptimal) {
                            visualView?.showAlreadyOptimal(effectiveProp, lvTruePortrait)
                            controlView?.showLocked()
                            playLunaLockedSfx()
                            if (portraitAdvice != null) {
                                maybeAutoApplyPortraitMasterLens(portraitAdvice, token)
                            } else {
                                maybeAutoAdjustXiaomi14Zoom(focalAdvice, curStopIdx)
                            }
                            return@postDelayed
                        }

                        lfVFovRad = (2.0 * atan(18.0 / curEqMm.toDouble())).toFloat().coerceIn(0.24f, 1.85f)
                        lfHFovRad = (2.0 * atan(tan(lfVFovRad.toDouble() * 0.5) * 0.75)).toFloat().coerceIn(0.18f, 1.55f)
                        lfRemPanRad = (firstProp.normCx - 0.5f) * lfHFovRad
                        lfRemTiltRad = (firstProp.normCy - 0.5f) * lfVFovRad
                        val initDxNorm = (lfRemPanRad / (lfHFovRad * 0.42f).coerceAtLeast(0.06f)).coerceIn(-1f, 1f)
                        val initDyNorm = (lfRemTiltRad / (lfVFovRad * 0.42f).coerceAtLeast(0.06f)).coerceIn(-1f, 1f)

                        visualView?.startGuiding(
                            prop = effectiveProp,
                            targetZoomLabel = miniBadgeLabel,
                            initDxNorm = initDxNorm,
                            initDyNorm = initDyNorm,
                            rollDeg = lvTrueRoll,
                            pitchDeg = lvTruePitch,
                            isPortraitHold = lvTruePortrait,
                            miniSource = vf43Bmp
                        )
                        controlView?.showGuiding()
                        startGyroSensor()
                    }, wait)
                }.start()
            }
        }, 55L)
    }

    private fun onOverlayLocked(prop: LunaFrameProposal) {
        stopGyroSensor()
        playLunaLockedSfx()
        controlView?.showLocked()
        val pAdvice = pendingPortraitAdvice
        if (activeCamMode == XiaomiCamMode.PORTRAIT && pAdvice != null) {
            maybeAutoApplyPortraitMasterLens(pAdvice, scanToken)
            return
        }
        val advice = pendingFocalAdvice
        if (advice != null) {
            maybeAutoAdjustXiaomi14Zoom(advice, lastDetectedStopIdx)
        }
    }

    /**
     * Tự động mở bảng "Hệ thống Ống kính chuyên nghiệp" trong chế độ Chân dung, ấn chọn đúng Master Lens
     * (`Tiêu chuẩn` / `Phim tài liệu 35mm` / `Bokeh xoáy 50mm` / `Chân dung 75mm` / `Lấy nét mềm 90mm`)
     * và vuốt chỉnh độ khẩu `f/` theo đề xuất của mạng 500 trường hợp.
     */
    private fun maybeAutoApplyPortraitMasterLens(advice: Xiaomi14PortraitAdvice, token: Int) {
        val vView = visualView ?: return
        val summary = "${advice.lensName} ${advice.eqMm}mm · ${advice.apertureLabel}"
        if (!cfg().autoZoom || autoZoomAppliedThisPass) {
            vView.updateZoomStatus("${tr("Gợi ý")} $summary", state = LunaOverlayVisualView.ZOOM_SUGGEST)
            return
        }
        autoZoomAppliedThisPass = true
        setLensPanelOpen(true)
        vView.updateZoomStatus("${tr("Đang chọn")} $summary...", state = LunaOverlayVisualView.ZOOM_SUGGEST)
        main.postDelayed({
            if (!isShowing || token != scanToken) {
                setLensPanelOpen(false)
                return@postDelayed
            }
            service.applyPortraitMasterLensAndAperture(
                advice = advice,
                screenW = screenW,
                screenH = screenH,
                isCancelled = { !isShowing || token != scanToken },
                onStep = { msg ->
                    main.post {
                        if (isShowing && token == scanToken) {
                            visualView?.updateZoomStatus(msg, state = LunaOverlayVisualView.ZOOM_SUGGEST)
                        }
                    }
                },
                onDone = { ok ->
                    main.post {
                        setLensPanelOpen(false)
                        if (!isShowing || token != scanToken) return@post
                        if (ok) {
                            visualView?.updateZoomStatus("${tr("Đã chọn")} $summary", state = LunaOverlayVisualView.ZOOM_SWITCHED)
                        } else {
                            visualView?.updateZoomStatus("${tr("Gợi ý")} $summary", state = LunaOverlayVisualView.ZOOM_SUGGEST)
                        }
                    }
                }
            )
        }, 220L)
    }

    /**
     * Tự động bấm đổi nấc tiêu cự theo đúng chế độ Xiaomi 14:
     * - PHOTO: `0.6× / 1× / 2× / 3.2×`
     * - PORTRAIT: `1× (23mm) / 2.6× (60mm)`
     * - FASTSHOT: `28mm / 35mm / 50mm / 75mm`
     */
    private fun maybeAutoAdjustXiaomi14Zoom(advice: Xiaomi14FocalAdvice, curStopIdx: Int) {
        val vView = visualView ?: return
        val mode = activeCamMode
        val targetIdx: Int
        val displayLabel: String
        when (mode) {
            XiaomiCamMode.PORTRAIT -> {
                targetIdx = if (advice.stopIdx >= 2) 1 else 0
                displayLabel = if (targetIdx == 1) "2.6× · 60mm" else "1× · 23mm"
            }
            XiaomiCamMode.FASTSHOT -> {
                targetIdx = advice.stopIdx.coerceIn(0, 3)
                displayLabel = arrayOf("28mm", "35mm", "50mm", "75mm")[targetIdx]
            }
            XiaomiCamMode.ULTRA_HD, XiaomiCamMode.PRO -> {
                // Ultra HD & Chuyên nghiệp trên Xiaomi 14 có 3 mốc: 0.6× · 1× · 3.2×
                targetIdx = when {
                    advice.stopIdx <= 0 -> 0
                    advice.stopIdx >= 2 -> 3
                    else -> 1
                }
                displayLabel = when (targetIdx) {
                    0 -> "0.6× · 14mm"
                    3 -> "3.2× · 75mm"
                    else -> "1× · 23mm"
                }
            }
            else -> {
                targetIdx = advice.stopIdx.coerceIn(0, 3)
                displayLabel = "${advice.label} · ${advice.eqMm}mm"
            }
        }
        val curMappedIdx = if (mode == XiaomiCamMode.PORTRAIT) curStopIdx.coerceIn(0, 1) else curStopIdx.coerceIn(0, 3)
        if (targetIdx == curMappedIdx) {
            vView.updateZoomStatus("${tr("Giữ")} $displayLabel", state = LunaOverlayVisualView.ZOOM_KEEP)
            return
        }
        if (!cfg().autoZoom || advice.confidence < 0.52f || autoZoomAppliedThisPass) {
            vView.updateZoomStatus("${tr("Gợi ý")} $displayLabel", state = LunaOverlayVisualView.ZOOM_SUGGEST)
            return
        }
        autoZoomAppliedThisPass = true
        vView.updateZoomStatus("${tr("Đang chuyển")} $displayLabel", state = LunaOverlayVisualView.ZOOM_SUGGEST)
        main.postDelayed({
            if (!isShowing) return@postDelayed
            service.tapZoomStop(targetIdx, screenW, screenH, mode) { ok ->
                main.post {
                    if (!isShowing) return@post
                    if (ok) {
                        lastDetectedStopIdx = targetIdx
                        visualView?.updateZoomStatus("${tr("Đã chuyển")} $displayLabel", state = LunaOverlayVisualView.ZOOM_SWITCHED)
                    } else {
                        visualView?.updateZoomStatus("${tr("Gợi ý")} $displayLabel", state = LunaOverlayVisualView.ZOOM_SUGGEST)
                    }
                }
            }
        }, 220L)
    }

    // ------------------------------------------------------------------ Cảm biến (Gravity + Gyroscope + tự đổi vị trí ngang/dọc mượt mà)

    private val levelListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (!isShowing) return
            val nowMs = SystemClock.uptimeMillis()
            val vView = visualView ?: return
            val lfLive = (vView.phase == LunaOverlayVisualView.Phase.ORIENTING ||
                vView.phase == LunaOverlayVisualView.Phase.GUIDING ||
                vView.phase == LunaOverlayVisualView.Phase.LOCKED)
            if (nowMs - lvLastDrawMs < (if (lfLive) 28L else 95L)) return
            lvLastDrawMs = nowMs

            val v = e.values
            if (!lvInit) {
                lvX = v[0]; lvY = v[1]; lvZ = v[2]; lvInit = true
            } else {
                lvX += (v[0] - lvX) * 0.28f
                lvY += (v[1] - lvY) * 0.28f
                lvZ += (v[2] - lvZ) * 0.28f
            }
            val n = sqrt((lvX * lvX + lvY * lvY + lvZ * lvZ).toDouble()).toFloat()
            if (n < 1f) return

            val planeMag = hypot(lvX.toDouble(), lvY.toDouble()).toFloat()
            if (planeMag > 2.5f) {
                if (lvTruePortrait && abs(lvX) > abs(lvY) * 1.25f) lvTruePortrait = false
                else if (!lvTruePortrait && abs(lvY) > abs(lvX) * 1.25f) lvTruePortrait = true
            }
            val pitch = Math.toDegrees(asin((-lvZ / n).coerceIn(-1f, 1f).toDouble())).toFloat()
            val nextUiRot: Float
            if (lvTruePortrait) {
                lvUprightCwDeg = if (lvY >= 0f) 0 else 180
                lvTrueRoll = Math.toDegrees(atan2(lvX.toDouble(), abs(lvY).toDouble())).toFloat()
                lvTruePitch = pitch
                nextUiRot = 0f
            } else {
                lvUprightCwDeg = if (lvX >= 0f) 90 else 270
                val rawHoriz = Math.toDegrees(atan2(lvY.toDouble(), abs(lvX).toDouble())).toFloat()
                lvTrueRoll = if (lvX >= 0f) -rawHoriz else rawHoriz
                lvTruePitch = pitch
                // Cầm ngang trái xuống (nút chụp bên phải, lvX > 0) -> xoay +90° (khớp 100% icon Xiaomi Leica)
                // Cầm ngang phải xuống (nút chụp bên trái, lvX < 0) -> xoay -90°
                nextUiRot = if (lvX >= 0f) 90f else -90f
            }

            // Đổi vị trí & xoay mượt toàn bộ chỉ báo + dời nút X / Tái cấu trúc xuống dưới cạnh trái khi xoay ngang!
            if (nextUiRot != currentUiRotDeg) {
                currentUiRotDeg = nextUiRot
                smartGripCandidateLeft = null
                vView.setUiRotation(nextUiRot, animate = true)
                controlView?.setUiRotation(nextUiRot, animate = true)
                animateControlWindowForRotation(nextUiRot, animate = true)
            }

            // (Cơ chế đổi cạnh 1 tay đã chuyển sang cảm biến lắc ngang `flickListener` chủ động bên dưới)

            if (vView.phase == LunaOverlayVisualView.Phase.ORIENTING) {
                if (lvTruePortrait == orientTargetPortrait) {
                    if (orientHoldRunnable == null) {
                        val r = Runnable {
                            orientHoldRunnable = null
                            if (isShowing && visualView?.phase == LunaOverlayVisualView.Phase.ORIENTING && lvTruePortrait == orientTargetPortrait) {
                                visualView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                captureAndAnalyze(skipOrientCheck = true)
                            }
                        }
                        orientHoldRunnable = r
                        main.postDelayed(r, 380L)
                    }
                } else {
                    orientHoldRunnable?.let { main.removeCallbacks(it) }
                    orientHoldRunnable = null
                }
            } else if (vView.phase == LunaOverlayVisualView.Phase.GUIDING || vView.phase == LunaOverlayVisualView.Phase.LOCKED) {
                vView.updatePose(lvTrueRoll, lvTruePitch, lvTruePortrait, lvUprightCwDeg)
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val gyroListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val vView = visualView ?: return
            if (!isShowing || vView.phase != LunaOverlayVisualView.Phase.GUIDING) return
            val now = e.timestamp
            if (lfLastNs == 0L) { lfLastNs = now; return }
            val dt = ((now - lfLastNs) * 1e-9f).coerceIn(0f, 0.08f)
            lfLastNs = now
            val v = e.values
            val dYawRad = -v[1] * dt
            val dPitchRad = -v[0] * dt
            lfRemPanRad = (lfRemPanRad - dYawRad).coerceIn(-lfHFovRad * 0.85f, lfHFovRad * 0.85f)
            lfRemTiltRad = (lfRemTiltRad - dPitchRad).coerceIn(-lfVFovRad * 0.85f, lfVFovRad * 0.85f)
            val dxNorm = (lfRemPanRad / (lfHFovRad * 0.42f).coerceAtLeast(0.06f)).coerceIn(-1f, 1f)
            val dyNorm = (lfRemTiltRad / (lfVFovRad * 0.42f).coerceAtLeast(0.06f)).coerceIn(-1f, 1f)
            val liveCx = (0.5f + lfRemPanRad / lfHFovRad.coerceAtLeast(0.12f)).coerceIn(0.06f, 0.94f)
            val liveCy = (0.5f + lfRemTiltRad / lfVFovRad.coerceAtLeast(0.12f)).coerceIn(0.06f, 0.94f)
            vView.updateGyroOffset(dxNorm, dyNorm, liveCx, liveCy)
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    /**
     * Cảm biến lắc ngang chủ động (Smart Flick-to-Switch):
     * Khi cầm dọc ở trạng thái rảnh, chỉ cần lắc nhẹ cổ tay theo phương ngang (trục X) là nút `luna.`
     * trượt mượt ra khỏi mép hiện tại và đi vào từ mép đối diện (phải <-> trái), phản hồi tức thì + rung nhẹ!
     */
    private val flickListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            if (!isShowing || !lvTruePortrait || abs(currentUiRotDeg) >= 45f) return
            val vView = visualView ?: return
            if (vView.phase != LunaOverlayVisualView.Phase.IDLE || lensPanelOpen || !cfg().smartGrip) return
            val ax = abs(e.values[0])
            val ay = abs(e.values[1])
            val az = abs(e.values[2])
            // Ngưỡng lắc ngang rõ ràng (trục X vượt trội trục Y & Z để không nhảy nhầm khi đi bộ hay bấm nút)
            if (ax >= 6.8f && ax > ay * 1.45f && ax > az * 1.25f) {
                val nowMs = SystemClock.uptimeMillis()
                if (nowMs - smartGripLastSwitchMs >= 750L) {
                    smartGripLastSwitchMs = nowMs
                    smartGripLeftEdge = !smartGripLeftEdge
                    main.post {
                        if (isShowing) {
                            controlView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            animateControlWindowForRotation(currentUiRotDeg, animate = true)
                        }
                    }
                }
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun startLevelSensor() {
        val sm = sensorManager ?: return
        if (!levelOn) {
            val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (sensor != null) {
                lvInit = false
                try {
                    sm.registerListener(levelListener, sensor, SensorManager.SENSOR_DELAY_UI)
                    levelOn = true
                } catch (_: Throwable) {}
            }
        }
        if (!flickOn) {
            val linAcc = sm.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            if (linAcc != null) {
                try {
                    sm.registerListener(flickListener, linAcc, SensorManager.SENSOR_DELAY_GAME)
                    flickOn = true
                } catch (_: Throwable) {}
            }
        }
    }

    private fun stopLevelSensor() {
        if (levelOn) {
            try { sensorManager?.unregisterListener(levelListener) } catch (_: Throwable) {}
            levelOn = false
        }
        if (flickOn) {
            try { sensorManager?.unregisterListener(flickListener) } catch (_: Throwable) {}
            flickOn = false
        }
    }

    private fun startGyroSensor() {
        if (gyroOn) return
        val sm = sensorManager ?: return
        val g = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
        lfLastNs = 0L
        try {
            sm.registerListener(gyroListener, g, SensorManager.SENSOR_DELAY_GAME)
            gyroOn = true
        } catch (_: Throwable) {}
    }

    private fun stopGyroSensor() {
        if (!gyroOn) return
        try { sensorManager?.unregisterListener(gyroListener) } catch (_: Throwable) {}
        gyroOn = false
        lfLastNs = 0L
    }

    // ------------------------------------------------------------------ Âm thanh & Rung

    private fun soundAllowed(): Boolean {
        val c = cfg()
        if (!c.sound) return false
        if (!c.respectSilent) return true
        return try {
            val am = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.ringerMode == AudioManager.RINGER_MODE_NORMAL
        } catch (_: Throwable) { true }
    }

    private fun playLunaScanSfx() {
        if (!sfxScanLoaded || !soundAllowed()) return
        if (sfxScanStream != 0) {
            try { soundPool?.stop(sfxScanStream) } catch (_: Throwable) {}
            sfxScanStream = 0
        }
        sfxScanStream = soundPool?.play(sfxScanId, 0.92f, 0.92f, 1, 0, 1f) ?: 0
    }

    private fun playLunaLockedSfx() {
        if (!sfxLockLoaded || !soundAllowed()) return
        if (sfxLockStream != 0) {
            try { soundPool?.stop(sfxLockStream) } catch (_: Throwable) {}
            sfxLockStream = 0
        }
        sfxLockStream = soundPool?.play(sfxLockId, 0.92f, 0.92f, 1, 0, 1f) ?: 0
    }

    private fun lunaVibrator(): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) {
            (service.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            service.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    } catch (_: Throwable) { null }

    private fun stopLunaHaptic() {
        if (SystemClock.uptimeMillis() < hapticActiveUntilMs) {
            try { lunaVibrator()?.cancel() } catch (_: Throwable) {}
        }
        hapticActiveUntilMs = 0L
    }

    @Suppress("DEPRECATION")
    private fun playLunaHaptic() {
        try {
            val vib = lunaVibrator() ?: return
            if (!vib.hasVibrator()) return
            hapticActiveUntilMs = SystemClock.uptimeMillis() + 360L
            val effect = when {
                vib.hasAmplitudeControl() -> VibrationEffect.createWaveform(
                    longArrayOf(12L, 52L, 9L, 62L, 8L, 74L, 7L, 88L, 6L),
                    intArrayOf(179, 0, 102, 0, 66, 0, 40, 0, 24),
                    -1
                )
                else -> VibrationEffect.createWaveform(longArrayOf(0L, 12L, 52L, 8L, 62L, 7L, 74L, 6L, 88L, 5L), -1)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                val attrs = VibrationAttributes.Builder().setUsage(VibrationAttributes.USAGE_TOUCH).build()
                vib.vibrate(effect, attrs)
            } else {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                vib.vibrate(effect, attrs)
            }
        } catch (_: Throwable) {}
    }
}

// ==============================================================================
// WINDOW 1: Lớp phủ hình ảnh & chỉ báo xuyên chạm (tự hoán đổi ngang ↔ dọc mượt mà)
// ==============================================================================

private class LunaOverlayVisualView(ctx: Context) : FrameLayout(ctx) {

    enum class Phase { IDLE, SCANNING, ORIENTING, GUIDING, LOCKED }

    companion object {
        const val ZOOM_KEEP = 0
        const val ZOOM_SUGGEST = 1
        const val ZOOM_SWITCHED = 2
    }

    var phase: Phase = Phase.IDLE
        private set
    var onLocked: ((LunaFrameProposal) -> Unit)? = null

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clipPath = Path()
    private val clipRect = RectF()
    private val srcRect = Rect()
    private val dstRect = Rect()
    private val modernEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    private var glowPhase = 0f
    private var scanStartMs = 0L
    private var glowAnim: ValueAnimator? = null
    private var lockAnim: ValueAnimator? = null
    private var lockProgress = 0f
    private var orientTargetPortrait = true
    private var orientAnimPhase = 0f

    private var dotDx = 0f
    private var dotDy = 0f
    private var targetDx = 0f
    private var targetDy = 0f
    private var alignHoldMs = 0L
    private var lastTickMs = 0L
    private var proposal: LunaFrameProposal? = null
    private var isAlreadyOptimal = false
    private var liveRollDeg = 0f
    private var livePitchDeg = 0f
    private var livePortraitHold = true
    private var liveUprightDeg = 0
    private var initPitchDeg = 0f
    private var poseAlignedHapticDone = false

    // Hoán đổi vị trí & xoay mượt cho các chỉ báo khi xoay máy Dọc (0°) ↔ Ngang (+90° / -90°) hoặc mở bảng Ống kính
    private var uiRotDeg = 0f
    private var lensPanelOpen = false
    private var fastshotMode = false
    private var photoAspect: XiaomiPhotoAspect = XiaomiPhotoAspect.RATIO_4_3
    private var dynRightTopNorm: Float = 1f
    private var dynLeftTopNorm: Float = 1f
    private var orientAnimating = false
    private val orientAnims = HashMap<View, AnimatorSet>()

    private val topStack: LinearLayout
    private val topPill: LinearLayout
    private val topDot: View
    private val topBadgeTv: TextView
    private val topMsgTv: TextView
    private val poseHintPill: LinearLayout
    private val poseGlyph: XiaomiGlyphView
    private val poseMsgTv: TextView

    private val zoomStatusPill: LinearLayout
    private val zoomStatusDot: View
    private val zoomStatusTv: TextView

    private val scanStatusPill: LinearLayout
    private val scanStatusTv: TextView
    private val miniCard: FrameLayout
    private val miniImage: ImageView
    private val miniZoomTv: TextView
    private var miniSrcBmp: Bitmap? = null
    private var miniCropBmp: Bitmap? = null

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false

        topStack = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        topPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(XiaomiCamStyle.PILL_STRONG_BG)
            }
            setPadding(dp(11f), dp(5.5f), dp(12f), dp(5.5f))
            visibility = GONE
        }
        topDot = View(ctx).apply {
            background = GlassDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(XiaomiCamStyle.LEICA_RED)
            }
        }
        topBadgeTv = TextView(ctx).apply {
            text = "LUNA.FR"
            textSize = 9.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(0xEBFFFFFF.toInt())
        }
        val topDivider = View(ctx).apply {
            setBackgroundColor(XiaomiCamStyle.HAIRLINE_WHITE)
        }
        topMsgTv = TextView(ctx).apply {
            textSize = 11.2f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }
        topPill.addView(topDot, LinearLayout.LayoutParams(dp(5f), dp(5f)).apply {
            marginEnd = dp(5.5f)
        })
        topPill.addView(topBadgeTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(7f)
        })
        topPill.addView(topDivider, LinearLayout.LayoutParams(dp(1f).coerceAtLeast(1), dp(10.5f)).apply {
            marginEnd = dp(7f)
        })
        topPill.addView(topMsgTv)
        topStack.addView(topPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        poseHintPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(XiaomiCamStyle.PILL_BG)
            }
            setPadding(dp(10f), dp(4f), dp(11f), dp(4f))
            visibility = GONE
        }
        poseGlyph = XiaomiGlyphView(ctx, XiaomiGlyphView.LEVEL).apply {
            strokeDp = 1.5f
            tintColor = XiaomiCamStyle.LEICA_RED
        }
        poseMsgTv = TextView(ctx).apply {
            textSize = 10.6f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        poseHintPill.addView(poseGlyph, LinearLayout.LayoutParams(dp(13f), dp(13f)).apply {
            marginEnd = dp(5f)
        })
        poseHintPill.addView(poseMsgTv)
        topStack.addView(poseHintPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
        })

        // Dùng WRAP_CONTENT cho chiều ngang để khi xoay ±90° quanh tâm `topStack` vị trí bám sát cạnh chính xác tuyệt đối!
        addView(topStack, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(10f)
        })

        scanStatusPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(XiaomiCamStyle.PILL_STRONG_BG)
            }
            setPadding(dp(12f), dp(6f), dp(13f), dp(6f))
            visibility = GONE
        }
        val scanDot = View(ctx).apply {
            background = GlassDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(XiaomiCamStyle.LEICA_RED)
            }
        }
        scanStatusTv = TextView(ctx).apply {
            text = tr("Giữ thiết bị ổn định...")
            textSize = 11.2f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        scanStatusPill.addView(scanDot, LinearLayout.LayoutParams(dp(5.5f), dp(5.5f)).apply {
            marginEnd = dp(7f)
        })
        scanStatusPill.addView(scanStatusTv)
        addView(scanStatusPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(54f)
        })

        zoomStatusPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(XiaomiCamStyle.PILL_STRONG_BG)
            }
            setPadding(dp(11f), dp(5f), dp(12f), dp(5f))
            visibility = GONE
        }
        zoomStatusDot = View(ctx).apply {
            background = GlassDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(XiaomiCamStyle.LEICA_RED)
            }
        }
        zoomStatusTv = TextView(ctx).apply {
            textSize = 10.8f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.02f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        zoomStatusPill.addView(zoomStatusDot, LinearLayout.LayoutParams(dp(5.5f), dp(5.5f)).apply {
            marginEnd = dp(6.5f)
        })
        zoomStatusPill.addView(zoomStatusTv)
        addView(zoomStatusPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(54f)
        })

        miniCard = FrameLayout(ctx).apply {
            background = GlassDrawable().apply {
                cornerRadius = dpf(8f)
                setColor(0xCC0D0D10.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x44FFFFFF)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            visibility = GONE
        }
        miniImage = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        miniZoomTv = TextView(ctx).apply {
            textSize = 9.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            background = GlassDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(0xA6000000.toInt())
            }
            setPadding(dp(5.5f), dp(1.5f), dp(5.5f), dp(1.5f))
        }
        miniCard.addView(miniImage, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        miniCard.addView(miniZoomTv, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(4f)
            bottomMargin = dp(4f)
        })
        addView(miniCard, LayoutParams(dp(70f), dp(94f), Gravity.BOTTOM or Gravity.START).apply {
            marginStart = dp(12f)
            bottomMargin = dp(58f)
        })

        // Tự căn lại ngay lập tức khi chữ đổi độ rộng lúc đang cầm ngang (±90°)
        val relayoutListener = OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (!orientAnimating && abs(uiRotDeg) > 45f && (l != ol || t != ot || r != or || b != ob)) {
                applyOrientationLayout(animate = false)
            }
        }
        topStack.addOnLayoutChangeListener(relayoutListener)
        zoomStatusPill.addOnLayoutChangeListener(relayoutListener)
        scanStatusPill.addOnLayoutChangeListener(relayoutListener)
        miniCard.addOnLayoutChangeListener(relayoutListener)
    }

    fun setUiRotation(rotDeg: Float, animate: Boolean) {
        if (uiRotDeg == rotDeg) return
        uiRotDeg = rotDeg
        applyOrientationLayout(animate = animate)
    }

    fun setLensPanelOpen(open: Boolean, animate: Boolean) {
        if (lensPanelOpen == open) return
        lensPanelOpen = open
        applyOrientationLayout(animate = animate)
    }

    fun setFastshotMode(isFastshot: Boolean, animate: Boolean) {
        if (fastshotMode == isFastshot) return
        fastshotMode = isFastshot
        applyOrientationLayout(animate = animate)
    }

    fun setPhotoAspect(aspect: XiaomiPhotoAspect, animate: Boolean) {
        if (photoAspect == aspect) return
        photoAspect = aspect
        applyOrientationLayout(animate = animate)
    }

    fun setDynamicColumnClearance(rightTopNorm: Float, leftTopNorm: Float, animate: Boolean) {
        if (abs(dynRightTopNorm - rightTopNorm) <= 0.012f && abs(dynLeftTopNorm - leftTopNorm) <= 0.012f) return
        dynRightTopNorm = rightTopNorm
        dynLeftTopNorm = leftTopNorm
        if (abs(uiRotDeg) > 45f) {
            applyOrientationLayout(animate = animate)
        }
    }

    /**
     * Hoán đổi vị trí & xoay mượt mọi chỉ báo giữa cầm dọc (`0°`) và cầm ngang (`+90°` / `-90°`),
     * đảm bảo đọc thẳng mắt như trên app gốc FatiCam2 và né hoàn toàn nút Làm đẹp/Bộ lọc/Zoom của Xiaomi 14.
     */
    private fun applyOrientationLayout(animate: Boolean) {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val dur = 380L
        var anyAnimated = false

        fun moveView(v: View, tx: Float, ty: Float, rot: Float) {
            orientAnims.remove(v)?.cancel()
            val wv = v.width
            val hv = v.height
            if (wv > 0 && hv > 0) {
                v.pivotX = wv * 0.5f
                v.pivotY = hv * 0.5f
            }
            val needAnim = animate && isAttachedToWindow && v.visibility == VISIBLE &&
                (abs(v.translationX - tx) > 0.5f || abs(v.translationY - ty) > 0.5f || abs(v.rotation - rot) > 0.5f)
            if (needAnim) {
                anyAnimated = true
                orientAnimating = true
                v.setLayerType(View.LAYER_TYPE_HARDWARE, null)
                val set = AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(v, View.TRANSLATION_X, v.translationX, tx),
                        ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, v.translationY, ty),
                        ObjectAnimator.ofFloat(v, View.ROTATION, v.rotation, rot)
                    )
                    duration = dur
                    interpolator = modernEase
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            v.setLayerType(View.LAYER_TYPE_NONE, null)
                            orientAnims.remove(v)
                            if (orientAnims.isEmpty()) orientAnimating = false
                        }
                        override fun onAnimationCancel(animation: Animator) {
                            v.setLayerType(View.LAYER_TYPE_NONE, null)
                            orientAnims.remove(v)
                            if (orientAnims.isEmpty()) orientAnimating = false
                        }
                    })
                }
                orientAnims[v] = set
                set.start()
            } else {
                v.translationX = tx
                v.translationY = ty
                v.rotation = rot
            }
        }

        if (abs(uiRotDeg) < 45f) {
            // --- CẦM DỌC (0°): bố cục chuẩn trên-dưới; khi mở bảng Ống kính chuyên nghiệp -> trượt mượt lên cao tránh che thẻ ---
            val topMaxW = (vw - dp(122f)).toInt().coerceAtLeast(dp(120f))
            if (topMsgTv.maxWidth != topMaxW) topMsgTv.maxWidth = topMaxW
            val poseMaxW = (vw - dp(64f)).toInt().coerceAtLeast(dp(120f))
            if (poseMsgTv.maxWidth != poseMaxW) poseMsgTv.maxWidth = poseMaxW
            val topSafeY = when (photoAspect) {
                XiaomiPhotoAspect.RATIO_FULL -> vh * 0.132f // Tránh thanh công cụ trên (Flash/HDR/Leica Auth) ở Toàn màn hình
                else -> 0f
            }
            val panelLiftY = when {
                lensPanelOpen -> -dpf(142f)
                fastshotMode -> -dpf(16f)
                photoAspect == XiaomiPhotoAspect.RATIO_FULL -> -(vh * 0.300f) // Đưa pill lên trên thanh zoom & nút chụp ở Toàn màn hình
                photoAspect == XiaomiPhotoAspect.RATIO_9_16 || photoAspect == XiaomiPhotoAspect.RATIO_MOVIE -> -(vh * 0.225f) // Tránh bị nút chụp đè ở 9:16 & Khung phim
                else -> 0f
            }
            moveView(topStack, 0f, topSafeY, 0f)
            moveView(zoomStatusPill, 0f, panelLiftY, 0f)
            moveView(scanStatusPill, 0f, panelLiftY, 0f)
            moveView(miniCard, 0f, panelLiftY, 0f)
            if (!anyAnimated) orientAnimating = false
            return
        }

        // --- CẦM NGANG (+90° = nút chụp bên phải; -90° = nút chụp bên trái) ---
        val isRightTop = uiRotDeg > 0f
        // Khi xoay ngang:
        // - Chụp nhanh (Fastshot): cạnh phải KHÔNG có nút Làm đẹp -> căn CHÍNH GIỮA khung (50%H, maxSpanH = 72%H)!
        // - Ảnh / Chân dung: đặt ở 39%H (maxSpanH = 60%H) để luôn cách thoáng nút Làm đẹp bên dưới ~65px!
        val maxSpanH = when {
            fastshotMode -> vh * 0.72f
            isRightTop -> vh * 0.60f
            else -> vh * 0.56f
        }
        val topMaxV = (maxSpanH - dp(104f)).toInt().coerceAtLeast(dp(110f))
        val poseMaxV = (maxSpanH - dp(44f)).toInt().coerceAtLeast(dp(110f))
        var widthChanged = false
        if (topMsgTv.maxWidth != topMaxV) { topMsgTv.maxWidth = topMaxV; widthChanged = true }
        if (poseMsgTv.maxWidth != poseMaxV) { poseMsgTv.maxWidth = poseMaxV; widthChanged = true }
        if (widthChanged && animate) {
            post { applyOrientationLayout(animate = true) }
            return
        }

        // 1) topStack (topPill + poseHintPill)
        val sw = topStack.width.toFloat()
        val sh = topStack.height.toFloat()
        if (sw > 0f && sh > 0f) {
            val baseCx = topStack.left + sw * 0.5f
            val baseCy = topStack.top + sh * 0.5f
            val tgtCx = if (isRightTop) (vw - dpf(14f) - sh * 0.5f) else (dpf(14f) + sh * 0.5f)
            val baseTopCy = when {
                fastshotMode -> vh * 0.50f
                isRightTop -> vh * 0.39f
                else -> vh * 0.34f
            }
            // Nếu có nút ngữ cảnh nổi lên ở cạnh phải/trái (vd: Chụp đêm, Macro...) -> tự đẩy nhẹ chỉ báo lên trên tránh dính!
            val colTopNorm = if (isRightTop) dynRightTopNorm else dynLeftTopNorm
            val tgtCy = if (colTopNorm < 0.60f && !fastshotMode) {
                min(baseTopCy, vh * 0.31f)
            } else baseTopCy
            moveView(topStack, tgtCx - baseCx, tgtCy - baseCy, uiRotDeg)
        }

        // 2) zoomStatusPill & scanStatusPill -> căn THẲNG TRỤC với cụm nút Tái cấu trúc + X (0.1021W cho +90°; 0.8979W cho -90°)
        //    để cả cạnh đáy tạo thành 1 hàng thanh công cụ Leica liền mạch, cân đối!
        val pillMaxV = (vh * 0.34f).toInt().coerceAtLeast(dp(110f))
        if (zoomStatusTv.maxWidth != pillMaxV) zoomStatusTv.maxWidth = pillMaxV
        for (pill in arrayOf(zoomStatusPill, scanStatusPill)) {
            val pw = pill.width.toFloat()
            val ph = pill.height.toFloat()
            if (pw > 0f && ph > 0f) {
                val baseCx = pill.left + pw * 0.5f
                val baseCy = pill.top + ph * 0.5f
                val tgtCx = if (isRightTop) (vw * 0.1021f) else (vw * 0.8979f)
                val tgtCy = if (isRightTop) (vh * 0.20f) else (vh * 0.46f)
                moveView(pill, tgtCx - baseCx, tgtCy - baseCy, uiRotDeg)
            }
        }

        // 3) miniCard -> góc dưới-trái theo mắt người dùng (Trên-Trái cho +90°, Trên-Phải cho -90°)
        val mw = miniCard.width.toFloat()
        val mh = miniCard.height.toFloat()
        if (mw > 0f && mh > 0f) {
            val baseCx = miniCard.left + mw * 0.5f
            val baseCy = miniCard.top + mh * 0.5f
            val tgtCx = if (isRightTop) (dpf(12f) + mh * 0.5f) else (vw - dpf(12f) - mh * 0.5f)
            val tgtCy = dpf(14f) + mw * 0.5f
            moveView(miniCard, tgtCx - baseCx, tgtCy - baseCy, uiRotDeg)
        }
        if (!anyAnimated) orientAnimating = false
    }

    fun stopAnimations() {
        glowAnim?.cancel(); glowAnim = null
        lockAnim?.cancel(); lockAnim = null
        orientAnimating = false
        for (a in orientAnims.values) a.cancel()
        orientAnims.clear()
        for (v in arrayOf<View>(topStack, topPill, poseHintPill, scanStatusPill, zoomStatusPill, miniCard)) {
            v.animate().cancel()
        }
    }

    fun clearMiniPreview() {
        miniSrcBmp = null
        miniImage.setImageBitmap(null)
        miniCropBmp?.let { if (!it.isRecycled) try { it.recycle() } catch (_: Throwable) {} }
        miniCropBmp = null
    }

    fun showIdle() {
        stopAnimations()
        phase = Phase.IDLE
        proposal = null
        isAlreadyOptimal = false
        topPill.visibility = GONE
        poseHintPill.visibility = GONE
        scanStatusPill.visibility = GONE
        zoomStatusPill.visibility = GONE
        miniCard.visibility = GONE
        clearMiniPreview()
        invalidate()
    }

    fun animateResetToIdle() {
        stopAnimations()
        for (v in arrayOf<View>(topPill, poseHintPill, zoomStatusPill, miniCard, scanStatusPill)) {
            if (v.visibility == VISIBLE) {
                v.animate().alpha(0f).setDuration(200L).withEndAction {
                    v.visibility = GONE
                    v.alpha = 1f
                }.start()
            }
        }
        phase = Phase.IDLE
        proposal = null
        isAlreadyOptimal = false
        clearMiniPreview()
        invalidate()
    }

    fun updateZoomStatus(text: String, state: Int) {
        zoomStatusTv.text = text
        val dotColor = when (state) {
            ZOOM_SWITCHED -> XiaomiCamStyle.ALIGNED_GREEN
            ZOOM_SUGGEST -> XiaomiCamStyle.LEICA_RED
            else -> 0xCCFFFFFF.toInt()
        }
        (zoomStatusDot.background as? GradientDrawable)?.setColor(dotColor)
        zoomStatusTv.setTextColor(Color.WHITE)
        if (zoomStatusPill.visibility != VISIBLE) {
            zoomStatusPill.visibility = VISIBLE
            zoomStatusPill.alpha = 0f
            zoomStatusPill.animate().alpha(1f).setDuration(220L).start()
        }
        post { applyOrientationLayout(animate = false) }
    }

    fun startScanning() {
        stopAnimations()
        phase = Phase.SCANNING
        proposal = null
        isAlreadyOptimal = false
        topPill.visibility = GONE
        poseHintPill.visibility = GONE
        zoomStatusPill.visibility = GONE
        miniCard.visibility = GONE
        scanStatusTv.text = tr("Giữ thiết bị ổn định...")
        scanStatusPill.visibility = VISIBLE
        scanStatusPill.alpha = 0f
        scanStatusPill.animate().alpha(1f).setDuration(220L).start()
        post { applyOrientationLayout(animate = false) }

        scanStartMs = SystemClock.uptimeMillis()
        glowPhase = 0f
        glowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                glowPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    fun startOrienting(targetPortrait: Boolean, reason: String) {
        stopAnimations()
        phase = Phase.ORIENTING
        orientTargetPortrait = targetPortrait
        orientAnimPhase = 0f
        proposal = null
        scanStatusPill.visibility = GONE
        zoomStatusPill.visibility = GONE
        miniCard.visibility = GONE

        topBadgeTv.text = "LUNA.FR"
        topMsgTv.text = if (targetPortrait) tr("Xoay dọc máy để chụp đẹp hơn") else tr("Xoay ngang máy để chụp rộng hơn")
        topPill.visibility = VISIBLE
        topPill.alpha = 0f
        topPill.animate().alpha(1f).setDuration(220L).start()

        poseGlyph.kind = if (targetPortrait) XiaomiGlyphView.ROTATE_CW else XiaomiGlyphView.ROTATE_CCW
        poseGlyph.tintColor = XiaomiCamStyle.LEICA_RED
        poseMsgTv.text = reason
        poseHintPill.visibility = VISIBLE
        poseHintPill.alpha = 0f
        poseHintPill.animate().alpha(1f).setDuration(220L).start()
        post { applyOrientationLayout(animate = false) }

        glowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                orientAnimPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    fun startGuiding(
        prop: LunaFrameProposal,
        targetZoomLabel: String,
        initDxNorm: Float,
        initDyNorm: Float,
        rollDeg: Float,
        pitchDeg: Float,
        isPortraitHold: Boolean,
        miniSource: Bitmap?
    ) {
        stopAnimations()
        phase = Phase.GUIDING
        proposal = prop
        isAlreadyOptimal = false
        alignHoldMs = 0L
        lastTickMs = SystemClock.uptimeMillis()
        lockProgress = 0f
        dotDx = initDxNorm.coerceIn(-1f, 1f)
        dotDy = initDyNorm.coerceIn(-1f, 1f)
        targetDx = dotDx
        targetDy = dotDy

        scanStatusPill.visibility = GONE
        zoomStatusPill.visibility = GONE
        topBadgeTv.text = "LUNA.FR"
        topMsgTv.text = tr("Di chuyển điện thoại đến vị trí đề xuất")
        topPill.visibility = VISIBLE
        topPill.alpha = 1f

        liveRollDeg = rollDeg
        livePitchDeg = pitchDeg
        livePortraitHold = isPortraitHold
        initPitchDeg = pitchDeg
        poseAlignedHapticDone = false
        refreshPoseHintPill()

        miniSrcBmp = miniSource
        miniZoomTv.text = targetZoomLabel
        if (miniSource != null && !miniSource.isRecycled) {
            renderMiniCrop(prop.normCx, prop.normCy)
            miniCard.visibility = VISIBLE
            miniCard.alpha = 0f
            miniCard.scaleX = 0.88f
            miniCard.scaleY = 0.88f
            miniCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L)
                .setInterpolator(DecelerateInterpolator(2f)).start()
        } else {
            miniCard.visibility = GONE
        }
        post { applyOrientationLayout(animate = false) }
        invalidate()
    }

    fun showAlreadyOptimal(prop: LunaFrameProposal, isPortraitHold: Boolean) {
        stopAnimations()
        phase = Phase.LOCKED
        proposal = prop
        isAlreadyOptimal = true
        lockProgress = 0f
        livePortraitHold = isPortraitHold
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        scanStatusPill.visibility = GONE
        miniCard.visibility = GONE
        topBadgeTv.text = "LUNA.FR"
        topMsgTv.text = if (prop.poseHint.isNotBlank()) prop.caption else tr("Bố cục hiện tại đã chuẩn")
        topPill.visibility = VISIBLE
        topPill.alpha = 1f
        refreshPoseHintPill()
        post { applyOrientationLayout(animate = false) }

        startLockAnim()
    }

    fun updatePose(rollDeg: Float, pitchDeg: Float, isPortraitHold: Boolean, uprightDeg: Int) {
        liveRollDeg = rollDeg
        livePitchDeg = pitchDeg
        livePortraitHold = isPortraitHold
        liveUprightDeg = uprightDeg
        if (phase != Phase.GUIDING && phase != Phase.LOCKED) return
        if (proposal != null) refreshPoseHintPill()
        invalidate()
    }

    fun updateGyroOffset(dxNorm: Float, dyNorm: Float, liveCx: Float, liveCy: Float) {
        if (phase != Phase.GUIDING) return
        targetDx = dxNorm.coerceIn(-1f, 1f)
        targetDy = dyNorm.coerceIn(-1f, 1f)
        dotDx += (targetDx - dotDx) * 0.24f
        dotDy += (targetDy - dotDy) * 0.24f
        renderMiniCrop(liveCx, liveCy)

        val now = SystemClock.uptimeMillis()
        val dt = (now - lastTickMs).coerceIn(0L, 120L)
        lastTickMs = now
        val dist = hypot(dotDx, dotDy)
        if (dist < 0.17f) {
            alignHoldMs += dt
            if (alignHoldMs >= 520L) {
                triggerLock()
                return
            }
        } else {
            alignHoldMs = (alignHoldMs - dt * 2L).coerceAtLeast(0L)
        }
        invalidate()
    }

    private fun renderMiniCrop(liveCx: Float, liveCy: Float) {
        val src = miniSrcBmp ?: return
        val prop = proposal ?: return
        if (src.isRecycled) return
        val sw = src.width
        val sh = src.height
        if (sw < 16 || sh < 16) return
        val cw = (sw * prop.cropScale).toInt().coerceIn(16, sw)
        val ch = (sh * prop.cropScale).toInt().coerceIn(16, sh)
        val cx = (liveCx.coerceIn(0.06f, 0.94f) * sw).toInt().coerceIn(cw / 2, sw - cw / 2)
        val cy = (liveCy.coerceIn(0.06f, 0.94f) * sh).toInt().coerceIn(ch / 2, sh - ch / 2)
        srcRect.set(cx - cw / 2, cy - ch / 2, cx + cw / 2, cy + ch / 2)
        val outW = 140
        val outH = 188
        if (miniCropBmp == null || miniCropBmp?.isRecycled == true) {
            miniCropBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        }
        val dst = miniCropBmp ?: return
        dstRect.set(0, 0, outW, outH)
        Canvas(dst).drawBitmap(src, srcRect, dstRect, null)
        miniImage.setImageBitmap(dst)
    }

    private fun triggerLock() {
        val prop = proposal ?: return
        phase = Phase.LOCKED
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        miniCard.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(200L)
            .withEndAction { miniCard.visibility = GONE }.start()

        topBadgeTv.text = "LUNA.FR"
        topMsgTv.text = prop.caption
        topPill.visibility = VISIBLE
        topPill.alpha = 1f
        post { applyOrientationLayout(animate = false) }

        startLockAnim()
        onLocked?.invoke(prop)
    }

    private fun startLockAnim() {
        lockAnim?.cancel()
        lockAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650L
            interpolator = DecelerateInterpolator(2.0f)
            addUpdateListener {
                lockProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    private fun refreshPoseHintPill() {
        val prop = proposal
        if (prop == null || (phase != Phase.GUIDING && phase != Phase.LOCKED)) {
            poseHintPill.visibility = GONE
            return
        }
        val isCreativeRoll = prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_RIGHT || prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_LEFT
        val elevNeeded = prop.elevMode != LunaFrameEngine.ELEV_OK
        val rollOk = if (isCreativeRoll) abs(liveRollDeg - prop.targetRollDeg) <= 3.0f else abs(liveRollDeg) <= 2.2f
        val elevOk = when (prop.elevMode) {
            LunaFrameEngine.ELEV_LOWER -> livePitchDeg >= 10f || (livePitchDeg - initPitchDeg) >= 9f
            LunaFrameEngine.ELEV_RAISE -> livePitchDeg <= -18f || (initPitchDeg - livePitchDeg) >= 9f
            LunaFrameEngine.ELEV_EYE_LEVEL -> abs(livePitchDeg) <= 6.5f
            else -> true
        }
        val allOk = rollOk && elevOk

        val parts = ArrayList<String>(2)
        if (!rollOk) {
            when (prop.rollMode) {
                LunaFrameEngine.ROLL_CREATIVE_RIGHT -> parts.add(tr("Nghiêng +{0}° góc nghệ thuật", abs(prop.targetRollDeg).toInt()))
                LunaFrameEngine.ROLL_CREATIVE_LEFT -> parts.add(tr("Nghiêng -{0}° góc nghệ thuật", abs(prop.targetRollDeg).toInt()))
                else -> {
                    val deg = abs(liveRollDeg).toInt().coerceAtLeast(2)
                    parts.add(if (liveRollDeg > 0f) tr("Xoay phải {0}° cho thẳng", deg) else tr("Xoay trái {0}° cho thẳng", deg))
                }
            }
        }
        if (elevNeeded && !elevOk) {
            when (prop.elevMode) {
                LunaFrameEngine.ELEV_LOWER -> parts.add(tr("Hạ thấp máy, hướng lên nhẹ"))
                LunaFrameEngine.ELEV_RAISE -> parts.add(tr("Nâng cao máy, góc 45°"))
                LunaFrameEngine.ELEV_EYE_LEVEL -> parts.add(tr("Giữ máy ngang tầm mắt"))
            }
        }

        if (allOk) {
            if (!poseAlignedHapticDone) {
                poseAlignedHapticDone = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            poseGlyph.kind = XiaomiGlyphView.CHECK
            poseGlyph.tintColor = if (isCreativeRoll) XiaomiCamStyle.LEICA_RED else XiaomiCamStyle.ALIGNED_GREEN
            poseMsgTv.text = if (isCreativeRoll) tr("Góc nghiêng nghệ thuật chuẩn") else tr("Góc máy chuẩn")
        } else {
            poseAlignedHapticDone = false
            poseGlyph.kind = when {
                !rollOk && prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_RIGHT -> XiaomiGlyphView.ROTATE_CW
                !rollOk && prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_LEFT -> XiaomiGlyphView.ROTATE_CCW
                !rollOk -> if (liveRollDeg > 0f) XiaomiGlyphView.ROTATE_CW else XiaomiGlyphView.ROTATE_CCW
                prop.elevMode == LunaFrameEngine.ELEV_LOWER -> XiaomiGlyphView.ARROW_DOWN
                prop.elevMode == LunaFrameEngine.ELEV_RAISE -> XiaomiGlyphView.ARROW_UP
                else -> XiaomiGlyphView.LEVEL
            }
            poseGlyph.tintColor = XiaomiCamStyle.LEICA_RED
            poseMsgTv.text = parts.joinToString(" · ")
        }
        if (poseHintPill.visibility != VISIBLE) {
            poseHintPill.visibility = VISIBLE
            poseHintPill.alpha = 0f
            poseHintPill.animate().alpha(1f).setDuration(220L).start()
            if (abs(uiRotDeg) > 45f) post { applyOrientationLayout(animate = false) }
        }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f

        if (phase == Phase.SCANNING) {
            val fadeIn = ((SystemClock.uptimeMillis() - scanStartMs) / 280f).coerceIn(0f, 1f)
            val angle = glowPhase * 2f * PI.toFloat()
            val cosT = cos(angle)
            val sinT = sin(angle)
            val cosT2 = cos(angle + PI.toFloat() * 0.6f)
            val sinT2 = sin(angle + PI.toFloat() * 0.6f)
            val minDim = min(w, h)
            val maxDim = max(w, h)
            val effCornerR = dpf(14f)

            c.save()
            clipPath.reset()
            clipRect.set(0f, 0f, w, h)
            clipPath.addRoundRect(clipRect, effCornerR, effCornerR, Path.Direction.CW)
            c.clipPath(clipPath)

            val palette = intArrayOf(0xFFE6A8, 0xFFAD99, 0xF49AC2, 0xC7A6FF, 0x8FA8FF, 0x88D8FF, 0x9BE5DC)
            fun withAlpha(rgb: Int, a: Float): Int =
                (((a * fadeIn * 255f).toInt().coerceIn(0, 255)) shl 24) or (rgb and 0xFFFFFF)
            fun sampleAurora(p: Float): Int {
                val wrap = ((p % 1f) + 1f) % 1f
                val scaled = wrap * palette.size
                val idx0 = scaled.toInt() % palette.size
                val idx1 = (idx0 + 1) % palette.size
                val frac = scaled - scaled.toInt()
                val u = frac * frac * (3f - 2f * frac)
                val c0 = palette[idx0]; val c1 = palette[idx1]
                val r = (((c0 shr 16) and 0xFF) * (1f - u) + ((c1 shr 16) and 0xFF) * u).toInt()
                val g = (((c0 shr 8) and 0xFF) * (1f - u) + ((c1 shr 8) and 0xFF) * u).toInt()
                val b = ((c0 and 0xFF) * (1f - u) + (c1 and 0xFF) * u).toInt()
                return (r shl 16) or (g shl 8) or b
            }

            paint.style = Paint.Style.FILL
            val lobeR = maxDim * 0.72f
            val stopsCloud = floatArrayOf(0f, 0.34f, 0.68f, 1f)

            val colTL = sampleAurora(glowPhase + 0.00f)
            paint.shader = RadialGradient(
                w * (0.14f + 0.14f * cosT), h * (0.12f + 0.12f * sinT), lobeR,
                intArrayOf(withAlpha(colTL, 0.34f), withAlpha(colTL, 0.16f), withAlpha(colTL, 0.04f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w, h, paint)

            val colBR = sampleAurora(glowPhase + 0.50f)
            paint.shader = RadialGradient(
                w * (0.86f - 0.14f * cosT), h * (0.88f - 0.12f * sinT), lobeR,
                intArrayOf(withAlpha(colBR, 0.38f), withAlpha(colBR, 0.18f), withAlpha(colBR, 0.04f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w, h, paint)

            val colTR = sampleAurora(glowPhase + 0.25f)
            paint.shader = RadialGradient(
                w * (0.86f + 0.12f * cosT2), h * (0.16f + 0.14f * sinT2), lobeR * 0.92f,
                intArrayOf(withAlpha(colTR, 0.32f), withAlpha(colTR, 0.14f), withAlpha(colTR, 0.03f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w, h, paint)

            val colBL = sampleAurora(glowPhase + 0.75f)
            paint.shader = RadialGradient(
                w * (0.14f - 0.12f * cosT2), h * (0.84f - 0.14f * sinT2), lobeR * 0.92f,
                intArrayOf(withAlpha(colBL, 0.34f), withAlpha(colBL, 0.15f), withAlpha(colBL, 0.03f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w, h, paint)

            val edgeDepth = (minDim * 0.24f).coerceAtLeast(dpf(54f))
            val edgeStops = floatArrayOf(0f, 0.22f, 0.48f, 0.76f, 1f)
            fun edgeColors(rgb: Int) = intArrayOf(
                withAlpha(rgb, 0.56f), withAlpha(rgb, 0.30f), withAlpha(rgb, 0.12f), withAlpha(rgb, 0.025f), 0x00000000
            )
            paint.shader = LinearGradient(0f, cy, edgeDepth, cy, edgeColors(colBL), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, edgeDepth, h, paint)
            paint.shader = LinearGradient(w, cy, w - edgeDepth, cy, edgeColors(colTR), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(w - edgeDepth, 0f, w, h, paint)
            paint.shader = LinearGradient(cx, 0f, cx, edgeDepth, edgeColors(colTL), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, edgeDepth, paint)
            paint.shader = LinearGradient(cx, h, cx, h - edgeDepth, edgeColors(colBR), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, h - edgeDepth, w, h, paint)

            val rimDepth = dpf(15f)
            val rimStops = floatArrayOf(0f, 0.24f, 0.58f, 1f)
            val rimCols = intArrayOf(withAlpha(0xFFFDF8, 0.76f), withAlpha(0xFFFBF2, 0.34f), withAlpha(0xFFFFFF, 0.08f), 0x00FFFFFF)
            paint.shader = LinearGradient(0f, cy, rimDepth, cy, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, rimDepth, h, paint)
            paint.shader = LinearGradient(w, cy, w - rimDepth, cy, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(w - rimDepth, 0f, w, h, paint)
            paint.shader = LinearGradient(cx, 0f, cx, rimDepth, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, rimDepth, paint)
            paint.shader = LinearGradient(cx, h, cx, h - rimDepth, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, h - rimDepth, w, h, paint)
            paint.shader = null

            glowPaint.shader = null
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = dpf(1.2f)
            glowPaint.color = withAlpha(0xFFFFFF, 0.68f)
            // Mép vuông chuẩn giao diện máy ảnh mặc định Xiaomi (không bo góc)
            c.drawRect(dpf(0.6f), dpf(0.6f), w - dpf(0.6f), h - dpf(0.6f), glowPaint)

            val step = dpf(19f)
            val dotR = dpf(1.1f)
            val shiftX = (glowPhase * step * 2f) % step
            val shiftY = (glowPhase * step * 1f) % step
            val waveCx = cx + w * 0.34f * cosT
            val waveCy = cy + h * 0.30f * sinT
            val halfW = (w * 0.5f).coerceAtLeast(1f)
            val halfH = (h * 0.5f).coerceAtLeast(1f)
            var gy = -step + shiftY
            while (gy < h + step * 0.5f) {
                if (gy >= dpf(4f) && gy <= h - dpf(4f)) {
                    val ny = (gy - cy) / halfH
                    var gx = -step + shiftX
                    while (gx < w + step * 0.5f) {
                        if (gx >= dpf(4f) && gx <= w - dpf(4f)) {
                            val nx = (gx - cx) / halfW
                            val edgeFactor = (hypot(nx, ny) * 0.72f).coerceIn(0.22f, 1f)
                            val dWave = hypot(gx - waveCx, gy - waveCy) / maxDim
                            val pulse = (1f - (dWave * 2.0f).coerceIn(0f, 1f)) * 0.50f + 0.50f
                            val dotA = (edgeFactor * pulse * 104f * fadeIn).toInt().coerceIn(0, 114)
                            if (dotA > 6) {
                                paint.color = Color.argb(dotA, 255, 252, 245)
                                c.drawCircle(gx, gy, dotR, paint)
                            }
                        }
                        gx += step
                    }
                }
                gy += step
            }
            c.restore()
            return
        }

        if (phase == Phase.ORIENTING) {
            val ease = if (orientAnimPhase < 0.72f) (orientAnimPhase / 0.72f) else 1f
            val angle = if (orientTargetPortrait) (90f - ease * 90f) else (ease * 90f)
            val pw = dpf(24f)
            val ph = dpf(38f)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.6f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0x99FFFFFF.toInt()
            val arcR = dpf(32f)
            clipRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            c.drawArc(clipRect, -135f, 90f, false, paint)
            c.drawArc(clipRect, 45f, 90f, false, paint)

            c.save()
            c.rotate(if (orientTargetPortrait) 0f else 90f, cx, cy)
            paint.strokeWidth = dpf(1.3f)
            paint.color = XiaomiCamStyle.LEICA_RED_GLOW
            c.drawRoundRect(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f, dpf(4.5f), dpf(4.5f), paint)
            c.restore()

            c.save()
            c.rotate(angle, cx, cy)
            paint.style = Paint.Style.FILL
            paint.color = 0x55121214
            c.drawRoundRect(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f, dpf(4.5f), dpf(4.5f), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.0f)
            paint.color = XiaomiCamStyle.LEICA_RED
            c.drawRoundRect(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f, dpf(4.5f), dpf(4.5f), paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            c.drawCircle(cx, cy - ph * 0.34f, dpf(2.0f), paint)
            c.restore()
            return
        }

        if (phase == Phase.GUIDING) {
            val ringR = dpf(16f)
            val maxOff = min(w, h) * 0.24f
            val tx = cx + dotDx * maxOff
            val ty = cy + dotDy * maxOff
            val aligned = hypot(dotDx, dotDy) < 0.17f

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.3f)
            paint.color = if (aligned) 0xDDED2927.toInt() else 0x80FFFFFF.toInt()
            c.drawLine(cx, cy, tx, ty, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.9f)
            paint.color = if (aligned) XiaomiCamStyle.LEICA_RED else 0xEEFFFFFF.toInt()
            c.drawCircle(cx, cy, ringR, paint)

            paint.style = Paint.Style.FILL
            paint.color = if (aligned) XiaomiCamStyle.LEICA_RED else Color.WHITE
            c.drawCircle(tx, ty, dpf(5.2f), paint)
            drawRollGuide(c, cx, cy)
            return
        }

        if (phase == Phase.LOCKED) {
            val alpha = (230 * (1f - lockProgress * 0.55f)).toInt().coerceIn(70, 230)
            val frameW = w * 0.56f
            val frameH = h * 0.44f
            val left = cx - frameW * 0.5f
            val top = cy - frameH * 0.5f
            val right = cx + frameW * 0.5f
            val bottom = cy + frameH * 0.5f
            val len = min(frameW, frameH) * 0.17f

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.1f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = if (isAlreadyOptimal) Color.argb(alpha, 0x34, 0xD3, 0x99) else Color.argb(alpha, 0xED, 0x29, 0x27)
            c.drawLine(left, top, left + len, top, paint)
            c.drawLine(left, top, left, top + len, paint)
            c.drawLine(right - len, top, right, top, paint)
            c.drawLine(right, top, right, top + len, paint)
            c.drawLine(left, bottom - len, left, bottom, paint)
            c.drawLine(left, bottom, left + len, bottom, paint)
            c.drawLine(right - len, bottom, right, bottom, paint)
            c.drawLine(right, bottom - len, right, bottom, paint)
            drawCompStyleGuide(c, left, top, right, bottom, (alpha * 0.42f).toInt().coerceIn(30, 110))

            val r = dpf(15.5f) * (0.85f + 0.15f * min(1f, lockProgress * 2.5f))
            paint.style = Paint.Style.FILL
            paint.color = if (isAlreadyOptimal) Color.argb((220 * (1f - lockProgress * 0.45f)).toInt(), 0x34, 0xD3, 0x99)
            else Color.argb((220 * (1f - lockProgress * 0.45f)).toInt(), 0xED, 0x29, 0x27)
            c.drawCircle(cx, cy, r, paint)

            c.save()
            c.rotate(uiRotDeg, cx, cy)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.1f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.argb((255 * (1f - lockProgress * 0.4f)).toInt(), 255, 255, 255)
            val ck = Path().apply {
                moveTo(cx - r * 0.36f, cy + r * 0.02f)
                lineTo(cx - r * 0.08f, cy + r * 0.30f)
                lineTo(cx + r * 0.40f, cy - r * 0.26f)
            }
            c.drawPath(ck, paint)
            c.restore()
            drawRollGuide(c, cx, cy)
        }
    }

    private fun drawCompStyleGuide(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, alpha: Int) {
        val prop = proposal ?: return
        val fw = right - left
        val fh = bottom - top
        val mcx = (left + right) * 0.5f
        val mcy = (top + bottom) * 0.5f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(1.0f)
        paint.color = Color.argb(alpha, 255, 255, 255)
        when (prop.compStyle) {
            LunaFrameEngine.STYLE_FRAME_IN_FRAME -> {
                val ix = fw * 0.14f; val iy = fh * 0.14f
                c.drawRect(left + ix, top + iy, right - ix, bottom - iy, paint)
                c.drawLine(left + fw / 3f, top, left + fw / 3f, bottom, paint)
                c.drawLine(left + fw * 2f / 3f, top, left + fw * 2f / 3f, bottom, paint)
            }
            LunaFrameEngine.STYLE_LEADING_LINES -> {
                c.drawLine(left, bottom, mcx, mcy, paint)
                c.drawLine(right, bottom, mcx, mcy, paint)
                c.drawLine(left, top + fh * 0.25f, mcx, mcy, paint)
                c.drawLine(right, top + fh * 0.25f, mcx, mcy, paint)
            }
            LunaFrameEngine.STYLE_DIAGONAL_CROSS -> {
                c.drawLine(left, top, right, bottom, paint)
                c.drawLine(right, top, left, bottom, paint)
            }
            LunaFrameEngine.STYLE_TRIANGLE -> {
                c.drawLine(mcx, top + fh * 0.08f, left + fw * 0.08f, bottom - fh * 0.06f, paint)
                c.drawLine(mcx, top + fh * 0.08f, right - fw * 0.08f, bottom - fh * 0.06f, paint)
                c.drawLine(left + fw * 0.08f, bottom - fh * 0.06f, right - fw * 0.08f, bottom - fh * 0.06f, paint)
            }
            LunaFrameEngine.STYLE_CHIAROSCURO -> {
                c.drawLine(left + fw * 0.12f, bottom, right - fw * 0.12f, top, paint)
                c.drawCircle(mcx, mcy, min(fw, fh) * 0.18f, paint)
            }
            else -> {
                c.drawLine(left + fw / 3f, top, left + fw / 3f, bottom, paint)
                c.drawLine(left + fw * 2f / 3f, top, left + fw * 2f / 3f, bottom, paint)
                c.drawLine(left, top + fh / 3f, right, top + fh / 3f, paint)
                c.drawLine(left, top + fh * 2f / 3f, right, top + fh * 2f / 3f, paint)
            }
        }
    }

    private fun drawRollGuide(c: Canvas, cx: Float, cy: Float) {
        val prop = proposal ?: return
        val innerR = dpf(25f)
        val outerR = dpf(41f)
        val isCreative = prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_RIGHT || prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_LEFT
        val rollOk = if (isCreative) abs(liveRollDeg - prop.targetRollDeg) <= 3.0f else abs(liveRollDeg) <= 2.2f
        val baseAxis = if (livePortraitHold) 0f else 90f

        c.save()
        c.rotate(baseAxis + prop.targetRollDeg, cx, cy)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(1.3f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (isCreative) 0x88ED2927.toInt() else 0x66FFFFFF
        c.drawLine(cx - outerR, cy, cx - innerR, cy, paint)
        c.drawLine(cx + innerR, cy, cx + outerR, cy, paint)
        c.restore()

        c.save()
        c.rotate(baseAxis + liveRollDeg.coerceIn(-35f, 35f), cx, cy)
        paint.strokeWidth = dpf(2.0f)
        paint.color = when {
            rollOk && isCreative -> XiaomiCamStyle.LEICA_RED
            rollOk -> XiaomiCamStyle.ALIGNED_GREEN
            else -> 0xEEFFFFFF.toInt()
        }
        c.drawLine(cx - outerR + dpf(2f), cy, cx - innerR - dpf(1f), cy, paint)
        c.drawLine(cx + innerR + dpf(1f), cy, cx + outerR - dpf(2f), cy, paint)
        c.restore()
    }
}

// ==============================================================================
// WINDOW 2: Nút tròn logo `luna.` căn quang học chính tâm + tự xoay ngang/dọc mượt mà
// ==============================================================================

private class LunaOverlayControlView(
    ctx: Context,
    private val circleDiamPx: Int
) : LinearLayout(ctx) {

    var onStartScan: (() -> Unit)? = null
    var onCancel: (() -> Unit)? = null
    var onKeepOrientation: (() -> Unit)? = null
    var onReframe: (() -> Unit)? = null
    var onResetToIdle: (() -> Unit)? = null
    var onDragged: ((Int, Int) -> Unit)? = null
    var onDragFinished: ((Int, Int) -> Unit)? = null

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn
    private val modernEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    // Bọc `actionPill` trong `RotatedPillSlot` để khi cầm ngang (±90°) pill dựng dọc phía trên nút tròn mà không bao giờ bị cắt!
    private val actionSlot: RotatedPillSlot
    private val actionPill: LinearLayout
    private val actionGlyph: XiaomiGlyphView
    private val actionLabelTv: TextView

    // Nút tròn phẳng khớp 1:1 đường kính & cột X của nút Làm đẹp & Bộ lọc Xiaomi 14
    private val circleBtn: FrameLayout
    private val lunaLogoIv: ImageView
    private val closeGlyph: XiaomiGlyphView

    private enum class Mode { IDLE, SCANNING, ORIENTING, GUIDING, LOCKED }
    private var mode: Mode = Mode.IDLE
    private var uiRotDeg: Float = 0f
    private var dockedLeft: Boolean = false

    private var downRawX = 0f
    private var downRawY = 0f
    private var startRightMargin = 0
    private var startBottomMargin = 0
    private var isDragging = false

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        clipChildren = false
        clipToPadding = false

        val pillH = (circleDiamPx * 0.80f).toInt().coerceAtLeast(dp(30f))
        actionPill = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = pillH
            background = GlassDrawable().apply {
                cornerRadius = dpf(999f)
                setColor(XiaomiCamStyle.PILL_STRONG_BG)
            }
            setPadding(dp(11f), 0, dp(13f), 0)
        }
        actionGlyph = XiaomiGlyphView(ctx, XiaomiGlyphView.REFRAME).apply {
            strokeDp = 1.55f
            tintColor = Color.WHITE
        }
        actionLabelTv = TextView(ctx).apply {
            text = tr("Tái cấu trúc")
            textSize = 10.8f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.01f
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        actionPill.addView(actionGlyph, LayoutParams(dp(15f), dp(15f)).apply {
            marginEnd = dp(5.5f)
        })
        actionPill.addView(actionLabelTv)
        attachDragAndClick(actionPill) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            when (mode) {
                Mode.ORIENTING -> onKeepOrientation?.invoke()
                Mode.LOCKED -> onReframe?.invoke()
                else -> {}
            }
        }

        actionSlot = RotatedPillSlot(ctx).apply {
            visibility = GONE
            addView(actionPill)
        }
        addView(actionSlot, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(7f)
        })

        // Nút tròn phẳng không viền, logo `luna.` to rõ hơn (~22%) & cân giữa tuyệt đối không chạm viền (cách mép ~5%)
        circleBtn = FrameLayout(ctx).apply {
            background = GlassDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(XiaomiCamStyle.DISC_IDLE_BG)
            }
        }
        val padL = (circleDiamPx * 0.055f).roundToInt().coerceAtLeast(dp(2f))
        val padR = padL
        val padT = 0
        val padB = (circleDiamPx * 0.100f).roundToInt().coerceAtLeast(dp(3f))
        lunaLogoIv = ImageView(ctx).apply {
            val sharpBmp = try {
                val opts = android.graphics.BitmapFactory.Options().apply { inScaled = false }
                android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_luna_btn_wordmark, opts)?.apply {
                    setHasMipMap(true)
                }
            } catch (_: Throwable) { null }
            if (sharpBmp != null) {
                val bd = android.graphics.drawable.BitmapDrawable(ctx.resources, sharpBmp).apply {
                    isFilterBitmap = true
                    setAntiAlias(true)
                }
                setImageDrawable(bd)
            } else {
                setImageResource(R.drawable.ic_luna_btn_wordmark)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(padL, padT, padR, padB)
        }
        closeGlyph = XiaomiGlyphView(ctx, XiaomiGlyphView.CLOSE).apply {
            strokeDp = 1.65f
            tintColor = Color.WHITE
            visibility = GONE
        }
        val closeSz = (circleDiamPx * 0.46f).toInt().coerceAtLeast(dp(16f))
        circleBtn.addView(lunaLogoIv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        circleBtn.addView(closeGlyph, FrameLayout.LayoutParams(closeSz, closeSz, Gravity.CENTER))

        attachDragAndClick(circleBtn) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            when (mode) {
                Mode.IDLE -> onStartScan?.invoke()
                Mode.SCANNING, Mode.ORIENTING, Mode.GUIDING -> onCancel?.invoke()
                Mode.LOCKED -> onResetToIdle?.invoke()
            }
        }
        addView(circleBtn, LayoutParams(circleDiamPx, circleDiamPx))
    }

    fun setDockedLeft(left: Boolean) {
        if (dockedLeft == left) return
        dockedLeft = left
        applyLayoutForEdgeAndRotation()
    }

    private fun applyLayoutForEdgeAndRotation() {
        val isLand = abs(uiRotDeg) > 45f
        val leftInPortrait = !isLand && dockedLeft
        orientation = if (isLand) VERTICAL else HORIZONTAL
        gravity = when {
            isLand -> Gravity.CENTER_HORIZONTAL
            leftInPortrait -> Gravity.CENTER_VERTICAL or Gravity.START
            else -> Gravity.CENTER_VERTICAL or Gravity.END
        }
        // Khi neo cạnh TRÁI ở chế độ dọc: đặt `circleBtn` trước, `actionSlot` bung sang PHẢI vào trong khung ngắm!
        val wantCircleFirst = leftInPortrait
        val firstChildIsCircle = (childCount > 0 && getChildAt(0) === circleBtn)
        if (wantCircleFirst != firstChildIsCircle) {
            removeView(actionSlot)
            removeView(circleBtn)
            if (wantCircleFirst) {
                addView(circleBtn, LayoutParams(circleDiamPx, circleDiamPx))
                addView(actionSlot, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            } else {
                addView(actionSlot, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(circleBtn, LayoutParams(circleDiamPx, circleDiamPx))
            }
        }
        val slotLp = actionSlot.layoutParams as LayoutParams
        when {
            isLand -> {
                slotLp.marginStart = 0
                slotLp.marginEnd = 0
                slotLp.bottomMargin = dp(8f)
            }
            leftInPortrait -> {
                slotLp.marginStart = dp(7f)
                slotLp.marginEnd = 0
                slotLp.bottomMargin = 0
            }
            else -> {
                slotLp.marginStart = 0
                slotLp.marginEnd = dp(7f)
                slotLp.bottomMargin = 0
            }
        }
        actionSlot.layoutParams = slotLp
        actionSlot.rotDeg = uiRotDeg
        requestLayout()
    }

    fun setUiRotation(rotDeg: Float, animate: Boolean) {
        if (uiRotDeg == rotDeg) return
        uiRotDeg = rotDeg
        val isLand = abs(rotDeg) > 45f

        // 1. Xoay mượt biểu tượng bên trong nút tròn bằng Hardware Layer (120 FPS, không khựng)
        for (icon in arrayOf<View>(lunaLogoIv, closeGlyph)) {
            icon.animate().cancel()
            if (animate) {
                icon.animate().withLayer().rotation(rotDeg).setDuration(280L).setInterpolator(modernEase).start()
            } else {
                icon.rotation = rotDeg
            }
        }

        fun applySlotOrientation() {
            applyLayoutForEdgeAndRotation()
        }

        // 2. Chống giật vị trí khi đang hiện `Tái cấu trúc` + `X`:
        //    Thu mờ `actionSlot` (95ms) -> đổi hướng layout khi đang ẩn -> bung trượt mượt tại vị trí mới (200ms)!
        actionSlot.animate().cancel()
        if (animate && actionSlot.visibility == VISIBLE) {
            actionSlot.animate()
                .withLayer()
                .alpha(0f)
                .scaleX(0.86f)
                .scaleY(0.86f)
                .setDuration(95L)
                .setInterpolator(modernEase)
                .withEndAction {
                    applySlotOrientation()
                    actionSlot.translationX = if (isLand) 0f else dpf(14f)
                    actionSlot.translationY = if (isLand) dpf(14f) else 0f
                    actionSlot.animate()
                        .withLayer()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationX(0f)
                        .translationY(0f)
                        .setStartDelay(70L)
                        .setDuration(210L)
                        .setInterpolator(modernEase)
                        .start()
                }
                .start()
        } else {
            applySlotOrientation()
        }
    }

    /** Khóa cứng vị trí nút AI: chỉ nhận chạm (tap), KHÔNG cho kéo/giữ di chuyển lung tung! */
    private fun attachDragAndClick(target: View, onClick: () -> Unit) {
        val touchSlop = dpf(14f)
        target.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    isDragging = false
                    target.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging && hypot(dx, dy) > touchSlop) {
                        isDragging = true
                        target.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    target.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    if (!isDragging && ev.actionMasked == MotionEvent.ACTION_UP) {
                        onClick()
                    }
                    isDragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun styleCircle(state: Mode) {
        val bg = circleBtn.background as? GradientDrawable ?: return
        when (state) {
            Mode.IDLE -> {
                bg.setColor(XiaomiCamStyle.DISC_IDLE_BG)
                bg.setStroke(0, Color.TRANSPARENT)
            }
            Mode.SCANNING, Mode.GUIDING, Mode.ORIENTING -> {
                bg.setColor(XiaomiCamStyle.DISC_ACTIVE_BG)
                bg.setStroke(dp(1.2f).coerceAtLeast(1), XiaomiCamStyle.LEICA_RED_SOFT)
            }
            Mode.LOCKED -> {
                bg.setColor(XiaomiCamStyle.PILL_STRONG_BG)
                bg.setStroke(0, Color.TRANSPARENT)
            }
        }
    }

    fun showIdle(animate: Boolean) {
        mode = Mode.IDLE
        // Hủy mọi animation cũ trên chính controlView & circleBtn để nút luna. KHÔNG BAO GIỜ bị kẹt scale nhỏ!
        this.animate().cancel()
        this.alpha = 1f
        this.scaleX = 1f
        this.scaleY = 1f
        circleBtn.animate().cancel()
        actionSlot.animate().cancel()
        actionSlot.visibility = GONE
        closeGlyph.visibility = GONE
        lunaLogoIv.visibility = VISIBLE
        lunaLogoIv.rotation = uiRotDeg
        styleCircle(Mode.IDLE)
        if (animate) {
            circleBtn.alpha = 0f
            circleBtn.scaleX = 0.90f; circleBtn.scaleY = 0.90f
            circleBtn.animate().withLayer().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(modernEase).start()
        } else {
            circleBtn.alpha = 1f; circleBtn.scaleX = 1f; circleBtn.scaleY = 1f
        }
    }

    fun showScanning() {
        mode = Mode.SCANNING
        actionSlot.visibility = GONE
        lunaLogoIv.visibility = GONE
        closeGlyph.visibility = VISIBLE
        closeGlyph.rotation = uiRotDeg
        styleCircle(Mode.SCANNING)
    }

    fun showOrienting(keepPortrait: Boolean) {
        mode = Mode.ORIENTING
        lunaLogoIv.visibility = GONE
        closeGlyph.visibility = VISIBLE
        closeGlyph.rotation = uiRotDeg
        styleCircle(Mode.ORIENTING)
        actionGlyph.kind = if (keepPortrait) XiaomiGlyphView.KEEP_PORTRAIT else XiaomiGlyphView.KEEP_LANDSCAPE
        actionGlyph.tintColor = XiaomiCamStyle.LEICA_RED
        actionLabelTv.text = if (keepPortrait) tr("Tôi muốn chụp ảnh dọc") else tr("Tôi muốn chụp ảnh ngang")
        (actionPill.background as? GradientDrawable)?.setStroke(dp(1f).coerceAtLeast(1), 0x88ED2927.toInt())
        revealActionSlot()
    }

    fun showGuiding() {
        mode = Mode.GUIDING
        actionSlot.visibility = GONE
        lunaLogoIv.visibility = GONE
        closeGlyph.visibility = VISIBLE
        closeGlyph.rotation = uiRotDeg
        styleCircle(Mode.GUIDING)
    }

    fun showLocked() {
        mode = Mode.LOCKED
        lunaLogoIv.visibility = GONE
        closeGlyph.visibility = VISIBLE
        closeGlyph.rotation = uiRotDeg
        styleCircle(Mode.LOCKED)
        actionGlyph.kind = XiaomiGlyphView.REFRAME
        actionGlyph.tintColor = Color.WHITE
        actionLabelTv.text = tr("Tái cấu trúc")
        (actionPill.background as? GradientDrawable)?.setStroke(0, Color.TRANSPARENT)
        revealActionSlot()
    }

    private fun revealActionSlot() {
        actionSlot.rotDeg = uiRotDeg
        actionSlot.visibility = VISIBLE
        actionSlot.alpha = 0f
        val isLand = abs(uiRotDeg) > 45f
        actionSlot.translationX = when {
            isLand -> 0f
            dockedLeft -> -dpf(16f)
            else -> dpf(16f)
        }
        actionSlot.translationY = if (isLand) dpf(16f) else 0f
        actionSlot.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(220L)
            .setInterpolator(modernEase)
            .start()
    }

    fun animateResetToIdle() {
        if (actionSlot.visibility == VISIBLE) {
            actionSlot.animate().alpha(0f).setDuration(150L).withEndAction {
                actionSlot.visibility = GONE
                actionSlot.alpha = 1f
                actionSlot.translationX = 0f
                actionSlot.translationY = 0f
                showIdle(animate = true)
            }.start()
        } else {
            showIdle(animate = true)
        }
    }
}


// ==============================================================================
// WINDOW 3: Nút chụp đỏ Leica xuyên chạm 100% (giống chế độ Chụp nhanh Xiaomi 14)
// ==============================================================================

internal class LeicaRedShutterOverlayView(ctx: Context, styleInit: Int = 1) : View(ctx) {

    companion object {
        const val STYLE_DEFAULT = 0 // Tắt lớp phủ nút chụp (dùng nút gốc của máy ảnh)
        const val STYLE_RED = 1     // Đỏ Leica
        const val STYLE_SILVER = 2  // Bạc phay xước đồng tâm CNC
        const val STYLE_GRAY = 3    // Xám kim loại mờ
        const val STYLE_WHITE = 4   // Trắng ngọc trai
        const val STYLE_BLACK = 5   // Đen nhám tối giản
    }

    var shutterStyle: Int = styleInit
        set(value) {
            val v = value.coerceIn(0, 5)
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepMatrix = Matrix()

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxR = min(w, h) * 0.5f

        paint.shader = null

        if (shutterStyle == STYLE_DEFAULT) {
            // Minh họa nút chụp trắng mặc định của camera Xiaomi (dùng trong bảng chọn Cài đặt)
            paint.style = Paint.Style.FILL
            paint.color = 0xFF0E0E10.toInt()
            c.drawCircle(cx, cy, maxR, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxR * 0.085f
            paint.color = 0xFFEAEAEA.toInt()
            c.drawCircle(cx, cy, maxR * 0.88f, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            c.drawCircle(cx, cy, maxR * 0.72f, paint)
            return
        }

        // 1. Nền đen khít che hoàn toàn vòng trắng của nút chụp gốc bên dưới
        paint.style = Paint.Style.FILL
        paint.color = 0xFF000000.toInt()
        c.drawCircle(cx, cy, maxR, paint)

        // 2. Vòng viền ngoài xám tối đồng bộ Xiaomi Leica
        val outerRingR = maxR * 0.935f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxR * 0.082f
        paint.color = if (shutterStyle == STYLE_RED) 0xFF2B2B2E.toInt() else 0xFF333336.toInt()
        c.drawCircle(cx, cy, outerRingR, paint)

        val innerR = maxR * 0.775f
        when (shutterStyle) {
            STYLE_RED -> {
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFF6B0608.toInt(), 0xFF96080A.toInt(), 0xFFC40C0E.toInt(), 0xFF9E070A.toInt()),
                    floatArrayOf(0f, 0.38f, 0.84f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR, paint)
                paint.shader = null

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxR * 0.052f
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFFE8242C.toInt(), 0xFF9E0B10.toInt(), 0xFF6E0508.toInt(), 0xFFB81218.toInt()),
                    floatArrayOf(0f, 0.35f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR - paint.strokeWidth * 0.5f, paint)
            }
            STYLE_SILVER -> {
                val sw = SweepGradient(
                    cx, cy,
                    intArrayOf(
                        0xFF8A8A8E.toInt(),
                        0xFFF4F4F7.toInt(),
                        0xFF9A9A9E.toInt(),
                        0xFF6C6C70.toInt(),
                        0xFFEFEFF2.toInt(),
                        0xFF8E8E92.toInt(),
                        0xFF8A8A8E.toInt()
                    ),
                    floatArrayOf(0f, 0.14f, 0.32f, 0.50f, 0.65f, 0.84f, 1f)
                )
                sweepMatrix.setRotate(-40f, cx, cy)
                sw.setLocalMatrix(sweepMatrix)
                paint.style = Paint.Style.FILL
                paint.shader = sw
                c.drawCircle(cx, cy, innerR, paint)
                paint.shader = null

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxR * 0.042f
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFFE6E6EA.toInt(), 0xFF7A7A7E.toInt(), 0xFFD2D2D6.toInt()),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR - paint.strokeWidth * 0.5f, paint)
            }
            STYLE_GRAY -> {
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFF5A5A5E.toInt(), 0xFF4C4C50.toInt(), 0xFF424246.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR, paint)
                paint.shader = null

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxR * 0.044f
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFF8A8A90.toInt(), 0xFF545458.toInt(), 0xFF6E6E74.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR - paint.strokeWidth * 0.5f, paint)
            }
            STYLE_WHITE -> {
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFF8C8C92.toInt(), 0xFFD2D2D8.toInt(), 0xFFF4F4F7.toInt()),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR, paint)
                paint.shader = null

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxR * 0.045f
                paint.color = 0xFFF2F2F5.toInt()
                c.drawCircle(cx, cy, innerR - paint.strokeWidth * 0.5f, paint)
            }
            STYLE_BLACK -> {
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFF3E3E42.toInt(), 0xFF303034.toInt(), 0xFF26262A.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR, paint)
                paint.shader = null

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxR * 0.040f
                paint.shader = LinearGradient(
                    cx, cy - innerR, cx, cy + innerR,
                    intArrayOf(0xFF58585E.toInt(), 0xFF343438.toInt(), 0xFF46464C.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(cx, cy, innerR - paint.strokeWidth * 0.5f, paint)
            }
        }
        paint.shader = null
    }
}


/** Dấu chấm đỏ Leica tinh tế ngay phía trên nút chụp (xuyên chạm 100%, sắc nét mọi DPI). */
private class LeicaShutterDotView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxR = min(w, h) * 0.5f

        // Quầng sáng đỏ Leica cực dịu quanh chấm
        paint.style = Paint.Style.FILL
        paint.shader = RadialGradient(
            cx, cy, maxR,
            intArrayOf(0x66E21A22.toInt(), 0x00E21A22),
            floatArrayOf(0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, maxR, paint)
        paint.shader = null

        // Lõi chấm đỏ Leica chuẩn (~5.5dp) với ánh nổi nhẹ
        val coreR = maxR * 0.56f
        paint.shader = RadialGradient(
            cx - coreR * 0.25f, cy - coreR * 0.25f, coreR * 1.25f,
            intArrayOf(0xFFFF424A.toInt(), 0xFFE21A22.toInt(), 0xFFB00D14.toInt()),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, coreR, paint)
        paint.shader = null
    }
}
