package com.xpanmode.app

import android.os.Build
import java.util.Locale

/**
 * Hồ sơ tương thích Camera2 tách biệt theo hãng máy:
 * - DEFAULT (Xiaomi, Vivo, Pixel, Honor, ...): GIỮ NGUYÊN 100% bộ đọc và luồng chụp hiện tại.
 * - OPPO (Oppo / OnePlus / Realme / Oplus - ColorOS) & SAMSUNG (OneUI):
 *   dùng bộ đọc riêng an toàn cho HAL hãng, tránh ID hệ thống bị khóa, tránh xung đột crop/zoom,
 *   tránh ép khóa ISP/ZSL gây treo chụp hoặc từ chối phiên trên thiết bị LIMITED/LEGACY.
 */
object OemCameraProfile {
    enum class Kind { DEFAULT, OPPO, SAMSUNG }

    val kind: Kind by lazy {
        val m = (Build.MANUFACTURER ?: "").lowercase(Locale.ROOT)
        val b = (Build.BRAND ?: "").lowercase(Locale.ROOT)
        val combined = "$m $b"
        when {
            "samsung" in combined -> Kind.SAMSUNG
            "oppo" in combined || "oneplus" in combined || "realme" in combined || "oplus" in combined -> Kind.OPPO
            else -> Kind.DEFAULT
        }
    }

    val isSamsung: Boolean get() = kind == Kind.SAMSUNG
    val isOppo: Boolean get() = kind == Kind.OPPO
    val isCompatOem: Boolean get() = kind != Kind.DEFAULT

    /** Chỉ dò mò ID ẩn 0..99 trên hồ sơ DEFAULT; Oppo & Samsung chỉ dùng ID chính thức từ cameraIdList. */
    val probeHiddenIds: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép mở phiên Camera2 Extensions (AUTO/HDR) ở chế độ thường (tắt trên Oppo/Samsung tránh treo 13%). */
    val allowNormalExtensions: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép dùng EXTENSION_NIGHT (tắt trên Oppo/Samsung vì HAL hãng thường treo app ngoài). */
    val allowNightExtension: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép ghép RAW 1x HDR+ trộn [JPEG+RAW]+[RAW] ở chế độ thường (tắt trên Oppo/Samsung tránh rớt khung RAW). */
    val allowNormalRaw1x: Boolean get() = kind == Kind.DEFAULT

    /** Số khung tối đa cho burst ảnh thường (Oppo/Samsung dùng 1 khung HW MFNR sạch; DEFAULT giữ nguyên 4-5 khung). */
    val normalBurstFramesCap: Int get() = if (kind == Kind.DEFAULT) Int.MAX_VALUE else 1

    /** Giới hạn số buffer JPEG chuẩn trong phiên thường (Oppo/Samsung giữ <= 2 tránh tràn bộ đệm HAL). */
    val maxStandardJpegBufs: Int get() = if (kind == Kind.DEFAULT) Int.MAX_VALUE else 2

    /** Cho phép dùng TEMPLATE_ZERO_SHUTTER_LAG ở Fast Mode (Oppo/Samsung luôn dùng TEMPLATE_STILL_CAPTURE an toàn). */
    val allowZslTemplate: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép mở physical stream qua OutputConfiguration.setPhysicalCameraId (Oppo/Samsung chặn app ngoài). */
    val allowPhysicalStream: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép ép CONTROL_ENABLE_ZSL=false khi chụp thường (trên Samsung Exynos / Oppo MTK có thể làm treo onImageAvailable). */
    val allowForceZslOff: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép ép TONEMAP/HOT_PIXEL/SHADING/ABERRATION HIGH_QUALITY (trên HAL LIMITED/LEGACY dễ gây onCaptureFailed). */
    val allowStrictIspOverrides: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép ghi đè NOISE_REDUCTION/EDGE trong chụp 1 khung thường (ColorOS HAL dễ báo onCaptureFailed nếu ép EDGE_OFF/NR_MINIMAL). */
    val allowNormalCaptureIspOverrides: Boolean get() = kind == Kind.DEFAULT

    /** Chất lượng JPEG phần cứng tối đa (ColorOS đôi khi treo bộ mã hóa JPEG khi truyền 100). */
    val maxJpegQuality: Int get() = if (kind == Kind.DEFAULT) 100 else 96

    /** Cho phép chụp chuỗi HDR đa phơi sáng 3-4 khung (trên OPPO ColorOS trộn AE_ON/AE_OFF vào bộ đệm 2 khung gây onCaptureFailed). */
    val allowHdrBracketBurst: Boolean get() = kind == Kind.DEFAULT

    /** Cho phép ghi đè dải FPS & ISP trên luồng xem trước (tắt trên OPPO/Samsung để tránh màn hình đen do HAL từ chối). */
    val allowPreviewPowerHints: Boolean get() = kind == Kind.DEFAULT

    /** Số lần thử mở lại khi HAL trả lỗi bận/thiết bị lúc chuyển ống kính nhanh trên ColorOS. */
    val openBusyRetryLimit: Int get() = if (kind == Kind.OPPO) 4 else 2

    /** Ưu tiên chỉ dùng CONTROL_ZOOM_RATIO (không gửi SCALER_CROP_REGION) trên Android 11+ ColorOS để tránh xung đột HAL. */
    val preferZoomRatioOverCrop: Boolean get() = kind == Kind.OPPO

    /** Tạo mới CaptureRequest.Builder khi cập nhật preview trên ColorOS để tránh key cũ (AE_LOCK/manual sensor) làm kẹt EV. */
    val useFreshPreviewBuilder: Boolean get() = kind == Kind.OPPO

    /** Cho phép hạ cấp sang createCaptureSession(List<Surface>) cổ điển khi SessionConfiguration bị màn hình đen trên ColorOS. */
    val allowLegacySessionFallback: Boolean get() = kind == Kind.OPPO

    /** Thời gian chờ HAL đóng camera trước khi mở lại (ColorOS đóng bất đồng bộ chậm hơn). */
    val closeTimeoutMs: Long get() = if (kind == Kind.OPPO) 1500L else 700L

    /** Tự phát hiện khi Oplus HAL bỏ qua CONTROL_AE_EXPOSURE_COMPENSATION và chuyển sang bù EV cảm biến (tốc độ/ISO) mượt mà. */
    val allowOppoSoftEvFallback: Boolean get() = kind == Kind.OPPO

    /** Giới hạn chiều rộng preview mặc định an toàn cho ColorOS tránh quá tải băng thông HAL tầm trung. */
    val maxPreviewWidth: Int get() = if (kind == Kind.OPPO) 1280 else 1440
    val maxPreviewHeight: Int get() = if (kind == Kind.OPPO) 960 else 1080
}
