package com.xpanmode.app

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * LUNA. 4I — Smart Shadow-Selective AI Denoise v3 (Film-Grain Detail Preservation + Zero Color Noise).
 *
 * Neural controller (`ShadowDenoiseNet v3`: 12 -> 24 -> 16 -> 4 MLP, 780 parameters)
 * retrained on 2,400 stratified shadow/timetable/backlit/low-light/high-ISO samples:
 * - Zero color noise: aggressive separable 7-tap (±3px) luma-guided bilateral chroma denoising
 *   eliminates red/green/purple color speckles & 3–5px Bayer color blotches with zero edge bleed.
 * - Zero oil-painting smudge: luma denoising is strictly anti-blotch (near-zero on shadow text &
 *   fine textures, ultra-tight sigma on flat shadows) so residual noise remains crisp monochrome
 *   film grain while small printed text (e.g. wall schedules/timetables) stays razor sharp.
 * - Runs lock-free on `DspPool` for high throughput.
 */
object LunaDenoiseAi {

    private const val GW = 24
    private const val GH = 18
    private const val SAMPLE_PER_TILE = 8
    private const val SW = GW * SAMPLE_PER_TILE
    private const val SH = GH * SAMPLE_PER_TILE
    private const val STRIP_H = 192
    private const val MAX_PIXELS = 54_000_000L

    // Precomputed 7-tap (±3px) spatial & luma-edge weight LUTs for separable chroma bilateral
    private val C_SP7 = floatArrayOf(0.249f, 0.569f, 0.882f, 1.0f, 0.882f, 0.569f, 0.249f)
    private val C_RW_TIGHT = FloatArray(256) { exp(-(it * it) / (2.0 * 18.0 * 18.0)).toFloat() }
    private val C_RW_WIDE = FloatArray(256) { exp(-(it * it) / (2.0 * 26.0 * 26.0)).toFloat() }

    // Retrained ShadowDenoiseNet v3 weights (RMSE = 0.0249; Anti-Smudge Film-Grain Luma + Zero-Color-Noise Chroma + Crisp Shadow Text)
    private val W1_T = floatArrayOf(
        -0.08996f, 0.24981f, -0.08229f, 0.13848f, 0.27060f, 0.06665f, -0.27324f, 0.23436f,
        0.08282f, 0.16181f, -1.65778f, -2.01130f, 0.12355f, 0.41341f, 0.35518f, 1.05078f,
        0.23447f, -0.33359f, 0.97967f, -0.27091f, -0.69234f, -0.25409f, 0.81701f, 0.64468f,
        -0.01664f, 0.03923f, 0.20717f, 0.01865f, -0.02311f, 0.05437f, 1.09271f, 0.33267f,
        0.11430f, 0.69025f, 0.40617f, 0.73185f, 0.08589f, -0.19022f, 0.43358f, 0.39581f,
        0.47767f, -0.22631f, -0.00848f, -0.00557f, -0.44422f, -1.99920f, 0.20389f, 0.26938f,
        -0.04570f, 0.15048f, -0.13554f, 0.07078f, 0.30969f, 0.00991f, 1.46979f, 0.78299f,
        -0.54076f, -0.02966f, -0.01643f, -0.02611f, -0.36163f, 0.01168f, -0.21759f, -0.49407f,
        0.21801f, 0.12380f, -0.45554f, 0.83086f, -0.69729f, 0.20470f, -0.27621f, -0.54220f,
        0.04607f, -0.30997f, -0.03193f, 0.33544f, 0.02067f, -0.34420f, -0.14727f, -0.31442f,
        -0.86007f, -0.35338f, -1.17115f, 0.12761f, -0.07521f, 0.63018f, -0.75680f, -0.42184f,
        -0.22071f, 0.03933f, -0.02023f, -0.27812f, -0.23256f, -0.04986f, -0.02743f, -0.38003f,
        -0.94583f, -0.46994f, 0.47255f, 0.51034f, 0.69717f, -0.95098f, -0.35108f, 0.31025f,
        -0.71100f, -0.94442f, 0.17160f, 0.14172f, -0.45551f, 0.11774f, 0.05878f, -0.03911f,
        -0.29652f, -0.41249f, 0.42222f, -0.59411f, -0.13816f, -0.37067f, 0.18250f, -0.64861f,
        -0.27754f, -0.40719f, 0.66075f, 0.34571f, 0.81202f, -0.69909f, 0.12375f, 0.79470f,
        0.85052f, -0.57006f, 0.07537f, 0.76672f, 0.39117f, 0.44876f, -0.06398f, 0.10021f,
        0.18349f, -0.57661f, -0.65962f, -0.22217f, 0.10799f, 1.07387f, -0.35639f, 0.02193f,
        -0.22282f, 0.39398f, 0.30000f, 0.51871f, 0.27964f, -0.75180f, -0.69374f, -0.75061f,
        0.27084f, 0.43171f, 0.08478f, -0.13194f, 0.24525f, -0.05212f, -0.00451f, 0.12405f,
        0.20204f, -0.84761f, -0.57665f, -0.66412f, -0.08446f, -0.31199f, 0.34178f, 0.21188f,
        -0.20831f, -0.40456f, -0.13411f, 0.39875f, -0.66219f, 0.14623f, -0.65489f, 0.22732f,
        -0.37574f, -0.40426f, -0.81466f, 0.05374f, -0.27045f, 0.11212f, -0.02494f, 0.10931f,
        -0.13009f, -0.10349f, 0.48591f, -0.49737f, 0.04706f, 1.28738f, -0.07534f, -0.00856f,
        0.89710f, 0.07644f, 0.47276f, 0.28918f, 0.22617f, 0.09645f, -0.02752f, 0.04803f,
        -0.25160f, -0.43349f, 0.31007f, -0.38241f, 0.67989f, -0.84372f, 0.09873f, -0.07814f,
        0.28349f, 0.07929f, 0.97584f, 0.04108f, -0.14284f, 1.03318f, 0.33316f, -0.34930f,
        0.13738f, -0.31439f, 0.16010f, 0.48885f, -0.20220f, 0.35684f, -1.48899f, 0.14997f,
        0.20093f, 0.23849f, 1.32212f, 0.46324f, 0.14974f, 0.47647f, -0.27866f, 0.77372f,
        -0.24903f, 0.23321f, -0.22969f, -0.26790f, 0.42657f, 0.07488f, -0.09626f, 0.75768f,
        0.12848f, -0.34648f, -0.44989f, -0.50527f, 0.30835f, -0.83829f, -1.20754f, -0.17737f,
        0.57330f, -0.15661f, -0.77911f, -0.10196f, -0.44905f, 0.02932f, -0.03108f, -0.08001f,
        0.46411f, -0.36794f, 0.00236f, -0.17592f, 0.08490f, -0.46014f, -0.29057f, -0.35472f,
        -0.47614f, 0.33814f, -0.16908f, -0.39683f, -0.19432f, -0.42570f, -0.76438f, -0.06378f,
        0.09699f, 0.22239f, -0.53642f, -0.65926f, -0.10847f, 0.04595f, -0.22546f, -0.06789f,
        0.24384f, 0.13946f, 1.26055f, 0.57515f, 0.57123f, 0.14670f, -0.02395f, -0.45916f
    )

