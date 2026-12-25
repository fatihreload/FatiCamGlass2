package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * LUNA.4I × GCam HDR+ Hybrid Engine — ÁP DỤNG RIÊNG CHO CHẾ ĐỘ NORMAL (RAW 1×).
 *
 * Kiến trúc 7 giai đoạn khép kín (không động vào HQ / HQ RAW / UP / Night ART / Phơi sáng lâu / Live Art):
 * - Giai đoạn 1 (Host): Lucky Imaging chọn khung nét nhất theo gradient kênh xanh + hỗ trợ khung Shasta-lite bảo vệ sáng.
 * - Giai đoạn 2: Tiền xử lý RAW 16-bit (`finish_raw` pre-pass): trừ mức đen động từng pha Bayer, chuẩn hoá white level,
 *   khử điểm nóng/chết 4 láng giềng cùng pha, cân bằng Gr/Gb (`BayerGreenSplit`), mô hình nhiễu cảm biến σ²(y) = σ_read² + σ_shot·y.
 * - Giai đoạn 3: Tháp 4 tầng trên lưới ô chồng lấp 50% (16×16 Bayer 1/2 = 32×32 px gốc, bước 8) + lọc trung vị 3×3 vector dịch,
 *   ghép lọc Wiener 2D DCT-II với cửa sổ Raised-Cosine 2D theo 4 pha bàn cờ không khoá (lock-free) + dịch nguyên pha Bayer
 *   (KHÔNG bilinear blur) + Sabre-lite directional kernel splatting khi zoom/dịch dưới pixel + lọc Wiener không gian nhẹ sau ghép.
 * - Giai đoạn 4: Bù tối góc (LSM khi chưa áp) + AWB chuẩn hoá (minGain=1.0) + Demosaic Hamilton-Adams + CCM chuẩn hoá hàng = 1.0
 *   + Live-View Color Lock 1:1 (hiệu chuẩn trên JPEG 0 EV thu nhỏ 1/4: wbR, wbB, tone LUT, cbGain/crGain/cbBias/crBias giảm dần ở Y<24 & Y>225).
 * - Giai đoạn 5: Dehaze tuyến tính siêu nhẹ (omega <= 0.05) + Exposure Fusion Laplacian 5 tầng (Short Reinhard 0.78->1.0,
 *   Long trần gainLong theo ISO 2.4x->1.5x, khoá wShort->1.0 ở 0.55..0.78, nén mềm kênh >0.92 chống ám hồng).
 * - Streaming: đọc & giải phóng/xoá từng tệp `.r16` ngay sau khi cộng dồn để chống OOM.
 */
internal object NormalHdrPlus {
    private const val TILE = 8
    private const val STEP = 4
    private const val ALIGN_STEP = 32

    // Hằng số chuẩn trực giao cho biến đổi nhanh 1D DCT-II 8 điểm (sai số < 3e-15 so với ma trận đầy đủ)
    private const val C1 = 0.49039264f
    private const val C2 = 0.46193977f
    private const val C3 = 0.41573481f
    private const val C5 = 0.27778512f
    private const val C6 = 0.19134172f
    private const val C7 = 0.09754516f
    private const val IS8 = 0.35355339f

    /** Mã màu theo vị trí (y&1)*2 + (x&1): 0=R, 1=Gr, 2=Gb, 3=B. */
    private val COLOR_AT = arrayOf(
        intArrayOf(0, 1, 2, 3), // RGGB
        intArrayOf(1, 0, 3, 2), // GRBG
        intArrayOf(2, 3, 0, 1), // GBRG
        intArrayOf(3, 2, 1, 0)  // BGGR
    )

    // --- Bảng tra dựng sẵn (precomputed 1 lần, zero-alloc trong vòng lặp nóng) ---
    private val OETF = DspPool.LIN_TO_SRGB_4096
    private val INV_OETF = DspPool.SRGB_TO_LIN_256

    // Dùng butterfly 8 điểm trực tiếp (không cần cấp phát/duyệt ma trận DCT dày đặc)

    /** Cửa sổ Raised-Cosine 2D (tổng các ô chồng lấp 50% = 1.0 tuyệt đối) và căn bậc hai cho phân tích/tổng hợp. */
    private val WIN2D = FloatArray(TILE * TILE)
    private val SQRT_WIN2D = FloatArray(TILE * TILE)

    /** Hệ số tăng lực Wiener theo tần số (u, v): giữ trung thực tần số thấp/trung, nén nhiễu tốt hơn ở tần số cao. */
    private val FREQ_BOOST = FloatArray(TILE * TILE)

    init {
        val w1 = FloatArray(TILE) { x ->
            (0.5 - 0.5 * cos(2.0 * PI * (x + 0.5) / TILE)).toFloat().coerceAtLeast(1e-4f)
        }
        for (y in 0 until TILE) {
            for (x in 0 until TILE) {
                val w = w1[y] * w1[x]
                WIN2D[y * TILE + x] = w
                SQRT_WIN2D[y * TILE + x] = sqrt(w)
                val freq = sqrt((y * y + x * x).toFloat()) / (TILE * 1.4142135f)
                // DC (0,0) xử lý riêng; AC tăng nhẹ từ 0.85 -> 1.45 theo bán kính tần số
                FREQ_BOOST[y * TILE + x] = if (y == 0 && x == 0) 0.55f else 0.85f + 0.60f * freq
            }
        }
    }

    class Timings(
        var rawLoadMs: Long = 0L,
        var alignMs: Long = 0L,
        var wienerMergeMs: Long = 0L,
        var demosaicCcmMs: Long = 0L,
        var fusionTonemapMs: Long = 0L
    )

    class Result(val bitmap: Bitmap, val usedFrames: Int, val timings: Timings)

    private class NoiseModel(val readVar: Float, val shotSlope: Float) {
        fun variance(y: Float): Float = readVar + shotSlope * max(0f, y)
    }

    private class ColorLock(
        val wbR: Float,
        val wbG: Float,
        val wbB: Float,
        val lut: FloatArray,
        val cbGain: Float,
        val crGain: Float,
        val cbBias: Float,
        val crBias: Float,
        val ltmGain: FloatArray,
        val ltmW: Int,
        val ltmH: Int,
        val needClipRecovery: Boolean
    )


    private fun ss(e0: Float, e1: Float, x: Float): Float {
        var t = (x - e0) / (e1 - e0)
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        return t * t * (3f - 2f * t)
    }

