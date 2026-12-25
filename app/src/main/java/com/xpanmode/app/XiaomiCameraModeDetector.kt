package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.max

/** Chế độ hiện tại trên ứng dụng máy ảnh mặc định Xiaomi 14. */
/** Tỷ lệ khung hình trong chế độ Ảnh trên Xiaomi 14 (4:3 · 1:1 Vuông · 9:16 · Toàn màn hình · Khung phim). */
enum class XiaomiPhotoAspect {
    RATIO_4_3,
    RATIO_1_1,
    RATIO_9_16,
    RATIO_FULL,
    RATIO_MOVIE
}

enum class XiaomiCamMode {
    PHOTO,      // Ảnh (phải: 2 nút; trái: 1 nút EV; 4 mốc 0.6×/1×/2×/3.2×)
    FASTSHOT,   // Chụp nhanh (phải: 1 nút Bộ lọc; trái: 1 nút EV; 4 mốc 28/35/50/75mm)
    ULTRA_HD,   // Ultra HD (phải: 1 nút Bộ lọc; trái: 1 nút EV; 3 mốc 0.6×/1×/3.2×)
    PORTRAIT,   // Chân dung (phải: 2 nút; trái: 2 nút EV + khẩu độ f/; 5 Master Lens)
    PRO,        // Chuyên nghiệp (phải: 2 tầng AF+Bộ lọc; trái: 2 nút Reset+Preset; 3 mốc 0.6×/1×/3.2×)
    HIDDEN      // Mọi chế độ khác (Video / Phim / Đêm / Quay chậm / Tua nhanh / Toàn cảnh / Tài liệu...) -> tự ẩn mượt
}

data class XiaomiModeDetection(
    val mode: XiaomiCamMode,
    val confidence: Float,
    val source: String,
    val lensPanelOpen: Boolean = false,
    val hasRightUpperBtn: Boolean = false,
    val hasLeftUpperBtn: Boolean = false,
    val photoAspect: XiaomiPhotoAspect? = null,
    val rightColTopNorm: Float = 1f,
    val leftColTopNorm: Float = 1f
)

/**
 * Bộ nhận biết chế độ giao diện thời gian thực dành riêng cho **Camera mặc định Xiaomi 14 (HyperOS)**
 * kết hợp 2 tầng độc lập để luôn chuẩn xác kể cả khi HyperOS ẩn cờ `isSelected` trên thanh chế độ:
 *
 * - **Tầng 1 — Cây giao diện Trợ năng (`detectFromAccessibilityTree`):**
 *   1) Tab đang `isSelected` / `isChecked` trên dải chế độ đáy (`y ∈ [0.75H..0.88H]`).
 *   2) **Tab nằm chính giữa trục ngang (`centerX ≈ 0.50W`)** trên dải chế độ đáy — khớp đúng cơ chế
 *      cuộn ngang của thanh chế độ Xiaomi (`Phim | Video | Ảnh | Chụp nhanh | Ultra HD | Chân dung`).
 *   3) **Dấu hiệu cấu trúc trên khung ngắm:** `MASTER PORTRAIT`, nút khẩu độ `f/` cạnh trái, mốc `2.6×`,
 *      mốc `28mm/35mm/50mm/75mm`, nút `AF` góc dưới-phải, `0.6×`/`3.2×`, `4K/60FPS/ISO/WB`.
 *
 * - **Tầng 2 — Xác thực trực quan từ ảnh chụp màn hình (`detectFromScreenshot`):**
 *   Đọc màu nút chụp chính `(0.50W, 0.895H)` (đỏ đậm toàn nút = `Chụp nhanh`, chấm đỏ giữa = `Video`)
 *   để xác nhận lại chế độ ngay khi người dùng bấm quét `luna.`.
 */
object XiaomiCameraModeDetector {