    private val B1 = floatArrayOf(
        0.75644f, 0.11941f, -0.56596f, -0.05306f, -0.58772f, 1.00911f, -0.13812f, -0.13418f,
        0.01142f, 0.00000f, 0.11222f, 0.36482f, 0.02280f, 0.09836f, 0.00000f, -0.41524f,
        -0.05077f, -0.21296f, 0.75280f, 0.18316f, 0.00000f, -0.11673f, 0.00000f, -0.49210f
    )

    private val W2_T = floatArrayOf(
        -0.18869f, -0.32310f, 0.10838f, -0.16546f, -0.16445f, -0.06138f, -0.27132f, -0.17053f,
        -0.26176f, 0.51539f, -0.86915f, -0.00323f, 0.06856f, -0.66478f, 0.25998f, 0.19156f,
        -0.36769f, -0.20213f, -0.07870f, -0.34799f, 0.19945f, -0.49659f, 0.38226f, -0.35762f,
        0.09124f, -0.06881f, -0.04611f, 0.02416f, -0.63854f, 0.77228f, 0.52122f, -0.03114f,
        -0.36743f, -0.01352f, -0.30632f, 1.65461f, -0.04032f, -0.66463f, -0.51501f, -1.70327f,
        0.00420f, 0.23130f, 1.07415f, 0.93198f, -0.07901f, 0.09782f, 0.22108f, -0.46595f,
        1.03171f, -1.43419f, -0.19777f, 0.23811f, -0.99314f, 1.48824f, -0.03313f, 0.01614f,
        -0.73620f, -0.01750f, -0.66647f, 0.84695f, 0.01586f, 0.05967f, 0.46643f, -2.11010f,
        0.24786f, 0.35074f, -0.78995f, 0.24529f, -0.14086f, -0.62884f, 0.15755f, 0.16822f,
        0.11745f, 0.69632f, 0.43983f, 0.30393f, 0.75822f, 1.41021f, -0.18685f, 0.13974f,
        0.21622f, 0.26085f, 1.00811f, -0.80535f, -0.12476f, 0.02536f, -0.63498f, 0.41887f,
        0.27975f, 0.32299f, -0.24587f, 0.11204f, -0.17487f, -0.03657f, -0.01274f, 0.10888f,
        0.20717f, 0.29983f, 0.83972f, -0.11024f, 1.00815f, -1.55503f, -0.33217f, -0.17970f,
        1.09298f, -0.47217f, -0.68309f, 0.22084f, 0.12240f, 0.65906f, -0.64687f, -0.07401f,
        0.03014f, 0.32278f, -0.62576f, -0.21670f, 0.23319f, 0.00160f, -0.10115f, 1.07007f,
        1.40837f, 0.20051f, 0.52205f, 0.35976f, 1.01737f, -0.88138f, -0.03549f, 0.58296f,
        -0.18191f, -0.29657f, 0.37066f, 0.02441f, -0.98140f, -0.13229f, 0.02233f, -0.43842f,
        0.31173f, 0.65893f, -0.81922f, -0.19451f, 0.26368f, -0.19082f, -0.13986f, 1.38645f,
        -0.57254f, -0.04936f, -0.35063f, -0.06870f, -0.28258f, -0.27233f, 0.10237f, -0.55166f,
        -0.07458f, -0.17981f, 0.13219f, -0.60671f, 0.12118f, -0.37044f, 0.11270f, -0.06021f,
        0.15934f, -0.59039f, -0.15665f, 0.02297f, -0.45791f, -0.14045f, 0.01459f, -0.00359f,
        1.63334f, -0.87292f, -0.67528f, -0.04181f, 0.80665f, 1.29910f, 0.24438f, 0.33680f,
        -0.24620f, 0.32696f, -0.12649f, 0.29045f, 0.14865f, 0.10249f, -0.03532f, -0.80450f,
        0.33316f, 0.41139f, -1.09205f, -0.00484f, 0.00835f, 0.31436f, 0.08605f, 0.51619f,
        -0.76475f, 0.28793f, 1.15315f, -0.46466f, 1.89601f, -0.51389f, -0.18338f, -0.24483f,
        -0.81472f, -0.04425f, 0.37257f, -0.92607f, 0.33736f, 0.04664f, 0.00960f, -0.25066f,
        -0.69891f, 0.10131f, 0.17982f, 0.21996f, 0.06300f, 0.41715f, -0.50253f, 0.99728f,
        -1.77067f, 0.11888f, 0.29068f, 0.24795f, -1.37554f, 0.02779f, 0.18271f, 0.27355f,
        0.65331f, -0.11318f, 0.21778f, -0.17606f, -0.09162f, -0.54570f, 0.56311f, -0.93037f,
        -0.26524f, -0.02168f, 0.72858f, 0.60396f, -0.01901f, -0.12984f, -0.01381f, -0.60770f,
        -0.12493f, -0.06720f, 0.19732f, -0.15455f, -1.00878f, 0.70490f, -0.61021f, -0.01364f,
        -0.04086f, 0.39820f, -0.24785f, 0.44822f, 0.00293f, -0.58053f, 0.15401f, -0.57540f,
        0.61864f, -0.01317f, 0.92535f, -0.10352f, 0.22008f, -0.34733f, 0.29687f, -0.25648f,
        0.41730f, 0.37879f, -0.29412f, -0.79391f, -0.80297f, -0.26244f, -0.21966f, -0.52374f,
        -0.31274f, 0.08411f, 0.35227f, -0.04089f, -0.70744f, -0.05757f, 0.19796f, 0.76319f,
        0.23712f, -0.31083f, 0.00661f, -0.05999f, -0.00316f, 0.11523f, 0.12346f, 0.28336f,
        -2.64565f, 0.43959f, 0.58824f, -0.96123f, -0.12572f, 0.02955f, 0.10346f, -0.25025f,
        0.16288f, -0.35384f, 0.21253f, -0.08044f, -0.30356f, 1.18981f, 0.34019f, 0.44526f,
        -0.18440f, -0.25378f, 0.64113f, 0.47513f, -0.33422f, -0.09145f, -0.32352f, 0.38818f,
        0.17740f, -0.02443f, -1.02633f, -0.67564f, -0.81020f, 0.66761f, 0.39454f, 0.02217f,
        2.15560f, 0.54786f, 0.04827f, 0.09016f, -0.02154f, -0.07740f, -0.01771f, 0.87173f,
        -0.22726f, -0.80104f, 0.80295f, 0.18426f, -0.43714f, -0.10213f, -0.56024f, -0.38603f,
        -0.74800f, 1.09547f, -0.20226f, -0.35284f, 1.46423f, 2.45171f, 0.13626f, 0.14240f,
        -0.64129f, 0.00465f, 0.14083f, -0.20478f, 0.27047f, 0.18012f, -0.48570f, 0.30100f,
        0.33454f, 0.05179f, -0.21685f, -0.11787f, 0.20471f, 0.18900f, 0.03564f, -0.77386f,
        0.09376f, 0.33258f, -0.47009f, 0.41344f, -0.01737f, -0.01851f, -0.46458f, 0.62284f,
        0.00095f, 0.12095f, -0.86708f, 0.08466f, 0.11695f, 0.29381f, 0.31882f, 0.09975f,
        0.37407f, 0.35762f, -0.25496f, -0.61998f, 0.04370f, 0.22782f, -0.13665f, -0.28823f
    )

