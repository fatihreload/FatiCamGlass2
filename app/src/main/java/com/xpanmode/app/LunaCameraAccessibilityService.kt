package com.xpanmode.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// XiaomiCamMode & bộ nhận biết đa tín hiệu được định nghĩa riêng trong XiaomiCameraModeDetector.kt

/**
 * Dịch vụ Trợ năng tối ưu riêng cho **Xiaomi 14 (HyperOS / com.android.camera)**:
 * - Tự động hiện lớp phủ Luna.FR on device khi mở máy ảnh mặc định ở 3 chế độ Ảnh / Chụp nhanh / Chân dung.
 * - Tự động ẩn mượt khi chuyển sang Video / Phim / Chuyên nghiệp hoặc ngay khi thoát ra khỏi app máy ảnh.
 * - Đọc nấc tiêu cự & tự bấm chuyển ống kính tương ứng cho từng chế độ.
 */
class LunaCameraAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: LunaCameraAccessibilityService? = null
            private set

        val CAMERA_PACKAGES = setOf(
            "com.android.camera",
            "com.miui.camera",
            "com.xiaomi.camera"
        )

        private val TRANSIENT_PACKAGES = setOf(
            "com.faticam2.app",
            "com.miui.screenshot",
            "com.xiaomi.screenshot",
            "com.android.screenshot",
            "com.miui.screenrecorder",
            "com.xiaomi.screenrecorder",
            "com.android.screenrecorder",
            "com.miui.touchassistant",
            "com.miui.freeform",
            "com.miui.notification",
            "com.miui.securitycenter",
            "com.lbe.security.miui",
            "com.xiaomi.xmsf",
            "com.google.android.inputmethod.latin",
            "com.sohu.inputmethod.sogou.xiaomi",
            "com.baidu.input_mi"
        )

        private fun isTransientOverlayPackage(pkg: String): Boolean {
            if (pkg in TRANSIENT_PACKAGES) return true
            val low = pkg.lowercase()
            return low.contains("screenshot") || low.contains("screen_shot") ||
                low.contains("screenrecord") || low.contains("screen_record") || low.contains("recorder")
        }

        fun isRunning(): Boolean = instance != null
    }

    private val main = Handler(Looper.getMainLooper())
    private val modeExec = Executors.newSingleThreadExecutor()
    private val modeEvalBusy = AtomicBoolean(false)
    private var controller: LunaOverlayController? = null
    @Volatile private var inTargetCamera = false
    @Volatile private var lastDetectedMode: XiaomiCamMode = XiaomiCamMode.PHOTO
    @Volatile private var lastAspectProbeMs: Long = 0L
    private var receiverRegistered = false
    private val modeCheckRunnable = Runnable {
        evaluateForegroundAndModeAsync()
    }
    private val settleCheckRunnable = Runnable {
        evaluateForegroundAndModeAsync()
    }

    private val configReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == LunaOverlayConfigStore.ACTION_CONFIG_UPDATED) {
                onConfigUpdated()
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val cfg = LunaOverlayConfigStore.load(this)
        I18n.init(cfg.lang)
        controller = LunaOverlayController(this)
        if (!receiverRegistered) {
            try {
                val filter = IntentFilter(LunaOverlayConfigStore.ACTION_CONFIG_UPDATED)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    registerReceiver(configReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(configReceiver, filter)
                }
                receiverRegistered = true
            } catch (_: Throwable) {}
        }
        if (cfg.enabled && cfg.keepAlive) {
            LunaKeepAliveService.sync(this, cfg)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val cfg = LunaOverlayConfigStore.load(this)
        if (!cfg.enabled || !Settings.canDrawOverlays(this)) {
            if (inTargetCamera || controller?.isShowing == true) {
                inTargetCamera = false
                controller?.hideOverlay(animated = true)
            }
            return
        }

        val et = event.eventType
        val pkg = event.packageName?.toString()?.trim() ?: ""

        if (et == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString()?.lowercase() ?: ""
            if (pkg in CAMERA_PACKAGES) {
                // Nếu là màn hình xem ảnh / cài đặt bên trong app camera -> ẩn mượt ngay!
                if (cls.contains("gallery") || cls.contains("photopage") || cls.contains("setting") || cls.contains("preference")) {
                    inTargetCamera = false
                    controller?.hideOverlay(animated = true)
                    return
                }
                inTargetCamera = true
                I18n.init(cfg.lang)
                if (cfg.keepAlive) LunaKeepAliveService.sync(this, cfg)
                scheduleModeCheck(delayMs = 60L)
            } else if (pkg.isNotEmpty() && !isTransientOverlayPackage(pkg)) {
                // Bỏ qua hoàn toàn nếu cửa sổ ứng dụng Camera vẫn đang hiển thị phía dưới lớp phủ (vd: quay màn hình, bong bóng nổi)
                if (isCameraWindowVisible()) {
                    if (!inTargetCamera) {
                        inTargetCamera = true
                        scheduleModeCheck(delayMs = 80L)
                    }
                    return
                }
                if (inTargetCamera || controller?.isShowing == true) {
                    inTargetCamera = false
                    controller?.hideOverlay(animated = true)
                }
            }
            return
        }

        if (et == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if (inTargetCamera || controller?.isShowing == true) {
                if (!isCameraWindowVisible()) {
                    inTargetCamera = false
                    controller?.hideOverlay(animated = true)
                    return
                }
                scheduleModeCheck(delayMs = 100L)
            }
            return
        }

        if (et == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (pkg in CAMERA_PACKAGES && inTargetCamera) {
                scheduleModeCheck(delayMs = 150L)
            } else if (inTargetCamera && pkg.isNotEmpty() && !isTransientOverlayPackage(pkg) && pkg != "com.android.systemui") {
                scheduleModeCheck(delayMs = 90L)
            }
        }
    }

    private fun scheduleModeCheck(delayMs: Long) {
        // Trailing-edge debounce + 1 nhịp chốt sau 320ms, chạy hoàn toàn trên nền modeExec -> 0ms khựng UI!
        main.removeCallbacks(modeCheckRunnable)
        main.postDelayed(modeCheckRunnable, delayMs)
        main.removeCallbacks(settleCheckRunnable)
        main.postDelayed(settleCheckRunnable, delayMs + 320L)
    }

    /**
     * Tìm trực tiếp cửa sổ `TYPE_APPLICATION` của app Camera trong danh sách `windows` (bỏ qua mọi lớp phủ
     * quay màn hình `com.miui.screenrecorder`, thanh trạng thái, bong bóng nổi...).
     */
    private fun findCameraWindowRoot(): AccessibilityNodeInfo? {
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                for (w in winList) {
                    if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        val r = w.root ?: continue
                        val p = r.packageName?.toString()?.trim() ?: continue
                        if (p in CAMERA_PACKAGES) return r
                    }
                }
            }
        } catch (_: Throwable) {}
        try {
            val r = rootInActiveWindow
            val p = r?.packageName?.toString()?.trim()
            if (p != null && p in CAMERA_PACKAGES) return r
        } catch (_: Throwable) {}
        return null
    }

    /** Kiểm tra chính xác app Camera có đang là cửa sổ ứng dụng hiển thị trên màn hình hay không. */
    private fun isCameraWindowVisible(): Boolean {
        try {
            val winList = windows
            if (!winList.isNullOrEmpty()) {
                var topAppPkg: String? = null
                var topLayer = Int.MIN_VALUE
                for (w in winList) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val p = w.root?.packageName?.toString()?.trim() ?: continue
                    if (p.isEmpty() || isTransientOverlayPackage(p)) continue
                    if (w.layer > topLayer) {
                        topLayer = w.layer
                        topAppPkg = p
                    }
                }
                if (topAppPkg != null) return topAppPkg in CAMERA_PACKAGES
            }
        } catch (_: Throwable) {}
        try {
            val p = rootInActiveWindow?.packageName?.toString()?.trim() ?: return false
            return p in CAMERA_PACKAGES || isTransientOverlayPackage(p)
        } catch (_: Throwable) {}
        return false
    }

    /**
     * Quét cây giao diện & kiểm tra cửa sổ trên luồng nền (`modeExec`) để KHÔNG BAO GIỜ
     * chiếm Main Thread khi animation đang chạy (chống drop FPS 100%).
     */
    private fun evaluateForegroundAndModeAsync() {
        if (!modeEvalBusy.compareAndSet(false, true)) return
        modeExec.execute {
            try {
                val cfg = LunaOverlayConfigStore.load(this)
                if (!cfg.enabled || !Settings.canDrawOverlays(this)) {
                    inTargetCamera = false
                    main.post { controller?.hideOverlay(animated = true) }
                    return@execute
                }
                if (!isCameraWindowVisible()) {
                    inTargetCamera = false
                    main.post { controller?.hideOverlay(animated = true) }
                    return@execute
                }
                if (!inTargetCamera) return@execute

                val dm = resources.displayMetrics
                val screenW = dm.widthPixels.coerceAtLeast(360)
                val screenH = dm.heightPixels.coerceAtLeast(1000)
                val root = findCameraWindowRoot() ?: return@execute
                val detected = XiaomiCameraModeDetector.detectFromAccessibilityTree(root, screenW, screenH)

                main.post {
                    if (!inTargetCamera) return@post
                    if (detected != null) {
                        lastDetectedMode = detected.mode
                        controller?.setLensPanelOpen(detected.lensPanelOpen)
                        controller?.setDetectedButtonOccupancy(
                            detected.hasRightUpperBtn,
                            detected.hasLeftUpperBtn,
                            detected.rightColTopNorm,
                            detected.leftColTopNorm
                        )
                        detected.photoAspect?.let { asp ->
                            if (detected.mode == XiaomiCamMode.PHOTO) {
                                controller?.setPhotoAspect(asp)
                            }
                        }
                    }
                    if (lastDetectedMode == XiaomiCamMode.HIDDEN) {
                        controller?.hideOverlay(animated = true)
                    } else {
                        controller?.setCameraMode(lastDetectedMode)
                        controller?.showOverlay(animated = true)
                        if (lastDetectedMode == XiaomiCamMode.PHOTO) {
                            maybeProbePhotoAspectByPixel()
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                modeEvalBusy.set(false)
            }
        }
    }

    /**
     * Xác thực tỷ lệ khung hình chế độ Ảnh (1:1 / 4:3 / 9:16 / Full / Khung phim) trực tiếp từ pixel
     * (tối đa 1 lần / 1.2 giây khi đang rảnh) để 100% miễn nhiễm việc HyperOS ẩn tọa độ nút trong Accessibility!
     */
    private fun maybeProbePhotoAspectByPixel() {
        val now = SystemClock.uptimeMillis()
        if (now - lastAspectProbeMs < 1200L) return
        lastAspectProbeMs = now
        captureScreenFrame { shot ->
            if (shot == null) return@captureScreenFrame
            try {
                if (inTargetCamera && lastDetectedMode == XiaomiCamMode.PHOTO) {
                    val asp = XiaomiCameraModeDetector.detectPhotoAspectFromScreenshot(shot)
                    controller?.setPhotoAspect(asp)
                }
            } catch (_: Throwable) {
            } finally {
                try { if (!shot.isRecycled) shot.recycle() } catch (_: Throwable) {}
            }
        }
    }

    override fun onInterrupt() {
        main.removeCallbacks(modeCheckRunnable)
        main.removeCallbacks(settleCheckRunnable)
        controller?.hideOverlay(animated = false)
    }

    override fun onDestroy() {
        main.removeCallbacks(modeCheckRunnable)
        main.removeCallbacks(settleCheckRunnable)
        try { modeExec.shutdownNow() } catch (_: Throwable) {}
        inTargetCamera = false
        if (receiverRegistered) {
            receiverRegistered = false
            try { unregisterReceiver(configReceiver) } catch (_: Throwable) {}
        }
        controller?.release()
        controller = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Đọc nhanh chế độ hiện tại trực tiếp từ cây UI (dùng ngay khi người dùng bấm quét luna.). */
    fun detectCurrentModeNow(): XiaomiCamMode? {
        val dm = resources.displayMetrics
        val root = findCameraWindowRoot() ?: return null
        return XiaomiCameraModeDetector.detectFromAccessibilityTree(
            root,
            dm.widthPixels.coerceAtLeast(360),
            dm.heightPixels.coerceAtLeast(1000)
        )?.mode
    }

    fun onConfigUpdated() {
        val cfg = LunaOverlayConfigStore.load(this)
        I18n.init(cfg.lang)
        if (!cfg.enabled || !Settings.canDrawOverlays(this)) {
            inTargetCamera = false
            controller?.hideOverlay(animated = true)
        } else if (inTargetCamera && lastDetectedMode != XiaomiCamMode.HIDDEN) {
            controller?.refreshLayoutMetrics()
        }
    }

    /** Chụp 1 khung hình toàn màn hình qua AccessibilityService API 30+. */
    fun captureScreenFrame(onResult: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var softBmp: Bitmap? = null
                        val hb = screenshot.hardwareBuffer
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            if (hw != null) {
                                softBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                            }
                        } catch (_: Throwable) {
                            softBmp = null
                        } finally {
                            try { hb.close() } catch (_: Throwable) {}
                        }
                        onResult(softBmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(null)
                    }
                }
            )
        } catch (_: Throwable) {
            onResult(null)
        }
    }

    private fun parseZoomStopFromText(raw: String?, mode: XiaomiCamMode): Int? {
        if (raw.isNullOrBlank()) return null
        val s = raw.lowercase().replace("×", "x").replace(" ", "").trim()
        return when (mode) {
            XiaomiCamMode.PORTRAIT -> when {
                s == "2.6" || s == "2.6x" || s.contains("2.6") || s.contains("2,6") -> 1
                s == "1" || s == "1x" || s == "1.0" || s == "1.0x" -> 0
                else -> null
            }
            XiaomiCamMode.FASTSHOT -> when {
                s == "28" || s == "28mm" -> 0
                s == "35" || s == "35mm" -> 1
                s == "50" || s == "50mm" -> 2
                s == "75" || s == "75mm" -> 3
                else -> null
            }
            else -> when {
                s == "0.6" || s == "0.6x" || s.contains("0.6") || s.contains("0,6") -> 0
                s == "3.2" || s == "3.2x" || s.contains("3.2") || s.contains("3,2") -> 3
                s == "2" || s == "2x" || s == "2.0" || s == "2.0x" -> 2
                s == "1" || s == "1x" || s == "1.0" || s == "1.0x" -> 1
                else -> null
            }
        }
    }

    fun detectActiveZoomStopFromUi(screenH: Int, mode: XiaomiCamMode = XiaomiCamMode.PHOTO): Int? {
        val root = findCameraWindowRoot() ?: return null
        val yMin = (screenH * 0.62f).toInt()
        val yMax = (screenH * 0.80f).toInt()
        val rect = Rect()
        var found: Int? = null
        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || found != null) return
            node.getBoundsInScreen(rect)
            val cy = rect.centerY()
            if (cy in yMin..yMax) {
                val txt = node.text?.toString()
                val desc = node.contentDescription?.toString()
                val stop = parseZoomStopFromText(txt, mode) ?: parseZoomStopFromText(desc, mode)
                if (stop != null && (node.isSelected || node.isChecked || (txt?.contains("x", true) == true) || (txt?.contains("×") == true))) {
                    found = stop
                    return
                }
            }
            val n = node.childCount
            for (i in 0 until n) {
                val ch = try { node.getChild(i) } catch (_: Throwable) { null }
                walk(ch)
                if (found != null) break
            }
        }
        try { walk(root) } catch (_: Throwable) {}
        return found
    }

    /**
     * Tự động bấm chuyển tiêu cự theo đúng chế độ Xiaomi 14:
     * - PHOTO: `0=0.6×`, `1=1×`, `2=2×`, `3=3.2×`
     * - PORTRAIT: `0=1×`, `1=2.6×`
     * - FASTSHOT: `0=28mm`, `1=35mm`, `2=50mm`, `3=75mm`
     */
    fun tapZoomStop(targetStopIdx: Int, screenW: Int, screenH: Int, mode: XiaomiCamMode = XiaomiCamMode.PHOTO, onDone: (Boolean) -> Unit) {
        val maxIdx = if (mode == XiaomiCamMode.PORTRAIT) 1 else 3
        val idx = targetStopIdx.coerceIn(0, maxIdx)
        val yMin = (screenH * 0.62f).toInt()
        val yMax = (screenH * 0.80f).toInt()
        val rect = Rect()
        var targetNodeCenter: Pair<Float, Float>? = null

        val root = findCameraWindowRoot()
        if (root != null) {
            fun walk(node: AccessibilityNodeInfo?) {
                if (node == null || targetNodeCenter != null) return
                node.getBoundsInScreen(rect)
                val cy = rect.centerY()
                if (cy in yMin..yMax && rect.width() > 16 && rect.height() > 16) {
                    val stop = parseZoomStopFromText(node.text?.toString(), mode)
                        ?: parseZoomStopFromText(node.contentDescription?.toString(), mode)
                    if (stop == idx) {
                        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            targetNodeCenter = -1f to -1f
                            return
                        }
                        targetNodeCenter = rect.centerX().toFloat() to rect.centerY().toFloat()
                        return
                    }
                }
                val n = node.childCount
                for (i in 0 until n) {
                    val ch = try { node.getChild(i) } catch (_: Throwable) { null }
                    walk(ch)
                    if (targetNodeCenter != null) break
                }
            }
            try { walk(root) } catch (_: Throwable) {}
        }

        val hit = targetNodeCenter
        if (hit != null && hit.first < 0f) {
            onDone(true)
            return
        }

        val fallbackXNorm = when (mode) {
            XiaomiCamMode.PORTRAIT -> if (idx == 0) 0.448f else 0.552f
            XiaomiCamMode.FASTSHOT -> floatArrayOf(0.340f, 0.445f, 0.555f, 0.660f)[idx]
            else -> LunaXiaomi14ZoomNet.ZOOM_BTN_X_NORM[idx]
        }
        val tapX = hit?.first ?: (screenW * fallbackXNorm)
        val tapY = hit?.second ?: (screenH * LunaXiaomi14ZoomNet.ZOOM_BTN_Y_NORM)
        performTapGesture(tapX, tapY, onDone)
    }

    private fun performTapGesture(x: Float, y: Float, onDone: (Boolean) -> Unit) {
        try {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 48L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val ok = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            }, null)
            if (!ok) onDone(false)
        } catch (_: Throwable) {
            onDone(false)
        }
    }

    private fun performSwipeGesture(
        x0: Float, y0: Float,
        x1: Float, y1: Float,
        durationMs: Long,
        onDone: (Boolean) -> Unit
    ) {
        try {
            val path = Path().apply {
                moveTo(x0, y0)
                lineTo(x1, y1)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(80L, 520L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val ok = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            }, null)
            if (!ok) onDone(false)
        } catch (_: Throwable) {
            onDone(false)
        }
    }

    /** Tìm node thật trên cây UI trong dải tọa độ `yMin..yMax` khớp 1 trong các từ khóa (ưu tiên `ACTION_CLICK`). */
    private fun findAndClickNodeInBand(
        keywords: Array<String>,
        yMin: Int,
        yMax: Int,
        xMin: Int = 0,
        xMax: Int = Int.MAX_VALUE
    ): Pair<Boolean, Pair<Float, Float>?> {
        val root = findCameraWindowRoot() ?: return (false to null)
        val rect = Rect()
        var foundCenter: Pair<Float, Float>? = null
        var clicked = false

        fun walk(node: AccessibilityNodeInfo?) {
            if (node == null || clicked || foundCenter != null) return
            node.getBoundsInScreen(rect)
            val cx = rect.centerX()
            val cy = rect.centerY()
            if (cy in yMin..yMax && cx in xMin..xMax && rect.width() > 16 && rect.height() > 16) {
                val combined = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).lowercase().trim()
                if (combined.isNotEmpty() && keywords.any { kw -> combined.contains(kw) }) {
                    if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        clicked = true
                        return
                    }
                    foundCenter = cx.toFloat() to cy.toFloat()
                    return
                }
            }
            val n = node.childCount
            for (i in 0 until n) {
                val ch = try { node.getChild(i) } catch (_: Throwable) { null }
                walk(ch)
                if (clicked || foundCenter != null) break
            }
        }
        try { walk(root) } catch (_: Throwable) {}
        return clicked to foundCenter
    }

    /**
     * Tự động thực hiện trọn chuỗi thao tác trên chế độ **Chân dung (Master Portrait)** của Xiaomi 14:
     * 1) Bấm mở nút khẩu độ `f/` bên trái (`0.102W, 0.6455H`) để bật "Hệ thống Ống kính chuyên nghiệp".
     * 2) Tìm và ấn chọn đúng ống kính (`Tiêu chuẩn` / `Phim tài liệu` / `Bokeh xoáy` / `Chân dung` / `Lấy nét mềm`,
     *    tự vuốt dải thẻ sang trái nếu cần chọn `Lấy nét mềm`).
     * 3) Vuốt thanh trượt khẩu độ `f/` (`y = 0.796H`) đúng số nấc đề xuất.
     * 4) Chạm nhẹ vùng trống khung ngắm phía trên (`0.50W, 0.34H`) để đóng gọn bảng, trả lại màn hình chụp sạch.
     */
    fun applyPortraitMasterLensAndAperture(
        advice: Xiaomi14PortraitAdvice,
        screenW: Int,
        screenH: Int,
        isCancelled: () -> Boolean,
        onStep: (String) -> Unit,
        onDone: (Boolean) -> Unit
    ) {
        if (isCancelled()) { onDone(false); return }

        fun finishStep4ClosePanel() {
            if (isCancelled()) { onDone(false); return }
            main.postDelayed({
                if (isCancelled()) { onDone(false); return@postDelayed }
                val dx = screenW * LunaXiaomi14PortraitNet.PANEL_DISMISS_X_NORM
                val dy = screenH * LunaXiaomi14PortraitNet.PANEL_DISMISS_Y_NORM
                performTapGesture(dx, dy) {
                    onDone(true)
                }
            }, 340L)
        }

        fun step3AdjustAperture() {
            if (isCancelled()) { onDone(false); return }
            val steps = advice.sliderStepsFromDefault
            if (steps == 0) {
                finishStep4ClosePanel()
                return
            }
            onStep("${tr("Đang chỉnh")} ${advice.apertureLabel}...")
            main.postDelayed({
                if (isCancelled()) { onDone(false); return@postDelayed }
                val sy = screenH * LunaXiaomi14PortraitNet.F_SLIDER_Y_NORM
                // Trên Xiaomi 14:
                // - 4 Master Lens (35/50/75/90mm) có 6 vạch thưa (~0.072W mỗi nấc);
                // - Tiêu chuẩn có ~24 vạch dày (~0.025W mỗi nấc).
                // Vuốt sang TRÁI (dx < 0) để tăng trị số f/ (khép khẩu); vuốt sang PHẢI (dx > 0) để giảm f/ (mở khẩu).
                val stepWidthPx = if (advice.lensIdx == 0) (screenW * 0.028f) else (screenW * 0.074f)
                val deltaX = (-steps * stepWidthPx).coerceIn(-screenW * 0.34f, screenW * 0.34f)
                val startX = (screenW * 0.50f).coerceIn(screenW * 0.22f, screenW * 0.78f)
                val endX = (startX + deltaX).coerceIn(screenW * 0.14f, screenW * 0.86f)
                performSwipeGesture(startX, sy, endX, sy, 260L) {
                    finishStep4ClosePanel()
                }
            }, 380L)
        }

        fun step2SelectLensCard() {
            if (isCancelled()) { onDone(false); return }
            onStep("${tr("Đang chọn")} ${advice.lensName} ${advice.eqMm}mm...")
            main.postDelayed({
                if (isCancelled()) { onDone(false); return@postDelayed }
                val yMin = (screenH * 0.61f).toInt()
                val yMax = (screenH * 0.76f).toInt()
                val (clicked, center) = findAndClickNodeInBand(advice.lensUiKeywords, yMin, yMax)
                if (clicked) {
                    step3AdjustAperture()
                    return@postDelayed
                }
                if (center != null) {
                    performTapGesture(center.first, center.second) { ok ->
                        if (ok) step3AdjustAperture() else onDone(false)
                    }
                    return@postDelayed
                }
                // Thẻ thứ 5 ("Lấy nét mềm") nằm ngoài mép phải -> vuốt dải thẻ sang trái rồi bấm chọn!
                if (advice.lensIdx == 4) {
                    val rowY = screenH * LunaXiaomi14PortraitNet.LENS_ROW_Y_NORM
                    performSwipeGesture(screenW * 0.84f, rowY, screenW * 0.28f, rowY, 240L) { swOk ->
                        if (!swOk || isCancelled()) { onDone(false); return@performSwipeGesture }
                        main.postDelayed({
                            if (isCancelled()) { onDone(false); return@postDelayed }
                            val (c2, pt2) = findAndClickNodeInBand(advice.lensUiKeywords, yMin, yMax)
                            if (c2) {
                                step3AdjustAperture()
                            } else {
                                val tx = pt2?.first ?: (screenW * LunaXiaomi14PortraitNet.LENS_SOFT_FOCUS_X_NORM)
                                val ty = pt2?.second ?: rowY
                                performTapGesture(tx, ty) { ok2 ->
                                    if (ok2) step3AdjustAperture() else onDone(false)
                                }
                            }
                        }, 320L)
                    }
                } else {
                    val idx = advice.lensIdx.coerceIn(0, 3)
                    val tx = screenW * LunaXiaomi14PortraitNet.LENS_CARD_X_NORM[idx]
                    val ty = screenH * LunaXiaomi14PortraitNet.LENS_ROW_Y_NORM
                    performTapGesture(tx, ty) { ok ->
                        if (ok) step3AdjustAperture() else onDone(false)
                    }
                }
            }, 440L)
        }

        // Bước 1: Mở nút khẩu độ f/ ở cạnh trái
        onStep("${tr("Đang mở ống kính")}...")
        val apYMin = (screenH * 0.58f).toInt()
        val apYMax = (screenH * 0.70f).toInt()
        val apXMax = (screenW * 0.24f).toInt()
        val (apClicked, apCenter) = findAndClickNodeInBand(
            arrayOf("khẩu độ", "aperture", "bokeh", "ống kính", "lens", "f/"),
            apYMin, apYMax, 0, apXMax
        )
        if (apClicked) {
            step2SelectLensCard()
        } else {
            val tapX = apCenter?.first ?: (screenW * LunaXiaomi14PortraitNet.APERTURE_BTN_X_NORM)
            val tapY = apCenter?.second ?: (screenH * LunaXiaomi14PortraitNet.APERTURE_BTN_Y_NORM)
            performTapGesture(tapX, tapY) { ok ->
                if (ok) step2SelectLensCard() else onDone(false)
            }
        }
    }
}