    private fun classifyModeText(raw: String?): XiaomiCamMode? {
        if (raw.isNullOrBlank()) return null
        val s = raw.lowercase().trim()
        return when {
            // 5 chế độ ĐƯỢC PHÉP hiện nút Luna.FR:
            s == "chân dung" || s == "portrait" || s.contains("chân dung") -> XiaomiCamMode.PORTRAIT
            s == "chụp nhanh" || s == "fastshot" || s == "street" || s.contains("chụp nhanh") -> XiaomiCamMode.FASTSHOT
            s == "ultra hd" || s == "50mp" || s == "siêu rõ nét" -> XiaomiCamMode.ULTRA_HD
            s == "chuyên nghiệp" || s == "pro" -> XiaomiCamMode.PRO
            s == "ảnh" || s == "photo" -> XiaomiCamMode.PHOTO
            // Mọi chế độ khác (Video, Phim, Đêm, Quay chậm, Tua nhanh, Toàn cảnh, Tài liệu, Vlog...) -> TỰ ẨN
            s == "video" || s == "quay video" || s == "phim" || s == "chế độ phim" || s == "điện ảnh" ||
                s == "movie" || s == "cinema" || s == "cinematic" || s == "film" ||
                s == "đêm" || s == "night" || s == "ban đêm" ||
                s == "director" || s == "đạo diễn" ||
                s.contains("slow") || s.contains("quay chậm") || s.contains("time-lapse") ||
                s.contains("tua nhanh") || s.contains("vlog") || s.contains("video kép") ||
                s.contains("dual video") || s.contains("short video") || s.contains("video ngắn") ||
                s.contains("panorama") || s.contains("toàn cảnh") ||
                (s.contains("tài liệu") && !s.contains("phim tài liệu")) ||
                s == "documents" || s == "thêm" || s == "more" || s == "phơi sáng lâu" || s == "long exposure" -> XiaomiCamMode.HIDDEN
            else -> null
        }
    }

    /** Tầng 1: Nhận diện chế độ hiện tại từ cây `AccessibilityNodeInfo` với chấm điểm đa tín hiệu. */
    fun detectFromAccessibilityTree(
        root: AccessibilityNodeInfo?,
        screenW: Int,
        screenH: Int
    ): XiaomiModeDetection? {
        if (root == null || screenW < 200 || screenH < 400) return null

        val tabYMin = (screenH * 0.75f).toInt()
        val tabYMax = (screenH * 0.88f).toInt()
        val centerX = screenW * 0.5f
        val maxCenterDist = screenW * 0.16f
        val rect = Rect()

        var selectedTabMode: XiaomiCamMode? = null
        var centerTabMode: XiaomiCamMode? = null
        var bestCenterDist = Float.MAX_VALUE

        // Quét trực tiếp sự tồn tại của nút tròn tầng 2 ở cột phải (Làm đẹp) & cột trái (Khẩu độ f/ / 50mm / Preset)
        var hasRightUpperBtn = false
        var hasLeftUpperBtn = false
        var minRightTopPx = screenH
        var minLeftTopPx = screenH
        var portraitMasterLensBadge = false
        var lensCardHits = 0
        var sawElevatedZoomOrBottomBtn = false
        var sawStandardBottomBtn = false
        var explicitPhotoAspect: XiaomiPhotoAspect? = null
        val upperBtnYMin = (screenH * 0.612f).toInt()
        val upperBtnYMax = (screenH * 0.678f).toInt()
        val colScanYMin = (screenH * 0.420f).toInt()
        val colScanYMax = (screenH * 0.745f).toInt()
        val rightBtnXMin = (screenW * 0.800f).toInt()
        val leftBtnXMax = (screenW * 0.200f).toInt()
        val btnMinSz = (screenW * 0.036f).toInt()
        val btnMaxSz = (screenW * 0.195f).toInt()

        // Điểm dấu hiệu cấu trúc (structural markers) trên toàn màn hình (CHỈ tính ngoài dải tab đáy!)
        var scorePhoto = 0f
        var scoreFastshot = 0f
        var scorePortrait = 0f
        var scorePro = 0f
        var scoreHidden = 0f
        var menuOverlayHits = 0
        var galleryBarHits = 0
        var lensPanelOpen = false
        var sawPhotoShutter = false
        var sawTopHdr = false

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 22) return
            val txt = node.text?.toString()?.trim()
            val desc = node.contentDescription?.toString()?.trim()
            val resId = try { node.viewIdResourceName?.lowercase() ?: "" } catch (_: Throwable) { "" }
            val combined = ((txt ?: "") + " " + (desc ?: "")).lowercase().trim()