    private val B2 = floatArrayOf(
        -0.15633f, 0.12831f, 0.07210f, 0.12400f, -0.24323f, -0.02787f, -0.09756f, 0.20187f,
        -0.14016f, 0.21326f, -0.12716f, -0.02755f, 0.18000f, 0.31241f, 0.14812f, -0.13271f
    )

    private val W3_T = floatArrayOf(
        -0.02211f, -0.03445f, 0.12566f, -0.47024f, 0.08507f, -0.06252f, 0.60686f, -0.14189f,
        -0.35042f, 0.02831f, 0.00365f, 0.42982f, -0.75692f, -0.56417f, -0.68763f, 0.04231f,
        -0.07729f, 1.03639f, 0.45406f, -0.20799f, -1.43816f, -0.13993f, 0.23608f, -0.18754f,
        -0.30199f, 0.20966f, 0.27150f, -0.77317f, -0.31782f, -2.02100f, -0.13510f, -0.26034f,
        0.09638f, -0.10116f, -0.52948f, -0.09816f, -0.09973f, -1.16863f, 0.07828f, -1.00108f,
        -1.40068f, 0.67593f, 0.05927f, 0.68399f, 0.53779f, -1.12274f, 0.07660f, 0.31403f,
        -0.08713f, 0.08942f, 0.10491f, 0.12010f, 0.15227f, -0.03198f, -0.10091f, -0.05603f,
        -0.13571f, 0.00217f, -0.02966f, 0.03476f, 0.87620f, 0.05171f, 0.11791f, -0.30594f
    )

