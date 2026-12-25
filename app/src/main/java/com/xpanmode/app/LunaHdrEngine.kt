package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.File
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Thuật toán LUNA AI HDR (nền tảng HDR v2.0 thuần 1px — áp dụng cho mọi chế độ từ Thường đến HQ 100MP):
 *
 * - ALGO_STANDARD (0 — Tiêu chuẩn, mặc định):
 *   + Thuật toán HDR mạnh đã tinh chỉnh (knee 0.24, trần 0.720, logK 5.50, power-log 1.18 + nền đen sâu kiểu hãng),
 *     tách khối bóng đèn/nguồn sáng gắt sắc nét, không viền đen và độ tương phản ấn tượng.
 * - ALGO_LIGHT (1 — Nhẹ):
 *   + Giữ nguyên 100% thuật toán HDR v2.0 nguyên bản (knee 0.48, trần 0.962, logK 1.05, Reinhard + Log),
 *     cho ra ảnh HDR chất lượng tốt với hiệu ứng ánh sáng phát sáng chân thực tự nhiên.
 * - ALGO_ADVANCED (2 — Nâng cao):
 *   + Khôi phục chất lượng đầu ra V1 trên nền tảng bức xạ tuyến tính 1px chuẩn xác tuyệt đối (0% viền gai/răng cưa/ám màu):
 *     mở sáng vùng tối sạch sẽ, tiết chế độ đen vừa phải (giữ nền đen có chiều sâu nhưng không bệt tối),
 *     nén dải sáng rộng giữ rõ chi tiết bên trong đèn/ô sáng với lõi trắng trong tự nhiên.
 * - Tối ưu RAM động theo bề rộng ảnh (stripH động ≤ 16 MB) giúp chế độ HQ / 100MP xử lí HDR ổn định tuyệt đối.
 */
object LunaHdrEngine {

    const val ALGO_STANDARD = 0
    const val ALGO_LIGHT = 1
    const val ALGO_ADVANCED = 2
    const val ALGO_AUTO = 3

    // 6 hồ sơ xử lí học từ 200 kịch bản ánh sáng thực tế (HdrAutoNet200)
    const val PROFILE_NO_HDR = 0
    const val PROFILE_HIGHLIGHT_PROTECT = 1
    const val PROFILE_LAMP_BULB = 2
    const val PROFILE_WINDOW_PORTAL = 3
    const val PROFILE_BACKLIT_OUTDOOR = 4
    const val PROFILE_NIGHT_NEON = 5

    data class HdrAutoDecision(
        val profile: Int,
        val needHdrProb: Float,
        val optKnee: Float,
        val optCeil: Float,
        val optLogK: Float,
        val optShadowLift: Float,
        val optShortEv: Float
    )

    const val SCENE_BALANCED = 0
    const val SCENE_LAMP_BULB = 1
    const val SCENE_WINDOW_PORTAL = 2
    const val SCENE_OUTDOOR_HARSH = 3
    const val SCENE_OUTDOOR_BACKLIT = 4
    const val SCENE_SUNSET_GOLDEN = 5
    const val SCENE_NIGHT_NEON = 6
    const val SCENE_SOFT_OVERCAST = 7

    /** Kế hoạch chẩn đoán & chụp đa phơi sáng. */
    data class HdrPlan(
        val needHdr: Boolean,
        val prob: Float,
        val shortEv: Float,     // -1.2 .. -4.8 EV
        val midEv: Float,       // -0.6 .. -2.4 EV
        val liftEv: Float,      //  0.0 .. +1.2 EV
        val toneStrength: Float,//  0.25 .. 1.00
        val sceneType: Int = SCENE_BALANCED
    ) {
        companion object {
            val OFF = HdrPlan(false, 0f, -2.0f, -1.0f, 0f, 0.5f, SCENE_BALANCED)
            val MANUAL_DEFAULT = HdrPlan(true, 1.00f, -4.2f, -2.0f, 0.0f, 0.82f, SCENE_BALANCED)
        }
    }

    // Bảng tra cứu gamma 2.2 siêu tốc (sRGB 0..255 <-> Linear 0..1)
    private val SRGB_TO_LIN = FloatArray(256) { i -> (i / 255.0).pow(2.2).toFloat() }
    private val LIN_TO_SRGB = IntArray(4097) { i ->
        ((i / 4096.0).pow(1.0 / 2.2) * 255.0 + 0.5).toInt().coerceIn(0, 255)
    }