            node.getBoundsInScreen(rect)
            val cx = rect.centerX()
            val cy = rect.centerY()

            // 0a) Bắt nhãn tiêu cự Master Lens bên trái ở bất kỳ kích thước node con nào
            if (node.isVisibleToUser && cx < (screenW * 0.22f).toInt() &&
                cy in (screenH * 0.595f).toInt()..(screenH * 0.675f).toInt()
            ) {
                if (combined.contains("35") || combined.contains("50") ||
                    combined.contains("75") || combined.contains("90") ||
                    combined.contains("phim tài liệu") || combined.contains("documentary") ||
                    combined.contains("bokeh xoáy") || combined.contains("swirly") ||
                    combined.contains("lấy nét mềm") || combined.contains("soft focus") ||
                    resId.contains("cv_lens") || resId.contains("master_lens")
                ) {
                    portraitMasterLensBadge = true
                }
            }

            // 0b) Quét CHỦ ĐỘNG mọi nút gốc & nút ngữ cảnh (Chụp đêm / Trăng, Macro, Tài liệu [T], Làm đẹp, Khẩu độ, 35-90mm...)
            //     dọc toàn bộ cột trái & cột phải trong khung ngắm để nút AI luôn tự động né lên trên khoảng cách đều!
            if (node.isVisibleToUser && cy in colScanYMin..colScanYMax &&
                rect.width() in btnMinSz..btnMaxSz && rect.height() in btnMinSz..btnMaxSz &&
                !combined.contains("luna")
            ) {
                val isInteractiveBtn = node.isClickable || !desc.isNullOrEmpty() || !txt.isNullOrEmpty() ||
                    resId.contains("night") || resId.contains("macro") || resId.contains("beauty") ||
                    resId.contains("bokeh") || resId.contains("aperture") || resId.contains("tip") ||
                    resId.contains("doc") || resId.contains("filter") || resId.contains("ev")
                if (isInteractiveBtn) {
                    if (cx >= rightBtnXMin) {
                        if (rect.top < minRightTopPx) minRightTopPx = rect.top
                        if (cy in upperBtnYMin..upperBtnYMax) hasRightUpperBtn = true
                    } else if (cx <= leftBtnXMax) {
                        if (rect.top < minLeftTopPx) minLeftTopPx = rect.top
                        if (cy in upperBtnYMin..upperBtnYMax) hasLeftUpperBtn = true
                    }
                }
            }

            // 0c) Phát hiện khung 1:1 (Vuông) theo thời gian thực:
            //     - Nút Làm đẹp ở cột phải bị đẩy lên tầng 0.550H..0.605H (chỉ có ở khung 1:1!)
            //     - Hoặc dải zoom / nút Bộ lọc / EV bị đẩy lên 0.620H..0.675H trong khi vùng đáy 0.692H..0.735H trống!
            if (node.isVisibleToUser && !combined.contains("luna")) {
                if (cx >= rightBtnXMin && cy in (screenH * 0.550f).toInt()..(screenH * 0.605f).toInt() &&
                    rect.width() in btnMinSz..btnMaxSz && rect.height() in btnMinSz..btnMaxSz &&
                    (node.isClickable || !desc.isNullOrEmpty() || !txt.isNullOrEmpty())
                ) {
                    sawElevatedZoomOrBottomBtn = true
                }
                if (cy in (screenH * 0.620f).toInt()..(screenH * 0.675f).toInt() &&
                    (txt == "0.6" || txt == "1x" || txt == "1×" || txt == "2" || txt == "3.2" ||
                        combined.contains("bộ lọc") || combined.contains("filter") ||
                        combined.contains("phơi sáng") || combined.contains("exposure"))
                ) {
                    sawElevatedZoomOrBottomBtn = true
                }
                if (cy in (screenH * 0.692f).toInt()..(screenH * 0.735f).toInt() &&
                    (txt == "0.6" || txt == "1x" || txt == "1×" || txt == "2" || txt == "3.2" ||
                        ((cx >= rightBtnXMin || cx <= leftBtnXMax) && rect.width() in btnMinSz..btnMaxSz))
                ) {
                    sawStandardBottomBtn = true
                }
                if (cy < (screenH * 0.14f).toInt() && (txt == "1:1" || combined.contains("1:1"))) {
                    explicitPhotoAspect = XiaomiPhotoAspect.RATIO_1_1
                }
            }