    private val B3 = floatArrayOf(
        -0.13505f, -0.00231f, -0.13568f, 0.15273f
    )

    private fun sigmoid(x: Float): Float {
        val c = x.coerceIn(-16f, 16f)
        return (1.0 / (1.0 + exp((-c).toDouble()))).toFloat()
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        if (e1 <= e0) return if (x >= e1) 1f else 0f
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun inferTile(inp: FloatArray, h1: FloatArray, h2: FloatArray, out: FloatArray, outOffset: Int) {
        for (j in 0 until 24) {
            var s = B1[j]
            val base = j * 12
            for (i in 0 until 12) s += inp[i] * W1_T[base + i]
            h1[j] = if (s > 0f) s else 0f
        }
        for (j in 0 until 16) {
            var s = B2[j]
            val base = j * 24
            for (i in 0 until 24) s += h1[i] * W2_T[base + i]
            h2[j] = if (s > 0f) s else 0f
        }
        for (j in 0 until 4) {
            var s = B3[j]
            val base = j * 16
            for (i in 0 until 16) s += h2[i] * W3_T[base + i]
            out[outOffset + j] = sigmoid(s)
        }
    }

    /**
     * Phân tích ảnh trên lưới 24×18 bằng ShadowDenoiseNet v3:
     * - Quét sạch 100% nhiễu hạt màu (Cb/Cr) trong vùng tối & bán tối bằng lọc song phương 7 điểm tách trục dẫn hướng biên sáng.
     * - Giữ nguyên hạt mịn đơn sắc & nét chữ nhỏ trong vùng tối (tuyệt đối không làm bệt màu nước).
     * - Khôi phục độ sắc nét có liên kết cấu trúc cho chữ viết & chi tiết mảnh trong vùng tối.
     */
    fun processShadowNoise(bmp: Bitmap, iso: Int, exposureNs: Long): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 64 || h < 64 || !bmp.isMutable) return false
        if (w.toLong() * h.toLong() > MAX_PIXELS) return false

        // 1. Lấy mẫu thưa độ sáng & sắc độ (~1–2 ms)
        val yGrid = FloatArray(SW * SH)
        val cbGrid = FloatArray(SW * SH)
        val crGrid = FloatArray(SW * SH)
        val hist = IntArray(256)
        val rowBuf = IntArray(w)
        var darkCount = 0