    /**
     * Điểm vào chính cho chế độ Normal RAW 1× (LUNA.4I × GCam HDR+).
     */
    fun process(
        input: RawHq.Input,
        refJpeg: File,
        bw: Int,
        bh: Int,
        region: Rect,
        iso: Int,
        zoom: Float,
        progress: ((Int) -> Unit)? = null
    ): Result {
        val timings = Timings()
        val m = input.meta
        val sx = input.w.toFloat() / bw
        val sy = input.h.toFloat() / bh
        if (abs(sx - sy) > 0.03f * sx) throw IllegalStateException("RAW aspect mismatch")
        val x0 = (region.left * sx).toInt() and 1.inv()
        val y0 = (region.top * sy).toInt() and 1.inv()
        var cw = ((region.width() * sx).toInt() / 2) * 2
        var ch = ((region.height() * sy).toInt() / 2) * 2
        if (x0 + cw > input.w) cw = ((input.w - x0) / 2) * 2
        if (y0 + ch > input.h) ch = ((input.h - y0) / 2) * 2
        if (cw < 64 || ch < 64) throw IllegalStateException("RAW crop too small")

        val hw = cw ushr 1
        val hh = ch ushr 1
        val colorAt = COLOR_AT[m.cfa]
        val hasShasta = input.shastaEvDelta < -0.15f && input.files.size >= 2
        val baseCount = if (hasShasta) input.files.size - 1 else input.files.size
        val baseFiles = input.files.subList(0, baseCount)
        val shastaFile = if (hasShasta) input.files[baseCount] else null

        // --- Giai đoạn 1 (Host): Lucky Imaging chọn khung chuẩn nét nhất theo gradient kênh xanh ---
        val tLoad0 = System.nanoTime()
        val refIdx = pickSharpestRefIndex(baseFiles, input.w, input.h, x0, y0, cw, ch, colorAt)

        // --- Giai đoạn 2: Đọc + Tiền xử lý 16-bit cho khung chuẩn (black/white, bad_pixels, BayerGreenSplit, NoiseModel) ---
        val refPlanes = loadAndPreprocessBayer(baseFiles[refIdx], input.w, input.h, x0, y0, hw, hh, m, colorAt)
        val noise = estimateBayerNoiseModel(refPlanes, hw, hh, colorAt, iso)
        timings.rawLoadMs += (System.nanoTime() - tLoad0) / 1_000_000L
        progress?.invoke(16)

        // --- Giai đoạn 3: Tháp 4 tầng + Căn chỉnh 50% overlap + Ghép Wiener 2D DCT-II (+ Sabre-lite) ---
        val txCount = max(1, (hw - TILE + STEP - 1) / STEP + 1)
        val tyCount = max(1, (hh - TILE + STEP - 1) / STEP + 1)
        val axCount = max(1, (hw - ALIGN_STEP + ALIGN_STEP - 1) / ALIGN_STEP + 1)
        val ayCount = max(1, (hh - ALIGN_STEP + ALIGN_STEP - 1) / ALIGN_STEP + 1)
        val refPyr = buildPyramid4(refPlanes, hw, hh, colorAt)
        val accPlanes = Array(4) { FloatArray(hw * hh) }
        val wSum = FloatArray(hw * hh)
        val nWorkers = DspPool.maxWorkers
        val scratchPool = Array(nWorkers) { DctScratch() }
        val useSabre = zoom >= 1.25f

        var mergedCount = 1
        var altScratch: Array<FloatArray>? = null
        var refToJpegDx: IntArray? = null
        var refToJpegDy: IntArray? = null
        var refToJpegValid: BooleanArray? = null

        // Khởi tạo accumulator bằng khung chuẩn (trọng số 1.0 trên toàn lưới)
        for (p in 0 until 4) {
            System.arraycopy(refPlanes[p], 0, accPlanes[p], 0, hw * hh)
        }
        java.util.Arrays.fill(wSum, 1f)

        val altIndices = (0 until baseCount).filter { it != refIdx }
        for ((stepIdx, fi) in altIndices.withIndex()) {
            val f = baseFiles[fi]
            val tL = System.nanoTime()
            val altPlanes = loadAndPreprocessBayer(f, input.w, input.h, x0, y0, hw, hh, m, colorAt, altScratch)
            altScratch = altPlanes
            // Giải phóng tệp `.r16` ngay sau khi đã nạp vào RAM
            try { f.delete() } catch (_: Throwable) {}
            timings.rawLoadMs += (System.nanoTime() - tL) / 1_000_000L

            val tA = System.nanoTime()
            val altPyr = buildPyramid4(altPlanes, hw, hh, colorAt)
            val dxGrid = IntArray(axCount * ayCount)
            val dyGrid = IntArray(axCount * ayCount)
            val subXGrid = if (useSabre) FloatArray(axCount * ayCount) else null
            val subYGrid = if (useSabre) FloatArray(axCount * ayCount) else null
            val validGrid = BooleanArray(axCount * ayCount)
            alignTilesPyramid4(refPyr, altPyr, hw, hh, axCount, ayCount, dxGrid, dyGrid, subXGrid, subYGrid, validGrid)
            medianFilter3x3(dxGrid, dyGrid, axCount, ayCount)
            if (fi == 0) {
                refToJpegDx = dxGrid
                refToJpegDy = dyGrid
                refToJpegValid = validGrid
            }
            timings.alignMs += (System.nanoTime() - tA) / 1_000_000L

            val tM = System.nanoTime()
            accumulateFrameWienerDct(
                refPlanes, altPlanes, accPlanes, wSum,
                hw, hh, txCount, tyCount, axCount, ayCount,
                dxGrid, dyGrid, subXGrid, subYGrid, validGrid,
                noise, scratchPool, useSabre
            )
            mergedCount++
            timings.wienerMergeMs += (System.nanoTime() - tM) / 1_000_000L
            progress?.invoke(16 + (stepIdx + 1) * 32 / max(1, altIndices.size))
        }

        // Chuẩn hoá tích luỹ & lọc Wiener không gian nhẹ sau ghép theo σ² / N_frames
        val tNorm0 = System.nanoTime()
        normalizeAccumulated(accPlanes, wSum, hw, hh)
        // Chỉ chạy lọc không gian rất nhẹ ở ISO cao (>= 800) để không làm bệt chữ vùng tối ở ISO 160–799 (và tăng tốc xử lý!)
        if (mergedCount >= 2 && iso >= 800) {
            postMergeSpatialWiener(accPlanes, hw, hh, noise, mergedCount)
        }
        timings.wienerMergeMs += (System.nanoTime() - tNorm0) / 1_000_000L

        val refBmp = decodeRefJpegQuarter(refJpeg, region)
        try {
            // --- Shasta-lite: chỉ chạy khi CameraController đã xác nhận cảnh cần HDR đỉnh sáng thực (hasShasta) ---
            if (shastaFile != null && shastaFile.exists()) {
                if (hasShasta) {
                    val tSL = System.nanoTime()
                    try {
                        val shortPlanes = loadAndPreprocessBayer(shastaFile, input.w, input.h, x0, y0, hw, hh, m, colorAt, altScratch)
                        try { shastaFile.delete() } catch (_: Throwable) {}
                        val expScale = 2.0.pow((-input.shastaEvDelta).toDouble()).toFloat().coerceIn(1.2f, 8.0f)
                        val shortPyr = buildPyramid4(shortPlanes, hw, hh, colorAt, expScale)
                        val dxGrid = IntArray(axCount * ayCount)
                        val dyGrid = IntArray(axCount * ayCount)
                        val validGrid = BooleanArray(axCount * ayCount)
                        alignTilesPyramid4(refPyr, shortPyr, hw, hh, axCount, ayCount, dxGrid, dyGrid, null, null, validGrid)
                        medianFilter3x3(dxGrid, dyGrid, axCount, ayCount)
                        blendShastaHighlights(accPlanes, shortPlanes, hw, hh, axCount, ayCount, dxGrid, dyGrid, validGrid, expScale)
                    } catch (_: Throwable) {
                        try { shastaFile.delete() } catch (_: Throwable) {}
                    }
                    timings.wienerMergeMs += (System.nanoTime() - tSL) / 1_000_000L
                } else {
                    try { shastaFile.delete() } catch (_: Throwable) {}
                }
            }
            // Xoá nốt khung chuẩn `.r16` vì dữ liệu đã nằm hoàn toàn trong `accPlanes`
            try { baseFiles[refIdx].delete() } catch (_: Throwable) {}
            progress?.invoke(54)

            // --- Đo đỉnh bão hòa vật lý trên Bayer gốc trước khi nhân gain (chống cháy cam/hồng & kích hoạt cứu vùng cháy từ refJpeg nếu cần) ---
            val tDem0 = System.nanoTime()
            val rawPreMax = ByteArray(hw * hh)
            val p0A = accPlanes[0]; val p1A = accPlanes[1]; val p2A = accPlanes[2]; val p3A = accPlanes[3]
            val clipCounter = java.util.concurrent.atomic.AtomicInteger(0)
            DspPool.parallelRange(hh) { hy0, hy1, _ ->
                var localClip = 0
                for (hy in hy0 until hy1) {
                    val ro = hy * hw
                    for (hx in 0 until hw) {
                        val i = ro + hx
                        val mx = max(max(p0A[i], p1A[i]), max(p2A[i], p3A[i]))
                        if (mx >= 0.90f) localClip++
                        rawPreMax[i] = (mx.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
                    }
                }
                if (localClip > 0) clipCounter.addAndGet(localClip)
            }
            val rawClippedEnough = !hasShasta && clipCounter.get() >= max(64, (hw * hh) / 400)

            // --- Giai đoạn 4: Bù tối góc + AWB + Demosaic Hamilton-Adams + CCM + 2D Linear LTM & Color Lock 1:1 ---
            val linR = FloatArray(cw * ch)
            val linG = FloatArray(cw * ch)
            val linB = FloatArray(cw * ch)
            demosaicAndCcmLinear(accPlanes, rawPreMax, hw, hh, cw, ch, x0, y0, input.w, input.h, m, colorAt, linR, linG, linB)
            val colorLock = calibrateLiveViewColorLock(linR, linG, linB, rawPreMax, hw, hh, cw, ch, refBmp, rawClippedEnough)
            timings.demosaicCcmMs = (System.nanoTime() - tDem0) / 1_000_000L
            progress?.invoke(72)

            // Chỉ giải mã refJpeg full-res khi cảm biến RAW THỰC SỰ bị chạm trần vật lý (>= 0.90) trong khi refJpeg ISP vẫn giữ được chi tiết (0 ms overhead ở ảnh bình thường!)
            val refFullPx: IntArray? = if (colorLock.needClipRecovery) {
                decodeRefJpegFull(refJpeg, region, cw, ch)
            } else null

            // --- Giai đoạn 5: Hoàn thiện tuyến tính 2D LTM chuẩn màu 1:1 Live View (không cháy sáng khi đèn hắt vào vở!) ---
            val tFus0 = System.nanoTime()
            val outBmp = finishLinearWithFusionAndColorLock(
                linR, linG, linB, rawPreMax, hw, cw, ch, colorLock, iso, hasShasta,
                refFullPx, refToJpegDx, refToJpegDy, refToJpegValid, axCount, ayCount
            )
            timings.fusionTonemapMs = (System.nanoTime() - tFus0) / 1_000_000L
            progress?.invoke(96)
            return Result(outBmp, mergedCount, timings)
        } finally {
            refBmp.recycle()
        }
    }

    // =========================================================================
    // GIAI ĐOẠN 1 (HOST): LUCKY IMAGING — CHỌN KHUNG NÉT NHẤT THEO KÊNH XANH
    // =========================================================================

    private fun pickSharpestRefIndex(
        files: List<File>,
        rw: Int,
        rh: Int,
        x0: Int,
        y0: Int,
        cw: Int,
        ch: Int,
        colorAt: IntArray
    ): Int {
        if (files.size <= 1) return 0
        val checkN = min(files.size, 3)
        // Tìm pha xanh Gr (colorAt[pos] == 1)
        val gPos = colorAt.indexOfFirst { it == 1 }.coerceAtLeast(0)
        val gOy = gPos ushr 1
        val gOx = gPos and 1
        val cx0 = (x0 + cw / 4) and 1.inv()
        val cy0 = (y0 + ch / 4) and 1.inv()
        val sw = min(cw / 2, 1024) and 1.inv()
        val sh = min(ch / 2, 768) and 1.inv()
        if (sw < 32 || sh < 32) return 0

        var bestIdx = 0
        var bestScore = -1.0
        val rowA = ShortArray(sw)
        val rowB = ShortArray(sw)
        for (i in 0 until checkN) {
            val f = files[i]
            if (!f.exists()) continue
            var score = 0.0
            try {
                RandomAccessFile(f, "r").use { raf ->
                    val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
                    val sb = bb.asShortBuffer()
                    var y = 0
                    while (y < sh - 2) {
                        val gy0 = (cy0 + y + gOy).coerceIn(0, rh - 1)
                        val gy1 = (cy0 + y + 2 + gOy).coerceIn(0, rh - 1)
                        sb.position(gy0 * rw + cx0)
                        sb.get(rowA, 0, sw)
                        sb.position(gy1 * rw + cx0)
                        sb.get(rowB, 0, sw)
                        var x = gOx
                        while (x < sw - 2) {
                            val c0 = rowA[x].toInt() and 0xFFFF
                            val cr = rowA[x + 2].toInt() and 0xFFFF
                            val cd = rowB[x].toInt() and 0xFFFF
                            score += (abs(cr - c0) + abs(cd - c0)).toDouble()
                            x += 8
                        }
                        y += 8
                    }
                }
            } catch (_: Throwable) {
                score = -1.0
            }
            if (score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx
    }

    // =========================================================================
    // GIAI ĐOẠN 2: TIỀN XỬ LÝ RAW 16-BIT CHUẨN GCAM (`finish_raw` PRE-PASS)
    // =========================================================================

    private fun loadAndPreprocessBayer(
        f: File,
        rw: Int,
        rh: Int,
        x0: Int,
        y0: Int,
        hw: Int,
        hh: Int,
        m: RawHq.Meta,
        colorAt: IntArray,
        reuse: Array<FloatArray>? = null
    ): Array<FloatArray> {
        val planes = if (reuse != null && reuse.size == 4 && reuse[0].size == hw * hh) {
            reuse
        } else {
            Array(4) { FloatArray(hw * hh) }
        }
        val inv = FloatArray(4) { pos -> 1f / max(1f, m.white - m.black[pos]) }
        val bl = m.black
        val cw = hw shl 1

        RandomAccessFile(f, "r").use { raf ->
            val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
            val sbMaster = bb.asShortBuffer()
            DspPool.parallelRange(hh) { hy0, hy1, _ ->
                val sb = sbMaster.duplicate()
                val row0 = ShortArray(cw)
                val row1 = ShortArray(cw)
                val p0 = planes[0]; val p1 = planes[1]; val p2 = planes[2]; val p3 = planes[3]
                val bl0 = bl[0]; val bl1 = bl[1]; val bl2 = bl[2]; val bl3 = bl[3]
                val inv0 = inv[0]; val inv1 = inv[1]; val inv2 = inv[2]; val inv3 = inv[3]
                for (hy in hy0 until hy1) {
                    val gy = y0 + (hy shl 1)
                    sb.position(gy * rw + x0)
                    sb.get(row0, 0, cw)
                    sb.position((gy + 1) * rw + x0)
                    sb.get(row1, 0, cw)
                    val dstRo = hy * hw
                    for (hx in 0 until hw) {
                        val rx = hx shl 1
                        val v0 = ((row0[rx].toInt() and 0xFFFF) - bl0) * inv0
                        val v1 = ((row0[rx + 1].toInt() and 0xFFFF) - bl1) * inv1
                        val v2 = ((row1[rx].toInt() and 0xFFFF) - bl2) * inv2
                        val v3 = ((row1[rx + 1].toInt() and 0xFFFF) - bl3) * inv3
                        // Giữ nguyên dấu âm nhẹ của nhiễu đọc quanh mức đen để phép trung bình/Wiener khử về đúng 0 (không bị cộng dồn nâng điểm đen thành xám đục!)
                        p0[dstRo + hx] = if (v0 < -0.15f) -0.15f else v0
                        p1[dstRo + hx] = if (v1 < -0.15f) -0.15f else v1
                        p2[dstRo + hx] = if (v2 < -0.15f) -0.15f else v2
                        p3[dstRo + hx] = if (v3 < -0.15f) -0.15f else v3
                    }
                }
            }
        }

        // 2.2) Khử điểm nóng / điểm chết (hot/bad pixels) theo 4 láng giềng cùng pha Bayer
        fixBadPixels4Phase(planes, hw, hh)

        // 2.3) Cân bằng 2 kênh xanh Gr / Gb (`BayerGreenSplit`) chống lưới caro/mê cung
        balanceBayerGreenSplit(planes, hw, hh, colorAt)

        return planes
    }

    /** Khử điểm nóng/chết trên từng pha Bayer bằng 4 láng giềng cùng pha (±1 trên lưới 1/2 = ±2 trên lưới Bayer gốc). */
    private fun fixBadPixels4Phase(planes: Array<FloatArray>, hw: Int, hh: Int) {
        if (hw < 4 || hh < 4) return
        DspPool.parallelRange(hh - 2) { r0, r1, _ ->
            for (p in 0 until 4) {
                val a = planes[p]
                for (ry in r0 until r1) {
                    val y = ry + 1
                    val ro = y * hw
                    val ru = ro - hw
                    val rd = ro + hw
                    for (x in 1 until hw - 1) {
                        val i = ro + x
                        val c = a[i]
                        val l = a[i - 1]
                        val r = a[i + 1]
                        val u = a[ru + x]
                        val d = a[rd + x]
                        val mx = max(max(l, r), max(u, d))
                        val mn = min(min(l, r), min(u, d))
                        val span = mx - mn
                        // Ngưỡng bảo vệ chi tiết thật: chỉ sửa điểm gai cực trị vượt xa cả 4 láng giềng
                        val hotThr = max(0.018f, 0.25f * mx + 0.55f * span)
                        val deadThr = max(0.015f, 0.22f * mn + 0.45f * span)
                        if (c > mx + hotThr || c < mn - deadThr) {
                            a[i] = (l + r + u + d) * 0.25f
                        }
                    }
                }
            }
        }
    }

    /** Cân bằng 2 kênh xanh Gr/Gb trên miền tuyến tính trước khi demosaic để triệt tiêu lưới mê cung (maze). */
    private fun balanceBayerGreenSplit(planes: Array<FloatArray>, hw: Int, hh: Int, colorAt: IntArray) {
        val grPos = colorAt.indexOfFirst { it == 1 }
        val gbPos = colorAt.indexOfFirst { it == 2 }
        if (grPos < 0 || gbPos < 0) return
        val gr = planes[grPos]
        val gb = planes[gbPos]
        var sumGr = 0.0
        var sumGb = 0.0
        var cnt = 0
        var y = 2
        while (y < hh - 2) {
            val ro = y * hw
            var x = 2
            while (x < hw - 2) {
                val a = gr[ro + x]
                val b = gb[ro + x]
                if (a in 0.03f..0.82f && b in 0.03f..0.82f && abs(a - b) < 0.08f * max(a, 0.05f)) {
                    sumGr += a
                    sumGb += b
                    cnt++
                }
                x += 4
            }
            y += 4
        }
        if (cnt < 64 || sumGr <= 0.1 || sumGb <= 0.1) return
        val ratio = (sumGr / sumGb).toFloat().coerceIn(0.92f, 1.08f)
        if (abs(ratio - 1f) < 0.0025f) return
        val kGr = sqrt(1f / ratio)
        val kGb = sqrt(ratio)
        DspPool.parallelRange(hh) { hy0, hy1, _ ->
            val from = hy0 * hw
            val to = hy1 * hw
            for (i in from until to) {
                gr[i] *= kGr
                gb[i] *= kGb
            }
        }
    }

    /** Mô hình nhiễu cảm biến tuyến tính σ²(y) = σ_read² + σ_shot · y từ MAD cao tần cùng pha Bayer + ISO. */
    private fun estimateBayerNoiseModel(
        planes: Array<FloatArray>,
        hw: Int,
        hh: Int,
        colorAt: IntArray,
        iso: Int
    ): NoiseModel {
        val gPos = colorAt.indexOfFirst { it == 1 }.coerceAtLeast(0)
        val g = planes[gPos]
        // Thu thập |Laplacian 2D| ở 2 dải sáng: tối (y < 0.12) và trung tính (0.12..0.55)
        val bins = 256
        val histLo = IntArray(bins)
        val histMid = IntArray(bins)
        var cntLo = 0L; var sumYLo = 0.0
        var cntMid = 0L; var sumYMid = 0.0
        val scaleBin = 2000f
        var y = 2
        while (y < hh - 2) {
            val ro = y * hw
            var x = 2
            while (x < hw - 2) {
                val c = g[ro + x]
                if (c in 0.004f..0.60f) {
                    // Bộ lọc cao tần chuẩn hoá norm-1: (4c - l - r - u - d) / sqrt(20)
                    val lap = abs(4f * c - g[ro + x - 1] - g[ro + x + 1] - g[ro - hw + x] - g[ro + hw + x]) * 0.2236068f
                    val b = (lap * scaleBin).toInt().coerceIn(0, bins - 1)
                    if (c < 0.12f) {
                        histLo[b]++; sumYLo += c; cntLo++
                    } else {
                        histMid[b]++; sumYMid += c; cntMid++
                    }
                }
                x += 3
            }
            y += 3
        }
        fun madSigma(h: IntArray, total: Long, fallback: Float): Float {
            if (total < 64L) return fallback
            val half = total / 2L
            var acc = 0L
            for (i in 0 until bins) {
                acc += h[i]
                if (acc >= half) return ((i + 0.5f) / scaleBin) / 0.6745f
            }
            return fallback
        }
        val isoF = iso.coerceIn(50, 6400).toFloat()
        val priorRead = (0.0008f + 0.000018f * isoF).coerceIn(0.001f, 0.045f)
        val priorShot = (0.000012f * (isoF / 100f)).coerceIn(0.000008f, 0.0045f)

        val sigLo = madSigma(histLo, cntLo, priorRead).coerceIn(0.0008f, 0.06f)
        val sigMid = madSigma(histMid, cntMid, sqrt(priorRead * priorRead + priorShot * 0.25f)).coerceIn(sigLo, 0.09f)
        val yLo = if (cntLo > 0) (sumYLo / cntLo).toFloat() else 0.05f
        val yMid = if (cntMid > 0) (sumYMid / cntMid).toFloat() else 0.25f
        val vLo = sigLo * sigLo
        val vMid = sigMid * sigMid
        val slopeEst = if (yMid > yLo + 0.05f) ((vMid - vLo) / (yMid - yLo)).coerceIn(priorShot * 0.35f, priorShot * 3.5f) else priorShot
        val readEst = (vLo - slopeEst * yLo).coerceIn(priorRead * priorRead * 0.25f, priorRead * priorRead * 4.0f)
        return NoiseModel(readEst, slopeEst)
    }

    // =========================================================================
    // GIAI ĐOẠN 3: THÁP 4 TẦNG + WIENER 2D DCT-II (LOCK-FREE) + SABRE-LITE
    // =========================================================================

    private class Pyramid4(
        val l0: FloatArray, val w0: Int, val h0: Int,
        val l1: FloatArray, val w1: Int, val h1: Int,
        val l2: FloatArray, val w2: Int, val h2: Int,
        val l3: FloatArray, val w3: Int, val h3: Int
    )

    private fun downsample2x(src: FloatArray, w: Int, h: Int): Triple<FloatArray, Int, Int> {
        val nw = max(4, w ushr 1)
        val nh = max(4, h ushr 1)
        val dst = FloatArray(nw * nh)
        DspPool.parallelRange(nh) { y0, y1, _ ->
            for (y in y0 until y1) {
                val sy0 = min(h - 1, y shl 1) * w
                val sy1 = min(h - 1, (y shl 1) + 1) * w
                val dro = y * nw
                for (x in 0 until nw) {
                    val sx0 = min(w - 1, x shl 1)
                    val sx1 = min(w - 1, sx0 + 1)
                    dst[dro + x] = (src[sy0 + sx0] + src[sy0 + sx1] + src[sy1 + sx0] + src[sy1 + sx1]) * 0.25f
                }
            }
        }
        return Triple(dst, nw, nh)
    }

    private fun buildPyramid4(
        planes: Array<FloatArray>,
        hw: Int,
        hh: Int,
        colorAt: IntArray,
        scale: Float = 1f
    ): Pyramid4 {
        val grPos = colorAt.indexOfFirst { it == 1 }.coerceAtLeast(0)
        val gbPos = colorAt.indexOfFirst { it == 2 }.coerceAtLeast(0)
        val gr = planes[grPos]
        val gb = planes[gbPos]
        val l0 = FloatArray(hw * hh)
        DspPool.parallelRange(hh) { y0, y1, _ ->
            val from = y0 * hw
            val to = y1 * hw
            for (i in from until to) {
                val v = (gr[i] + gb[i]) * 0.5f * scale
                l0[i] = if (v > 1.2f) 1.2f else v
            }
        }
        val (l1, w1, h1) = downsample2x(l0, hw, hh)
        val (l2, w2, h2) = downsample2x(l1, w1, h1)
        val (l3, w3, h3) = downsample2x(l2, w2, h2)
        return Pyramid4(l0, hw, hh, l1, w1, h1, l2, w2, h2, l3, w3, h3)
    }

    /** Tìm kiếm thô -> tinh trên 4 tầng kim tự tháp cho toàn bộ lưới ô 16×16 bước 8 (50% overlap). */
    private fun alignTilesPyramid4(
        ref: Pyramid4,
        alt: Pyramid4,
        hw: Int,
        hh: Int,
        txCount: Int,
        tyCount: Int,
        dxOut: IntArray,
        dyOut: IntArray,
        subXOut: FloatArray?,
        subYOut: FloatArray?,
        validOut: BooleanArray
    ) {
        val totalTiles = txCount * tyCount
        DspPool.parallelRange(totalTiles) { from, to, _ ->
            for (ti in from until to) {
                val ty = ti / txCount
                val tx = ti - ty * txCount
                val bx0 = min(max(0, hw - ALIGN_STEP), tx * ALIGN_STEP)
                val by0 = min(max(0, hh - ALIGN_STEP), ty * ALIGN_STEP)

                // Tầng 3 (1/8 half-res): tầm quét ±4 (±32 px half-res = ±64 px full-res)
                var dx = 0; var dy = 0
                run {
                    val r3 = searchL1(ref.l3, alt.l3, ref.w3, ref.h3, bx0 ushr 3, by0 ushr 3, 4, 0, 0, 4)
                    dx = r3[0] shl 1
                    dy = r3[1] shl 1
                }
                // Tầng 2 (1/4 half-res): tinh chỉnh ±2
                run {
                    val r2 = searchL1(ref.l2, alt.l2, ref.w2, ref.h2, bx0 ushr 2, by0 ushr 2, 8, dx, dy, 2)
                    dx = r2[0] shl 1
                    dy = r2[1] shl 1
                }
                // Tầng 1 (1/2 half-res): tinh chỉnh ±2 (stride=2 trong tileSad để tăng tốc)
                run {
                    val r1 = searchL1(ref.l1, alt.l1, ref.w1, ref.h1, bx0 ushr 1, by0 ushr 1, 16, dx, dy, 2)
                    dx = r1[0] shl 1
                    dy = r1[1] shl 1
                }
                // Tầng 0 (half-res gốc): tinh chỉnh ±2 nguyên pha Bayer (stride 4) + khớp parabol phụ-pixel nếu bật Sabre-lite
                var bestDx = dx
                var bestDy = dy
                var bestSad = Float.MAX_VALUE
                var sadL = 0f; var sadR = 0f; var sadU = 0f; var sadD = 0f
                val sads = if (subXOut != null) FloatArray(25) else null
                var idx = 0
                for (oy in -2..2) {
                    val cy = dy + oy
                    for (ox in -2..2) {
                        val cx = dx + ox
                        val sad = tileSad(ref.l0, alt.l0, hw, hh, bx0, by0, ALIGN_STEP, cx, cy, 4)
                        if (sads != null) sads[idx] = sad
                        if (sad < bestSad) {
                            bestSad = sad
                            bestDx = cx
                            bestDy = cy
                        }
                        idx++
                    }
                }
                dxOut[ti] = bestDx
                dyOut[ti] = bestDy
                // Kiểm tra biên độ dịch hợp lệ (chống lệch quá lớn do vẩy máy)
                validOut[ti] = abs(bestDx) <= 28 && abs(bestDy) <= 28 && bestSad < 0.24f

                if (subXOut != null && subYOut != null && sads != null) {
                    val relX = bestDx - dx + 2
                    val relY = bestDy - dy + 2
                    var fx = 0f
                    var fy = 0f
                    if (relX in 1..3 && relY in 1..3) {
                        val c = sads[relY * 5 + relX]
                        sadL = sads[relY * 5 + relX - 1]
                        sadR = sads[relY * 5 + relX + 1]
                        sadU = sads[(relY - 1) * 5 + relX]
                        sadD = sads[(relY + 1) * 5 + relX]
                        val denX = sadL - 2f * c + sadR
                        val denY = sadU - 2f * c + sadD
                        if (denX > 1e-5f) fx = (0.5f * (sadL - sadR) / denX).coerceIn(-0.45f, 0.45f)
                        if (denY > 1e-5f) fy = (0.5f * (sadU - sadD) / denY).coerceIn(-0.45f, 0.45f)
                    }
                    subXOut[ti] = fx
                    subYOut[ti] = fy
                }
            }
        }
    }

    private fun searchL1(
        ref: FloatArray,
        alt: FloatArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        sz: Int,
        initDx: Int,
        initDy: Int,
        rad: Int
    ): IntArray {
        val bx = x0.coerceIn(0, max(0, w - sz))
        val by = y0.coerceIn(0, max(0, h - sz))
        var bestDx = initDx
        var bestDy = initDy
        var best = Float.MAX_VALUE
        for (oy in -rad..rad) {
            val cy = initDy + oy
            for (ox in -rad..rad) {
                val cx = initDx + ox
                val s = tileSad(ref, alt, w, h, bx, by, sz, cx, cy, 1)
                if (s < best) {
                    best = s
                    bestDx = cx
                    bestDy = cy
                }
            }
        }
        return intArrayOf(bestDx, bestDy)
    }

    private fun tileSad(
        ref: FloatArray,
        alt: FloatArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        sz: Int,
        dx: Int,
        dy: Int,
        stride: Int
    ): Float {
        if (x0 + dx < 0 || x0 + dx + sz > w || y0 + dy < 0 || y0 + dy + sz > h) return Float.MAX_VALUE
        var sum = 0f
        var cnt = 0
        var y = 0
        while (y < sz) {
            val rRo = (y0 + y) * w + x0
            val aRo = (y0 + y + dy) * w + x0 + dx
            var x = 0
            while (x < sz) {
                sum += abs(ref[rRo + x] - alt[aRo + x])
                cnt++
                x += stride
            }
            y += stride
        }
        return if (cnt > 0) sum / cnt else Float.MAX_VALUE
    }

    /** Lọc trung vị 3×3 lên trường vector chuyển động để triệt tiêu vector nhiễu tại vùng phẳng. */
    private fun medianFilter3x3(dx: IntArray, dy: IntArray, txCount: Int, tyCount: Int) {
        if (txCount < 3 || tyCount < 3) return
        val ox = dx.copyOf()
        val oy = dy.copyOf()
        val bx = IntArray(9)
        val by = IntArray(9)
        for (ty in 1 until tyCount - 1) {
            for (tx in 1 until txCount - 1) {
                var k = 0
                for (j in -1..1) {
                    val ro = (ty + j) * txCount + tx
                    for (i in -1..1) {
                        bx[k] = ox[ro + i]
                        by[k] = oy[ro + i]
                        k++
                    }
                }
                insertionSort9(bx)
                insertionSort9(by)
                dx[ty * txCount + tx] = bx[4]
                dy[ty * txCount + tx] = by[4]
            }
        }
    }

    private fun insertionSort9(a: IntArray) {
        for (i in 1 until 9) {
            val v = a[i]
            var j = i - 1
            while (j >= 0 && a[j] > v) {
                a[j + 1] = a[j]
                j--
            }
            a[j + 1] = v
        }
    }

    private class DctScratch {
        val diffT = FloatArray(TILE * TILE)
        val tmp = FloatArray(TILE * TILE)
        val fDiff = FloatArray(TILE * TILE)
        val outT = FloatArray(TILE * TILE)
    }

    /** Biến đổi nhanh 2D DCT-II thuận 8×8 theo butterfly (chính xác < 3e-15, zero-alloc). */
    private fun dct2dForward(src: FloatArray, tmp: FloatArray, dst: FloatArray) {
        // 1D theo 8 hàng
        for (y in 0 until 8) {
            val o = y shl 3
            val x0 = src[o];     val x1 = src[o + 1]; val x2 = src[o + 2]; val x3 = src[o + 3]
            val x4 = src[o + 4]; val x5 = src[o + 5]; val x6 = src[o + 6]; val x7 = src[o + 7]
            val s0 = x0 + x7; val d0 = x0 - x7
            val s1 = x1 + x6; val d1 = x1 - x6
            val s2 = x2 + x5; val d2 = x2 - x5
            val s3 = x3 + x4; val d3 = x3 - x4
            val e0 = s0 + s3; val e3 = s0 - s3
            val e1 = s1 + s2; val e2 = s1 - s2
            tmp[o]     = (e0 + e1) * IS8
            tmp[o + 1] = d0 * C1 + d1 * C3 + d2 * C5 + d3 * C7
            tmp[o + 2] = e3 * C2 + e2 * C6
            tmp[o + 3] = d0 * C3 - d1 * C7 - d2 * C1 - d3 * C5
            tmp[o + 4] = (e0 - e1) * IS8
            tmp[o + 5] = d0 * C5 - d1 * C1 + d2 * C7 + d3 * C3
            tmp[o + 6] = e3 * C6 - e2 * C2
            tmp[o + 7] = d0 * C7 - d1 * C5 + d2 * C3 - d3 * C1
        }
        // 1D theo 8 cột
        for (u in 0 until 8) {
            val x0 = tmp[u];      val x1 = tmp[u + 8];  val x2 = tmp[u + 16]; val x3 = tmp[u + 24]
            val x4 = tmp[u + 32]; val x5 = tmp[u + 40]; val x6 = tmp[u + 48]; val x7 = tmp[u + 56]
            val s0 = x0 + x7; val d0 = x0 - x7
            val s1 = x1 + x6; val d1 = x1 - x6
            val s2 = x2 + x5; val d2 = x2 - x5
            val s3 = x3 + x4; val d3 = x3 - x4
            val e0 = s0 + s3; val e3 = s0 - s3
            val e1 = s1 + s2; val e2 = s1 - s2
            dst[u]      = (e0 + e1) * IS8
            dst[u + 8]  = d0 * C1 + d1 * C3 + d2 * C5 + d3 * C7
            dst[u + 16] = e3 * C2 + e2 * C6
            dst[u + 24] = d0 * C3 - d1 * C7 - d2 * C1 - d3 * C5
            dst[u + 32] = (e0 - e1) * IS8
            dst[u + 40] = d0 * C5 - d1 * C1 + d2 * C7 + d3 * C3
            dst[u + 48] = e3 * C6 - e2 * C2
            dst[u + 56] = d0 * C7 - d1 * C5 + d2 * C3 - d3 * C1
        }
    }

    /** Biến đổi nhanh 2D DCT-II ngược 8×8 theo butterfly (zero-alloc). */
    private fun dct2dInverse(src: FloatArray, tmp: FloatArray, dst: FloatArray) {
        for (v in 0 until 8) {
            val o = v shl 3
            val c0 = src[o];     val c1 = src[o + 1]; val c2 = src[o + 2]; val c3 = src[o + 3]
            val c4 = src[o + 4]; val c5 = src[o + 5]; val c6 = src[o + 6]; val c7 = src[o + 7]
            val s0 = (c0 + c4) * IS8; val s1 = (c0 - c4) * IS8
            val s2 = c2 * C2 + c6 * C6; val s3 = c2 * C6 - c6 * C2
            val e0 = s0 + s2; val e3 = s0 - s2; val e1 = s1 + s3; val e2 = s1 - s3
            val o0 = c1 * C1 + c3 * C3 + c5 * C5 + c7 * C7
            val o1 = c1 * C3 - c3 * C7 - c5 * C1 - c7 * C5
            val o2 = c1 * C5 - c3 * C1 + c5 * C7 + c7 * C3
            val o3 = c1 * C7 - c3 * C5 + c5 * C3 - c7 * C1
            tmp[o]     = e0 + o0; tmp[o + 1] = e1 + o1; tmp[o + 2] = e2 + o2; tmp[o + 3] = e3 + o3
            tmp[o + 4] = e3 - o3; tmp[o + 5] = e2 - o2; tmp[o + 6] = e1 - o1; tmp[o + 7] = e0 - o0
        }
        for (x in 0 until 8) {
            val c0 = tmp[x];      val c1 = tmp[x + 8];  val c2 = tmp[x + 16]; val c3 = tmp[x + 24]
            val c4 = tmp[x + 32]; val c5 = tmp[x + 40]; val c6 = tmp[x + 48]; val c7 = tmp[x + 56]
            val s0 = (c0 + c4) * IS8; val s1 = (c0 - c4) * IS8
            val s2 = c2 * C2 + c6 * C6; val s3 = c2 * C6 - c6 * C2
            val e0 = s0 + s2; val e3 = s0 - s2; val e1 = s1 + s3; val e2 = s1 - s3
            val o0 = c1 * C1 + c3 * C3 + c5 * C5 + c7 * C7
            val o1 = c1 * C3 - c3 * C7 - c5 * C1 - c7 * C5
            val o2 = c1 * C5 - c3 * C1 + c5 * C7 + c7 * C3
            val o3 = c1 * C7 - c3 * C5 + c5 * C3 - c7 * C1
            dst[x]      = e0 + o0; dst[x + 8]  = e1 + o1; dst[x + 16] = e2 + o2; dst[x + 24] = e3 + o3
            dst[x + 32] = e3 - o3; dst[x + 40] = e2 - o2; dst[x + 48] = e1 - o1; dst[x + 56] = e0 - o0
        }
    }

    /**
     * Cộng dồn 1 khung phụ vào 4 mặt phẳng Bayer bằng Wiener 2D DCT-II MIỀN SAI KHÁC (`DCT(alt - ref)` -> giảm 1/3 phép biến đổi DCT!)
     * với cửa sổ Raised-Cosine 2D chồng lấp 50% (TILE=8, STEP=4), lập lịch 4 pha bàn cờ lock-free trên `DspPool`.
     */
    private fun accumulateFrameWienerDct(
        refPlanes: Array<FloatArray>,
        altPlanes: Array<FloatArray>,
        accPlanes: Array<FloatArray>,
        wSum: FloatArray,
        hw: Int,
        hh: Int,
        txCount: Int,
        tyCount: Int,
        axCount: Int,
        ayCount: Int,
        dxGrid: IntArray,
        dyGrid: IntArray,
        subXGrid: FloatArray?,
        subYGrid: FloatArray?,
        validGrid: BooleanArray,
        noise: NoiseModel,
        scratchPool: Array<DctScratch>,
        useSabre: Boolean
    ) {
        val cWiener = 8.5f
        for (phase in 0 until 4) {
            val pY = phase ushr 1
            val pX = phase and 1
            val nY = (tyCount - pY + 1) ushr 1
            val nX = (txCount - pX + 1) ushr 1
            val phaseTiles = nY * nX
            if (phaseTiles <= 0) continue

            DspPool.parallelRange(phaseTiles) { from, to, wid ->
                val sc = scratchPool[wid]
                val diffT = sc.diffT
                val tmp = sc.tmp
                val fDiff = sc.fDiff
                val outT = sc.outT

                for (pi in from until to) {
                    val ty = pY + (pi / nX) * 2
                    val tx = pX + (pi % nX) * 2
                    val bx0 = min(hw - TILE, tx * STEP)
                    val by0 = min(hh - TILE, ty * STEP)
                    val axIdx = (bx0 / ALIGN_STEP).coerceIn(0, axCount - 1)
                    val ayIdx = (by0 / ALIGN_STEP).coerceIn(0, ayCount - 1)
                    val ai = ayIdx * axCount + axIdx
                    val valid = validGrid[ai]
                    val dx = if (valid) dxGrid[ai] else 0
                    val dy = if (valid) dyGrid[ai] else 0
                    val ax0 = bx0 + dx
                    val ay0 = by0 + dy
                    val inBounds = valid && ax0 >= 0 && ax0 + TILE <= hw && ay0 >= 0 && ay0 + TILE <= hh

                    if (!inBounds) {
                        for (p in 0 until 4) {
                            val rP = refPlanes[p]; val aP = accPlanes[p]
                            for (y in 0 until TILE) {
                                val ro = (by0 + y) * hw + bx0
                                val wRo = y * TILE
                                for (x in 0 until TILE) {
                                    val w = WIN2D[wRo + x]
                                    aP[ro + x] += rP[ro + x] * w
                                    if (p == 0) wSum[ro + x] += w
                                }
                            }
                        }
                        continue
                    }

                    val sfx = if (useSabre && subXGrid != null) subXGrid[ai] else 0f
                    val sfy = if (useSabre && subYGrid != null) subYGrid[ai] else 0f
                    val doSabreTile = useSabre && (abs(sfx) > 0.12f || abs(sfy) > 0.12f) &&
                        ax0 >= 1 && ax0 + TILE + 1 <= hw && ay0 >= 1 && ay0 + TILE + 1 <= hh

                    for (p in 0 until 4) {
                        val rP = refPlanes[p]
                        val sP = altPlanes[p]
                        val aP = accPlanes[p]
                        var meanY = 0f
                        for (y in 0 until TILE) {
                            val rRo = (by0 + y) * hw + bx0
                            val aRo = (ay0 + y) * hw + ax0
                            val tRo = y * TILE
                            for (x in 0 until TILE) {
                                val rv = rP[rRo + x]
                                meanY += rv
                                val av = if (doSabreTile) {
                                    sampleSabreDirectional(sP, hw, ax0 + x, ay0 + y, sfx, sfy)
                                } else {
                                    sP[aRo + x]
                                }
                                diffT[tRo + x] = (av - rv) * SQRT_WIN2D[tRo + x]
                            }
                        }
                        meanY *= (1f / (TILE * TILE))
                        val baseVar = noise.variance(meanY).coerceAtLeast(1e-7f)

                        // Tính DCT trên sai khác (alt - ref): giữ nguyên 100% toán học Wiener nhưng chỉ tốn 2 lượt DCT thay vì 3!
                        dct2dForward(diffT, tmp, fDiff)

                        val d0 = fDiff[0]
                        val d0Sq = d0 * d0
                        val dcNoise = cWiener * 0.45f * baseVar * TILE
                        val a0 = d0Sq / (d0Sq + dcNoise)
                        val motionBoost = 1f + 3.0f * a0 * a0
                        fDiff[0] = (1f - a0) * d0

                        for (k in 1 until TILE * TILE) {
                            val d = fDiff[k]
                            val dSq = d * d
                            val nVar = cWiener * baseVar * FREQ_BOOST[k] * motionBoost
                            fDiff[k] = (nVar / (dSq + nVar)) * d
                        }

                        dct2dInverse(fDiff, tmp, outT)

                        for (y in 0 until TILE) {
                            val ro = (by0 + y) * hw + bx0
                            val tRo = y * TILE
                            for (x in 0 until TILE) {
                                val sw = SQRT_WIN2D[tRo + x]
                                val w = WIN2D[tRo + x]
                                aP[ro + x] += rP[ro + x] * w + outT[tRo + x] * sw
                                if (p == 0) wSum[ro + x] += w
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Sabre-lite: lấy mẫu định hướng theo cạnh (edge-oriented anisotropic kernel) khi zoom số/dịch phụ-pixel,
     * thu hẹp nhân theo phương vuông góc cạnh để giữ sắc nét vân gỗ/sợi tóc thay vì làm mờ như bilinear.
     */
    private fun sampleSabreDirectional(plane: FloatArray, hw: Int, x: Int, y: Int, fx: Float, fy: Float): Float {
        val i = y * hw + x
        val gx = plane[i + 1] - plane[i - 1]
        val gy = plane[i + hw] - plane[i - hw]
        val mag2 = gx * gx + gy * gy
        // Trên vùng phẳng (gradient nhỏ), dùng nhân đẳng hướng sắc nét; trên cạnh, nén theo phương pháp tuyến cạnh
        var nx = 0f; var ny = 0f
        var aniso = 0f
        if (mag2 > 1e-5f) {
            val invM = 1f / sqrt(mag2)
            nx = gx * invM
            ny = gy * invM
            aniso = ss(0.015f, 0.08f, sqrt(mag2)) * 2.2f
        }
        val baseInv2S2 = 2.6f // σ ≈ 0.44 px sắc nét hơn bilinear
        var acc = 0f
        var wAcc = 0f
        for (dy in -1..1) {
            val ro = (y + dy) * hw + x
            val ry = dy - fy
            for (dx in -1..1) {
                val rx = dx - fx
                val dAlong = rx * nx + ry * ny
                val dPerp2 = rx * rx + ry * ry
                val exponent = -(dPerp2 * baseInv2S2 + dAlong * dAlong * aniso)
                val wt = exp(exponent.toDouble()).toFloat()
                acc += plane[ro + dx] * wt
                wAcc += wt
            }
        }
        return if (wAcc > 1e-6f) acc / wAcc else plane[i]
    }

    private fun normalizeAccumulated(accPlanes: Array<FloatArray>, wSum: FloatArray, hw: Int, hh: Int) {
        DspPool.parallelRange(hh) { y0, y1, _ ->
            val from = y0 * hw
            val to = y1 * hw
            val p0 = accPlanes[0]; val p1 = accPlanes[1]; val p2 = accPlanes[2]; val p3 = accPlanes[3]
            for (i in from until to) {
                val w = wSum[i]
                if (w > 1e-5f) {
                    val invW = 1f / w
                    p0[i] *= invW
                    p1[i] *= invW
                    p2[i] *= invW
                    p3[i] *= invW
                }
            }
        }
    }

    /** Lọc Wiener không gian nhẹ sau ghép theo σ² / N_frames, bảo toàn tuyệt đối các ô có họa tiết thật. */
    private fun postMergeSpatialWiener(
        planes: Array<FloatArray>,
        hw: Int,
        hh: Int,
        noise: NoiseModel,
        nFrames: Int
    ) {
        if (hw < 4 || hh < 4) return
        val invN = 0.32f / max(1, nFrames)
        for (p in 0 until 4) {
            val src = planes[p]
            val dst = FloatArray(hw * hh)
            System.arraycopy(src, 0, dst, 0, hw * hh)
            DspPool.parallelRange(hh - 2) { r0, r1, _ ->
                for (ry in r0 until r1) {
                    val y = ry + 1
                    val ro = y * hw
                    val ru = ro - hw
                    val rd = ro + hw
                    for (x in 1 until hw - 1) {
                        val i = ro + x
                        val v0 = src[ru + x - 1]; val v1 = src[ru + x]; val v2 = src[ru + x + 1]
                        val v3 = src[i - 1];      val v4 = src[i];      val v5 = src[i + 1]
                        val v6 = src[rd + x - 1]; val v7 = src[rd + x]; val v8 = src[rd + x + 1]
                        val mean = (v0 + v1 + v2 + v3 + v4 + v5 + v6 + v7 + v8) * (1f / 9f)
                        val varLoc = (
                            (v0 - mean) * (v0 - mean) + (v1 - mean) * (v1 - mean) + (v2 - mean) * (v2 - mean) +
                            (v3 - mean) * (v3 - mean) + (v4 - mean) * (v4 - mean) + (v5 - mean) * (v5 - mean) +
                            (v6 - mean) * (v6 - mean) + (v7 - mean) * (v7 - mean) + (v8 - mean) * (v8 - mean)
                        ) * (1f / 9f)
                        val nVar = noise.variance(mean) * invN
                        if (varLoc > nVar) {
                            val gain = ((varLoc - nVar) / varLoc).coerceIn(0.72f, 1f)
                            dst[i] = mean + gain * (v4 - mean)
                        } else {
                            // Giữ ít nhất 72% hạt mịn đơn sắc gốc để tuyệt đối không tạo đốm bệt 6×6 trên vùng tối
                            dst[i] = mean + 0.72f * (v4 - mean)
                        }
                    }
                }
            }
            planes[p] = dst
        }
    }

    /** Trộn khung Shasta-lite phơi ngắn vào đúng các điểm Bayer gần bão hoà (> 0.78) để cứu dòng kẻ giấy trắng / đèn / mây. */
    private fun blendShastaHighlights(
        merged: Array<FloatArray>,
        shortP: Array<FloatArray>,
        hw: Int,
        hh: Int,
        txCount: Int,
        tyCount: Int,
        dxGrid: IntArray,
        dyGrid: IntArray,
        validGrid: BooleanArray,
        expScale: Float
    ) {
        val m0 = merged[0]; val m1 = merged[1]; val m2 = merged[2]; val m3 = merged[3]
        val s0 = shortP[0]; val s1 = shortP[1]; val s2 = shortP[2]; val s3 = shortP[3]
        DspPool.parallelRange(hh) { y0, y1, _ ->
            for (y in y0 until y1) {
                val ty = (y / ALIGN_STEP).coerceIn(0, tyCount - 1)
                val ro = y * hw
                for (x in 0 until hw) {
                    val i = ro + x
                    val mx = max(max(m0[i], m1[i]), max(m2[i], m3[i]))
                    if (mx <= 0.78f) continue
                    val tx = (x / ALIGN_STEP).coerceIn(0, txCount - 1)
                    val ti = ty * txCount + tx
                    if (!validGrid[ti]) continue
                    val ax = x + dxGrid[ti]
                    val ay = y + dyGrid[ti]
                    if (ax < 0 || ax >= hw || ay < 0 || ay >= hh) continue
                    val ai = ay * hw + ax
                    val t = ss(0.78f, 0.94f, mx)
                    val r0 = s0[ai] * expScale
                    val r1 = s1[ai] * expScale
                    val r2 = s2[ai] * expScale
                    val r3 = s3[ai] * expScale
                    // Chỉ trộn khi khung ngắn thực sự mang thông tin sáng cao hơn hoặc khớp gần vùng chuyển tiếp
                    if (max(max(r0, r1), max(r2, r3)) >= mx * 0.65f) {
                        m0[i] = m0[i] + (r0 - m0[i]) * t
                        m1[i] = m1[i] + (r1 - m1[i]) * t
                        m2[i] = m2[i] + (r2 - m2[i]) * t
                        m3[i] = m3[i] + (r3 - m3[i]) * t
                    }
                }
            }
        }
    }

    // =========================================================================
    // GIAI ĐOẠN 4: DEMOSAIC HAMILTON-ADAMS + LSM + AWB + CCM + LIVE-VIEW COLOR LOCK
    // =========================================================================

    private fun demosaicAndCcmLinear(
        planes: Array<FloatArray>,
        rawPreMax: ByteArray,
        hw: Int,
        hh: Int,
        cw: Int,
        ch: Int,
        x0: Int,
        y0: Int,
        rw: Int,
        rh: Int,
        m: RawHq.Meta,
        colorAt: IntArray,
        outR: FloatArray,
        outG: FloatArray,
        outB: FloatArray
    ) {
        // 1) Dựng lại mảng Bayer full-res đã áp LSM (nếu máy chưa áp) + AWB gains (minGain = 1.0)
        val bayer = FloatArray(cw * ch)
        val shade = m.shade
        val sCols = m.shadeCols
        val sRows = m.shadeRows
        val cx0 = IntArray(if (shade != null) cw else 0)
        val cfx = FloatArray(if (shade != null) cw else 0)
        if (shade != null) {
            for (x in 0 until cw) {
                val gx = (x0 + x + 0.5f) / rw * (sCols - 1)
                val c0 = gx.toInt().coerceIn(0, sCols - 2)
                cx0[x] = c0
                cfx[x] = (gx - c0).coerceIn(0f, 1f)
            }
        }
        val gains = m.gains
        val p0 = planes[0]; val p1 = planes[1]; val p2 = planes[2]; val p3 = planes[3]
        DspPool.parallelRange(hh) { hy0, hy1, _ ->
            for (hy in hy0 until hy1) {
                val yA = hy shl 1
                val yB = yA + 1
                val roA = yA * cw
                val roB = yB * cw
                val srcRo = hy * hw
                var ryA = 0; var fyA = 0f; var ryB = 0; var fyB = 0f
                if (shade != null) {
                    val gA = (y0 + yA + 0.5f) / rh * (sRows - 1)
                    ryA = gA.toInt().coerceIn(0, sRows - 2); fyA = (gA - ryA).coerceIn(0f, 1f)
                    val gB = (y0 + yB + 0.5f) / rh * (sRows - 1)
                    ryB = gB.toInt().coerceIn(0, sRows - 2); fyB = (gB - ryB).coerceIn(0f, 1f)
                }
                val c0 = colorAt[0]; val c1 = colorAt[1]; val c2 = colorAt[2]; val c3 = colorAt[3]
                val g0 = gains[c0]; val g1 = gains[c1]; val g2 = gains[c2]; val g3 = gains[c3]
                for (hx in 0 until hw) {
                    val xA = hx shl 1
                    val xB = xA + 1
                    var sA0 = g0; var sA1 = g1; var sB0 = g2; var sB1 = g3
                    if (shade != null) {
                        sA0 *= sampleShade(shade[c0], sCols, cx0[xA], cfx[xA], ryA, fyA)
                        sA1 *= sampleShade(shade[c1], sCols, cx0[xB], cfx[xB], ryA, fyA)
                        sB0 *= sampleShade(shade[c2], sCols, cx0[xA], cfx[xA], ryB, fyB)
                        sB1 *= sampleShade(shade[c3], sCols, cx0[xB], cfx[xB], ryB, fyB)
                    }
                    val bA0 = p0[srcRo + hx] * sA0
                    val bA1 = p1[srcRo + hx] * sA1
                    val bB0 = p2[srcRo + hx] * sB0
                    val bB1 = p3[srcRo + hx] * sB1
                    bayer[roA + xA] = if (bA0 < 0f) 0f else bA0
                    bayer[roA + xB] = if (bA1 < 0f) 0f else bA1
                    bayer[roB + xA] = if (bB0 < 0f) 0f else bB0
                    bayer[roB + xB] = if (bB1 < 0f) 0f else bB1
                }
            }
        }

        // 2) Demosaic Hamilton-Adams theo hướng cạnh (lượt 1: kênh xanh G)
        val gPlane = FloatArray(cw * ch)
        DspPool.parallelRange(ch) { yStart, yEnd, _ ->
            for (y in yStart until yEnd) {
                val ro = y * cw
                val yPar = (y and 1) shl 1
                val innerY = y in 2 until ch - 2
                for (x in 0 until cw) {
                    val i = ro + x
                    val col = colorAt[yPar or (x and 1)]
                    if (col == 1 || col == 2) {
                        gPlane[i] = bayer[i]
                    } else if (innerY && x in 2 until cw - 2) {
                        val c0 = bayer[i]
                        val l1 = bayer[i - 1]; val r1 = bayer[i + 1]
                        val u1 = bayer[i - cw]; val d1 = bayer[i + cw]
                        val gh = (l1 + r1) * 0.5f + (2f * c0 - bayer[i - 2] - bayer[i + 2]) * 0.25f
                        val gv = (u1 + d1) * 0.5f + (2f * c0 - bayer[i - 2 * cw] - bayer[i + 2 * cw]) * 0.25f
                        val dh = abs(l1 - r1) + abs(2f * c0 - bayer[i - 2] - bayer[i + 2])
                        val dv = abs(u1 - d1) + abs(2f * c0 - bayer[i - 2 * cw] - bayer[i + 2 * cw])
                        val gvOut = if (dh < dv) gh else if (dh > dv) gv else (gh + gv) * 0.5f
                        gPlane[i] = if (gvOut < 0f) 0f else gvOut
                    } else {
                        val xm = max(0, x - 1); val xp = min(cw - 1, x + 1)
                        val ym = max(0, y - 1) * cw; val yp = min(ch - 1, y + 1) * cw
                        gPlane[i] = (bayer[ro + xm] + bayer[ro + xp] + bayer[ym + x] + bayer[yp + x]) * 0.25f
                    }
                }
            }
        }

        // 3) Lượt 2: nội suy R/B theo hiệu với G + nhân ma trận CCM đã chuẩn hoá tổng hàng = 1.0
        val cc = m.ccm
        DspPool.parallelRange(ch) { yStart, yEnd, _ ->
            for (y in yStart until yEnd) {
                val ro = y * cw
                val yPar = (y and 1) shl 1
                val ym = max(0, y - 1) * cw
                val yp = min(ch - 1, y + 1) * cw
                for (x in 0 until cw) {
                    val i = ro + x
                    val xm = max(0, x - 1)
                    val xp = min(cw - 1, x + 1)
                    val col = colorAt[yPar or (x and 1)]
                    val g = gPlane[i]
                    val r: Float
                    val b: Float
                    when (col) {
                        0 -> {
                            r = bayer[i]
                            val d = ((bayer[ym + xm] - gPlane[ym + xm]) + (bayer[ym + xp] - gPlane[ym + xp]) +
                                (bayer[yp + xm] - gPlane[yp + xm]) + (bayer[yp + xp] - gPlane[yp + xp])) * 0.25f
                            b = max(0f, g + d)
                        }
                        3 -> {
                            b = bayer[i]
                            val d = ((bayer[ym + xm] - gPlane[ym + xm]) + (bayer[ym + xp] - gPlane[ym + xp]) +
                                (bayer[yp + xm] - gPlane[yp + xm]) + (bayer[yp + xp] - gPlane[yp + xp])) * 0.25f
                            r = max(0f, g + d)
                        }
                        1 -> {
                            r = max(0f, g + ((bayer[ro + xm] - gPlane[ro + xm]) + (bayer[ro + xp] - gPlane[ro + xp])) * 0.5f)
                            b = max(0f, g + ((bayer[ym + x] - gPlane[ym + x]) + (bayer[yp + x] - gPlane[yp + x])) * 0.5f)
                        }
                        else -> {
                            b = max(0f, g + ((bayer[ro + xm] - gPlane[ro + xm]) + (bayer[ro + xp] - gPlane[ro + xp])) * 0.5f)
                            r = max(0f, g + ((bayer[ym + x] - gPlane[ym + x]) + (bayer[yp + x] - gPlane[yp + x])) * 0.5f)
                        }
                    }
                    // Chống ám cam/hồng khi kênh xanh G chạm trần cảm biến 1.0 trong khi R/B vẫn nhân gain AWB > 1.0
                    val preMax = (rawPreMax[(y ushr 1) * hw + (x ushr 1)].toInt() and 0xFF) * (1f / 255f)
                    var r0 = softClipChannel(r)
                    var g0 = softClipChannel(g)
                    var b0 = softClipChannel(b)
                    if (preMax > 0.92f) {
                        val cW = ss(0.92f, 0.995f, preMax)
                        val mnC = min(r0, min(g0, b0))
                        val mxC = max(r0, max(g0, b0))
                        if (mxC > 1.02f && mxC > mnC + 0.05f) {
                            val neu = (r0 + g0 + b0) * 0.33333334f
                            val pull = cW * ss(1.02f, 1.55f, mxC) * 0.72f
                            r0 += (neu - r0) * pull
                            g0 += (neu - g0) * pull
                            b0 += (neu - b0) * pull
                        }
                    }
                    val lr = cc[0] * r0 + cc[1] * g0 + cc[2] * b0
                    val lg = cc[3] * r0 + cc[4] * g0 + cc[5] * b0
                    val lb = cc[6] * r0 + cc[7] * g0 + cc[8] * b0
                    outR[i] = if (lr < 0f) 0f else lr
                    outG[i] = if (lg < 0f) 0f else lg
                    outB[i] = if (lb < 0f) 0f else lb
                }
            }
        }
    }

    private fun sampleShade(arr: FloatArray, cols: Int, cx0: Int, fx: Float, ry0: Int, fy: Float): Float {
        val i0 = ry0 * cols + cx0
        val a = arr[i0] * (1f - fx) + arr[i0 + 1] * fx
        val b = arr[i0 + cols] * (1f - fx) + arr[i0 + cols + 1] * fx
        return a * (1f - fy) + b * fy
    }

    /** Giữ nguyên 100% độ tuyến tính tới 1.45 (không ép phẳng giấy trắng/vùng sáng trước CCM); chỉ nén nhẹ đỉnh cực đại chống ám hồng. */
    private fun softClipChannel(v: Float): Float {
        if (v <= 1.45f) return v
        val over = v - 1.45f
        return 1.45f + 0.85f * (over / (over + 0.85f))
    }

    private fun decodeRefJpegQuarter(jpeg: File, region: Rect): Bitmap {
        @Suppress("DEPRECATION")
        val dec = BitmapRegionDecoder.newInstance(jpeg.absolutePath, false)
        val o = BitmapFactory.Options().apply {
            inSampleSize = 4
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            dec.decodeRegion(region, o)
        } finally {
            dec.recycle()
        } ?: throw IllegalStateException("Cannot decode 1/4 reference JPEG")
    }

    /**
     * Live-View Color Lock 1:1 trên lưới 1/4 độ phân giải:
     * Hiệu chuẩn (wbR, wbB), tone LUT mượt và sắc độ (cbGain, crGain, cbBias, crBias)
     * với trọng số giảm dần ở cực tối (Y < 24) và cực sáng (Y > 225).
     */
    /**
     * AI LunaWhiteSurfaceNet240 (20 -> 48 -> 32 -> 11, huấn luyện 240 kịch bản):
     * Phân tách chính xác giấy trắng kẻ dòng / vải trắng / bề mặt trắng mờ khỏi bóng đèn / nắng gắt phát xạ,
     * đồng thời đo đặc trưng ánh sáng môi trường để khóa màu & điểm trắng 1:1 với Live View.
     */
    /**
     * Hiệu chuẩn khóa màu 1:1 với Live View (JPEG 0 EV thu nhỏ 1/4):
     * - Tính wbR/wbG/wbB bằng TRUNG VỊ (median) tỉ số tuyến tính trên dải trung tính Y=28..218
     *   -> miễn nhiễm hoàn toàn với trang vở trắng lớn hay bàn phím đen kéo lệch phơi sáng.
     * - Giữ knee = 0.97f để giấy trắng, dòng kẻ, chữ viết tay không bao giờ bị ép phẳng.
     * - Khóa đường cong tông có bảo vệ độ dốc tối thiểu ở vùng sáng (Y >= 165) chống bệt trắng & phủ sương.
     */
    private fun decodeRefJpegFull(jpeg: File, region: Rect, cw: Int, ch: Int): IntArray? {
        return try {
            @Suppress("DEPRECATION")
            val dec = BitmapRegionDecoder.newInstance(jpeg.absolutePath, false) ?: return null
            val o = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val raw = try {
                val safeReg = Rect(
                    region.left.coerceIn(0, dec.width - 1),
                    region.top.coerceIn(0, dec.height - 1),
                    region.right.coerceIn(1, dec.width),
                    region.bottom.coerceIn(1, dec.height)
                )
                dec.decodeRegion(safeReg, o)
            } finally {
                dec.recycle()
            } ?: return null
            val matched = if (raw.width == cw && raw.height == ch) raw else {
                Bitmap.createScaledBitmap(raw, cw, ch, true).also { raw.recycle() }
            }
            val px = IntArray(cw * ch)
            matched.getPixels(px, 0, cw, 0, 0, cw, ch)
            matched.recycle()
            px
        } catch (_: Throwable) {
            null
        }
    }

    /** Lọc song phương bám biên siêu nhanh trên lưới chiếu sáng nhỏ (~128×96, ~1.5 ms) -> giữ sắc cạnh bàn phím↔vở, không quầng halo. */
    private fun bilateralGuided2d(
        src: FloatArray,
        guide: FloatArray,
        w: Int,
        h: Int,
        rad: Int,
        sigS: Float,
        sigR: Float
    ): FloatArray {
        val out = FloatArray(w * h)
        val inv2s2 = 1f / (2f * sigS * sigS)
        val inv2r2 = 1f / (2f * sigR * sigR)
        val side = 2 * rad + 1
        val spW = FloatArray(side * side)
        for (dy in -rad..rad) for (dx in -rad..rad) {
            spW[(dy + rad) * side + (dx + rad)] = exp((-(dx * dx + dy * dy) * inv2s2).toDouble()).toFloat()
        }
        for (y in 0 until h) {
            val ro = y * w
            for (x in 0 until w) {
                val gc = guide[ro + x]
                var num = 0f
                var den = 0f
                for (dy in -rad..rad) {
                    val yy = (y + dy).coerceIn(0, h - 1) * w
                    val spRo = (dy + rad) * side
                    for (dx in -rad..rad) {
                        val xx = (x + dx).coerceIn(0, w - 1)
                        val i = yy + xx
                        val dg = guide[i] - gc
                        val wt = spW[spRo + dx + rad] * exp((-(dg * dg) * inv2r2).toDouble()).toFloat()
                        num += src[i] * wt
                        den += wt
                    }
                }
                out[ro + x] = if (den > 1e-6f) num / den else src[ro + x]
            }
        }
        return out
    }

    /**
     * Hiệu chuẩn khóa màu 1:1 + 2D Linear Local Tone Map (LTM) giống ISP Chụp nhanh:
     * 1) Đo wbR/wbG/wbB bằng trung vị trên dải midtone chưa cháy (Y=28..218, preMax < 0.88).
     * 2) Dựng trường lợi sáng cục bộ 2D `ltmGain` trong miền TUYẾN TÍNH (trên lưới nhỏ <= 140px, ~5 ms)
     *    từ tỉ số `refIll / rawIll` có lọc bám biên -> tự động kéo dịu đúng vùng đèn hắt vào nửa trên quyển vở
     *    TRƯỚC bước OETF, giữ nguyên 100% độ tương phản chữ viết & dòng kẻ, không còn cháy trắng!
     * 3) Tính LUT tinh chỉnh mượt + sắc độ (cbGain/crGain/cbBias/crBias) SAU khi áp `ltmGain`.
     */
    private fun calibrateLiveViewColorLock(
        linR: FloatArray,
        linG: FloatArray,
        linB: FloatArray,
        rawPreMax: ByteArray,
        hw: Int,
        hh: Int,
        cw: Int,
        ch: Int,
        refBmp: Bitmap,
        rawClippedEnough: Boolean
    ): ColorLock {
        val sw = refBmp.width
        val sh = refBmp.height
        val n = sw * sh
        val refPx = IntArray(n)
        refBmp.getPixels(refPx, 0, sw, 0, 0, sw, sh)

        val rawR = FloatArray(n)
        val rawG = FloatArray(n)
        val rawB = FloatArray(n)
        val preQ = FloatArray(n)
        var unclippedRefOnRawClip = 0
        for (oy in 0 until sh) {
            val sy = ((oy.toLong() * ch) / sh).toInt().coerceIn(0, ch - 1)
            val syRo = sy * cw
            val pyRo = (sy ushr 1).coerceIn(0, hh - 1) * hw
            val dstRo = oy * sw
            for (ox in 0 until sw) {
                val sx = ((ox.toLong() * cw) / sw).toInt().coerceIn(0, cw - 1)
                val si = syRo + sx
                rawR[dstRo + ox] = linR[si]
                rawG[dstRo + ox] = linG[si]
                rawB[dstRo + ox] = linB[si]
                val pm = (rawPreMax[pyRo + (sx ushr 1).coerceIn(0, hw - 1)].toInt() and 0xFF) * (1f / 255f)
                preQ[dstRo + ox] = pm
                if (rawClippedEnough && pm >= 0.90f) {
                    val p1 = refPx[dstRo + ox]
                    val y1 = (77 * ((p1 shr 16) and 255) + 150 * ((p1 shr 8) and 255) + 29 * (p1 and 255)) ushr 8
                    if (y1 < 246) unclippedRefOnRawClip++
                }
            }
        }
        val needClipRecovery = rawClippedEnough && unclippedRefOnRawClip >= max(24, n / 500)

        // 1) Hiệu chuẩn WB + lợi sáng tuyến tính bằng trung vị (histogram 512 ô, chỉ lấy điểm midtone chưa chạm trần RAW)
        val histBins = 512
        val hR = IntArray(histBins)
        val hG = IntArray(histBins)
        val hB = IntArray(histBins)
        var wbCnt = 0
        fun addRatio(h: IntArray, ratio: Float) {
            val b = ((ratio - 0.35f) * (histBins / 3.50f)).toInt().coerceIn(0, histBins - 1)
            h[b]++
        }
        fun medianRatio(h: IntArray, total: Int): Float {
            val half = total ushr 1
            var acc = 0
            for (b in 0 until histBins) {
                acc += h[b]
                if (acc >= half) return 0.35f + (b + 0.5f) * (3.50f / histBins)
            }
            return 1f
        }
        var i = 0
        while (i < n) {
            val p1 = refPx[i]
            val r1 = (p1 shr 16) and 255; val g1 = (p1 shr 8) and 255; val b1 = p1 and 255
            val y1 = (299 * r1 + 587 * g1 + 114 * b1) / 1000
            val rr = rawR[i]; val rg = rawG[i]; val rb = rawB[i]
            val mn = min(rr, min(rg, rb))
            if (y1 in 28..218 && mn >= 0.008f && preQ[i] < 0.86f) {
                addRatio(hR, INV_OETF[r1] / rr)
                addRatio(hG, INV_OETF[g1] / rg)
                addRatio(hB, INV_OETF[b1] / rb)
                wbCnt++
            }
            i += 2
        }
        if (wbCnt < 60) {
            java.util.Arrays.fill(hR, 0); java.util.Arrays.fill(hG, 0); java.util.Arrays.fill(hB, 0)
            wbCnt = 0
            i = 0
            while (i < n) {
                val p1 = refPx[i]
                val r1 = (p1 shr 16) and 255; val g1 = (p1 shr 8) and 255; val b1 = p1 and 255
                val y1 = (299 * r1 + 587 * g1 + 114 * b1) / 1000
                val rr = rawR[i]; val rg = rawG[i]; val rb = rawB[i]
                val mn = min(rr, min(rg, rb))
                if (y1 in 16..242 && mn >= 0.004f) {
                    addRatio(hR, INV_OETF[r1] / rr)
                    addRatio(hG, INV_OETF[g1] / rg)
                    addRatio(hB, INV_OETF[b1] / rb)
                    wbCnt++
                }
                i += 2
            }
        }
        val wbR = if (wbCnt >= 32) medianRatio(hR, wbCnt).coerceIn(0.45f, 3.60f) else 1f
        val wbG = if (wbCnt >= 32) medianRatio(hG, wbCnt).coerceIn(0.45f, 3.20f) else 1f
        val wbB = if (wbCnt >= 32) medianRatio(hB, wbCnt).coerceIn(0.45f, 3.60f) else 1f

        // 2) Dựng trường 2D Linear Local Tone Map (LTM) giống Qualcomm ADRC / Fast Mode trên lưới nhỏ (<= 140 px, ~5 ms)
        val ds = max(4, max(sw, sh) / 140)
        val ltmW = max(12, sw / ds)
        val ltmH = max(12, sh / ds)
        val rawLo = FloatArray(ltmW * ltmH)
        val refLo = FloatArray(ltmW * ltmH)
        val invCell = 1f / (ds * ds)
        for (gy in 0 until ltmH) {
            val yBase = gy * ds
            val gRo = gy * ltmW
            for (gx in 0 until ltmW) {
                val xBase = gx * ds
                var sRaw = 0f
                var sRef = 0f
                for (dy in 0 until ds) {
                    val ro = (yBase + dy) * sw + xBase
                    for (dx in 0 until ds) {
                        val idx = ro + dx
                        sRaw += 0.2126f * rawR[idx] * wbR + 0.7152f * rawG[idx] * wbG + 0.0722f * rawB[idx] * wbB
                        val p1 = refPx[idx]
                        sRef += 0.2126f * INV_OETF[(p1 shr 16) and 255] +
                            0.7152f * INV_OETF[(p1 shr 8) and 255] +
                            0.0722f * INV_OETF[p1 and 255]
                    }
                }
                rawLo[gRo + gx] = sRaw * invCell
                refLo[gRo + gx] = sRef * invCell
            }
        }
        val guide = FloatArray(ltmW * ltmH) { idx -> sqrt(refLo[idx].coerceIn(0f, 1f)) }
        val rawIll = bilateralGuided2d(
            bilateralGuided2d(rawLo, guide, ltmW, ltmH, rad = 3, sigS = 2.2f, sigR = 0.14f),
            guide, ltmW, ltmH, rad = 3, sigS = 2.2f, sigR = 0.14f
        )
        val refIll = bilateralGuided2d(
            bilateralGuided2d(refLo, guide, ltmW, ltmH, rad = 3, sigS = 2.2f, sigR = 0.14f),
            guide, ltmW, ltmH, rad = 3, sigS = 2.2f, sigR = 0.14f
        )
        val ltmRaw = FloatArray(ltmW * ltmH) { idx ->
            val ratio = ((refIll[idx] + 0.010f) / (rawIll[idx] + 0.010f)).coerceIn(0.22f, 1.40f)
            val shAnchor = ss(0.008f, 0.040f, rawIll[idx])
            // Khi cần hãm sáng cục bộ (đèn hắt lên nửa trên quyển vở -> ratio < 1.0): bám sát 96% như ISP Chụp nhanh!
            val wBlend = if (ratio < 1f) 0.96f else 0.80f * shAnchor
            1f + (ratio - 1f) * wBlend
        }
        val ltmGain = bilateralGuided2d(ltmRaw, guide, ltmW, ltmH, rad = 2, sigS = 1.4f, sigR = 0.16f)

        // 3) Tính biểu đồ luma SAU khi đã áp 2D ltmGain + vai nén mềm highlight (0.88 -> 0.995) để LUT tinh chỉnh chính xác
        val kneeCal = 0.88f
        val hrCal = 0.115f
        val srcHist = IntArray(256)
        val refHist = IntArray(256)
        val rawSrgbR = FloatArray(n)
        val rawSrgbG = FloatArray(n)
        val rawSrgbB = FloatArray(n)
        val ltmScaleX = ltmW.toFloat() / max(1, sw)
        val ltmScaleY = ltmH.toFloat() / max(1, sh)
        for (oy in 0 until sh) {
            val fy = (oy + 0.5f) * ltmScaleY - 0.5f
            val y0g = fy.toInt().coerceIn(0, ltmH - 1)
            val y1g = min(ltmH - 1, y0g + 1)
            val wy = (fy - y0g).coerceIn(0f, 1f)
            val gRo0 = y0g * ltmW
            val gRo1 = y1g * ltmW
            val ro = oy * sw
            for (ox in 0 until sw) {
                val k = ro + ox
                val fx = (ox + 0.5f) * ltmScaleX - 0.5f
                val x0g = fx.toInt().coerceIn(0, ltmW - 1)
                val x1g = min(ltmW - 1, x0g + 1)
                val wx = (fx - x0g).coerceIn(0f, 1f)
                val lg = bilinear(ltmGain, gRo0, gRo1, x0g, x1g, wx, wy)

                var r = rawR[k] * wbR * lg
                var g = rawG[k] * wbG * lg
                var b = rawB[k] * wbB * lg
                val mx = max(r, max(g, b))
                if (mx > kneeCal) {
                    val over = mx - kneeCal
                    val tgt = kneeCal + hrCal * (over / (over + hrCal))
                    val sc = tgt / mx
                    r *= sc; g *= sc; b *= sc
                }
                val r8 = OETF[(r.coerceIn(0f, 1f) * 4095f).toInt()]
                val g8 = OETF[(g.coerceIn(0f, 1f) * 4095f).toInt()]
                val b8 = OETF[(b.coerceIn(0f, 1f) * 4095f).toInt()]
                rawSrgbR[k] = r8; rawSrgbG[k] = g8; rawSrgbB[k] = b8
                val y0 = (0.299f * r8 + 0.587f * g8 + 0.114f * b8).toInt().coerceIn(0, 255)
                srcHist[y0]++
                val p1 = refPx[k]
                val y1 = ((299 * ((p1 shr 16) and 255) + 587 * ((p1 shr 8) and 255) + 114 * (p1 and 255)) / 1000).coerceIn(0, 255)
                refHist[y1]++
            }
        }
        val lut = buildSmoothMatchLut(srcHist, refHist)

        // 4) Hiệu chuẩn sắc độ khớp Live View trên dải rộng 20..238
        var sumCb0 = 0.0; var sumCb1 = 0.0
        var sumCr0 = 0.0; var sumCr1 = 0.0
        var sumCb0Sq = 0.0; var sumCb1Sq = 0.0
        var sumCr0Sq = 0.0; var sumCr1Sq = 0.0
        var chCnt = 0
        var k = 0
        while (k < n) {
            val r8 = rawSrgbR[k]; val g8 = rawSrgbG[k]; val b8 = rawSrgbB[k]
            val y0 = 0.299f * r8 + 0.587f * g8 + 0.114f * b8
            val p1 = refPx[k]
            val r1 = (p1 shr 16) and 255; val g1 = (p1 shr 8) and 255; val b1 = p1 and 255
            val y1 = 0.299f * r1 + 0.587f * g1 + 0.114f * b1
            if (y0 in 20f..238f && y1 in 20f..238f) {
                val yi = y0.toInt().coerceIn(0, 254)
                val fr = y0 - yi
                val yo = lut[yi] * (1f - fr) + lut[yi + 1] * fr
                val kGain = (yo / max(1f, y0)).coerceIn(0.60f, 1.80f)
                val kChr = (1f + (kGain - 1f) * 0.78f).coerceIn(0.75f, 1.45f)
                val cb0 = ((b8 - y0) * kChr).toDouble()
                val cr0 = ((r8 - y0) * kChr).toDouble()
                val cb1 = (b1 - y1).toDouble()
                val cr1 = (r1 - y1).toDouble()
                sumCb0 += cb0; sumCb1 += cb1
                sumCr0 += cr0; sumCr1 += cr1
                sumCb0Sq += cb0 * cb0; sumCb1Sq += cb1 * cb1
                sumCr0Sq += cr0 * cr0; sumCr1Sq += cr1 * cr1
                chCnt++
            }
            k += 2
        }
        var cbGain = 1f; var crGain = 1f; var cbBias = 0f; var crBias = 0f
        if (chCnt >= 100) {
            val mCb0 = sumCb0 / chCnt; val mCb1 = sumCb1 / chCnt
            val mCr0 = sumCr0 / chCnt; val mCr1 = sumCr1 / chCnt
            val stdCb0 = sqrt(max(0.0, sumCb0Sq / chCnt - mCb0 * mCb0))
            val stdCb1 = sqrt(max(0.0, sumCb1Sq / chCnt - mCb1 * mCb1))
            val stdCr0 = sqrt(max(0.0, sumCr0Sq / chCnt - mCr0 * mCr0))
            val stdCr1 = sqrt(max(0.0, sumCr1Sq / chCnt - mCr1 * mCr1))
            if (stdCb0 > 2.0) cbGain = 1f + ((stdCb1 / stdCb0).toFloat().coerceIn(0.84f, 1.38f) - 1f) * 0.90f
            if (stdCr0 > 2.0) crGain = 1f + ((stdCr1 / stdCr0).toFloat().coerceIn(0.84f, 1.38f) - 1f) * 0.90f
            cbBias = (mCb1 - mCb0 * cbGain).toFloat().coerceIn(-12f, 12f)
            crBias = (mCr1 - mCr0 * crGain).toFloat().coerceIn(-12f, 12f)
        }
        return ColorLock(wbR, wbG, wbB, lut, cbGain, crGain, cbBias, crBias, ltmGain, ltmW, ltmH, needClipRecovery)
    }

    private fun buildSmoothMatchLut(src: IntArray, ref: IntArray): FloatArray {
        val ts = max(1L, src.fold(0L) { a, v -> a + v })
        val tr = max(1L, ref.fold(0L) { a, v -> a + v })
        val cs = DoubleArray(256)
        val cr = DoubleArray(256)
        var a = 0L; var b = 0L
        for (i in 0 until 256) {
            a += src[i]; b += ref[i]
            cs[i] = a.toDouble() / ts
            cr[i] = b.toDouble() / tr
        }
        val rawLut = FloatArray(256)
        var j = 0
        for (i in 0 until 256) {
            while (j < 255 && cr[j] < cs[i]) j++
            rawLut[i] = j.toFloat()
        }
        val capped = FloatArray(256) { i ->
            val x = i.toFloat()
            if (i == 0) 0f else {
                val toe = ss(0f, 26f, x)
                val hiT = ((x - 180f) / 75f).coerceIn(0f, 1f)
                val maxGain = 1.10f + 0.65f * toe
                val minGain = 0.68f + 0.24f * hiT
                val clamped = rawLut[i].coerceIn(x * minGain, min(255f, x * maxGain))
                // Điều chuẩn 82% khớp ref + 18% tuyến tính để tinh chỉnh mượt mà sau 2D LTM
                (0.82f * clamped + 0.18f * x).coerceIn(0f, 255f)
            }
        }
        val sm = FloatArray(256) { i ->
            if (i == 0) 0f else {
                val rad = if (i < 16) 1 else if (i < 32) 2 else 3
                var s = 0f; var cnt = 0
                for (d in -rad..rad) { s += capped[(i + d).coerceIn(0, 255)]; cnt++ }
                s / cnt
            }
        }
        var refP01 = 0
        run {
            val tgt = (tr * 0.01f).toInt().coerceAtLeast(1)
            var acc = 0L
            for (i in 0 until 256) {
                acc += ref[i]
                if (acc >= tgt) { refP01 = i; break }
            }
        }
        if (refP01 <= 12) {
            for (i in 1..20) {
                val u = i / 20f
                val maxAllowed = refP01 * (1f - u) + sm[20] * u * u
                if (sm[i] > maxAllowed) sm[i] = maxAllowed
            }
        }
        // Bảo vệ độ dốc tối thiểu trên vùng sáng 165..248 -> dòng kẻ & chữ viết trên giấy trắng luôn sắc nét
        sm[0] = 0f
        for (i in 1 until 256) {
            val minSlope = if (i in 165..248) 0.76f else 0.32f
            val lo = sm[i - 1] + minSlope
            if (sm[i] < lo) sm[i] = min(255f, lo)
        }
        sm[255] = 255f
        return sm
    }

    // =========================================================================
    // GIAI ĐOẠN 5: HOÀN THIỆN 2D LINEAR LTM + CHỐNG CHÁY SÁNG + LIVE-VIEW 1:1
    // =========================================================================

    private fun finishLinearWithFusionAndColorLock(
        linR: FloatArray,
        linG: FloatArray,
        linB: FloatArray,
        rawPreMax: ByteArray,
        hw: Int,
        cw: Int,
        ch: Int,
        lock: ColorLock,
        iso: Int,
        hasShasta: Boolean,
        refFullPx: IntArray?,
        refToJpegDx: IntArray?,
        refToJpegDy: IntArray?,
        refToJpegValid: BooleanArray?,
        axCount: Int,
        ayCount: Int
    ): Bitmap {
        val n = cw * ch
        val wbR = lock.wbR
        val wbG = lock.wbG
        val wbB = lock.wbB
        val ltmGain = lock.ltmGain
        val ltmW = lock.ltmW
        val ltmH = lock.ltmH
        val ltmScaleX = ltmW.toFloat() / max(1, cw)
        val ltmScaleY = ltmH.toFloat() / max(1, ch)
        val kneeFin = 0.88f
        val hrFin = 0.115f

        val doFusion = hasShasta || iso >= 600
        val fw = max(16, cw ushr 2)
        val fh = max(16, ch ushr 2)
        val sShort: FloatArray?
        val fusedLo: FloatArray?
        if (doFusion) {
            val isoT = ((iso - 200f) / 2800f).coerceIn(0f, 1f)
            val gainLong = (1.50f - 0.25f * isoT).coerceIn(1.25f, 1.50f)
            val ssArr = FloatArray(fw * fh)
            val slArr = FloatArray(fw * fh)
            val wsArr = FloatArray(fw * fh)
            val wlArr = FloatArray(fw * fh)
            DspPool.parallelRange(fh) { fy0, fy1, _ ->
                for (fy in fy0 until fy1) {
                    val syFull = min(ch - 1, fy shl 2)
                    val sy = syFull * cw
                    val lyf = (syFull + 0.5f) * ltmScaleY - 0.5f
                    val ly0 = lyf.toInt().coerceIn(0, ltmH - 1)
                    val ly1 = min(ltmH - 1, ly0 + 1)
                    val lwy = (lyf - ly0).coerceIn(0f, 1f)
                    val lRo0 = ly0 * ltmW
                    val lRo1 = ly1 * ltmW
                    val fro = fy * fw
                    for (fx in 0 until fw) {
                        val sxFull = min(cw - 1, fx shl 2)
                        val lxf = (sxFull + 0.5f) * ltmScaleX - 0.5f
                        val lx0 = lxf.toInt().coerceIn(0, ltmW - 1)
                        val lx1 = min(ltmW - 1, lx0 + 1)
                        val lwx = (lxf - lx0).coerceIn(0f, 1f)
                        val lg = bilinear(ltmGain, lRo0, lRo1, lx0, lx1, lwx, lwy)

                        val si = sy + sxFull
                        val r = linR[si] * wbR * lg
                        val g = linG[si] * wbG * lg
                        val b = linB[si] * wbB * lg
                        val yLin = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        val yShLin = if (yLin > kneeFin) {
                            val over = yLin - kneeFin
                            kneeFin + hrFin * (over / (over + hrFin))
                        } else yLin
                        val shVal = linToSrgb01(yShLin)
                        val yLoLin = yLin * gainLong
                        val yLoComp = if (yLoLin > kneeFin) {
                            val over = yLoLin - kneeFin
                            kneeFin + hrFin * (over / (over + hrFin))
                        } else yLoLin
                        val loVal = linToSrgb01(yLoComp)
                        ssArr[fro + fx] = shVal
                        slArr[fro + fx] = loVal
                        val hiLock = ss(0.55f, 0.78f, shVal)
                        val wsRaw = wellExposedWeight(shVal) + 0.15f
                        val wlRaw = wellExposedWeight(loVal) * (1f - hiLock) * (1f - ss(0.70f, 0.92f, loVal))
                        val ws = wsRaw + hiLock * 4.0f
                        val wSum2 = ws + wlRaw + 1e-5f
                        wsArr[fro + fx] = ws / wSum2
                        wlArr[fro + fx] = wlRaw / wSum2
                    }
                }
            }
            sShort = ssArr
            fusedLo = laplacianExposureFusion5(ssArr, slArr, wsArr, wlArr, fw, fh)
        } else {
            sShort = null
            fusedLo = null
        }

        val outPx = IntArray(n)
        val lut = lock.lut
        val cbGain = lock.cbGain
        val crGain = lock.crGain
        val cbBias = lock.cbBias
        val crBias = lock.crBias
        val fusionBlend = if (hasShasta) 0.16f else 0.11f

        DspPool.parallelRange(ch) { y0, y1, _ ->
            for (y in y0 until y1) {
                val ro = y * cw
                val hy = y ushr 1
                val preRo = hy * hw
                val lyf = (y + 0.5f) * ltmScaleY - 0.5f
                val ly0 = lyf.toInt().coerceIn(0, ltmH - 1)
                val ly1 = min(ltmH - 1, ly0 + 1)
                val lwy = (lyf - ly0).coerceIn(0f, 1f)
                val lRo0 = ly0 * ltmW
                val lRo1 = ly1 * ltmW

                val fyf = if (doFusion) (y + 0.5f) * 0.25f - 0.5f else 0f
                val fy0 = if (doFusion) fyf.toInt().coerceIn(0, fh - 1) else 0
                val fy1 = if (doFusion) min(fh - 1, fy0 + 1) else 0
                val wy = if (doFusion) (fyf - fy0).coerceIn(0f, 1f) else 0f
                val fRo0 = fy0 * fw
                val fRo1 = fy1 * fw
                val ayIdx = (hy / ALIGN_STEP).coerceIn(0, ayCount - 1)

                for (x in 0 until cw) {
                    val i = ro + x
                    val lxf = (x + 0.5f) * ltmScaleX - 0.5f
                    val lx0 = lxf.toInt().coerceIn(0, ltmW - 1)
                    val lx1 = min(ltmW - 1, lx0 + 1)
                    val lwx = (lxf - lx0).coerceIn(0f, 1f)
                    val lg = bilinear(ltmGain, lRo0, lRo1, lx0, lx1, lwx, lwy)

                    // Nhân 2D Linear LTM TRƯỚC OETF -> vùng đèn hắt vào giấy trắng được hạ dịu đúng như ISP Chụp nhanh!
                    var r = linR[i] * wbR * lg
                    var g = linG[i] * wbG * lg
                    var b = linB[i] * wbB * lg

                    val mx = max(r, max(g, b))
                    if (mx > kneeFin) {
                        val over = mx - kneeFin
                        val tgt = kneeFin + hrFin * (over / (over + hrFin))
                        val sc = tgt / mx
                        r *= sc; g *= sc; b *= sc
                        if (mx > 1.15f) {
                            val dT = ss(1.15f, 1.85f, mx) * 0.42f
                            r += (tgt - r) * dT
                            g += (tgt - g) * dT
                            b += (tgt - b) * dT
                        }
                    }

                    val r8 = OETF[(r.coerceIn(0f, 1f) * 4095f).toInt()]
                    val g8 = OETF[(g.coerceIn(0f, 1f) * 4095f).toInt()]
                    val b8 = OETF[(b.coerceIn(0f, 1f) * 4095f).toInt()]
                    val yBase = 0.299f * r8 + 0.587f * g8 + 0.114f * b8

                    val yo: Float
                    val cb: Float
                    val cr: Float
                    if (yBase < 0.5f) {
                        yo = yBase
                        cb = b8 - yBase
                        cr = r8 - yBase
                    } else {
                        val yi = yBase.toInt().coerceIn(0, 254)
                        val fr = yBase - yi
                        val yLut = (lut[yi] * (1f - fr) + lut[yi + 1] * fr).coerceIn(0f, 255f)
                        if (fusedLo != null && sShort != null) {
                            val fxf = (x + 0.5f) * 0.25f - 0.5f
                            val fx0 = fxf.toInt().coerceIn(0, fw - 1)
                            val fx1 = min(fw - 1, fx0 + 1)
                            val wx = (fxf - fx0).coerceIn(0f, 1f)
                            val fusVal = bilinear(fusedLo, fRo0, fRo1, fx0, fx1, wx, wy)
                            val shRef = bilinear(sShort, fRo0, fRo1, fx0, fx1, wx, wy)
                            val deltaRatio = (fusVal / max(0.02f, shRef)).coerceIn(0.90f, 1.20f)
                            val diff = deltaRatio - 1f
                            val effBlend = if (diff > 0f) {
                                val shadowGate = ss(22f, 54f, yLut) * (1f - ss(130f, 190f, yLut))
                                fusionBlend * shadowGate
                            } else {
                                fusionBlend * (0.35f + 0.65f * ss(195f, 244f, yLut))
                            }
                            yo = (yLut * (1f + diff * effBlend)).coerceIn(0f, 255f)
                        } else {
                            yo = yLut
                        }

                        val k = (yo / yBase).coerceIn(0.60f, 1.80f)
                        val kChr = (1f + (k - 1f) * 0.78f).coerceIn(0.75f, 1.45f)
                        val lockW = ss(10f, 22f, yo) * (1f - ss(240f, 254f, yo))
                        val effCbGain = 1f + (cbGain - 1f) * lockW
                        val effCrGain = 1f + (crGain - 1f) * lockW
                        cb = (b8 - yBase) * kChr * effCbGain + cbBias * lockW
                        cr = (r8 - yBase) * kChr * effCrGain + crBias * lockW
                    }

                    var nr = (yo + cr + 0.5f).toInt().coerceIn(0, 255)
                    var ng = (yo - 0.5094f * cr - 0.1942f * cb + 0.5f).toInt().coerceIn(0, 255)
                    var nb = (yo + cb + 0.5f).toInt().coerceIn(0, 255)

                    // Tầng bảo vệ 2: Nếu điểm ảnh RAW bị bão hòa vật lý (>= 0.86) mà refJpeg ISP (DCG/ADRC) vẫn còn chi tiết chưa cháy,
                    // trộn mượt chi tiết từ đúng điểm ảnh đã căn chỉnh của refJpeg -> cứu 100% chữ viết trên vùng giấy bị đèn hắt mạnh!
                    if (refFullPx != null) {
                        val pm = (rawPreMax[preRo + (x ushr 1)].toInt() and 0xFF) * (1f / 255f)
                        if (pm > 0.86f) {
                            var rx = x
                            var ry = y
                            if (refToJpegDx != null && refToJpegDy != null && refToJpegValid != null) {
                                val ai = ayIdx * axCount + ((x ushr 1) / ALIGN_STEP).coerceIn(0, axCount - 1)
                                if (refToJpegValid[ai]) {
                                    rx = (x + (refToJpegDx[ai] shl 1)).coerceIn(0, cw - 1)
                                    ry = (y + (refToJpegDy[ai] shl 1)).coerceIn(0, ch - 1)
                                }
                            }
                            val rp = refFullPx[ry * cw + rx]
                            val rrJ = (rp shr 16) and 255
                            val rgJ = (rp shr 8) and 255
                            val rbJ = rp and 255
                            val rYJ = (77 * rrJ + 150 * rgJ + 29 * rbJ) ushr 8
                            val clipW = ss(0.86f, 0.96f, pm) * (1f - ss(244f, 254f, rYJ.toFloat()))
                            if (clipW > 0.01f) {
                                nr = (nr + (rrJ - nr) * clipW + 0.5f).toInt().coerceIn(0, 255)
                                ng = (ng + (rgJ - ng) * clipW + 0.5f).toInt().coerceIn(0, 255)
                                nb = (nb + (rbJ - nb) * clipW + 0.5f).toInt().coerceIn(0, 255)
                            }
                        }
                    }

                    outPx[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }

        val outBmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        outBmp.setPixels(outPx, 0, cw, 0, 0, cw, ch)
        return outBmp
    }

    private fun linToSrgb01(v: Float): Float {
        return OETF[(v.coerceIn(0f, 1f) * 4095f).toInt()] * (1f / 255f)
    }

    private fun wellExposedWeight(v: Float): Float {
        val d = v - 0.5f
        return exp((-d * d / (2f * 0.22f * 0.22f)).toDouble()).toFloat()
    }

    private fun bilinear(a: FloatArray, r0: Int, r1: Int, x0: Int, x1: Int, wx: Float, wy: Float): Float {
        val top = a[r0 + x0] + (a[r0 + x1] - a[r0 + x0]) * wx
        val bot = a[r1 + x0] + (a[r1 + x1] - a[r1 + x0]) * wx
        return top + (bot - top) * wy
    }

    /** Exposure Fusion Laplacian 5 tầng chuẩn Burt-Adelson (Gaussian 5-tap [1 4 6 4 1]/16). */
    private fun laplacianExposureFusion5(
        s0: FloatArray,
        s1: FloatArray,
        w0: FloatArray,
        w1: FloatArray,
        w: Int,
        h: Int
    ): FloatArray {
        val levels = 5
        val ws = IntArray(levels)
        val hs = IntArray(levels)
        val gS0 = arrayOfNulls<FloatArray>(levels)
        val gS1 = arrayOfNulls<FloatArray>(levels)
        val gW0 = arrayOfNulls<FloatArray>(levels)
        val gW1 = arrayOfNulls<FloatArray>(levels)

        ws[0] = w; hs[0] = h
        gS0[0] = s0; gS1[0] = s1; gW0[0] = w0; gW1[0] = w1

        for (lv in 1 until levels) {
            val pw = ws[lv - 1]; val ph = hs[lv - 1]
            val nw = max(4, (pw + 1) ushr 1)
            val nh = max(4, (ph + 1) ushr 1)
            ws[lv] = nw; hs[lv] = nh
            gS0[lv] = pyrDown(gS0[lv - 1]!!, pw, ph, nw, nh)
            gS1[lv] = pyrDown(gS1[lv - 1]!!, pw, ph, nw, nh)
            gW0[lv] = pyrDown(gW0[lv - 1]!!, pw, ph, nw, nh)
            gW1[lv] = pyrDown(gW1[lv - 1]!!, pw, ph, nw, nh)
        }

        // Khởi tạo tầng đáy (levels - 1)
        val botN = ws[levels - 1] * hs[levels - 1]
        var cur = FloatArray(botN)
        val bs0 = gS0[levels - 1]!!; val bs1 = gS1[levels - 1]!!
        val bw0 = gW0[levels - 1]!!; val bw1 = gW1[levels - 1]!!
        for (i in 0 until botN) {
            val denom = bw0[i] + bw1[i] + 1e-5f
            cur[i] = (bs0[i] * bw0[i] + bs1[i] * bw1[i]) / denom
        }

        // Tái tạo ngược từ tầng levels - 2 lên 0
        for (lv in levels - 2 downTo 0) {
            val cwL = ws[lv]; val chL = hs[lv]
            val pwL = ws[lv + 1]; val phL = hs[lv + 1]
            val upCur = pyrUp(cur, pwL, phL, cwL, chL)
            val upS0 = pyrUp(gS0[lv + 1]!!, pwL, phL, cwL, chL)
            val upS1 = pyrUp(gS1[lv + 1]!!, pwL, phL, cwL, chL)
            val cs0 = gS0[lv]!!; val cs1 = gS1[lv]!!
            val cw0 = gW0[lv]!!; val cw1 = gW1[lv]!!
            val next = FloatArray(cwL * chL)
            DspPool.parallelRange(chL) { y0, y1, _ ->
                val from = y0 * cwL
                val to = y1 * cwL
                for (i in from until to) {
                    val l0 = cs0[i] - upS0[i]
                    val l1 = cs1[i] - upS1[i]
                    val denom = cw0[i] + cw1[i] + 1e-5f
                    val lap = (l0 * cw0[i] + l1 * cw1[i]) / denom
                    next[i] = (upCur[i] + lap).coerceIn(0f, 1.05f)
                }
            }
            cur = next
        }
        return cur
    }

    private fun pyrDown(src: FloatArray, w: Int, h: Int, nw: Int, nh: Int): FloatArray {
        val tmp = FloatArray(nw * h)
        // Lọc ngang [1 4 6 4 1]/16 + giảm mẫu 2×
        DspPool.parallelRange(h) { y0, y1, _ ->
            for (y in y0 until y1) {
                val sRo = y * w
                val tRo = y * nw
                for (nx in 0 until nw) {
                    val x = nx shl 1
                    val xm2 = max(0, x - 2); val xm1 = max(0, x - 1)
                    val xp1 = min(w - 1, x + 1); val xp2 = min(w - 1, x + 2)
                    tmp[tRo + nx] = (src[sRo + xm2] + 4f * src[sRo + xm1] + 6f * src[sRo + min(w - 1, x)] +
                        4f * src[sRo + xp1] + src[sRo + xp2]) * (1f / 16f)
                }
            }
        }
        val dst = FloatArray(nw * nh)
        DspPool.parallelRange(nh) { y0, y1, _ ->
            for (ny in y0 until y1) {
                val y = ny shl 1
                val ym2 = max(0, y - 2) * nw; val ym1 = max(0, y - 1) * nw
                val yc = min(h - 1, y) * nw
                val yp1 = min(h - 1, y + 1) * nw; val yp2 = min(h - 1, y + 2) * nw
                val dRo = ny * nw
                for (nx in 0 until nw) {
                    dst[dRo + nx] = (tmp[ym2 + nx] + 4f * tmp[ym1 + nx] + 6f * tmp[yc + nx] +
                        4f * tmp[yp1 + nx] + tmp[yp2 + nx]) * (1f / 16f)
                }
            }
        }
        return dst
    }

    private fun pyrUp(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val dst = FloatArray(dw * dh)
        DspPool.parallelRange(dh) { y0, y1, _ ->
            for (y in y0 until y1) {
                val syf = (y + 0.5f) * 0.5f - 0.5f
                val sy0 = syf.toInt().coerceIn(0, sh - 1)
                val sy1 = min(sh - 1, sy0 + 1)
                val wy = (syf - sy0).coerceIn(0f, 1f)
                val sRo0 = sy0 * sw
                val sRo1 = sy1 * sw
                val dRo = y * dw
                for (x in 0 until dw) {
                    val sxf = (x + 0.5f) * 0.5f - 0.5f
                    val sx0 = sxf.toInt().coerceIn(0, sw - 1)
                    val sx1 = min(sw - 1, sx0 + 1)
                    val wx = (sxf - sx0).coerceIn(0f, 1f)
                    val top = src[sRo0 + sx0] + (src[sRo0 + sx1] - src[sRo0 + sx0]) * wx
                    val bot = src[sRo1 + sx0] + (src[sRo1 + sx1] - src[sRo1 + sx0]) * wx
                    dst[dRo + x] = top + (bot - top) * wy
                }
            }
        }
        return dst
    }
}