            // 1) Quét dải tab chế độ ở cạnh dưới (y ∈ [0.75H..0.88H])
            val inTabBar = cy in tabYMin..tabYMax && rect.width() in 20..(screenW / 2) && rect.height() in 16..(screenH / 8)
            if (inTabBar) {
                val tabMode = classifyModeText(txt) ?: classifyModeText(desc)
                if (tabMode != null) {
                    val parentSel = try { node.parent?.isSelected == true } catch (_: Throwable) { false }
                    if (node.isSelected || node.isChecked || parentSel) {
                        selectedTabMode = tabMode
                    }
                    val dist = abs(cx - centerX)
                    if (dist <= maxCenterDist && dist < bestCenterDist) {
                        bestCenterDist = dist
                        centerTabMode = tabMode
                    }
                }
            }

            // 2) Quét các dấu hiệu cấu trúc đặc trưng của từng chế độ & menu/thư viện trên Xiaomi 14
            if (combined.isNotEmpty() || resId.isNotEmpty()) {
                // 2a) Phát hiện Menu cài đặt nhanh (top dropdown) & Menu chế độ mở rộng (More drawer) -> ẨN NÚT AI
                val inMenuZone = cy in (screenH * 0.30f).toInt()..(screenH * 0.96f).toInt()
                if (inMenuZone) {
                    if (combined.contains("tỷ lệ khung hình") || combined.contains("aspect ratio") ||
                        combined.contains("tilt-shift") || combined.contains("camera hỗ trợ") ||
                        combined.contains("hẹn giờ chụp liên tiếp") || combined.contains("timed burst") ||
                        combined.contains("chuyển động chậm") || combined.contains("chuyển động nhanh") ||
                        combined.contains("phơi sáng lâu") || combined.contains("siêu trăng") ||
                        combined.contains("supermoon") || combined.contains("dấu chìm ai") ||
                        combined.contains("ảnh đại diện biểu tượng") || combined.contains("phim ngắn") ||
                        combined.contains("chụp toàn cảnh") || combined.contains("short film") ||
                        (txt == "Cài đặt" || txt == "Settings")
                    ) {
                        menuOverlayHits++
                    }
                }

                // 2b) Phát hiện màn hình xem ảnh / Thư viện mở trực tiếp từ camera -> ẨN NÚT AI
                if (cy > (screenH * 0.80f).toInt()) {
                    if (txt == "Chia sẻ" || txt == "Gửi" || txt == "Share" || txt == "Send" ||
                        txt == "Chỉnh sửa" || txt == "Edit" ||
                        txt == "Yêu thích" || txt == "Favorite" ||
                        txt == "Xóa" || txt == "Delete"
                    ) {
                        galleryBarHits++
                    }
                }

                // 2c) Chỉ bật lensPanelOpen khi thấy tiêu đề ở GIỮA màn hình hoặc có >= 2 thẻ ống kính ở đáy
                val inPanelTitleZone = cx in (screenW * 0.22f).toInt()..(screenW * 0.78f).toInt() &&
                    cy in (screenH * 0.54f).toInt()..(screenH * 0.69f).toInt()
                if (inPanelTitleZone && (combined.contains("hệ thống ống kính") || combined.contains("master lens"))) {
                    lensPanelOpen = true
                    scorePortrait += 3.5f
                }
                if (cy in (screenH * 0.64f).toInt()..(screenH * 0.78f).toInt() &&
                    (combined.contains("tiêu chuẩn") || combined.contains("phim tài liệu") ||
                        combined.contains("bokeh xoáy") || combined.contains("lấy nét mềm") ||
                        combined.contains("standard") || combined.contains("documentary") ||
                        combined.contains("swirly") || combined.contains("soft focus"))
                ) {
                    lensCardHits++
                    scorePortrait += 1.8f
                }

                // Dấu hiệu CHÂN DUNG (MASTER PORTRAIT) — nhận cả nhãn góc trên phải (MASTER PORTRAIT / Chân dung)
                if (combined.contains("master portrait") ||
                    (cy < (screenH * 0.14f).toInt() && cx > (screenW * 0.68f).toInt() &&
                        (combined.contains("portrait") || combined.contains("chân dung")))
                ) {
                    scorePortrait += 4.0f
                }
                if ((txt == "2.6" || txt == "2.6x" || txt == "2.6×") && cy in (screenH * 0.64f).toInt()..(screenH * 0.78f).toInt()) {
                    scorePortrait += 2.2f
                    // Chân dung Tiêu chuẩn (có nấc 1 / 2.6×) LUÔN có nút Làm đẹp bên phải -> nâng luna. lên tầng 3!
                    hasRightUpperBtn = true
                }
                if (cx < (screenW * 0.22f).toInt() && cy in (screenH * 0.58f).toInt()..(screenH * 0.69f).toInt() &&
                    (combined.contains("khẩu độ") || combined.contains("aperture") || combined.contains("bokeh") || resId.contains("bokeh") || resId.contains("aperture"))
                ) {
                    scorePortrait += 2.0f
                    hasLeftUpperBtn = true
                    hasRightUpperBtn = true
                }

                // Dấu hiệu CHỤP NHANH (FASTSHOT)
                if ((txt == "28" || txt == "28mm" || txt == "35" || txt == "35mm" || txt == "50" || txt == "50mm" || txt == "75" || txt == "75mm") &&
                    cy in (screenH * 0.64f).toInt()..(screenH * 0.78f).toInt()
                ) {
                    scoreFastshot += 1.6f
                }
                if ((txt == "AF" || txt == "MF") && cx > (screenW * 0.72f).toInt() && cy > (screenH * 0.82f).toInt()) {
                    scoreFastshot += 2.5f
                }

                // Dấu hiệu nút chụp ảnh vs nút quay Video / Phim ở tâm đáy
                if (cy > (screenH * 0.80f).toInt() && cx in (screenW * 0.36f).toInt()..(screenW * 0.64f).toInt()) {
                    if (combined.contains("quay") || combined.contains("record") || combined.contains("ghi hình") ||
                        resId.contains("video") || resId.contains("movie") || resId.contains("cine")
                    ) {
                        scoreHidden += 4.0f
                    } else if (combined.contains("chụp") || combined.contains("shutter") || combined.contains("capture") || combined.contains("take photo")) {
                        sawPhotoShutter = true
                    }
                }
                if (cy < (screenH * 0.14f).toInt() && (combined.contains("hdr") || txt == "HDRA")) {
                    sawTopHdr = true
                }

                // Dấu hiệu ẢNH (PHOTO)
                if ((txt == "0.6" || txt == "0.6x" || txt == "0.6×" || txt == "3.2" || txt == "3.2x" || txt == "3.2×") &&
                    cy in (screenH * 0.64f).toInt()..(screenH * 0.78f).toInt()
                ) {
                    scorePhoto += 1.8f
                }
                if (combined.contains("leica auth") || combined.contains("leica vib") || combined.contains("leica")) {
                    scorePhoto += 1.8f
                }

                // Dấu hiệu CHUYÊN NGHIỆP (PRO)
                if ((txt == "ISO" || txt == "WB" || txt == "EV" || txt == "S") && cy in (screenH * 0.64f).toInt()..(screenH * 0.78f).toInt()) {
                    scorePro += 2.2f
                }
                if (txt == "JPG" || txt == "RAW" || txt == "50M") {
                    scorePro += 1.2f
                }

                // KHÔNG chấm điểm chữ "Ultra HD" trên thanh tab đáy để tránh nhận nhầm khi đang ở Ảnh / Chân dung!
                // Dấu hiệu VIDEO / PHIM (HIDDEN)
                if (combined.contains("bắt đầu quay") || combined.contains("start recording") ||
                    combined.contains("dừng quay") || combined.contains("stop recording") ||
                    combined.contains("quay video") || combined.contains("quay phim") ||
                    combined.contains("record video") || combined.contains("video record") ||
                    combined.contains("chống rung") || combined.contains("shootsteady") || combined.contains("steady video") ||
                    combined.contains("2.39:1") || combined.contains("24fps") ||
                    combined.contains("60fps") || combined.contains("30fps") || combined.contains("4k") ||
                    combined.contains("8k") || combined.contains("1080p") || combined.contains("720p") ||
                    combined.contains("master cinema") || combined.contains("movie effects") ||
                    combined.contains("chế độ phim") || combined.contains("hiệu ứng phim") ||
                    combined.contains("điện ảnh") || combined.contains("cinematic") ||
                    combined.contains("cinemaster") || combined.contains("movie mode") ||
                    combined.contains("hdr10") || combined.contains("dolby") ||
                    resId.contains("cinemaster") || resId.contains("movie_mode") || resId.contains("film_mode") ||
                    (cy < (screenH * 0.16f).toInt() && (txt == "1080" || txt == "30" || txt == "60" || txt == "24" || txt == "4K" || txt == "8K" || txt == "FHD" || txt == "LUT" || txt == "LOG" || txt == "2.39:1"))
                ) {
                    scoreHidden += 3.5f
                }
            }