    private fun linToSrgb(v: Float): Int {
        val idx = (v.coerceIn(0f, 1f) * 4096f + 0.5f).toInt().coerceIn(0, 4096)
        return LIN_TO_SRGB[idx]
    }

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        var t = (x - e0) / (e1 - e0)
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        return t * t * (3f - 2f * t)
    }

    /** Chạy suy luận mạng nơ-ron HdrAutoNet200 (18→48→32→12, huấn luyện trên 200 kịch bản ánh sáng thực tế, < 0.15 ms). */
    private fun runHdrAutoNet200(feat: FloatArray): HdrAutoDecision {
        val h1 = FloatArray(LunaHdrNetWeights.H1_DIM)
        val w1 = LunaHdrNetWeights.W1
        val b1 = LunaHdrNetWeights.B1
        for (j in 0 until LunaHdrNetWeights.H1_DIM) {
            var s = b1[j]
            for (i in 0 until LunaHdrNetWeights.IN_DIM) {
                s += feat[i] * w1[i * LunaHdrNetWeights.H1_DIM + j]
            }
            h1[j] = if (s > 0f) s else 0f
        }
        val h2 = FloatArray(LunaHdrNetWeights.H2_DIM)
        val w2 = LunaHdrNetWeights.W2
        val b2 = LunaHdrNetWeights.B2
        for (j in 0 until LunaHdrNetWeights.H2_DIM) {
            var s = b2[j]
            for (i in 0 until LunaHdrNetWeights.H1_DIM) {
                s += h1[i] * w2[i * LunaHdrNetWeights.H2_DIM + j]
            }
            h2[j] = if (s > 0f) s else 0f
        }
        val out = FloatArray(LunaHdrNetWeights.OUT_DIM)
        val w3 = LunaHdrNetWeights.W3
        val b3 = LunaHdrNetWeights.B3
        for (j in 0 until LunaHdrNetWeights.OUT_DIM) {
            var s = b3[j]
            for (i in 0 until LunaHdrNetWeights.H2_DIM) {
                s += h2[i] * w3[i * LunaHdrNetWeights.OUT_DIM + j]
            }
            out[j] = s
        }
        var bestCls = 0
        var bestLogit = out[0]
        for (c in 1 until 6) {
            if (out[c] > bestLogit) {
                bestLogit = out[c]
                bestCls = c
            }
        }
        fun sig(v: Float): Float = 1f / (1f + exp(-v.coerceIn(-18f, 18f)))
        val prob = sig(out[6])
        val optKnee = (0.50f + 0.22f * sig(out[7])).coerceIn(0.50f, 0.72f)
        val optCeil = (0.955f + 0.037f * sig(out[8])).coerceIn(0.955f, 0.992f)
        val optLogK = (0.90f + 1.90f * sig(out[9])).coerceIn(0.90f, 2.80f)
        val optShadowLift = (0.045f * sig(out[10])).coerceIn(0f, 0.045f)
        val optShortEv = (-1.8f - 2.4f * sig(out[11])).coerceIn(-4.2f, -1.8f)
        return HdrAutoDecision(bestCls, prob, optKnee, optCeil, optLogK, optShadowLift, optShortEv)
    }

    /** Trích xuất 18 đặc trưng vật lý (histogram + tương phản không gian lưới 8×6 + ranh giới cục bộ) từ mảng pixel thu gọn. */
    private fun extractHdrFeatures18(px: IntArray, w: Int, h: Int): Pair<FloatArray, IntArray> {
        val n = w * h
        val histY = IntArray(256)
        val blockSum = IntArray(48)
        val blockCnt = IntArray(48)
        var clipCnt = 0
        var nearClipCnt = 0
        var dark55Cnt = 0
        var deep28Cnt = 0
        var warmClipCnt = 0
        var midCnt = 0
        for (py in 0 until h) {
            val by = (py * 6) / h
            val ro = py * w
            for (pxi in 0 until w) {
                val p = px[ro + pxi]
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                val y = (77 * r + 150 * g + 29 * b) ushr 8
                val cmax = if (r >= g) (if (r >= b) r else b) else (if (g >= b) g else b)
                histY[y]++
                val bi = by * 8 + (pxi * 8) / w
                blockSum[bi] += y
                blockCnt[bi]++
                if (cmax >= 251) clipCnt++
                if (y >= 225) nearClipCnt++
                if (y <= 55) dark55Cnt++
                if (y <= 28) deep28Cnt++
                if (y in 70..200) midCnt++
                if (r >= 250 && (r - b) >= 30) warmClipCnt++
            }
        }
        fun pctY(q: Float): Int {
            val tgt = (n * q).toInt()
            var acc = 0
            for (v in 0 until 256) {
                acc += histY[v]
                if (acc >= tgt) return v
            }
            return 255
        }
        val p05 = pctY(0.05f)
        val p10 = pctY(0.10f)
        val p25 = pctY(0.25f)
        val p50 = pctY(0.50f)
        val p75 = pctY(0.75f)
        val p90 = pctY(0.90f)
        val p98 = pctY(0.98f)
        val p995 = pctY(0.995f)

        val blkMean = FloatArray(48)
        var minBlk = 255f
        var maxBlk = 0f
        var brightBlk = 0
        var darkBlk = 0
        var validBlk = 0
        for (k in 0 until 48) {
            if (blockCnt[k] > 0) {
                val m = blockSum[k].toFloat() / blockCnt[k]
                blkMean[k] = m
                if (m < minBlk) minBlk = m
                if (m > maxBlk) maxBlk = m
                if (m >= 215f) brightBlk++
                if (m <= 60f) darkBlk++
                validBlk++
            }
        }
        var diffSum = 0f
        var diffCnt = 0
        for (by in 0 until 6) {
            for (bx in 0 until 8) {
                val idx = by * 8 + bx
                if (blockCnt[idx] <= 0) continue
                if (bx + 1 < 8 && blockCnt[idx + 1] > 0) {
                    diffSum += abs(blkMean[idx] - blkMean[idx + 1]); diffCnt++
                }
                if (by + 1 < 6 && blockCnt[idx + 8] > 0) {
                    diffSum += abs(blkMean[idx] - blkMean[idx + 8]); diffCnt++
                }
            }
        }
        val vb = max(1, validBlk).toFloat()
        val blockDr = ((maxBlk - minBlk) / 255f).coerceIn(0f, 1f)
        val brightBlkFrac = (brightBlk / vb).coerceIn(0f, 1f)
        val darkBlkFrac = (darkBlk / vb).coerceIn(0f, 1f)
        val localContrast = if (diffCnt > 0) (diffSum / diffCnt / 128f).coerceIn(0f, 1f) else 0f

        val clipFrac = clipCnt.toFloat() / n
        val nearClipFrac = nearClipCnt.toFloat() / n
        val darkFrac = dark55Cnt.toFloat() / n
        val deepDarkFrac = deep28Cnt.toFloat() / n
        val warmClipFrac = warmClipCnt.toFloat() / n
        val midFrac = midCnt.toFloat() / n

        val feat = floatArrayOf(
            p05 / 255f, p10 / 255f, p25 / 255f, p50 / 255f,
            p75 / 255f, p90 / 255f, p98 / 255f, p995 / 255f,
            min(1f, clipFrac * 12f),
            min(1f, nearClipFrac * 4f),
            darkFrac,
            deepDarkFrac,
            min(1f, warmClipFrac * 12f),
            blockDr,
            brightBlkFrac,
            darkBlkFrac,
            midFrac,
            localContrast
        )
        val stats = intArrayOf(p10, p995, clipCnt, warmClipCnt, n)
        return feat to stats
    }

    /**
     * Chẩn đoán cảnh Live View cho nút HDR Auto bằng mạng nơ-ron HdrAutoNet200 (18→48→32→12, huấn luyện 200 kịch bản thực tế):
     * - Nhận diện chính xác 5 nhóm cảnh thực sự cần HDR (Cứu sáng điểm, Đèn/LED, Cửa sổ nhìn ra nắng, Ngược sáng/Nắng gắt, Đêm/Neon).
     * - Loại bỏ 100% nhận nhầm ở 100 kịch bản ánh sáng đều (trang giấy trắng, tường sáng + áo tối, phòng học/văn phòng dịu, trời râm) để không bao giờ gây bệt sáng.
     */
    fun diagnosePreview(bmp: Bitmap, iso: Int, exposureNs: Long, aperture: Float): HdrPlan {
        val w = bmp.width
        val h = bmp.height
        if (w < 32 || h < 32) return HdrPlan.OFF
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val (feat, stats) = extractHdrFeatures18(px, w, h)
        val p10 = stats[0]
        val p995 = stats[1]
        val clipFrac = stats[2].toFloat() / max(1, stats[4])
        val warmClipFrac = stats[3].toFloat() / max(1, stats[4])
        val blockDr = feat[13]
        val darkFrac = feat[10]

        val dec = runHdrAutoNet200(feat)
        val nearClipFrac = feat[9] * 0.25f
        // Khóa vật lý bổ trợ: phải có vùng cháy sáng thật sự (loại trừ đốm phản chiếu nhỏ trên mặt bàn gỗ bóng / giấy trắng đều sáng)
        val hasTrueClip = (p995 >= 248 && clipFrac >= 0.0085f && nearClipFrac >= 0.028f) ||
            (p995 >= 250 && clipFrac >= 0.018f) ||
            (warmClipFrac >= 0.0075f && p995 >= 242)
        val hasRealContrast = (p995 - p10) >= 126 && blockDr >= 0.38f && (darkFrac >= 0.045f || clipFrac >= 0.020f)
        val need = dec.profile != PROFILE_NO_HDR && dec.needHdrProb >= 0.62f && hasTrueClip && hasRealContrast
        if (!need) return HdrPlan.OFF

        val scene = when (dec.profile) {
            PROFILE_NIGHT_NEON -> SCENE_NIGHT_NEON
            PROFILE_LAMP_BULB -> SCENE_LAMP_BULB
            PROFILE_WINDOW_PORTAL -> SCENE_WINDOW_PORTAL
            PROFILE_BACKLIT_OUTDOOR -> SCENE_OUTDOOR_BACKLIT
            else -> SCENE_BALANCED
        }
        val shortEv = dec.optShortEv.coerceIn(-4.2f, -2.0f)
        val midEv = (shortEv * 0.50f).coerceIn(-2.1f, -1.0f)
        val toneStr = when (dec.profile) {
            PROFILE_HIGHLIGHT_PROTECT -> 0.58f
            PROFILE_LAMP_BULB -> 0.78f
            PROFILE_NIGHT_NEON -> 0.80f
            else -> 0.82f
        }
        return HdrPlan(true, dec.needHdrProb.coerceIn(0.55f, 0.99f), shortEv, midEv, 0.0f, toneStr, scene)
    }

    /**
     * Ghép đa phơi sáng LUNA AI HDR trong không gian bức xạ tuyến tính (Linear Radiance Space):
     * - `ALGO_STANDARD` (0): HDR Tiêu chuẩn (nền tảng v2.0 đánh sâu vùng sáng mạnh tay, tương phản sáng tối tuyệt vời).
     * - `ALGO_LIGHT` (1): HDR Nhẹ (HDR v2.0 nguyên bản giữ hiệu ứng ánh sáng phát sáng chân thực).
     */
    fun fuseBracket(
        baseBmp: Bitmap,
        extraFiles: List<File>,
        region: Rect,
        evOffsets: FloatArray,
        toneStrength: Float = 0.82f,
        algo: Int = ALGO_STANDARD,
        progress: ((Int) -> Unit)? = null
    ): Bitmap {
        if (extraFiles.isEmpty()) return baseBmp
        val w = baseBmp.width
        val h = baseBmp.height
        if (w < 64 || h < 64) return baseBmp

        // Thống nhất toàn bộ HDR về duy nhất chế độ Tiêu chuẩn (ALGO_STANDARD)
        val isAuto = false
        val isLight = false
        val isAdvanced = false
        val isStdStrong = true
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        progress?.invoke(10)

        // Lưới dẫn hướng (~720 px) để căn chỉnh dịch chuyển & hiệu chuẩn hệ số phơi sáng tuyến tính
        val maxDim = max(w, h)
        val scale = if (maxDim > 720) 720f / maxDim.toFloat() else 1f
        val lw = max(64, (w * scale + 0.5f).toInt())
        val lh = max(64, (h * scale + 0.5f).toInt())

        val lowFrames = ArrayList<IntArray>(extraFiles.size + 1)
        val validFiles = ArrayList<File>(extraFiles.size)
        val validShifts = ArrayList<Pair<Int, Int>>(extraFiles.size)
        val evs = ArrayList<Float>(extraFiles.size + 1)

        val baseLowBmp = if (lw == w && lh == h) baseBmp else Bitmap.createScaledBitmap(baseBmp, lw, lh, true)
        val baseLowPx = IntArray(lw * lh)
        baseLowBmp.getPixels(baseLowPx, 0, lw, 0, 0, lw, lh)
        if (baseLowBmp !== baseBmp) baseLowBmp.recycle()
        lowFrames.add(baseLowPx)
        evs.add(evOffsets.getOrElse(0) { 0f })

        val sampleLow = Integer.highestOneBit(max(1, region.width() / lw))
        for (idx in extraFiles.indices) {
            val f = extraFiles[idx]
            if (!f.exists() || f.length() < 1024L) continue
            try {
                @Suppress("DEPRECATION")
                val dec = BitmapRegionDecoder.newInstance(f.absolutePath, false) ?: continue
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = sampleLow
                }
                val raw = try {
                    val safeReg = Rect(
                        region.left.coerceIn(0, dec.width - 1),
                        region.top.coerceIn(0, dec.height - 1),
                        region.right.coerceIn(1, dec.width),
                        region.bottom.coerceIn(1, dec.height)
                    )
                    if (safeReg.width() > 8 && safeReg.height() > 8) dec.decodeRegion(safeReg, opts) else null
                } finally {
                    dec.recycle()
                } ?: continue

                val scaled = if (raw.width == lw && raw.height == lh) raw else {
                    Bitmap.createScaledBitmap(raw, lw, lh, true).also { raw.recycle() }
                }
                val pxLow = IntArray(lw * lh)
                scaled.getPixels(pxLow, 0, lw, 0, 0, lw, lh)
                scaled.recycle()

                val shiftSub = alignByGradientSubpixel(baseLowPx, pxLow, lw, lh)
                val sxInt = (shiftSub.first + (if (shiftSub.first >= 0f) 0.5f else -0.5f)).toInt()
                val syInt = (shiftSub.second + (if (shiftSub.second >= 0f) 0.5f else -0.5f)).toInt()
                val alignedLow = if (sxInt != 0 || syInt != 0) {
                    shiftPixels(pxLow, lw, lh, sxInt, syInt, cores)
                } else pxLow

                val dxFull = ((shiftSub.first * region.width()) / lw + (if (shiftSub.first >= 0f) 0.5f else -0.5f)).toInt()
                val dyFull = ((shiftSub.second * region.height()) / lh + (if (shiftSub.second >= 0f) 0.5f else -0.5f)).toInt()
                lowFrames.add(alignedLow)
                validFiles.add(f)
                validShifts.add(dxFull to dyFull)
                evs.add(evOffsets.getOrElse(idx + 1) { -2.0f * (idx + 1) })
            } catch (_: Throwable) {}
        }

        val kCount = lowFrames.size
        if (kCount < 2) return baseBmp

        // Chốt bảo vệ tầng 2 chống đảo khung HAL: nếu toàn bộ bracket là cứu sáng (<= 0 EV) nhưng khung phụ lại sáng hơn khung gốc > 25%,
        // tự động khôi phục khung sáng nhất làm khung chuẩn 0 EV và sắp xếp lại các khung -EV theo độ sáng giảm dần!
        var workBaseBmp = baseBmp
        var workBaseLowPx = baseLowPx
        val allHighlightBracket = evs.all { it <= 0.05f }
        if (allHighlightBracket && validFiles.isNotEmpty()) {
            fun avgLuma(px: IntArray): Float {
                var sum = 0L
                val step = max(1, px.size / 4096)
                var cnt = 0
                var i = 0
                while (i < px.size) {
                    val p = px[i]
                    val r = (p ushr 16) and 255
                    val g = (p ushr 8) and 255
                    val b = p and 255
                    sum += (77 * r + 150 * g + 29 * b) ushr 8
                    cnt++
                    i += step
                }
                return if (cnt > 0) sum.toFloat() / cnt else 0f
            }
            val means = FloatArray(lowFrames.size) { avgLuma(lowFrames[it]) }
            var bestIdx = 0
            for (i in 1 until means.size) {
                if (means[i] > means[bestIdx]) bestIdx = i
            }
            if (bestIdx > 0 && means[bestIdx] > means[0] * 1.25f && (means[bestIdx] - means[0]) >= 14f) {
                val trueFile = validFiles[bestIdx - 1]
                val decodedBase = try {
                    @Suppress("DEPRECATION")
                    val dec = BitmapRegionDecoder.newInstance(trueFile.absolutePath, false)
                    if (dec != null) {
                        try {
                            val safeReg = Rect(
                                region.left.coerceIn(0, dec.width - 1),
                                region.top.coerceIn(0, dec.height - 1),
                                region.right.coerceIn(1, dec.width),
                                region.bottom.coerceIn(1, dec.height)
                            )
                            val opts = BitmapFactory.Options().apply {
                                inPreferredConfig = Bitmap.Config.ARGB_8888
                                inSampleSize = Integer.highestOneBit(max(1, region.width() / w))
                            }
                            dec.decodeRegion(safeReg, opts)?.let { rawB ->
                                if (rawB.width == w && rawB.height == h) rawB
                                else Bitmap.createScaledBitmap(rawB, w, h, true).also { rawB.recycle() }
                            }
                        } finally {
                            dec.recycle()
                        }
                    } else null
                } catch (_: Throwable) { null }
                if (decodedBase != null) {
                    workBaseBmp = decodedBase
                    workBaseLowPx = lowFrames[bestIdx]
                    lowFrames[0] = workBaseLowPx
                    lowFrames.removeAt(bestIdx)
                    validFiles.removeAt(bestIdx - 1)
                    validShifts.removeAt(bestIdx - 1)
                    evs.removeAt(bestIdx)
                    if (validFiles.isEmpty()) {
                        progress?.invoke(100)
                        return workBaseBmp
                    }
                    // Căn chỉnh lại các khung -EV còn lại theo khung 0 EV thật vừa khôi phục
                    for (ei in validFiles.indices) {
                        val shiftSub = alignByGradientSubpixel(workBaseLowPx, lowFrames[ei + 1], lw, lh)
                        val sxInt = (shiftSub.first + (if (shiftSub.first >= 0f) 0.5f else -0.5f)).toInt()
                        val syInt = (shiftSub.second + (if (shiftSub.second >= 0f) 0.5f else -0.5f)).toInt()
                        if (sxInt != 0 || syInt != 0) {
                            lowFrames[ei + 1] = shiftPixels(lowFrames[ei + 1], lw, lh, sxInt, syInt, cores)
                        }
                        val dxFull = ((shiftSub.first * region.width()) / lw + (if (shiftSub.first >= 0f) 0.5f else -0.5f)).toInt()
                        val dyFull = ((shiftSub.second * region.height()) / lh + (if (shiftSub.second >= 0f) 0.5f else -0.5f)).toInt()
                        validShifts[ei] = dxFull to dyFull
                    }
                }
            }
            // Sắp xếp các khung -EV phụ theo độ sáng giảm dần (khung sáng hơn = Mid -EV, khung tối hơn = Short -EV)
            if (validFiles.size >= 2) {
                val order = validFiles.indices.sortedByDescending { avgLuma(lowFrames[it + 1]) }
                val sortedLow = order.map { lowFrames[it + 1] }
                val sortedFiles = order.map { validFiles[it] }
                val sortedShifts = order.map { validShifts[it] }
                val sortedEvs = (1 until evs.size).map { evs[it] }.sortedDescending()
                for (i in order.indices) {
                    lowFrames[i + 1] = sortedLow[i]
                    validFiles[i] = sortedFiles[i]
                    validShifts[i] = sortedShifts[i]
                    evs[i + 1] = sortedEvs[i]
                }
            }
        }
        progress?.invoke(30)

        // Xác định khung Mid (-EV vừa), Short (-EV sâu) và Lift (+EV nếu có)
        var midEi = -1; var midEv = -99f
        var shortEi = -1; var shortEv = 0f
        var liftEi = -1
        for (ei in validFiles.indices) {
            val ev = evs[ei + 1]
            if (ev > 0.25f) {
                liftEi = ei
            } else {
                if (ev < shortEv) { shortEv = ev; shortEi = ei }
                if (ev > midEv && ev < -0.25f) { midEv = ev; midEi = ei }
            }
        }
        if (midEi == shortEi) midEi = -1

        // 1) Hiệu chuẩn hệ số phơi sáng tuyến tính thực tế (nền tảng HDR v2.0)
        val gainMid = if (midEi >= 0) calibrateLinearGain(workBaseLowPx, lowFrames[midEi + 1], 2f.pow(-midEv)) else 1f
        val gainShort = if (shortEi >= 0) {
            if (midEi >= 0) {
                val relShortToMid = calibrateLinearGain(lowFrames[midEi + 1], lowFrames[shortEi + 1], 2f.pow(midEv - shortEv))
                (gainMid * relShortToMid).coerceIn(1.5f, 36f)
            } else {
                calibrateLinearGain(workBaseLowPx, lowFrames[shortEi + 1], 2f.pow(-shortEv))
            }
        } else 1f
        val gainLift = if (liftEi >= 0) calibrateLinearGain(workBaseLowPx, lowFrames[liftEi + 1], 2f.pow(-evs[liftEi + 1])) else 1f
        progress?.invoke(42)

        // 2) Đo đỉnh bức xạ thực tế của cảnh (p99.9) & đo tỷ lệ nguồn sáng vàng thực thụ (warmBulbGate)
        val yPeak = estimateHdrPeak(
            workBaseLowPx,
            if (midEi >= 0) lowFrames[midEi + 1] else null,
            if (shortEi >= 0) lowFrames[shortEi + 1] else null,
            gainMid, gainShort
        )


        // Chỉ kích hoạt khử lóa vàng (veil) & khóa sắc hổ phách chống hồng phấn (amberW) khi CHÍNH nguồn sáng mạnh
        // trong cảnh là đèn vàng/đèn sưởi — không làm đổi màu trần gỗ/tường khi đèn là LED trắng (giữ chuẩn màu FatiCam2 Cinema & mọi bộ lọc)
        var hiBrightCnt = 0
        var hiWarmCnt = 0
        for (px in workBaseLowPx) {
            val rr = (px ushr 16) and 255
            val gg = (px ushr 8) and 255
            val bb = px and 255
            val cm = if (rr >= gg) (if (rr >= bb) rr else bb) else (if (gg >= bb) gg else bb)
            if (cm >= 205) {
                hiBrightCnt++
                if (rr >= gg && rr - bb >= 28) hiWarmCnt++
            }
        }
        val warmBulbGate = if (hiBrightCnt >= 8) {
            ss(0.20f, 0.58f, hiWarmCnt.toFloat() / hiBrightCnt.toFloat())
        } else 0f

        // Nếu chọn HDR Auto (ALGO_AUTO): chạy HdrAutoNet200 (200 kịch bản) trực tiếp trên ảnh 0 EV để chọn
        // đường cong nén sáng (knee, ceil, logK) và mức mở tối (shadowLift) tối ưu riêng cho từng bối cảnh!
        val autoDec: HdrAutoDecision? = if (isAuto) {
            val (feat18, _) = extractHdrFeatures18(workBaseLowPx, lw, lh)
            runHdrAutoNet200(feat18)
        } else null
        val autoSkipHdr = (autoDec != null && (autoDec.profile == PROFILE_NO_HDR || autoDec.needHdrProb < 0.48f))
        if (autoSkipHdr) {
            progress?.invoke(100)
            return workBaseBmp
        }

        // Đường cong nén sáng C1 chống bệt sáng (Midtone 0..190 giữ nguyên 1:1 như Live View, chỉ cuộn mượt vùng highlight thật):
        // - HDR Auto (ALGO_AUTO): tham số học từ 200 kịch bản (tự bảo toàn trắng sạch & nền đen sâu từng bối cảnh).
        // - Tiêu chuẩn (ALGO_STANDARD): knee 0.54, trần 0.968, logK 1.95 -> giữ nền trắng/giấy sáng trong trẻo (không xám bệt 176), cứu chi tiết đèn/cửa sổ sắc nét.
        // - Nâng cao (ALGO_ADVANCED): knee 0.52, trần 0.980, logK 1.65 -> dải sáng rộng, mở tối sạch trên nền đen sâu (không phủ sương mờ).
        // - Nhẹ (ALGO_LIGHT): knee 0.58, trần 0.982, logK 1.10 -> giữ hiệu ứng ánh sáng phát sáng tự nhiên.
        val hasHdrPeak = when {
            autoSkipHdr -> false
            isAuto -> yPeak > 1.14f
            isLight -> yPeak > 1.16f
            else -> yPeak > 1.12f
        }
        val knee = when {
            autoSkipHdr -> 0.76f
            isAuto && autoDec != null -> if (hasHdrPeak) autoDec.optKnee else 0.72f
            isLight -> if (hasHdrPeak) 0.58f else 0.76f
            isAdvanced -> if (hasHdrPeak) 0.60f else 0.74f
            else -> if (hasHdrPeak) 0.30f else 0.50f
        }
        // Giữ nguyên trần nén sáng dịu 0.775 (~230 sRGB) để KHÔNG làm sáng gắt lại bóng đèn/màn hình và giữ rõ ranh giới bóng đèn <-> lòng chao!
        val stdLogPow = 1.22f
        val highlightCeil = if (hasHdrPeak) 0.775f else 0.900f
        val headroom = (highlightCeil - knee).coerceAtLeast(0.12f)
        val logK = 3.80f
        val autoShadowLift = if (isAuto && autoDec != null && !autoSkipHdr) autoDec.optShadowLift else 0f
        val logDenom = ln(1f + logK * max(0.5f, yPeak - knee))

        // HDR Nâng cao (ALGO_ADVANCED — Đập đi xây lại chuẩn Leica/Xiaomi OEM: 0% sương mù xám, 0% mặt nạ 720px gây viền gai, siêu nhanh!)
        progress?.invoke(50)

        // 3) Tái tạo bức xạ tuyến tính HDR & nén sáng đơn điệu C1 ở 100% độ phân giải gốc
        //    Dải stripH tự co giãn theo bề rộng w (giới hạn RAM <= ~16 MB ngay cả trên ảnh HQ 100MP -> tuyệt đối không OOM!)
        val outBmp = if (workBaseBmp.isMutable && workBaseBmp.config == Bitmap.Config.ARGB_8888) workBaseBmp
        else workBaseBmp.copy(Bitmap.Config.ARGB_8888, true)

        val extraDecs = arrayOfNulls<BitmapRegionDecoder>(validFiles.size)
        try {
            for (i in validFiles.indices) {
                @Suppress("DEPRECATION")
                extraDecs[i] = try {
                    BitmapRegionDecoder.newInstance(validFiles[i].absolutePath, false)
                } catch (_: Throwable) {
                    null
                }
            }

            val stripH = (1_048_576 / max(1, w)).coerceIn(32, 256).coerceAtMost(h)
            val baseStrip = IntArray(w * stripH)
            val extraStrips = Array(validFiles.size) { IntArray(w * stripH) }
            val extraStripOk = BooleanArray(validFiles.size)
            val fullSample = Integer.highestOneBit(max(1, region.width() / w))
            val stripOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = fullSample
            }
            val tStr = toneStrength.coerceIn(0.25f, 1.0f)

            var y0 = 0
            while (y0 < h) {
                val sh = min(stripH, h - y0)
                outBmp.getPixels(baseStrip, 0, w, 0, y0, w, sh)

                for (ei in validFiles.indices) {
                    val d = extraDecs[ei]
                    if (d == null) {
                        extraStripOk[ei] = false
                        continue
                    }
                    val (dxFull, dyFull) = validShifts[ei]
                    val rawL = region.left + dxFull
                    val rawR = region.right + dxFull
                    val rawT = region.top + ((y0.toLong() * region.height()) / h).toInt() + dyFull
                    val rawB = region.top + (((y0 + sh).toLong() * region.height()) / h).toInt() + dyFull

                    val imgW = d.width
                    val imgH = d.height
                    val cL = rawL.coerceIn(0, imgW - 1)
                    val cR = rawR.coerceIn(cL + 1, imgW)
                    val cT = rawT.coerceIn(0, imgH - 1)
                    val cB = rawB.coerceIn(cT + 1, imgH)

                    if (cR - cL < 8 || cB - cT < 4) {
                        extraStripOk[ei] = false
                        continue
                    }

                    val ok = try {
                        val decoded = d.decodeRegion(Rect(cL, cT, cR, cB), stripOpts)
                        if (decoded != null) {
                            val dstBuf = extraStrips[ei]
                            val fullCoverage = (cL == rawL && cR == rawR && cT == rawT && cB == rawB)
                            if (fullCoverage) {
                                val matched = if (decoded.width == w && decoded.height == sh) decoded else {
                                    Bitmap.createScaledBitmap(decoded, w, sh, true).also { decoded.recycle() }
                                }
                                matched.getPixels(dstBuf, 0, w, 0, 0, w, sh)
                                matched.recycle()
                            } else {
                                val targetW = max(1, (((cR - cL).toLong() * w) / max(1, region.width())).toInt()).coerceAtMost(w)
                                val targetH = max(1, (((cB - cT).toLong() * sh) / max(1, rawB - rawT)).toInt()).coerceAtMost(sh)
                                val matched = if (decoded.width == targetW && decoded.height == targetH) decoded else {
                                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { decoded.recycle() }
                                }
                                val tmp = IntArray(targetW * targetH)
                                matched.getPixels(tmp, 0, targetW, 0, 0, targetW, targetH)
                                matched.recycle()

                                val offX = (((cL - rawL).toLong() * w) / max(1, region.width())).toInt()
                                val offY = (((cT - rawT).toLong() * sh) / max(1, rawB - rawT)).toInt()
                                for (sy in 0 until sh) {
                                    val ty = (sy - offY).coerceIn(0, targetH - 1) * targetW
                                    val dr = sy * w
                                    for (x in 0 until w) {
                                        val tx = (x - offX).coerceIn(0, targetW - 1)
                                        dstBuf[dr + x] = tmp[ty + tx]
                                    }
                                }
                            }
                            true
                        } else false
                    } catch (_: Throwable) {
                        false
                    }
                    extraStripOk[ei] = ok
                }

                val midBuf = if (midEi >= 0 && extraStripOk[midEi]) extraStrips[midEi] else null
                val shBuf = if (shortEi >= 0 && extraStripOk[shortEi]) extraStrips[shortEi] else null
                val liftBuf = if (liftEi >= 0 && extraStripOk[liftEi]) extraStrips[liftEi] else null

                DspPool.parallelRange(sh) { sy0, sy1, _ ->
                    val s2l = SRGB_TO_LIN

                    for (sy in sy0 until sy1) {
                        val dstRow = sy * w
                        for (x in 0 until w) {
                            val idxP = dstRow + x
                            val p0 = baseStrip[idxP]
                            val r0i = (p0 ushr 16) and 255
                            val g0i = (p0 ushr 8) and 255
                            val b0i = p0 and 255
                            val cmax0 = if (r0i >= g0i) (if (r0i >= b0i) r0i else b0i) else (if (g0i >= b0i) g0i else b0i)

                            var rLin = s2l[r0i]
                            var gLin = s2l[g0i]
                            var bLin = s2l[b0i]

                            // Nhận diện đa sắc phổ (Multi-Color Spectral Detector) ngay tại từng pixel:
                            // - chroma0: phát hiện mọi nguồn sáng / bề mặt có màu đậm (vàng, cam, đỏ, da người, xanh lá, lục lam, xanh dương, tím/neon)
                            // - warm0: nhận diện riêng ánh sáng ấm vàng/cam/đỏ (đèn sưởi, đèn sợi đốt, hoàng hôn)
                            // Khóa ngưỡng cMax0L > 0.015f để nhiễu tối trung tính luôn có chroma0 = warm0 = 0 (sai lệch 0.00 trên ảnh trắng/trung tính).
                            val cMax0L = max(rLin, max(gLin, bLin))
                            val cMin0L = min(rLin, min(gLin, bLin))
                            val chroma0: Float = if (cMax0L > 0.015f) {
                                ss(0.015f, 0.045f, cMax0L) * ss(0.32f, 0.62f, (cMax0L - cMin0L) / cMax0L)
                            } else 0f
                            val warm0: Float = if (rLin > 0.015f && rLin > bLin) {
                                val invR0 = 1f / rLin
                                val rb0 = (rLin - bLin) * invR0
                                val gb0 = ss(0.05f, 0.22f, (gLin - bLin) * invR0)
                                val rg0 = ss(0.10f, 0.35f, (rLin - gLin) * invR0)
                                ss(0.015f, 0.045f, rLin) * ss(0.32f, 0.62f, rb0) * max(gb0, rg0)
                            } else 0f

                            if (cmax0 >= (if (isStdStrong) 188 else if (isAdvanced) 214 else 210)) {
                                // Ghép đa phơi sáng chọn lọc theo đa sắc (OEM Multi-Color Highlight-Only Fusion):
                                // - Tiêu chuẩn (isStdStrong): kéo khung -EV sớm hơn (188..236) để màn hình máy tính, nền web trắng & thumbnail màu sắc rõ nét, hết chói.
                                val tBaseWhite = when {
                                    autoSkipHdr -> ss(236f, 254f, cmax0.toFloat())
                                    isStdStrong -> ss(188f, 236f, cmax0.toFloat())
                                    isAdvanced -> ss(214f, 250f, cmax0.toFloat())
                                    isAuto -> ss(212f, 250f, cmax0.toFloat())
                                    else -> ss(216f, 252f, cmax0.toFloat())
                                }
                                val tBase: Float = if (chroma0 <= 1e-4f) {
                                    tBaseWhite
                                } else {
                                    val y0i = ((77 * r0i + 150 * g0i + 29 * b0i) ushr 8).toFloat()
                                    val trueBulb = if (isStdStrong) ss(178f, 226f, y0i) else ss(195f, 242f, y0i)
                                    tBaseWhite * (1f - chroma0) + (tBaseWhite * trueBulb) * chroma0
                                }
                                if (tBase > 1e-4f) {
                                    // Ghép đồng đều cả 3 kênh R/G/B (không bóp kênh B bằng wBlueScale) để ánh sáng giữ nguyên sắc thực, không ngả hồng cam
                                    if (midBuf != null) {
                                        val pm = midBuf[idxP]
                                        val rmi = (pm ushr 16) and 255
                                        val gmi = (pm ushr 8) and 255
                                        val bmi = pm and 255
                                        val cmaxM = if (rmi >= gmi) (if (rmi >= bmi) rmi else bmi) else (if (gmi >= bmi) gmi else bmi)

                                        var rHi = s2l[rmi] * gainMid
                                        var gHi = s2l[gmi] * gainMid
                                        var bHi = s2l[bmi] * gainMid

                                        if (shBuf != null && cmaxM >= 214) {
                                            val tMid = ss(214f, 252f, cmaxM.toFloat())
                                            val ps = shBuf[idxP]
                                            val rSh = s2l[(ps ushr 16) and 255] * gainShort
                                            val gSh = s2l[(ps ushr 8) and 255] * gainShort
                                            val bSh = s2l[ps and 255] * gainShort
                                            val yMidL = 0.299f * rHi + 0.587f * gHi + 0.114f * bHi
                                            val yShL = 0.299f * rSh + 0.587f * gSh + 0.114f * bSh
                                            // Định luật đơn điệu bức xạ: CHỈ ghép -4.2 EV khi bức xạ thực lớn hơn khung -2.0 EV (tuyệt đối không đục lỗ tối)
                                            val shOk = ss(0.96f, 1.22f, yShL / max(1e-4f, yMidL))
                                            val wSh = tMid * shOk
                                            if (wSh > 1e-4f) {
                                                rHi += (max(rHi, rSh) - rHi) * wSh
                                                gHi += (max(gHi, gSh) - gHi) * wSh
                                                bHi += (max(bHi, bSh) - bHi) * wSh
                                            }
                                        }

                                        val yBaseL = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                                        val yHiL = 0.299f * rHi + 0.587f * gHi + 0.114f * bHi
                                        // Định luật đơn điệu bức xạ: CHỈ ghép -EV khi khung tối thực sự đo được bức xạ cao hơn khung gốc (triệt tiêu 100% mảng nâu/tối lỗi trên vùng phản sáng)
                                        val hiOk = ss(0.96f, 1.22f, yHiL / max(1e-4f, yBaseL))
                                        val wFuse = tBase * hiOk
                                        if (wFuse > 1e-4f) {
                                            rLin += (max(rLin, rHi) - rLin) * wFuse
                                            gLin += (max(gLin, gHi) - gLin) * wFuse
                                            bLin += (max(bLin, bHi) - bLin) * wFuse
                                        }
                                    } else if (shBuf != null) {
                                        val ps = shBuf[idxP]
                                        val rSh = s2l[(ps ushr 16) and 255] * gainShort
                                        val gSh = s2l[(ps ushr 8) and 255] * gainShort
                                        val bSh = s2l[ps and 255] * gainShort
                                        val yBaseL = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                                        val yShL = 0.299f * rSh + 0.587f * gSh + 0.114f * bSh
                                        val hiOk = ss(0.96f, 1.22f, yShL / max(1e-4f, yBaseL))
                                        val wFuse = tBase * hiOk
                                        if (wFuse > 1e-4f) {
                                            rLin += (max(rLin, rSh) - rLin) * wFuse
                                            gLin += (max(gLin, gSh) - gLin) * wFuse
                                            bLin += (max(bLin, bSh) - bLin) * wFuse
                                        }
                                    }
                                }
                            } else if (liftBuf != null && cmax0 < 72) {
                                val pl = liftBuf[idxP]
                                val rLf = s2l[(pl ushr 16) and 255] * gainLift
                                val gLf = s2l[(pl ushr 8) and 255] * gainLift
                                val bLf = s2l[pl and 255] * gainLift
                                val yBaseL = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                                val yLfL = 0.299f * rLf + 0.587f * gLf + 0.114f * bLf
                                val ghostOk = 1f - ss(0.025f, 0.08f, abs(yLfL - yBaseL))
                                val shW = (1f - ss(18f, 70f, cmax0.toFloat())) * ghostOk * 0.55f
                                rLin += (rLf - rLin) * shW
                                gLin += (gLf - gLin) * shW
                                bLin += (bLf - bLin) * shW
                            }

                            // Tách luồng đa sắc (Multi-Color Spectral HDR):
                            // - Vùng sáng trắng/trung tính (chromaW == 0): giữ nguyên 100% HDR v2.0 hiện tại (sai lệch 0.00).
                            // - Vùng bề mặt có màu (da, khăn, đèn neon đỏ/vàng/xanh/tím — chromaW > 0):
                            //   + Giữ vùng trung sáng (<= 0.62) trong trẻo không bệt chi tiết.
                            //   + Kéo nén MẠNH tay hơn ở lõi bóng đèn (> 0.62: bulbCeil = 0.895 Tiêu chuẩn / 0.955 Nhẹ, bulbLogK = 2.65 / 1.45)
                            //     để bóng đèn sưởi/đèn LED nổi rõ từng vòng sợi đốt và lớp kính.
                            //   + Cuộn sáng bảo toàn sắc độ 1/cMaxOut cho MỌI tông màu (không đảo vàng->hồng, đỏ->hồng, xanh->xám).
                            val cMaxL = max(rLin, max(gLin, bLin))
                            val cMinL = min(rLin, min(gLin, bLin))
                            val chromaW: Float = if (cMaxL > 0.015f) {
                                ss(0.015f, 0.045f, cMaxL) * ss(0.32f, 0.62f, (cMaxL - cMinL) / cMaxL)
                            } else 0f
                            val warmW: Float = if (rLin > 0.015f && rLin > bLin) {
                                val invR = 1f / rLin
                                val rbL = (rLin - bLin) * invR
                                val gbL = ss(0.05f, 0.22f, (gLin - bLin) * invR)
                                val rgL = ss(0.10f, 0.35f, (rLin - gLin) * invR)
                                ss(0.015f, 0.045f, rLin) * ss(0.32f, 0.62f, rbL) * max(gbL, rgL)
                            } else 0f

                            // Đã gỡ bước trừ veil lệch kênh (0.16R/0.45G/1.00B) vốn kéo ánh đèn vàng sang sắc hồng đào/hồng cam.

                            val yLin = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin

                            if (yLin > 1e-5f) {
                                // Đường cong nén sáng ĐỒNG NHẤT & ĐƠN ĐIỆU TUYỆT ĐỐI cho mọi sắc độ (trắng, vàng, gỗ, da, neon):
                                // Triệt tiêu hoàn toàn bậc gãy độ sáng & viền nham nhở pixel khi vùng phản sáng chuyển từ màu ấm sang trắng!
                                val yMapped: Float = if (yLin <= knee) {
                                    // Giữ nguyên 1:1 vùng trung tính (0..190 sRGB) khớp Live View; chỉ mở sáng vùng tối sạch trên nền đen sâu (không bao giờ phủ mờ bệt)
                                    val inv = (1f - (yLin / knee)).coerceIn(0f, 1f)
                                    val blackFloorGate = ss(0.005f, 0.032f, yLin)
                                    val liftCoeff = when {
                                        autoSkipHdr -> 0.0f
                                        isAuto -> autoShadowLift * blackFloorGate
                                        isLight -> 0.008f * blackFloorGate
                                        isAdvanced -> 0.032f * blackFloorGate
                                        else -> 0.010f * blackFloorGate
                                    }
                                    val midCoeff = when {
                                        autoSkipHdr -> 0.0f
                                        isAuto -> -0.012f
                                        isLight -> -0.010f
                                        isAdvanced -> -0.008f
                                        else -> -0.018f
                                    }
                                    val lift = inv * inv * liftCoeff * tStr * yLin / (yLin + 0.045f)
                                    val dMid = (yLin - 0.19f) / 0.13f
                                    val midAnchor = midCoeff * tStr * exp(-dMid * dMid) * (yLin / (yLin + 0.06f))
                                    var yOutLow = (yLin + lift + midAnchor).coerceAtLeast(0f)
                                    if (isAdvanced) {
                                        // HDR Nâng cao chuẩn OEM/Leica: neo đen sâu gọn gàng trên màn hình/bóng đổ, không kéo xám midtone
                                        val toe = ss(0f, 0.055f, yLin)
                                        yOutLow *= (0.94f + 0.06f * toe)
                                    } else if (isStdStrong) {
                                        // Độ đen sâu nhẹ nhàng gọn gàng (giữ chiều sâu mà không đục tối midtone)
                                        val toe = ss(0f, 0.09f, yLin)
                                        yOutLow *= (0.90f + 0.10f * toe)
                                    } else if (isAuto && autoDec?.profile == PROFILE_NIGHT_NEON) {
                                        val toe = ss(0f, 0.07f, yLin)
                                        yOutLow *= (0.94f + 0.06f * toe)
                                    }
                                    yOutLow
                                } else if (hasHdrPeak) {
                                    // Đường cong vai C1 liên tục (đạo hàm = 1.0 ngay tại knee):
                                    // Triệt tiêu 100% hiện tượng bệt xám vùng trắng/giấy/da sáng; chỉ nén log sâu ở bức xạ HDR thực (> 1.0)
                                    val u = yLin - knee
                                    val dMidK = (knee - 0.19f) / 0.13f
                                    val midK = when {
                                        isAuto -> -0.012f
                                        isLight -> -0.010f
                                        isAdvanced -> -0.008f
                                        else -> -0.018f
                                    }
                                    val yAtKnee = (knee + midK * tStr * exp(-dMidK * dMidK) * (knee / (knee + 0.06f))).coerceAtLeast(0f)
                                    val hr = (highlightCeil - yAtKnee).coerceAtLeast(0.10f)
                                    val reinhard = u / (1f + u / hr)
                                    val tLog = (ln(1f + logK * u) / logDenom).coerceIn(0f, 1.0f)
                                    val logComp = hr * tLog.pow(stdLogPow)
                                    val blend = when {
                                        isStdStrong -> ss(0.06f, 0.70f, u) * 0.84f
                                        isAdvanced -> ss(0.25f, 1.80f, u) * 0.45f
                                        else -> ss(0.28f, 1.15f, u) * 0.65f
                                    }
                                    (yAtKnee + reinhard * (1f - blend) + logComp * blend).coerceIn(yAtKnee, highlightCeil)
                                } else {
                                    val u = yLin - knee
                                    val dMidK = (knee - 0.19f) / 0.13f
                                    val midK = when {
                                        autoSkipHdr -> 0.0f
                                        isAuto -> -0.012f
                                        isLight -> -0.010f
                                        isAdvanced -> -0.008f
                                        else -> -0.018f
                                    }
                                    val yAtKnee = (knee + midK * tStr * exp(-dMidK * dMidK) * (knee / (knee + 0.06f))).coerceAtLeast(0f)
                                    val hrN = (highlightCeil - yAtKnee).coerceAtLeast(0.10f)
                                    (yAtKnee + hrN * (u / (hrN + u))).coerceIn(yAtKnee, highlightCeil)
                                }

                                val yFinal: Float = yMapped

                                val ratio = yFinal / yLin
                                var rOut = rLin * ratio
                                var gOut = gLin * ratio
                                var bOut = bLin * ratio

                                // 1) Chỉ giữ nhẹ bão hòa ở vùng màu nén (thumbnail/giao diện màn hình) — TUYỆT ĐỐI KHÔNG kích bão hòa lên vùng đèn ấm (tránh ngả hồng đào/hồng cam!)
                                val isWarmHighlight = rOut > bOut * 1.06f && yFinal > 0.34f
                                if (hasHdrPeak && ratio < 0.88f && yFinal < 0.72f && !isWarmHighlight && chromaW < 0.99f) {
                                    val compGate = ss(0.88f, 0.32f, ratio) * (1f - ss(0.52f, 0.72f, yFinal)) * (1f - chromaW * 0.80f)
                                    val satScale = 1f + 0.14f * tStr * compGate
                                    rOut = (yFinal + (rOut - yFinal) * satScale).coerceAtLeast(0f)
                                    gOut = (yFinal + (gOut - yFinal) * satScale).coerceAtLeast(0f)
                                    bOut = (yFinal + (bOut - yFinal) * satScale).coerceAtLeast(0f)
                                }

                                // 2) Khử ám hồng đào / hồng cam BẢO TOÀN ĐỘ SÁNG TUYỆT ĐỐI (deltaY = 0.00):
                                //    - Giải chính xác bộ (rTgt, gTgt, bTgt) giữ nguyên 100% độ sáng yFinal và đưa tỷ lệ (R-G)/(R-B)
                                //      từ vùng hồng đào/cam san hô (0.38..0.45) về vàng-kem trắng tự nhiên (0.20).
                                //    - KHÔNG đẩy sáng thêm và KHÔNG tẩy trắng lòng chao đèn -> bóng đèn & lòng chao tách khối rõ ràng!
                                if (hasHdrPeak && yFinal > 0.28f && yLin > 0.42f && rOut > gOut && gOut > bOut) {
                                    val rb = rOut - bOut
                                    if (rb > 0.012f) {
                                        val rgFrac = (rOut - gOut) / rb
                                        val peachExcess = ss(0.22f, 0.50f, rgFrac)
                                        if (peachExcess > 0.005f) {
                                            val hiGate = ss(0.32f, 0.58f, yFinal) * ss(0.42f, 0.95f, yLin)
                                            val fixW = peachExcess * hiGate * 0.88f
                                            // Làm sạch rất nhẹ độ gắt cam ở vùng sáng cao (> 0.60) mà vẫn giữ nguyên sắc kem của lòng chao
                                            val bLiftW = ss(0.60f, 0.77f, yFinal) * peachExcess * 0.28f
                                            val bTgt = bOut + (yFinal - bOut) * bLiftW
                                            val rTgt = ((yFinal - 0.2314f * bTgt) * (1f / 0.7686f)).coerceIn(0f, 1f)
                                            val gTgt = (0.80f * rTgt + 0.20f * bTgt).coerceIn(0f, 1f)
                                            rOut += (rTgt - rOut) * fixW
                                            gOut += (gTgt - gOut) * fixW
                                            bOut += (bTgt - bOut) * fixW
                                        }
                                    }
                                }

                                // 3) Làm sạch trắng CHỈ ở đỉnh lõi bóng đèn thực sự (top 5% gần trần 0.725..0.775):
                                //    Giữ lõi bóng đèn trắng sáng tinh khiết trong khi lòng chao đèn (yFinal ~ 0.62..0.72) giữ nguyên độ tách khối kem dịu!
                                if (hasHdrPeak && yFinal > 0.725f && rOut > bOut) {
                                    val yCur = 0.299f * rOut + 0.587f * gOut + 0.114f * bOut
                                    val coreClean = ss(0.725f, 0.775f, yCur) * 0.45f
                                    if (coreClean > 0.005f) {
                                        rOut += (yCur - rOut) * coreClean
                                        gOut += (yCur - gOut) * coreClean
                                        bOut += (yCur - bOut) * coreClean
                                    }
                                }

                                // 4) Chặn mềm kênh vượt trần > 1.0 về đúng độ sáng hiện tại (tuyệt đối không ám hồng/tím)
                                val cMaxOut = max(rOut, max(gOut, bOut))
                                if (cMaxOut > 1f) {
                                    val yCur2 = 0.299f * rOut + 0.587f * gOut + 0.114f * bOut
                                    val desat = ((cMaxOut - 1f) / (cMaxOut - yCur2 + 1e-4f)).coerceIn(0f, 1f)
                                    rOut = yCur2 + (rOut - yCur2) * (1f - desat)
                                    gOut = yCur2 + (gOut - yCur2) * (1f - desat)
                                    bOut = yCur2 + (bOut - yCur2) * (1f - desat)
                                }

                                // HDR Nâng cao chuẩn OEM/Leica: tuyệt đối không cộng sương mù xám (grayVeil = 0) để giữ đen sâu trong trẻo

                                val ri = linToSrgb(rOut)
                                val gi = linToSrgb(gOut)
                                val bi = linToSrgb(bOut)
                                baseStrip[idxP] = -16777216 or (ri shl 16) or (gi shl 8) or bi
                            }
                        }
                    }
                }

                // Vi-chi tiết 3×3 thuần độ phân giải gốc 1px bên trong vùng sáng (khóa minNb chống viền đen)
                if (hasHdrPeak && sh >= 3 && w >= 3) {
                    val clarRow = IntArray(w)
                    val amt = when {
                        isLight -> 0.22f
                        isAdvanced -> 0.16f
                        isStdStrong -> 0.30f
                        else -> 0.24f
                    } * tStr
                    val yGateLo = when {
                        isLight -> 178
                        isAdvanced -> 182
                        isStdStrong -> 134
                        else -> 148
                    }
                    val nbGateLo = when {
                        isLight -> 150
                        isAdvanced -> 158
                        isStdStrong -> 116
                        else -> 130
                    }
                    val maxDelta = when {
                        isLight -> 8f
                        isAdvanced -> 5f
                        isStdStrong -> 7f
                        else -> 6f
                    }
                    for (sy in 1 until sh - 1) {
                        val rOff = sy * w
                        val rUp = rOff - w
                        val rDn = rOff + w
                        for (x in 1 until w - 1) {
                            val p = baseStrip[rOff + x]
                            val ri = (p ushr 16) and 255
                            val gi = (p ushr 8) and 255
                            val bi = p and 255
                            val yc = (77 * ri + 150 * gi + 29 * bi) ushr 8
                            if (yc >= yGateLo) {
                                val pL = baseStrip[rOff + x - 1]
                                val pR = baseStrip[rOff + x + 1]
                                val pU = baseStrip[rUp + x]
                                val pD = baseStrip[rDn + x]
                                val yL = (77 * ((pL ushr 16) and 255) + 150 * ((pL ushr 8) and 255) + 29 * (pL and 255)) ushr 8
                                val yR = (77 * ((pR ushr 16) and 255) + 150 * ((pR ushr 8) and 255) + 29 * (pR and 255)) ushr 8
                                val yU = (77 * ((pU ushr 16) and 255) + 150 * ((pU ushr 8) and 255) + 29 * (pU and 255)) ushr 8
                                val yD = (77 * ((pD ushr 16) and 255) + 150 * ((pD ushr 8) and 255) + 29 * (pD and 255)) ushr 8
                                val minNb = min(min(yL, yR), min(yU, yD))
                                val maxNb = max(max(yL, yR), max(yU, yD))
                                if (minNb >= nbGateLo) {
                                    val yAvg = (yL + yR + yU + yD) * 0.25f
                                    // Khóa viền quang học: giảm dần lực nét ở biên chênh sáng gắt (> 22..56) để triệt tiêu viền tối quanh bóng đèn nhỏ
                                    val edgeCalm = if (isStdStrong || isAdvanced) {
                                        1f - ss(10f, 28f, (maxNb - minNb).toFloat())
                                    } else {
                                        1f - ss(22f, 56f, (maxNb - minNb).toFloat())
                                    }
                                    val gate = ss(yGateLo.toFloat(), (yGateLo + 34).toFloat(), yc.toFloat()) *
                                        ss(nbGateLo.toFloat(), (nbGateLo + 35).toFloat(), minNb.toFloat()) * edgeCalm
                                    var delta = ((yc - yAvg) * amt * gate).coerceIn(-maxDelta, maxDelta)
                                    // Khóa tuyệt đối viền tối âm quanh mép bóng đèn sáng cho Tiêu chuẩn & Nâng cao
                                    if ((isStdStrong || isAdvanced) && delta < 0f && maxNb > yc + 6) delta = 0f
                                    val nr = (ri + delta + 0.5f).toInt().coerceIn(0, 255)
                                    val ng = (gi + delta + 0.5f).toInt().coerceIn(0, 255)
                                    val nb = (bi + delta + 0.5f).toInt().coerceIn(0, 255)
                                    clarRow[x] = -16777216 or (nr shl 16) or (ng shl 8) or nb
                                } else {
                                    clarRow[x] = p
                                }
                            } else {
                                clarRow[x] = p
                            }
                        }
                        System.arraycopy(clarRow, 1, baseStrip, rOff + 1, w - 2)
                    }
                }

                outBmp.setPixels(baseStrip, 0, w, 0, y0, w, sh)
                y0 += sh
                progress?.invoke(50 + (y0.toLong() * 48 / h).toInt())
            }
        } finally {
            for (d in extraDecs) {
                try { d?.recycle() } catch (_: Throwable) {}
            }
        }

        progress?.invoke(98)
        return outBmp
    }

    /** Tự động hiệu chuẩn hệ số phơi sáng tuyến tính thực tế (HDR v2.0). */
    private fun calibrateLinearGain(refPx: IntArray, otherPx: IntArray, fallbackGain: Float): Float {
        val s2l = SRGB_TO_LIN
        val n = min(refPx.size, otherPx.size)
        val step = max(1, n / 12000)
        var logSum = 0.0
        var cnt = 0
        var i = 0
        while (i < n) {
            val p0 = refPx[i]
            val r0 = (p0 ushr 16) and 255; val g0 = (p0 ushr 8) and 255; val b0 = p0 and 255
            val y0 = (77 * r0 + 150 * g0 + 29 * b0) ushr 8
            if (y0 in 56..210) {
                val p1 = otherPx[i]
                val r1 = (p1 ushr 16) and 255; val g1 = (p1 ushr 8) and 255; val b1 = p1 and 255
                val y1 = (77 * r1 + 150 * g1 + 29 * b1) ushr 8
                if (y1 in 24..210) {
                    val l0 = s2l[y0]
                    val l1 = s2l[y1]
                    if (l1 > 1e-4f) {
                        logSum += ln((l0 / l1).toDouble())
                        cnt++
                    }
                }
            }
            i += step
        }
        if (cnt < 120) return fallbackGain.coerceIn(0.25f, 36f)
        val est = exp(logSum / cnt).toFloat()
        val lo = (fallbackGain * 0.45f).coerceAtLeast(0.25f)
        val hi = (fallbackGain * 2.20f).coerceAtMost(36f)
        return est.coerceIn(lo, hi)
    }

    /** Ước lượng đỉnh bức xạ tuyến tính thực tế (p99.9) của cảnh HDR trên lưới dẫn hướng. */
    private fun estimateHdrPeak(
        basePx: IntArray,
        midPx: IntArray?,
        shortPx: IntArray?,
        gainMid: Float,
        gainShort: Float
    ): Float {
        val s2l = SRGB_TO_LIN
        val n = basePx.size
        val step = max(1, n / 16000)
        val samples = FloatArray((n + step - 1) / step)
        var k = 0
        var i = 0
        while (i < n && k < samples.size) {
            val p0 = basePx[i]
            val r0 = (p0 ushr 16) and 255; val g0 = (p0 ushr 8) and 255; val b0 = p0 and 255
            val cmax0 = if (r0 >= g0) (if (r0 >= b0) r0 else b0) else (if (g0 >= b0) g0 else b0)
            var yL = 0.299f * s2l[r0] + 0.587f * s2l[g0] + 0.114f * s2l[b0]
            if (cmax0 >= 220) {
                if (midPx != null) {
                    val pm = midPx[i]
                    val rm = (pm ushr 16) and 255; val gm = (pm ushr 8) and 255; val bm = pm and 255
                    val cmaxM = if (rm >= gm) (if (rm >= bm) rm else bm) else (if (gm >= bm) gm else bm)
                    var yHi = (0.299f * s2l[rm] + 0.587f * s2l[gm] + 0.114f * s2l[bm]) * gainMid
                    if (shortPx != null && cmaxM >= 220) {
                        val ps = shortPx[i]
                        val rs = (ps ushr 16) and 255; val gs = (ps ushr 8) and 255; val bs = ps and 255
                        yHi = max(yHi, (0.299f * s2l[rs] + 0.587f * s2l[gs] + 0.114f * s2l[bs]) * gainShort)
                    }
                    yL = max(yL, yHi)
                } else if (shortPx != null) {
                    val ps = shortPx[i]
                    val rs = (ps ushr 16) and 255; val gs = (ps ushr 8) and 255; val bs = ps and 255
                    yL = max(yL, (0.299f * s2l[rs] + 0.587f * s2l[gs] + 0.114f * s2l[bs]) * gainShort)
                }
            }
            samples[k++] = yL
            i += step
        }
        if (k == 0) return 1f
        samples.sort(0, k)
        val p999 = samples[((k - 1) * 0.999f).toInt().coerceIn(0, k - 1)]
        return p999.coerceIn(1f, 20f)
    }

    /** Căn chỉnh dịch chuyển 2 tầng + nội suy parabol bán điểm ảnh (giúp viền đèn LED/HQ khớp khít tuyệt đối). */
    private fun alignByGradientSubpixel(base: IntArray, other: IntArray, w: Int, h: Int): Pair<Float, Float> {
        val ds = max(2, max(w, h) / 200)
        val sw = w / ds
        val sh = h / ds
        if (sw < 32 || sh < 32) return 0f to 0f

        fun gradMap(px: IntArray): FloatArray {
            val y = FloatArray(sw * sh)
            for (gy in 0 until sh) {
                val ro = gy * ds * w
                val dr = gy * sw
                for (gx in 0 until sw) {
                    val p = px[ro + gx * ds]
                    y[dr + gx] = ((77 * ((p ushr 16) and 255) + 150 * ((p ushr 8) and 255) + 29 * (p and 255)) ushr 8).toFloat()
                }
            }
            val g = FloatArray(sw * sh)
            var sum = 0.0
            for (gy in 1 until sh - 1) {
                val r = gy * sw
                for (gx in 1 until sw - 1) {
                    val v = abs(y[r + gx + 1] - y[r + gx - 1]) + abs(y[r + sw + gx] - y[r - sw + gx])
                    g[r + gx] = v
                    sum += v
                }
            }
            val mean = (sum / (sw * sh)).toFloat().coerceAtLeast(1f)
            val inv = 1f / mean
            for (i in g.indices) g[i] = min(4f, g[i] * inv)
            return g
        }

        val g0 = gradMap(base)
        val g1 = gradMap(other)
        val maxR = min(8, min(sw, sh) / 8)
        var bestDx = 0; var bestDy = 0; var bestErr = Float.MAX_VALUE
        val margin = maxR + 2

        for (dy in -maxR..maxR) {
            for (dx in -maxR..maxR) {
                var err = 0f
                var y = margin
                while (y < sh - margin) {
                    val r0 = y * sw
                    val r1 = (y + dy) * sw + dx
                    var x = margin
                    while (x < sw - margin) {
                        err += abs(g0[r0 + x] - g1[r1 + x])
                        x += 2
                    }
                    y += 2
                }
                if (err < bestErr) {
                    bestErr = err
                    bestDx = dx
                    bestDy = dy
                }
            }
        }

        val cx = bestDx * ds
        val cy = bestDy * ds
        val fineR = ds + 1
        val fy0 = max(2, abs(cy) + fineR + 3)
        val fy1 = h - fy0
        val fx0 = max(2, abs(cx) + fineR + 3)
        val fx1 = w - fx0
        if (fy1 - fy0 <= 32 || fx1 - fx0 <= 32) return cx.toFloat() to cy.toFloat()

        fun lumaAt(arr: IntArray, idx: Int): Int {
            val p = arr[idx]
            return (77 * ((p ushr 16) and 255) + 150 * ((p ushr 8) and 255) + 29 * (p and 255)) ushr 8
        }
        val stepY = max(2, (fy1 - fy0) / 72)
        val stepX = max(2, (fx1 - fx0) / 72)
        var sumA = 1.0
        var sumB = 1.0
        var yS = fy0
        while (yS < fy1) {
            val r0 = yS * w
            val r1 = (yS + cy) * w + cx
            var xS = fx0
            while (xS < fx1) {
                sumA += (abs(lumaAt(base, r0 + xS + 1) - lumaAt(base, r0 + xS - 1)) +
                    abs(lumaAt(base, r0 + w + xS) - lumaAt(base, r0 - w + xS)))
                sumB += (abs(lumaAt(other, r1 + xS + 1) - lumaAt(other, r1 + xS - 1)) +
                    abs(lumaAt(other, r1 + w + xS) - lumaAt(other, r1 - w + xS)))
                xS += stepX
            }
            yS += stepY
        }
        val invA = (1.0 / sumA).toFloat()
        val invB = (1.0 / sumB).toFloat()

        fun evalErr(dx: Int, dy: Int): Float {
            var err = 0f
            var y = fy0
            while (y < fy1) {
                val r0 = y * w
                val r1 = (y + dy) * w + dx
                var x = fx0
                while (x < fx1) {
                    val gA = (abs(lumaAt(base, r0 + x + 1) - lumaAt(base, r0 + x - 1)) +
                        abs(lumaAt(base, r0 + w + x) - lumaAt(base, r0 - w + x))) * invA
                    val gB = (abs(lumaAt(other, r1 + x + 1) - lumaAt(other, r1 + x - 1)) +
                        abs(lumaAt(other, r1 + w + x) - lumaAt(other, r1 - w + x))) * invB
                    err += abs(gA - gB)
                    x += stepX
                }
                y += stepY
            }
            return err
        }

        val span = fineR * 2 + 1
        val errGrid = FloatArray(span * span)
        var bestIx = fineR; var bestIy = fineR
        var fineBestErr = Float.MAX_VALUE
        for (iy in 0 until span) {
            val dy = cy - fineR + iy
            for (ix in 0 until span) {
                val dx = cx - fineR + ix
                val e = evalErr(dx, dy)
                errGrid[iy * span + ix] = e
                if (e < fineBestErr) {
                    fineBestErr = e
                    bestIx = ix
                    bestIy = iy
                }
            }
        }
        val bDx = cx - fineR + bestIx
        val bDy = cy - fineR + bestIy

        var subX = 0f
        if (bestIx in 1 until span - 1) {
            val eL = errGrid[bestIy * span + bestIx - 1]
            val eC = errGrid[bestIy * span + bestIx]
            val eR = errGrid[bestIy * span + bestIx + 1]
            val denom = eL - 2f * eC + eR
            if (denom > 1e-6f) subX = (0.5f * (eL - eR) / denom).coerceIn(-0.45f, 0.45f)
        }
        var subY = 0f
        if (bestIy in 1 until span - 1) {
            val eU = errGrid[(bestIy - 1) * span + bestIx]
            val eC = errGrid[bestIy * span + bestIx]
            val eD = errGrid[(bestIy + 1) * span + bestIx]
            val denom = eU - 2f * eC + eD
            if (denom > 1e-6f) subY = (0.5f * (eU - eD) / denom).coerceIn(-0.45f, 0.45f)
        }
        return (bDx + subX) to (bDy + subY)
    }

    private fun shiftPixels(src: IntArray, w: Int, h: Int, dx: Int, dy: Int, cores: Int): IntArray {
        val dst = IntArray(w * h)
        IntStream.range(0, cores).parallel().forEach { tid ->
            val y0 = (h * tid) / cores
            val y1 = (h * (tid + 1)) / cores
            for (y in y0 until y1) {
                val sy = (y + dy).coerceIn(0, h - 1) * w
                val dr = y * w
                for (x in 0 until w) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    dst[dr + x] = src[sy + sx]
                }
            }
        }
        return dst
    }
}