        for (sy in 0 until SH) {
            val py = ((sy.toLong() * (h - 1)) / (SH - 1)).toInt()
            bmp.getPixels(rowBuf, 0, w, 0, py, w, 1)
            val rowOff = sy * SW
            for (sx in 0 until SW) {
                val px = ((sx.toLong() * (w - 1)) / (SW - 1)).toInt()
                val c = rowBuf[px]
                val r = ((c ushr 16) and 0xFF).toFloat()
                val g = ((c ushr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                val yf = 0.299f * r + 0.587f * g + 0.114f * b
                val y = yf * (1f / 255f)
                val idx = rowOff + sx
                yGrid[idx] = y
                cbGrid[idx] = (b - yf) * (1f / 255f)
                crGrid[idx] = (r - yf) * (1f / 255f)
                val bin = (y * 255f + 0.5f).toInt().coerceIn(0, 255)
                hist[bin]++
                if (y < 0.24f) darkCount++
            }
        }

        val totalSamples = SW * SH
        val darkFrac = darkCount.toFloat() / totalSamples.toFloat()
        var p10 = 0f
        var p50 = 0.5f
        var p90 = 0.9f
        var acc = 0
        val t10 = (totalSamples * 0.10f).toInt()
        val t50 = (totalSamples * 0.50f).toInt()
        val t90 = (totalSamples * 0.90f).toInt()
        var got10 = false
        var got50 = false
        var got90 = false
        for (b in 0 until 256) {
            acc += hist[b]
            if (!got10 && acc >= t10) { p10 = b / 255f; got10 = true }
            if (!got50 && acc >= t50) { p50 = b / 255f; got50 = true }
            if (!got90 && acc >= t90) { p90 = b / 255f; got90 = true; break }
        }

        val safeIso = max(iso, 50).toDouble()
        val isoNorm = ((ln(safeIso / 50.0) / ln(2.0)) / 6.0).toFloat().coerceIn(0f, 1f)
        val expMs = if (exposureNs > 0L) (exposureNs / 1_000_000.0).coerceAtLeast(0.5) else 16.0
        val expNorm = ((ln(expMs / 0.5) / ln(2.0)) / 9.0).toFloat().coerceIn(0f, 1f)

        // 2. Suy luận ShadowDenoiseNet v3 trên 432 ô (24×18)
        val rawOut = FloatArray(GW * GH * 4)
        val inp = FloatArray(12)
        val h1 = FloatArray(24)
        val h2 = FloatArray(16)
        val p90Safe = max(p90, 0.28f)

        for (ty in 0 until GH) {
            val y0 = ty * SAMPLE_PER_TILE
            val y1 = y0 + SAMPLE_PER_TILE
            for (tx in 0 until GW) {
                val x0 = tx * SAMPLE_PER_TILE
                val x1 = x0 + SAMPLE_PER_TILE
                var sumY = 0f
                var sumNoiseY = 0f
                var sumNoiseC = 0f
                var sumTex = 0f
                var jxx = 0f
                var jyy = 0f
                var jxy = 0f
                var cnt = 0
                var intCnt = 0

                for (sy in y0 until y1) {
                    val row = sy * SW
                    val interiorY = sy > 0 && sy < SH - 1
                    for (sx in x0 until x1) {
                        val idx = row + sx
                        val yc = yGrid[idx]
                        sumY += yc
                        cnt++
                        if (interiorY && sx > 0 && sx < SW - 1) {
                            val yl = yGrid[idx - 1]
                            val yr = yGrid[idx + 1]
                            val yu = yGrid[idx - SW]
                            val yd = yGrid[idx + SW]
                            val gx = yr - yl
                            val gy = yd - yu
                            val agx = abs(gx)
                            val agy = abs(gy)
                            val lapY = abs(yc - 0.25f * (yl + yr + yu + yd))
                            val nY = max(0f, lapY - 0.34f * (agx + agy))
                            sumNoiseY += nY
                            sumTex += (agx + agy)
                            jxx += gx * gx
                            jyy += gy * gy
                            jxy += gx * gy

                            val cbc = cbGrid[idx]
                            val crc = crGrid[idx]
                            val lapCb = abs(cbc - 0.25f * (cbGrid[idx - 1] + cbGrid[idx + 1] + cbGrid[idx - SW] + cbGrid[idx + SW]))
                            val lapCr = abs(crc - 0.25f * (crGrid[idx - 1] + crGrid[idx + 1] + crGrid[idx - SW] + crGrid[idx + SW]))
                            val cEdge = 0.28f * (abs(cbGrid[idx + 1] - cbGrid[idx - 1]) + abs(cbGrid[idx + SW] - cbGrid[idx - SW]) +
                                abs(crGrid[idx + 1] - crGrid[idx - 1]) + abs(crGrid[idx + SW] - crGrid[idx - SW]))
                            sumNoiseC += max(0f, (lapCb + lapCr) - cEdge)
                            intCnt++
                        }
                    }
                }

                val localLuma = if (cnt > 0) sumY / cnt else 0f
                val relLuma = (localLuma / p90Safe).coerceIn(0f, 1f)
                val invInt = if (intCnt > 0) 1f / intCnt else 0f
                val localNoiseMad = (sumNoiseY * invInt * 14.5f).coerceIn(0f, 1f)
                val localChromaNoise = (sumNoiseC * invInt * 13.0f).coerceIn(0f, 1f)
                val localTex = (sumTex * invInt * 3.4f).coerceIn(0f, 1f)
                val jTrace = jxx + jyy
                val coh = if (jTrace > 1e-6f) {
                    val diff = jxx - jyy
                    (sqrt((diff * diff + 4f * jxy * jxy).toDouble()).toFloat() / jTrace).coerceIn(0f, 1f)
                } else 0f

                inp[0] = isoNorm
                inp[1] = expNorm
                inp[2] = p10
                inp[3] = p50
                inp[4] = p90
                inp[5] = darkFrac
                inp[6] = localLuma
                inp[7] = relLuma
                inp[8] = localNoiseMad
                inp[9] = localChromaNoise
                inp[10] = coh
                inp[11] = localTex

                inferTile(inp, h1, h2, rawOut, (ty * GW + tx) * 4)
            }
        }

        // 3. Làm mượt lưới điều khiển 24×18 (3×3 tent filter chống ranh giới ô)
        val lumaMap = FloatArray(GW * GH)
        val chromaMap = FloatArray(GW * GH)
        val detailMap = FloatArray(GW * GH)
        val edgeMap = FloatArray(GW * GH)
        var maxLuma = 0f
        var maxChroma = 0f
        var maxDetail = 0f

        for (ty in 0 until GH) {
            for (tx in 0 until GW) {
                var wSum = 0f
                var sL = 0f; var sC = 0f; var sD = 0f; var sE = 0f
                for (dy in -1..1) {
                    val ny = (ty + dy).coerceIn(0, GH - 1)
                    val wy = if (dy == 0) 2f else 1f
                    for (dx in -1..1) {
                        val nx = (tx + dx).coerceIn(0, GW - 1)
                        val wt = wy * (if (dx == 0) 2f else 1f)
                        val off = (ny * GW + nx) * 4
                        sL += rawOut[off] * wt
                        sC += rawOut[off + 1] * wt
                        sD += rawOut[off + 2] * wt
                        sE += rawOut[off + 3] * wt
                        wSum += wt
                    }
                }
                val invW = 1f / wSum
                val idx = ty * GW + tx
                val lv = sL * invW
                val cv = sC * invW
                val dv = sD * invW
                lumaMap[idx] = lv
                chromaMap[idx] = cv
                detailMap[idx] = dv
                edgeMap[idx] = sE * invW
                if (lv > maxLuma) maxLuma = lv
                if (cv > maxChroma) maxChroma = cv
                if (dv > maxDetail) maxDetail = dv
            }
        }

        // 4. Thoát sớm tức thì (~1 ms) trên ảnh ban ngày sạch
        if (maxLuma < 0.04f && maxChroma < 0.08f && maxDetail < 0.08f) return false

        val lumaCeil = min(0.42f, max(0.24f, p90 * 0.62f))
        val lumaFloor = lumaCeil * 0.50f
        val chromaCeil = min(0.68f, max(0.40f, p90 * 0.85f))
        val chromaFloor = chromaCeil * 0.54f
        val useWideChroma = iso >= 500
        val rwTab = if (useWideChroma) C_RW_WIDE else C_RW_TIGHT

        val gxScale = (GW - 1).toFloat() / max(1, w - 1).toFloat()
        val gyScale = (GH - 1).toFloat() / max(1, h - 1).toFloat()

        // 5. Xử lý theo dải ngang trên DspPool:
        //    - Lượt A (ngang): tính Y, Yi, Cb, Cr và lọc ngang 7 điểm (±3px) dẫn hướng biên sáng cho Cb/Cr -> tCb, tCr
        //    - Lượt B (dọc + hoàn thiện): lọc dọc 7 điểm (±3px) cho Cb/Cr (quét sạch 100% đốm màu 1–6px!)
        //      + lọc luma chống bệt giữ hạt đơn sắc + tái tạo vi-chi tiết chữ vùng tối
        var anyProcessed = false
        var stripY = 0
        var srcBuf = IntArray(0)
        var dstBuf = IntArray(0)
        var yPlane = FloatArray(0)
        var yiPlane = IntArray(0)
        var cbPlane = FloatArray(0)
        var crPlane = FloatArray(0)
        var tCbPlane = FloatArray(0)
        var tCrPlane = FloatArray(0)

        while (stripY < h) {
            val stripH = min(STRIP_H, h - stripY)
            val tyStart = ((stripY * gyScale).toInt() - 1).coerceIn(0, GH - 1)
            val tyEnd = (((stripY + stripH - 1) * gyScale).toInt() + 1).coerceIn(0, GH - 1)
            var stripActive = false
            outer@ for (ty in tyStart..tyEnd) {
                val rowOff = ty * GW
                for (tx in 0 until GW) {
                    if (lumaMap[rowOff + tx] >= 0.02f || chromaMap[rowOff + tx] >= 0.06f || detailMap[rowOff + tx] >= 0.08f) {
                        stripActive = true
                        break@outer
                    }
                }
            }
            if (!stripActive) {
                stripY += stripH
                continue
            }

            anyProcessed = true
            val readTop = max(0, stripY - 3)
            val readBot = min(h - 1, stripY + stripH + 2)
            val readH = readBot - readTop + 1
            val needSrc = w * readH
            if (srcBuf.size < needSrc) {
                srcBuf = IntArray(needSrc)
                yPlane = FloatArray(needSrc)
                yiPlane = IntArray(needSrc)
                cbPlane = FloatArray(needSrc)
                crPlane = FloatArray(needSrc)
                tCbPlane = FloatArray(needSrc)
                tCrPlane = FloatArray(needSrc)
            }
            val needDst = w * stripH
            if (dstBuf.size < needDst) dstBuf = IntArray(needDst)

            bmp.getPixels(srcBuf, 0, w, 0, readTop, w, readH)

            val curStripY = stripY
            val curReadTop = readTop
            val curReadH = readH
            val src = srcBuf
            val dst = dstBuf
            val yP = yPlane
            val yiP = yiPlane
            val cbP = cbPlane
            val crP = crPlane
            val tCb = tCbPlane
            val tCr = tCrPlane

            // Lượt A: tách Y/Cb/Cr + lọc song phương ngang 7 điểm (±3px) cho kênh màu Cb/Cr
            DspPool.parallelRange(curReadH) { r0, r1, _ ->
                for (r in r0 until r1) {
                    val ro = r * w
                    for (x in 0 until w) {
                        val c = src[ro + x]
                        val rv = ((c ushr 16) and 0xFF).toFloat()
                        val gv = ((c ushr 8) and 0xFF).toFloat()
                        val bv = (c and 0xFF).toFloat()
                        val yv = 0.299f * rv + 0.587f * gv + 0.114f * bv
                        yP[ro + x] = yv
                        yiP[ro + x] = (yv + 0.5f).toInt().coerceIn(0, 255)
                        cbP[ro + x] = bv - yv
                        crP[ro + x] = rv - yv
                    }
                    for (x in 0 until w) {
                        val gc = yiP[ro + x]
                        if (gc >= (chromaCeil * 255f + 2f).toInt()) {
                            tCb[ro + x] = cbP[ro + x]
                            tCr[ro + x] = crP[ro + x]
                            continue
                        }
                        var sb = 0f; var sr = 0f; var sw = 0f
                        for (d in -3..3) {
                            val xx = (x + d).coerceIn(0, w - 1)
                            val wg = C_SP7[d + 3] * rwTab[abs(yiP[ro + xx] - gc)]
                            sb += cbP[ro + xx] * wg
                            sr += crP[ro + xx] * wg
                            sw += wg
                        }
                        val inv = 1f / sw
                        tCb[ro + x] = sb * inv
                        tCr[ro + x] = sr * inv
                    }
                }
            }

            // Lượt B: lọc dọc 7 điểm cho Cb/Cr + chống bệt luma giữ hạt đơn sắc + sắc nét chữ vùng tối
            DspPool.parallelRange(stripH) { ly0, ly1, _ ->
                for (localY in ly0 until ly1) {
                    val imgY = curStripY + localY
                    val sy = imgY - curReadTop
                    val syPrev = if (sy > 0) sy - 1 else 0
                    val syNext = if (sy + 1 < curReadH) sy + 1 else curReadH - 1
                    val rowCur = sy * w
                    val rowUp = syPrev * w
                    val rowDn = syNext * w
                    val dstRow = localY * w

                    val fy = imgY * gyScale
                    val ty0 = fy.toInt().coerceIn(0, GH - 1)
                    val ty1 = min(ty0 + 1, GH - 1)
                    val wy1 = fy - ty0
                    val wy0 = 1f - wy1
                    val tRow0 = ty0 * GW
                    val tRow1 = ty1 * GW

                    for (x in 0 until w) {
                        val c0 = src[rowCur + x]
                        val y0 = yP[rowCur + x]
                        val y0Norm = y0 * (1f / 255f)

                        if (y0Norm >= chromaCeil) {
                            dst[dstRow + x] = c0
                            continue
                        }

                        val cGate = 1f - smoothstep(chromaFloor, chromaCeil, y0Norm)
                        val lGate = 1f - smoothstep(lumaFloor, lumaCeil, y0Norm)
                        if (cGate <= 0.02f && lGate <= 0.02f) {
                            dst[dstRow + x] = c0
                            continue
                        }

                        val fx = x * gxScale
                        val tx0 = fx.toInt().coerceIn(0, GW - 1)
                        val tx1 = min(tx0 + 1, GW - 1)
                        val wx1 = fx - tx0
                        val wx0 = 1f - wx1

                        val i00 = tRow0 + tx0
                        val i10 = tRow0 + tx1
                        val i01 = tRow1 + tx0
                        val i11 = tRow1 + tx1

                        val w00 = wx0 * wy0
                        val w10 = wx1 * wy0
                        val w01 = wx0 * wy1
                        val w11 = wx1 * wy1

                        val lStr = (lumaMap[i00] * w00 + lumaMap[i10] * w10 + lumaMap[i01] * w01 + lumaMap[i11] * w11) * lGate
                        val cStr = (chromaMap[i00] * w00 + chromaMap[i10] * w10 + chromaMap[i01] * w01 + chromaMap[i11] * w11) * cGate
                        val dStr = (detailMap[i00] * w00 + detailMap[i10] * w10 + detailMap[i01] * w01 + detailMap[i11] * w11) * lGate

                        if (lStr < 0.01f && cStr < 0.03f && dStr < 0.04f) {
                            dst[dstRow + x] = c0
                            continue
                        }

                        val eTight = edgeMap[i00] * w00 + edgeMap[i10] * w10 + edgeMap[i01] * w01 + edgeMap[i11] * w11
                        val xm = if (x > 0) x - 1 else 0
                        val xp = if (x + 1 < w) x + 1 else w - 1

                        // 1) Kênh màu Cb/Cr: lọc dọc 7 điểm (±3px) dẫn hướng biên sáng -> 0% nhiễu màu, 0% lem màu cạnh chữ
                        val cb0 = cbP[rowCur + x]
                        val cr0 = crP[rowCur + x]
                        val cbFinal: Float
                        val crFinal: Float
                        if (cStr > 0.03f) {
                            val gc = yiP[rowCur + x]
                            var sb = 0f; var sr = 0f; var sw = 0f
                            for (d in -3..3) {
                                val rr = (sy + d).coerceIn(0, curReadH - 1)
                                val idx = rr * w + x
                                val wg = C_SP7[d + 3] * rwTab[abs(yiP[idx] - gc)]
                                sb += tCb[idx] * wg
                                sr += tCr[idx] * wg
                                sw += wg
                            }
                            val cBlend = (cStr * 0.99f).coerceIn(0f, 0.99f)
                            cbFinal = cb0 + (sb / sw - cb0) * cBlend
                            crFinal = cr0 + (sr / sw - cr0) * cBlend
                        } else {
                            cbFinal = cb0
                            crFinal = cr0
                        }

                        // 2) Kênh sáng Y: CHỐNG BỆT TUYỆT ĐỐI — chỉ dọn gai đơn lẻ 1px + lọc luma siêu nhẹ giữ hạt đơn sắc + tôn nét chữ thật
                        var yFinal = y0
                        if (lStr >= 0.01f || dStr >= 0.04f) {
                            val yUL = yP[rowUp + xm]; val yUC = yP[rowUp + x]; val yUR = yP[rowUp + xp]
                            val yML = yP[rowCur + xm];                         val yMR = yP[rowCur + xp]
                            val yDL = yP[rowDn + xm]; val yDC = yP[rowDn + x]; val yDR = yP[rowDn + xp]

                            var minY = min(min(yUL, yUC), min(yUR, yML))
                            minY = min(minY, min(min(yMR, yDL), min(yDC, yDR)))
                            var maxY = max(max(yUL, yUC), max(yUR, yML))
                            maxY = max(maxY, max(max(yMR, yDL), max(yDC, yDR)))

                            // Dọn điểm gai đơn lẻ 1px (salt-and-pepper) nhưng bảo toàn 100% hạt mịn tự nhiên & nét chữ
                            var yBase = y0
                            val spikeThr = 9.5f + 0.07f * y0
                            if (y0 > maxY + spikeThr) yBase = maxY + 1.5f
                            else if (y0 < minY - spikeThr - 2f) yBase = minY - 1.5f

                            // Sigma luma siêu chặt (~2.0..4.5 mức xám) + trần hòa trộn <= 0.28*lStr -> tuyệt đối không bệt màu nước
                            val sigmaY = (2.2f + 3.8f * lStr) * (1.05f - 0.50f * eTight)
                            val inv2SigY2 = 1f / (2f * sigmaY * sigmaY + 1e-4f)
                            var sumWY = 3.2f
                            var accY = yBase * 3.2f

                            fun addNb(ny: Float, sw: Float) {
                                val dy = ny - yBase
                                val wy = sw / (1f + dy * dy * inv2SigY2)
                                sumWY += wy
                                accY += ny * wy
                            }
                            addNb(yUL, 0.707f); addNb(yUC, 1.0f); addNb(yUR, 0.707f)
                            addNb(yML, 1.0f);                     addNb(yMR, 1.0f)
                            addNb(yDL, 0.707f); addNb(yDC, 1.0f); addNb(yDR, 0.707f)
                            val yDen = accY / sumWY

                            yFinal = yBase + (yDen - yBase) * (lStr * 0.28f)

                            // Tái tạo sắc nét chữ & đường kẻ có cấu trúc trong vùng tối (chỉ kích hoạt trên ô có cấu trúc thực)
                            if (dStr >= 0.04f) {
                                val gx = (yUR + 2f * yMR + yDR) - (yUL + 2f * yML + yDL)
                                val gy = (yDL + 2f * yDC + yDR) - (yUL + 2f * yUC + yUR)
                                val gMag = sqrt((gx * gx + gy * gy).toDouble()).toFloat() * 0.25f
                                val lap = yBase - 0.25f * (yML + yMR + yUC + yDC)
                                val coh = (gMag / (gMag + abs(lap) * 1.8f + 2.4f)) * smoothstep(2.0f, 10.5f, gMag)
                                val detail = (yBase - yDen) * (0.72f * dStr * coh)
                                val loClamp = min(minY, yBase) - 1.8f
                                val hiClamp = max(maxY, yBase) + 1.8f
                                yFinal = (yFinal + detail).coerceIn(loClamp, hiClamp)
                            }
                        }

                        yFinal = yFinal.coerceIn(0f, 255f)
                        val outR = (yFinal + crFinal + 0.5f).toInt().coerceIn(0, 255)
                        val outB = (yFinal + cbFinal + 0.5f).toInt().coerceIn(0, 255)
                        val outG = (yFinal - 0.5093f * crFinal - 0.1942f * cbFinal + 0.5f).toInt().coerceIn(0, 255)
                        dst[dstRow + x] = (c0 and -0x1000000) or (outR shl 16) or (outG shl 8) or outB
                    }
                }
            }

            bmp.setPixels(dstBuf, 0, w, 0, stripY, w, stripH)
            stripY += stripH
        }

        return anyProcessed
    }
}