            val n = node.childCount
            for (i in 0 until n) {
                val ch = try { node.getChild(i) } catch (_: Throwable) { null }
                walk(ch, depth + 1)
            }
        }

        try { walk(root, 0) } catch (_: Throwable) {}
        if (lensCardHits >= 2) {
            lensPanelOpen = true
        }
        if (portraitMasterLensBadge) {
            hasRightUpperBtn = false
            scorePortrait += 4.0f
        } else if (scorePortrait >= 2.0f || centerTabMode == XiaomiCamMode.PORTRAIT || selectedTabMode == XiaomiCamMode.PORTRAIT) {
            // Ở chế độ Chân dung Tiêu chuẩn (không bật Master Lens 35/50/75/90mm):
            // Nút Làm đẹp LUÔN tồn tại ở cột phải (0.6452H) -> giữ hasRightUpperBtn = true để luna. không bao giờ đè lên!
            hasRightUpperBtn = true
            hasLeftUpperBtn = true
        }

        // Ưu tiên 0: Đang mở Menu (cài đặt nhanh / thêm chế độ) hoặc đang xem ảnh Thư viện -> ẨN NGAY nút AI
        if (menuOverlayHits >= 2 || galleryBarHits >= 2) {
            return XiaomiModeDetection(XiaomiCamMode.HIDDEN, 0.99f, if (galleryBarHits >= 2) "in_app_gallery" else "camera_menu", false, hasRightUpperBtn, hasLeftUpperBtn)
        }

        // Ưu tiên 0b: Dấu hiệu rõ ràng của Video / Phim (nút quay, 4K/1080P/24FPS/30FPS/60FPS, 2.39:1, chống rung) -> ẨN NGAY!
        if (scoreHidden >= 2.5f) {
            return XiaomiModeDetection(XiaomiCamMode.HIDDEN, 0.98f, "video_or_movie_markers", false, hasRightUpperBtn, hasLeftUpperBtn)
        }

        // Ưu tiên 0c: Đang mở bảng "Hệ thống Ống kính chuyên nghiệp" -> chắc chắn 100% là PORTRAIT + lensPanelOpen = true
        if (lensPanelOpen) {
            return XiaomiModeDetection(XiaomiCamMode.PORTRAIT, 0.98f, "master_lens_panel", true, hasRightUpperBtn, hasLeftUpperBtn)
        }

        val livePhotoAspect: XiaomiPhotoAspect? = when {
            explicitPhotoAspect != null -> explicitPhotoAspect
            sawElevatedZoomOrBottomBtn && !sawStandardBottomBtn -> XiaomiPhotoAspect.RATIO_1_1
            sawStandardBottomBtn -> XiaomiPhotoAspect.RATIO_4_3
            else -> null
        }

        val rightColTopNorm = if (minRightTopPx < screenH) (minRightTopPx.toFloat() / screenH.toFloat()).coerceIn(0.35f, 1f) else 1f
        val leftColTopNorm = if (minLeftTopPx < screenH) (minLeftTopPx.toFloat() / screenH.toFloat()).coerceIn(0.35f, 1f) else 1f

        // Ưu tiên 1: Tab nằm chính giữa thanh chọn chế độ (< 8%W) — luôn phản ánh đúng chế độ hiện tại ngay cả khi isSelected trễ
        if (centerTabMode != null && bestCenterDist <= screenW * 0.08f) {
            return XiaomiModeDetection(centerTabMode!!, 0.97f, "center_tab_exact", false, hasRightUpperBtn, hasLeftUpperBtn, livePhotoAspect, rightColTopNorm, leftColTopNorm)
        }

        // Ưu tiên 2: Tab đang chọn có `isSelected`/`isChecked`
        selectedTabMode?.let {
            return XiaomiModeDetection(it, 0.95f, "selected_tab", false, hasRightUpperBtn, hasLeftUpperBtn, livePhotoAspect, rightColTopNorm, leftColTopNorm)
        }

        // Ưu tiên 3: Tab gần giữa thanh chọn chế độ
        centerTabMode?.let {
            return XiaomiModeDetection(it, 0.90f, "center_tab", false, hasRightUpperBtn, hasLeftUpperBtn, livePhotoAspect, rightColTopNorm, leftColTopNorm)
        }

        // Ưu tiên 4: Tổng hợp điểm dấu hiệu cấu trúc trên khung ngắm
        val scores = arrayOf(
            XiaomiCamMode.PHOTO to scorePhoto,
            XiaomiCamMode.FASTSHOT to scoreFastshot,
            XiaomiCamMode.PORTRAIT to scorePortrait,
            XiaomiCamMode.PRO to scorePro,
            XiaomiCamMode.HIDDEN to scoreHidden
        )
        val best = scores.maxByOrNull { it.second }
        if (best != null && best.second >= 1.5f) {
            return XiaomiModeDetection(best.first, (best.second / 4f).coerceIn(0.60f, 0.88f), "ui_markers", false, hasRightUpperBtn, hasLeftUpperBtn, livePhotoAspect, rightColTopNorm, leftColTopNorm)
        }

        // Ưu tiên 5 (Chốt an toàn cho Ảnh & Ultra HD khi HyperOS vẽ thanh chế độ bằng Canvas):
        // Nếu đang ở giao diện chụp ảnh (không phải Video/Chân dung/Chụp nhanh/Pro) -> phân biệt PHOTO vs ULTRA_HD qua nút Làm đẹp!
        if (scoreHidden == 0f && scorePortrait == 0f && scoreFastshot == 0f && scorePro == 0f && (sawPhotoShutter || sawTopHdr || hasRightUpperBtn)) {
            val fallbackMode = if (hasRightUpperBtn || sawTopHdr) XiaomiCamMode.PHOTO else XiaomiCamMode.ULTRA_HD
            return XiaomiModeDetection(fallbackMode, 0.78f, "photo_fallback", false, hasRightUpperBtn, hasLeftUpperBtn)
        }
        return null
    }

    /**
     * Tầng 2: Xác thực nhanh từ ảnh chụp màn hình (khi người dùng bấm quét `luna.`):
     * - Nút chụp chính `(0.50W, 0.895H)` đỏ toàn bộ -> `FASTSHOT` (Chụp nhanh).
     * - Nút chụp chính có chấm đỏ nhỏ ở tâm trên nền tối -> `HIDDEN` (Video).
     */
    /**
     * Nhận diện chuẩn xác tỷ lệ khung hình hiện tại của chế độ Ảnh trực tiếp từ ảnh chụp màn hình (<2ms):
     * - Viền đen 2 bên (trái & phải) -> `RATIO_MOVIE` (Khung phim 2.39:1: X=0.1275..0.8725W, Y=0.1255..0.9240H).
     * - Viền đen dày trên (y=0.18H) & dưới (y=0.71H) -> `RATIO_1_1` (Vuông: Y=0.2303..0.6794H).
     * - Sáng sát mép trên (y=0.02H) & mép dưới (y=0.96H) -> `RATIO_FULL` (Toàn màn hình: Y=0..1H).
     * - Sáng xuống vùng tab đáy (y=0.815H) nhưng đen sát đỉnh -> `RATIO_9_16` (Y=0.1255..0.9240H).
     * - Mặc định -> `RATIO_4_3` (Y=0.1490..0.7483H).
     */
    fun detectPhotoAspectFromScreenshot(fullShot: Bitmap): XiaomiPhotoAspect {
        val w = fullShot.width
        val h = fullShot.height
        if (w < 200 || h < 400) return XiaomiPhotoAspect.RATIO_4_3

        fun rowLuma(yNorm: Float, x0Norm: Float = 0.24f, x1Norm: Float = 0.76f): Float {
            val y = (h * yNorm).toInt().coerceIn(0, h - 1)
            val x0 = (w * x0Norm).toInt().coerceIn(0, w - 1)
            val x1 = (w * x1Norm).toInt().coerceIn(x0 + 1, w)
            val step = ((x1 - x0) / 14).coerceAtLeast(1)
            var sum = 0f; var cnt = 0
            var x = x0
            while (x < x1) {
                val px = fullShot.getPixel(x, y)
                sum += (Color.red(px) + Color.green(px) + Color.blue(px)) / 3f
                cnt++
                x += step
            }
            return if (cnt > 0) sum / cnt else 0f
        }

        val leftBar = rowLuma(0.45f, 0.02f, 0.09f)
        val rightBar = rowLuma(0.45f, 0.91f, 0.98f)
        val midContent = rowLuma(0.45f, 0.30f, 0.70f)
        if (leftBar < 14f && rightBar < 14f && midContent > 22f) {
            return XiaomiPhotoAspect.RATIO_MOVIE
        }

        val topEdge = rowLuma(0.025f, 0.25f, 0.75f)
        val botEdge = rowLuma(0.965f, 0.25f, 0.75f)
        if (topEdge > 16f && botEdge > 16f) {
            return XiaomiPhotoAspect.RATIO_FULL
        }

        val upperStrip = rowLuma(0.185f, 0.25f, 0.75f)
        val lowerStrip = rowLuma(0.710f, 0.25f, 0.75f)
        if (upperStrip < 14f && lowerStrip < 14f && midContent > 20f) {
            return XiaomiPhotoAspect.RATIO_1_1
        }

        val below43 = rowLuma(0.815f, 0.25f, 0.75f)
        if (below43 > 16f) {
            return XiaomiPhotoAspect.RATIO_9_16
        }

        return XiaomiPhotoAspect.RATIO_4_3
    }

    fun detectFromScreenshot(fullShot: Bitmap): XiaomiModeDetection? {
        val sw = fullShot.width
        val sh = fullShot.height
        if (sw < 200 || sh < 400) return null
        val cx = (sw * 0.50f).toInt()
        val cy = (sh * 0.895f).toInt().coerceIn(20, sh - 21)
        val rInner = max(8, (sw * 0.025f).toInt())
        val rOuter = max(16, (sw * 0.052f).toInt())

        var innerRed = 0; var innerTotal = 0
        var ringRed = 0; var ringWhite = 0; var ringTotal = 0

        var y = cy - rOuter
        while (y <= cy + rOuter) {
            var x = cx - rOuter
            while (x <= cx + rOuter) {
                val dx = x - cx
                val dy = y - cy
                val d2 = dx * dx + dy * dy
                val px = fullShot.getPixel(x, y)
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                val isRed = r > 120 && (r - g) > 55 && (r - b) > 50
                val isWhite = r > 210 && g > 210 && b > 210
                if (d2 <= rInner * rInner) {
                    innerTotal++
                    if (isRed) innerRed++
                } else if (d2 <= rOuter * rOuter) {
                    ringTotal++
                    if (isRed) ringRed++
                    if (isWhite) ringWhite++
                }
                x += 3
            }
            y += 3
        }
        val innerRedFrac = innerRed.toFloat() / innerTotal.coerceAtLeast(1)
        val ringRedFrac = ringRed.toFloat() / ringTotal.coerceAtLeast(1)
        val ringWhiteFrac = ringWhite.toFloat() / ringTotal.coerceAtLeast(1)

        return when {
            innerRedFrac > 0.65f && ringRedFrac > 0.55f -> XiaomiModeDetection(XiaomiCamMode.FASTSHOT, 0.92f, "red_shutter")
            innerRedFrac > 0.55f && ringRedFrac < 0.20f && ringWhiteFrac < 0.35f -> XiaomiModeDetection(XiaomiCamMode.HIDDEN, 0.88f, "video_shutter")
            else -> null
        }
    }
}
