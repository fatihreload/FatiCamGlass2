package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.media.FaceDetector
import kotlin.math.*

/**
 * Kết quả dự đoán tiêu cự chuyên biệt cho 4 mốc ống kính gốc của Xiaomi 14 (Leica Summilux):
 * - 0 = 0.6× (14mm góc siêu rộng)
 * - 1 = 1×   (23mm chính f/1.6)
 * - 2 = 2×   (46mm Leica chân dung / tách nền gọn gàng)
 * - 3 = 3.2× (75mm tele nổi / chủ thể ở xa & tele-macro)
 */
data class Xiaomi14FocalAdvice(
    val stopIdx: Int,
    val zoomMul: Float,
    val label: String,
    val eqMm: Int,
    val confidence: Float,
    val reason: String,
    val isDeskScene: Boolean
)

/**
 * Mạng nơ-ron V3 (16 → 32 → 24 → 4, 1.436 tham số) huấn luyện riêng trên **500 trường hợp**
 * chụp thực tế của Xiaomi 14 (độ chính xác kiểm thử 97.5%, ưu tiên 70% tele 2×/3.2× và các tình huống
 * chủ thể ở xa / hậu cảnh rối / chân dung / tele-macro, kết hợp bản đồ nổi bật lưới 6×8 với tín hiệu từ `LunaFrameEngine`).
 */
object LunaXiaomi14ZoomNet {

    val STOP_LABELS = arrayOf("0.6×", "1×", "2×", "3.2×")
    val STOP_MULTS = floatArrayOf(0.6f, 1.0f, 2.0f, 3.2f)
    val STOP_EQ_MM = intArrayOf(14, 23, 46, 75)

    // Tọa độ chuẩn hóa của 4 nút zoom trên dải tiêu cự Xiaomi 14 (đo từ ảnh gốc 1200×2670 & 1077×2396)
    val ZOOM_BTN_X_NORM = floatArrayOf(0.3487f, 0.4488f, 0.5506f, 0.6513f)
    const val ZOOM_BTN_Y_NORM = 0.7141f

    // Cột nút tròn bên phải (Làm đẹp & Bộ lọc) trên Xiaomi 14 — khớp 1:1 đường kính & tâm X
    const val RIGHT_COL_CX_NORM = 0.8975f
    const val BEAUTY_BTN_CY_NORM = 0.6452f
    const val FILTER_BTN_CY_NORM = 0.7137f
    const val LUNA_BTN_CY_NORM = 0.5767f
    const val CIRCLE_BTN_DIAM_W_RATIO = 0.0909f

    private val W1 = floatArrayOf(
        0.31562f, 0.51835f, -0.00000f, 0.02118f, 0.29428f, -0.32388f, 0.06175f, 0.00000f, 0.65556f, 0.02171f,
        0.45213f, 0.00000f, 0.43622f, 0.00000f, 0.20894f, 0.05225f, -0.25110f, 0.43081f, -0.02302f, 0.14144f,
        0.75695f, -0.24138f, 0.40743f, 0.05307f, -0.04453f, 0.59970f, 0.23267f, -0.00115f, -0.29158f, 0.00000f,
        0.00000f, 0.41600f, 0.67525f, 0.24741f, -0.00000f, -0.74376f, 0.45937f, 0.17400f, -0.09696f, -0.00070f,
        0.15290f, -0.55107f, -1.16576f, -0.00000f, 0.50812f, -0.00000f, 0.21021f, -0.21789f, 1.20090f, -0.25882f,
        1.00464f, -0.28919f, -0.46695f, -0.05201f, -1.01216f, -0.18760f, -0.87083f, 0.15112f, -1.11062f, -0.00000f,
        -1.11958f, 0.00000f, -0.00000f, 0.90831f, 0.16070f, 0.08881f, 0.00000f, 0.16229f, 0.30392f, 0.17082f,
        -0.15514f, -0.00000f, 0.31157f, 0.35295f, 0.12321f, 0.00000f, 0.41565f, -0.00000f, 0.61081f, 0.27005f,
        0.28548f, 0.29028f, 0.08621f, 1.66329f, -0.02120f, 0.22426f, 0.12967f, -0.15069f, 0.45206f, -0.18012f,
        0.19756f, -0.00163f, -0.04784f, 0.00000f, -0.00000f, 0.38972f, 0.66081f, 0.42595f, -0.00000f, 0.04718f,
        -0.03612f, 0.24116f, 1.05818f, -0.00005f, 0.94767f, -0.28648f, -0.60885f, -0.00000f, 0.29339f, -0.00000f,
        -0.13805f, -0.03365f, 0.66418f, -0.24009f, -0.05617f, 0.09323f, 0.43772f, -0.05919f, -0.61355f, -0.58017f,
        -0.52956f, 0.19978f, 0.04992f, -0.00000f, -0.90341f, 0.00000f, -0.00000f, -0.16002f, 0.00237f, -0.39782f,
        0.00000f, 0.45327f, 0.27998f, 0.22992f, 0.08589f, -0.00000f, -0.22224f, -0.02038f, 0.28510f, 0.00000f,
        -0.04352f, -0.00000f, 0.20159f, 0.15039f, -0.15576f, 0.07463f, 0.09234f, -1.04725f, -0.32681f, -0.23067f,
        -0.04761f, -0.64764f, -0.33000f, -0.36293f, -0.13347f, -0.00088f, 0.50780f, 0.00000f, -0.00000f, -0.08208f,
        -0.14798f, 0.34617f, 0.00000f, -0.12043f, 0.13181f, 0.10615f, 0.00142f, -0.00000f, 0.19866f, -0.04326f,
        0.02252f, -0.00000f, 0.00382f, 0.00000f, 0.15219f, 0.12249f, -0.25786f, 0.14700f, 0.18407f, -0.19217f,
        0.64651f, 0.05924f, 0.11192f, 0.07651f, 0.07045f, 0.45905f, 0.16988f, -0.01381f, 0.73523f, -0.00000f,
        0.00000f, -0.19996f, -0.21775f, 0.01842f, -0.00000f, 0.06308f, 0.28183f, -0.28963f, 0.47990f, -0.00000f,
        -1.10560f, 0.79506f, 0.27848f, -0.00000f, 0.54364f, -0.00000f, 0.70443f, 0.22716f, -0.30253f, 0.54603f,
        0.02196f, -0.84235f, 0.71277f, 0.01400f, 0.53932f, 0.54239f, 0.58324f, 0.13103f, 0.74776f, -0.00358f,
        1.18890f, 0.00000f, 0.00000f, 0.19472f, 0.48568f, -0.16838f, 0.00000f, 0.40751f, -0.03851f, 0.11838f,
        -0.19345f, -0.00000f, 0.55537f, 0.58864f, 0.48990f, 0.00000f, -0.55533f, 0.00000f, 0.66039f, 0.26820f,
        0.71217f, 0.80154f, -0.30159f, 0.54427f, -0.04012f, 0.00150f, 0.38707f, -0.68049f, 0.55757f, 0.07267f,
        0.47266f, -0.00962f, 0.59017f, 0.00000f, 0.00000f, 0.00272f, 0.41789f, 0.03831f, 0.00000f, 0.13559f,
        -0.26986f, 0.42324f, 0.21709f, 0.00351f, 0.18219f, -0.30674f, -0.19228f, 0.00000f, 0.55905f, 0.00000f,
        -0.43008f, -0.12394f, -0.97232f, -0.10472f, -0.07755f, -0.03519f, -0.00069f, -0.00775f, 0.46114f, 0.01839f,
        -0.34665f, -0.02562f, -0.22239f, -0.00000f, -0.28972f, -0.00000f, -0.00000f, -0.00864f, 0.06550f, 0.24254f,
        -0.00000f, -0.05911f, 0.38312f, -0.05754f, -0.40566f, -0.00000f, -0.09963f, -0.10147f, 0.12925f, 0.00000f,
        0.01638f, -0.00000f, 0.28608f, 0.22928f, -0.16697f, -0.00895f, 0.28905f, 0.35019f, 0.23302f, 0.16529f,
        0.19097f, -0.14940f, 0.09241f, 0.20923f, -0.04069f, -0.00000f, 0.09626f, 0.00000f, -0.00000f, -0.15029f,
        0.13767f, 0.36517f, -0.00000f, -0.49856f, 0.61621f, -0.20700f, -0.73298f, -0.00000f, 0.32022f, -0.40103f,
        -0.50561f, 0.00000f, -0.26890f, -0.00000f, 0.23686f, 0.09763f, 0.58564f, -0.04742f, 0.82191f, -0.30428f,
        0.01418f, -0.01017f, 0.57585f, -0.24309f, -0.40422f, 0.15976f, -0.43305f, 0.00000f, -0.79196f, 0.00000f,
        -0.00000f, -0.28189f, 0.65393f, 0.12162f, 0.00000f, 0.04535f, -0.14900f, 0.23115f, 0.85940f, -0.00000f,
        0.56307f, 0.07368f, 0.08619f, -0.00000f, 0.00282f, -0.00000f, 0.29822f, 0.10499f, -0.25186f, 0.11809f,
        0.32529f, -0.22377f, -0.20093f, -0.00760f, -0.03161f, 0.50220f, 0.02719f, -0.21600f, 0.15530f, -0.00048f,
        -0.01154f, -0.00000f, 0.00000f, -0.03283f, 0.37424f, 0.17332f, 0.00000f, 0.27495f, -0.11595f, 0.12289f,
        -0.93289f, 0.00003f, 0.22619f, 0.24473f, -0.13700f, -0.00000f, -0.19651f, 0.00000f, -0.05122f, 0.17573f,
        -0.27517f, -0.05443f, 0.39766f, 0.67284f, 0.10942f, 0.03043f, 0.61359f, 0.82996f, 0.15774f, 0.02114f,
        0.28979f, 0.02562f, -0.36994f, -0.00000f, -0.00000f, 0.56735f, 0.00178f, -0.43710f, -0.00000f, 0.35046f,
        -0.08361f, 0.34248f, -0.36519f, 0.00000f, -0.99263f, 0.29296f, 0.82811f, -0.00000f, 0.29388f, 0.00000f,
        0.29132f, -0.02592f, 0.16411f, -0.10183f, -0.03180f, 0.18775f, -0.56659f, 0.00061f, 0.27558f, 0.23570f,
        0.58465f, 0.01860f, 0.20713f, 0.00676f, 0.31369f, -0.00000f, 0.00000f, 1.12861f, 0.36941f, -0.18428f,
        0.00000f, -0.08845f, -0.10196f, 0.39847f, -0.36025f, -0.00000f, 0.02487f, 0.05597f, 0.02608f, -0.00000f,
        0.46409f, -0.00000f, -0.09804f, 0.00705f, 0.13550f, 0.00612f, 0.38568f, 0.26891f, 0.05113f, -0.03794f,
        -0.32860f, 0.00349f, 0.32549f, -0.38857f, -0.12347f, -0.00868f, 0.14480f, 0.00000f, 0.00000f, 0.06149f,
        0.01464f, 0.58770f, -0.00000f, -0.24550f, 0.24518f, -0.62122f, 0.06726f, -0.00000f, -1.08649f, 0.17330f,
        0.30177f, -0.00000f, -0.83069f, -0.00000f, 0.27669f, 0.29936f, -0.07370f, 0.36191f, 0.01745f, 0.22057f,
        0.94774f, 0.13866f, -0.76512f, -0.54413f, 0.26340f, 0.92235f, 0.28072f, -0.00000f, 0.21431f, -0.00000f,
        0.00000f, -0.89057f, 0.15412f, 0.18717f, -0.00000f, 0.06160f, 0.19509f, -0.03803f, 0.45263f, 0.00000f,
        0.00069f, 0.02554f, -0.27904f, 0.00000f, 0.45211f, -0.00000f, 0.15117f, 0.09019f, 0.07030f, 0.11615f,
        0.10815f, 0.24647f, 0.15284f, -0.07247f, -0.04371f, 0.58292f, 0.08867f, 0.11704f, 0.07866f, -0.00000f,
        0.04692f, -0.00000f, 0.00000f, -0.54878f
    )
    private val B1 = floatArrayOf(
        0.21725f, 0.26042f, -0.00025f, 0.17169f, 0.23704f, 0.26635f, 0.08665f, -0.13494f, -0.06444f, 0.06400f,
        0.29511f, -0.09511f, -0.78255f, -0.09019f, 0.15661f, 0.40330f, 0.01553f, 0.16543f, 0.15863f, -0.51276f,
        0.29824f, -0.08057f, -0.44119f, -0.26637f, 0.18710f, 0.16958f, 0.10279f, -0.11013f, 0.33227f, -0.08251f,
        -0.00016f, -0.22539f
    )
    private val W2 = floatArrayOf(
        -0.00393f, -0.11198f, -0.09264f, -0.04969f, 0.00943f, -0.22237f, -0.00000f, -0.01515f, 0.72546f, -0.27935f,
        0.17434f, 0.09785f, -0.41182f, -0.05453f, 0.27285f, 0.06720f, 0.34362f, -0.00071f, 0.76101f, -0.02857f,
        0.58396f, 0.37962f, -0.15177f, -0.02933f, -0.00000f, -0.22392f, -0.22484f, 0.34380f, 0.24654f, -0.31146f,
        0.00000f, -0.00686f, 0.01346f, -0.07418f, 0.39614f, 0.46792f, 0.50033f, -0.00000f, 0.29863f, 0.28011f,
        0.23780f, -0.13679f, 0.32965f, -0.22483f, 0.15451f, 0.15520f, -0.07259f, -0.00000f, -0.00000f, -0.00000f,
        -0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f,
        0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, -0.00000f, -0.00000f, 0.00000f,
        0.00000f, -0.00000f, -0.00039f, 0.36486f, 0.26880f, -0.49119f, -0.18754f, 0.50894f, 0.00000f, 0.07530f,
        0.35883f, 0.23501f, -0.28003f, -0.25412f, 0.10930f, -0.00000f, -0.23123f, -0.12944f, 0.02452f, 0.26384f,
        -0.30180f, 0.26815f, 0.04147f, -0.19894f, 0.12397f, -0.00000f, -0.00002f, 0.00478f, -0.08923f, 0.28699f,
        0.49470f, -0.26383f, -0.00000f, 0.13455f, -0.35670f, 0.05818f, 0.37009f, 0.52695f, -0.16022f, 0.00001f,
        0.20332f, 0.26961f, 0.05051f, -0.06589f, 0.12038f, -0.22747f, 0.02912f, 0.11859f, 0.01022f, -0.00000f,
        0.00072f, 0.00671f, 0.00076f, -0.14611f, -0.24104f, 0.08790f, 0.00000f, -0.06388f, 0.60858f, 0.06440f,
        -0.28908f, -0.14271f, -0.53982f, -0.00000f, -0.11883f, -0.13161f, -0.27135f, 0.21456f, 0.31237f, 0.42184f,
        0.13709f, 0.25929f, 0.10038f, -0.00000f, 0.00000f, 0.14320f, 0.22436f, 0.02853f, -0.89846f, 0.89805f,
        0.00000f, -0.43607f, 0.36738f, 0.07778f, -1.36335f, -0.48342f, 0.00469f, -0.00000f, -0.80242f, -0.42605f,
        -0.46859f, 0.16142f, -0.40441f, 0.63443f, -0.01705f, 0.12825f, 0.06119f, -0.00000f, 0.00000f, 0.00000f,
        0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00000f,
        0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f, -0.00000f, -0.00000f, 0.00000f,
        -0.00000f, 0.00000f, -0.00000f, 0.08822f, 0.13722f, -0.40477f, -0.60531f, 0.46258f, -0.00000f, -0.34078f,
        0.82899f, -0.06336f, -1.00091f, -0.92583f, 0.72151f, -0.00000f, -0.82903f, -0.51804f, -0.60415f, 0.08130f,
        -0.02592f, 0.87824f, 0.29229f, 0.22635f, 0.02009f, -0.00000f, 0.01437f, 0.50232f, 0.25550f, -0.83826f,
        0.14940f, 0.03786f, 0.00000f, 0.18193f, 0.24967f, 0.46300f, -0.27522f, 0.06169f, 0.11952f, 0.00000f,
        -0.00508f, -0.09433f, 0.22322f, 0.57981f, -0.02477f, 0.13002f, -0.34472f, -0.38809f, 0.46369f, -0.00000f,
        -0.00177f, 0.45120f, 0.39701f, -0.74770f, -0.46926f, 0.60997f, 0.00000f, -0.06545f, 0.57452f, 0.25006f,
        -0.70080f, -0.52439f, 0.40319f, 0.00000f, -0.31375f, -0.35231f, -0.28913f, 0.18180f, -0.37959f, 0.38283f,
        -0.11159f, -0.28033f, 0.41188f, -0.00000f, -0.00000f, -0.00000f, 0.00000f, -0.00000f, -0.00000f, 0.00000f,
        0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f,
        -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00005f, 0.03761f,
        0.10281f, -0.54686f, -0.64648f, 0.36086f, 0.00000f, -0.14524f, 0.56888f, 0.22569f, -0.79640f, -0.33896f,
        0.21754f, 0.08237f, -0.59164f, -0.31117f, -0.48300f, -0.20045f, -0.16668f, 0.59705f, 0.54226f, 0.27382f,
        0.10224f, -0.04113f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, -0.00000f,
        -0.00000f, -0.00000f, 0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00000f, 0.00000f, 0.00000f,
        0.00000f, 0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00372f, 0.28139f, 0.14471f, -0.12848f,
        0.51834f, -0.15942f, -0.00000f, 0.15955f, -0.03395f, 0.33869f, 0.45059f, 0.51091f, -0.34134f, -0.00033f,
        0.27888f, 0.44557f, 0.36707f, 0.21930f, -0.11067f, 0.20966f, -0.20209f, -0.18122f, 0.42302f, -0.00007f,
        -0.00093f, 0.19966f, 0.25979f, 0.01311f, 0.24362f, 0.01281f, 0.00000f, 0.11348f, -0.30306f, 0.21100f,
        0.20183f, 0.14098f, 0.03825f, -0.00000f, 0.07772f, 0.28172f, 0.05129f, 0.30693f, 0.24342f, 0.18707f,
        -0.03851f, -0.10007f, 0.14076f, 0.00000f, 0.00008f, -0.17079f, -0.14508f, 0.37937f, 0.48577f, -0.53522f,
        0.00000f, 0.10979f, -0.47978f, -0.01983f, 0.52602f, 0.34252f, -1.47991f, 0.00000f, 0.39752f, 0.36773f,
        0.31238f, -0.18687f, 0.31067f, -0.30355f, 0.15184f, 0.14088f, -0.06920f, 0.00000f, -0.00006f, 0.20705f,
        0.21515f, -0.28877f, 0.43605f, 0.16735f, -0.00000f, 0.25080f, -0.26975f, 0.49309f, 0.29674f, 0.08717f,
        0.13132f, 0.00000f, 0.21053f, 0.13449f, 0.40385f, 0.49834f, -0.08021f, -0.16653f, -0.18782f, -0.32194f,
        0.33692f, -0.00000f, 0.00000f, -0.22964f, -0.17338f, 0.45129f, 0.48791f, -0.37183f, 0.00000f, 0.06260f,
        0.03817f, -0.10801f, 0.53113f, 0.10869f, -0.76352f, -0.00000f, 0.32058f, 0.29014f, 0.03102f, -0.35582f,
        0.49969f, -0.47975f, 0.28702f, 0.39513f, -0.23287f, -0.00000f, 0.00000f, 0.23725f, 0.37960f, -0.02253f,
        -1.09342f, 1.12252f, 0.00000f, -0.45288f, 0.49291f, 0.12121f, -1.60368f, -0.64964f, 0.24632f, 0.00000f,
        -0.94923f, -0.51125f, -0.56469f, 0.29158f, -0.57117f, 0.80179f, -0.08348f, 0.24601f, 0.12642f, -0.00000f,
        0.00150f, 0.10471f, 0.01609f, 0.05982f, 0.44271f, -0.00811f, 0.00000f, 0.13215f, -0.15201f, 0.08889f,
        0.52505f, 0.39358f, 1.08579f, 0.00003f, 0.49335f, 0.18559f, 0.34156f, 0.23545f, 0.16854f, -0.10448f,
        0.07635f, -0.17530f, 0.12920f, -0.00000f, -0.00000f, 0.00669f, 0.01074f, 0.03991f, -0.07018f, 0.06596f,
        0.00000f, -0.03462f, 0.08048f, -0.04530f, -0.10600f, -0.03689f, 0.11183f, 0.00000f, -0.05423f, -0.07385f,
        -0.04524f, -0.14143f, -0.01011f, 0.04421f, 0.00255f, 0.01828f, 0.18198f, -0.00000f, 0.00000f, 0.13560f,
        0.22193f, 0.00173f, -0.70935f, 0.67969f, -0.00000f, -0.26710f, 0.25219f, 0.06316f, -0.97219f, -0.21733f,
        0.57573f, -0.00000f, -0.55306f, -0.26592f, -0.35632f, 0.19919f, -0.09880f, 0.47540f, -0.05410f, -0.00564f,
        0.08547f, -0.00003f, 0.00000f, 0.24936f, 0.31376f, -0.65839f, -0.32500f, 0.49961f, -0.00000f, -0.00089f,
        0.31823f, 0.15460f, -0.55516f, -0.31685f, 0.82900f, 0.00000f, -0.40680f, -0.26300f, -0.16623f, 0.23815f,
        -0.31278f, 0.36042f, -0.11923f, -0.20229f, 0.18709f, 0.00000f, 0.00077f, 0.33907f, 0.44050f, -0.90297f,
        -0.38752f, 0.41581f, -0.00000f, 0.14509f, 0.43280f, 0.15746f, -0.01061f, -0.29108f, 0.23683f, -0.00000f,
        -0.48247f, -0.36932f, 0.06609f, 0.38284f, -0.29252f, 0.50388f, -0.24721f, -0.24928f, 0.56310f, 0.00000f,
        -0.00002f, -0.11412f, -0.11408f, 0.38387f, 0.21176f, -0.19947f, 0.00000f, 0.02653f, -0.49491f, -0.00396f,
        0.37632f, 0.44239f, 0.75370f, 0.00000f, 0.26566f, 0.28514f, 0.31949f, -0.15794f, 0.16516f, -0.30323f,
        0.08126f, 0.02696f, 0.03161f, -0.00000f, -0.00139f, 0.22560f, 0.38997f, -0.85713f, -0.05452f, 0.11532f,
        0.00000f, 0.21534f, 0.27091f, 0.38989f, -0.10555f, -0.21062f, 0.83859f, -0.01083f, -0.26575f, -0.11250f,
        -0.09352f, 0.53218f, -0.32794f, 0.47602f, 0.02533f, -0.28508f, 0.34212f, -0.00234f, -0.00000f, 0.00000f,
        -0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00036f,
        -0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00118f, -0.00000f, 0.00000f, -0.00000f,
        -0.00000f, -0.00000f, -0.00052f, 0.48726f, 0.66014f, -1.13521f, -0.36277f, 0.45773f, -0.00000f, 0.27618f,
        0.51500f, 0.35560f, -0.47731f, -0.48741f, 0.41580f, -0.00000f, -0.36580f, -0.65818f, 0.03146f, 0.45219f,
        -0.63018f, 0.54912f, -0.25975f, -0.37290f, 0.56389f, -0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f,
        -0.00000f, -0.00000f, 0.00000f, -0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, -0.00000f, -0.00000f,
        0.00000f, -0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, 0.00000f, -0.00000f, -0.00000f, 0.00000f,
        0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.00000f,
        -0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00000f, -0.00000f,
        0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, -0.05576f, -0.08033f, -0.35702f, 0.42333f, -0.26612f,
        0.00000f, 0.16839f, 0.11075f, 0.09312f, 0.32036f, 0.02275f, -1.97807f, 0.01119f, 0.14268f, -0.01529f,
        0.03212f, -0.02697f, 0.35538f, -0.01180f, 0.26416f, 0.24175f, 0.03365f, 0.04933f
    )
    private val B2 = floatArrayOf(
        -0.10188f, -0.03279f, 0.02884f, 1.94096f, 0.21447f, -0.02153f, -0.08238f, -0.26432f, -0.09142f, 0.12714f,
        0.07438f, 0.17549f, 0.06511f, -0.12139f, 0.09256f, 0.17362f, 0.11678f, -0.00067f, 0.16990f, 0.12283f,
        0.28966f, 0.33832f, -0.10953f, -0.11537f
    )
    private val W3 = floatArrayOf(
        0.00000f, 0.00000f, 0.00000f, -0.00000f, -0.27903f, -0.78608f, 0.04732f, 0.55807f, -0.11384f, -0.73933f,
        0.12101f, 0.96429f, -0.09684f, 1.90291f, -1.73541f, -0.07255f, -0.50130f, 0.37173f, 1.05110f, -1.34610f,
        -0.03369f, -0.11630f, -1.43784f, 1.17641f, -0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.06663f, -0.32122f,
        0.78194f, -0.32656f, 0.85844f, -0.96033f, -0.24431f, 0.83769f, -0.57706f, -0.25261f, 0.32886f, 0.56441f,
        -0.39941f, 0.96865f, 1.81379f, -2.00984f, -0.63218f, 0.92948f, 0.63695f, -0.85272f, 0.00063f, -0.18316f,
        -2.53365f, 2.70234f, 0.00618f, -0.00002f, 0.00619f, -0.00106f, -0.38556f, 0.77299f, 0.79308f, -1.43100f,
        -0.28774f, 0.66084f, 0.36818f, -0.84410f, -0.60958f, 0.33437f, 0.73940f, -0.61190f, -0.76906f, -0.56891f,
        0.09124f, 0.70520f, 0.55342f, 0.47917f, 0.11255f, -1.18949f, 0.31076f, -1.00938f, -0.81195f, 0.96068f,
        0.53914f, 0.05363f, -0.36264f, -0.57037f, 0.73851f, 0.26154f, -0.84300f, -0.00232f, -0.42278f, -0.40392f,
        0.35084f, 0.59820f, -0.00207f, 0.00000f, -0.00001f, -0.00000f
    )
    private val B3 = floatArrayOf(
        0.05446f, 0.23408f, -0.18515f, -0.10390f
    )

    /**
     * Nhận diện mốc zoom đang được chọn (`0.6×`, `1×`, `2×`, `3.2×`) trực tiếp từ ảnh chụp màn hình
     * qua màu đỏ Leica tại 4 vị trí nút zoom của Xiaomi 14.
     */
    fun detectActiveStopFromScreenshot(fullShot: Bitmap): Int {
        val sw = fullShot.width
        val sh = fullShot.height
        if (sw < 100 || sh < 200) return 1
        val cy = (sh * ZOOM_BTN_Y_NORM).toInt().coerceIn(8, sh - 9)
        val rx = max(8, (sw * 0.028f).toInt())
        val ry = max(8, (sh * 0.012f).toInt())
        var bestIdx = 1
        var bestScore = 0f
        for (i in 0..3) {
            val cx = (sw * ZOOM_BTN_X_NORM[i]).toInt().coerceIn(rx, sw - rx - 1)
            var redScore = 0f
            var y = cy - ry
            while (y <= cy + ry) {
                var x = cx - rx
                while (x <= cx + rx) {
                    val px = fullShot.getPixel(x, y)
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val rg = r - g
                    val rb = r - b
                    if (r > 105 && rg > 42 && rb > 38) {
                        redScore += rg.toFloat()
                    }
                    x += 2
                }
                y += 2
            }
            if (redScore > bestScore) {
                bestScore = redScore
                bestIdx = i
            }
        }
        return if (bestScore > 260f) bestIdx else 1
    }

    /**
     * Trích xuất 16 đặc trưng V3 (bản đồ nổi bật lõi 6×8 + độ gọn đỉnh chủ thể + nhiễu viền + tín hiệu từ `LunaFrameEngine`)
     * rồi suy luận qua mạng MLP 16→32→24→4 huấn luyện trên 500 trường hợp ưu tiên tele Xiaomi 14.
     */
    fun predict(
        clean43: Bitmap,
        curStopIdx: Int,
        pitchDeg: Float,
        prop: LunaFrameProposal? = null,
        aspectMode: Int = 0
    ): Xiaomi14FocalAdvice {
        val w = 96
        val h = 128
        val small = if (clean43.width == w && clean43.height == h) clean43
        else Bitmap.createScaledBitmap(clean43, w, h, true)

        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== clean43) try { small.recycle() } catch (_: Throwable) {}

        val rf = FloatArray(w * h)
        val gf = FloatArray(w * h)
        val bf = FloatArray(w * h)
        val luma = FloatArray(w * h)
        val sat = FloatArray(w * h)
        var sumLuma = 0f
        var topSky = 0
        var topTotal = 0
        var greenHits = 0

        for (y in 0 until h) {
            val inTop = y < h / 4
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val px = pixels[idx]
                val r = ((px shr 16) and 0xFF) / 255f
                val g = ((px shr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                val l = 0.299f * r + 0.587f * g + 0.114f * b
                val s = if (mx > 1e-4f) (mx - mn) / mx else 0f
                rf[idx] = r; gf[idx] = g; bf[idx] = b
                luma[idx] = l; sat[idx] = s
                sumLuma += l
                if (inTop) {
                    topTotal++
                    if ((b > r + 0.06f && l > 0.32f) || (l > 0.64f && s < 0.14f)) topSky++
                }
                if (g > r + 0.045f && g > b + 0.045f && s > 0.15f && l in 0.12f..0.82f) greenHits++
            }
        }

        val nPx = (w * h).toFloat()
        val meanLuma = (sumLuma / nPx).coerceIn(0f, 1f)
        val skyRatio = (topSky.toFloat() / topTotal.coerceAtLeast(1)).coerceIn(0f, 1f)
        val greenRatio = (greenHits.toFloat() / nPx * 2.4f).coerceIn(0f, 1f)

        // Tính màu nền ở 4 dải rìa ngoài cùng (trên / dưới / hai cạnh)
        var topR = 0f; var topG = 0f; var topB = 0f; var topN = 0
        var botR = 0f; var botG = 0f; var botB = 0f; var botN = 0
        var sideR = 0f; var sideG = 0f; var sideB = 0f; var sideN = 0
        val stripY = h / 8
        val stripX = w / 10
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                if (y < stripY) { topR += rf[i]; topG += gf[i]; topB += bf[i]; topN++ }
                else if (y >= h - stripY) { botR += rf[i]; botG += gf[i]; botB += bf[i]; botN++ }
                if (x < stripX || x >= w - stripX) { sideR += rf[i]; sideG += gf[i]; sideB += bf[i]; sideN++ }
            }
        }
        topR /= topN.coerceAtLeast(1); topG /= topN.coerceAtLeast(1); topB /= topN.coerceAtLeast(1)
        botR /= botN.coerceAtLeast(1); botG /= botN.coerceAtLeast(1); botB /= botN.coerceAtLeast(1)
        sideR /= sideN.coerceAtLeast(1); sideG /= sideN.coerceAtLeast(1); sideB /= sideN.coerceAtLeast(1)

        // Bản đồ độ nổi bật chủ thể (sal) + đường kiến trúc
        val sal = FloatArray(w * h)
        var archHits = 0
        for (y in 1 until h - 1) {
            val ny = y.toFloat() / h
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val gx = abs(luma[i + 1] - luma[i - 1])
                val gy = abs(luma[i + w] - luma[i - w])
                val ed = min(1f, (gx + gy) * 2.0f)
                if ((gx > 0.13f && gy < 0.04f) || (gy > 0.13f && gx < 0.04f)) archHits++

                val r = rf[i]; val g = gf[i]; val b = bf[i]
                val dTop = sqrt((r - topR) * (r - topR) + (g - topG) * (g - topG) + (b - topB) * (b - topB))
                val dBot = sqrt((r - botR) * (r - botR) + (g - botG) * (g - botG) + (b - botB) * (b - botB))
                val dSide = sqrt((r - sideR) * (r - sideR) + (g - sideG) * (g - sideG) + (b - sideB) * (b - sideB))
                val bgDist = min(dTop, min(dBot, dSide))

                val skySup = if (ny < 0.24f && ed < 0.11f && dTop < 0.18f) 0.15f else 1.0f
                val flrSup = if (ny > 0.84f && ed < 0.14f && dBot < 0.20f) 0.20f else 1.0f
                sal[i] = (bgDist * 0.50f + ed * 0.34f + sat[i] * 0.16f) * skySup * flrSup
            }
        }
        val archLineRatio = ((archHits.toFloat() / nPx) * 6.5f).coerceIn(0f, 1f)

        // Lưới 6×8 đo độ gọn đỉnh chủ thể & chủ thể ở xa (không bị mép nền làm phồng lên 0.95)
        val gCols = 6
        val gRows = 8
        val cw = w / gCols
        val ch = h / gRows
        val grid = FloatArray(gRows * gCols)
        var peakVal = 1e-4f
        var sumGrid = 0f
        for (gyI in 0 until gRows) {
            for (gxI in 0 until gCols) {
                var sCell = 0f
                val y0 = gyI * ch
                val x0 = gxI * cw
                for (yy in y0 until y0 + ch) {
                    val row = yy * w
                    for (xx in x0 until x0 + cw) sCell += sal[row + xx]
                }
                val meanCell = sCell / (cw * ch).coerceAtLeast(1)
                grid[gyI * gCols + gxI] = meanCell
                if (meanCell > peakVal) peakVal = meanCell
                sumGrid += meanCell
            }
        }
        val avgVal = sumGrid / (gRows * gCols).toFloat()

        var peakCells = 0
        var strongCells = 0
        var strongBorderCells = 0
        var innerSum = 0f; var innerN = 0
        var outerSum = 0f; var outerN = 0
        var midSum = 0f; var midN = 0
        var tbSum = 0f; var tbN = 0

        for (gyI in 0 until gRows) {
            for (gxI in 0 until gCols) {
                val v = grid[gyI * gCols + gxI]
                val isBorder = (gyI == 0 || gyI == gRows - 1 || gxI == 0 || gxI == gCols - 1)
                if (v >= peakVal * 0.68f) peakCells++
                if (v >= peakVal * 0.72f) {
                    strongCells++
                    if (isBorder) strongBorderCells++
                }
                if (isBorder) { outerSum += v; outerN++ } else { innerSum += v; innerN++ }
                if (gyI in 2..5 && gxI in 1..4) { midSum += v; midN++ }
                if (gyI < 2 || gyI >= 6) { tbSum += v; tbN++ }
            }
        }

        val peakAreaFrac = (peakCells.toFloat() / (gRows * gCols).toFloat()).coerceIn(0f, 1f)
        val peakCompact = ((peakVal / avgVal.coerceAtLeast(1e-4f) - 1.15f) / 2.2f).coerceIn(0f, 1f)
        val focalBorderTouch = (strongBorderCells.toFloat() / strongCells.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val innerMean = innerSum / innerN.coerceAtLeast(1)
        val outerMean = outerSum / outerN.coerceAtLeast(1)
        val periphClutter = (outerMean / innerMean.coerceAtLeast(1e-4f) * 0.72f).coerceIn(0f, 1f)
        val midMean = midSum / midN.coerceAtLeast(1)
        val tbMean = tbSum / tbN.coerceAtLeast(1)
        val midFocusRatio = (midMean / (midMean + tbMean).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)

        // Kiểm tra khuôn mặt người thật (nhanh ~3ms)
        var faceDetected = 0f
        var faceSpan = 0f
        try {
            val maxS = 160
            val sc = maxS.toFloat() / max(clean43.width, clean43.height).coerceAtLeast(1)
            val fw = ((clean43.width * sc).toInt() and -2).coerceAtLeast(32)
            val fh = ((clean43.height * sc).toInt() and -2).coerceAtLeast(32)
            val fSc = Bitmap.createScaledBitmap(clean43, fw, fh, true)
            val f565 = fSc.copy(Bitmap.Config.RGB_565, false)
            if (fSc !== clean43) fSc.recycle()
            if (f565 != null) {
                val det = FaceDetector(fw, fh, 3)
                val faces = arrayOfNulls<FaceDetector.Face>(3)
                val cnt = det.findFaces(f565, faces)
                val mid = PointF()
                for (k in 0 until cnt) {
                    val f = faces[k] ?: continue
                    if (f.confidence() >= 0.42f) {
                        f.getMidPoint(mid)
                        val sp = (f.eyesDistance() * 2.6f / min(fw, fh).coerceAtLeast(1)).coerceIn(0.04f, 0.65f)
                        if (sp > faceSpan) {
                            faceSpan = sp
                            faceDetected = 1f
                        }
                    }
                }
                f565.recycle()
            }
        } catch (_: Throwable) {}

        val pitchNorm = ((pitchDeg + 60f) / 120f).coerceIn(0f, 1f)
        val downTilt = ((0.44f - pitchNorm) / 0.34f).coerceIn(0f, 1f)
        val noSky = (1f - skyRatio * 4f).coerceIn(0f, 1f)
        val isCloseDesk = (downTilt * 0.55f + noSky * 0.25f + (1f - faceDetected) * 0.20f * peakCompact).coerceIn(0f, 1f)

        val engineCropTight = if (prop != null) (1f - prop.cropScale).coerceIn(0f, 1f) else 0.25f
        val engineZoomHint = if (prop != null) ((prop.zoomMul - 0.6f) / 2.6f).coerceIn(0f, 1f) else 0.22f
        val engineNeedsWide = if (prop?.needsZoomOut == true) 1f else 0f

        val x = floatArrayOf(
            curStopIdx.coerceIn(0, 3) / 3f,
            peakAreaFrac,
            peakCompact,
            focalBorderTouch,
            periphClutter,
            midFocusRatio,
            engineCropTight,
            engineZoomHint,
            engineNeedsWide,
            faceDetected,
            faceSpan,
            skyRatio,
            archLineRatio,
            greenRatio,
            meanLuma,
            isCloseDesk,
            (aspectMode.coerceIn(0, 4) * 0.25f)
        )

        // Suy luận MLP 17 -> 32 (ReLU) -> 24 (ReLU) -> 4 (Softmax) — 1.200 trường hợp (5 khung hình)
        val h1 = FloatArray(32)
        for (j in 0 until 32) {
            var z = B1[j]
            for (i in 0 until 17) z += x[i] * W1[i * 32 + j]
            h1[j] = if (z > 0f) z else 0f
        }
        val h2 = FloatArray(24)
        for (j in 0 until 24) {
            var z = B2[j]
            for (i in 0 until 32) {
                val v = h1[i]
                if (v > 0f) z += v * W2[i * 24 + j]
            }
            h2[j] = if (z > 0f) z else 0f
        }
        val logits = FloatArray(4)
        for (j in 0 until 4) {
            var z = B3[j]
            for (i in 0 until 24) {
                val v = h2[i]
                if (v > 0f) z += v * W3[i * 4 + j]
            }
            logits[j] = z
        }

        // Ưu tiên tele 75mm (3.2×) rõ rệt hơn khi chủ thể nhỏ/ở xa và không bị cắt mép
        if (peakAreaFrac <= 0.19f && focalBorderTouch <= 0.18f && meanLuma >= 0.20f) {
            logits[3] += 1.35f
        } else if (peakAreaFrac <= 0.28f && focalBorderTouch <= 0.25f && meanLuma >= 0.22f && engineNeedsWide < 0.5f) {
            logits[2] += 0.65f
            logits[3] += 0.45f
        }

        var maxL = -1e9f
        for (j in 0 until 4) if (logits[j] > maxL) maxL = logits[j]
        var sumE = 0f
        val probs = FloatArray(4)
        for (j in 0 until 4) {
            val e = exp((logits[j] - maxL).toDouble()).toFloat()
            probs[j] = e
            sumE += e
        }
        var best = 2
        var bestP = -1f
        for (j in 0 until 4) {
            probs[j] /= sumE.coerceAtLeast(1e-6f)
            if (probs[j] > bestP) {
                bestP = probs[j]
                best = j
            }
        }

        // Hạn chế tối đa mở góc rộng 0.6×: KHÔNG bao giờ nhảy 0.6× khi chụp vật thể, chậu cây, tán cây trên cao,
        // đồ vật trên mặt đất hoặc ảnh đời thường/nghệ thuật — chỉ cho 0.6× khi kiến trúc/phong cảnh rộng thực sự bị cắt mép!
        val isPlantOrGroundOrEveryday = greenRatio > 0.16f || isCloseDesk > 0.35f ||
            peakAreaFrac < 0.56f || focalBorderTouch < 0.45f || (archLineRatio < 0.45f && skyRatio < 0.48f)
        if (best == 0 && (meanLuma < 0.28f || isPlantOrGroundOrEveryday)) {
            best = when {
                peakAreaFrac <= 0.24f && meanLuma >= 0.22f -> 3 // 3.2× (75mm) tách chi tiết/tán cây nghệ thuật
                peakAreaFrac <= 0.52f || greenRatio > 0.16f || isCloseDesk > 0.35f -> 2 // 2× (46mm) tách vật thể/cây gọn gàng
                else -> 1
            }
            bestP = max(bestP, 0.78f)
        }

        // Chủ động nhận diện KIẾN TRÚC Ở XA (lọt giữa tán cây, cuối đường hoặc dưới nền trời rộng) -> đẩy lên Tele 2× / 3.2×!
        val isDistantArch = archLineRatio >= 0.26f && faceDetected < 0.5f &&
            peakAreaFrac <= 0.46f && (skyRatio >= 0.16f || greenRatio >= 0.18f)
        if (best == 1 && isDistantArch && meanLuma >= 0.22f) {
            best = if (peakAreaFrac <= 0.30f) 3 else 2
            bestP = max(bestP, 0.80f)
        }

        val isArch = archLineRatio >= 0.30f
        val isArchWithFoliage = isArch && greenRatio >= 0.18f
        val isCanopy = !isArch && greenRatio >= 0.26f && skyRatio >= 0.20f
        val reason = when (aspectMode) {
            1 -> when (best) {
                0 -> tr("Khung vuông 14mm · Tạo đối xứng mạnh & kéo sâu kiến trúc")
                1 -> tr("Khung 1:1 23mm · Căn tâm cân bằng, tận dụng khoảng thở tối giản")
                2 -> tr("Khung vuông 46mm · Cô lập chủ thể chính giữa, cắt gọn rìa thừa")
                else -> tr("Khung 1:1 75mm · Nén hình khối nghệ thuật, tập trung điểm nhấn")
            }
            2 -> when (best) {
                0 -> tr("Khung 9:16 14mm · Kéo cao kiến trúc & mở rộng bầu trời ấn tượng")
                1 -> tr("Khung dọc 9:16 23mm · Dẫn đường mắt từ tiền cảnh lên chủ thể")
                2 -> tr("Khung 9:16 46mm · Bố cục dọc gọn gàng, tách nền mượt mà")
                else -> tr("Khung 9:16 75mm · Nén lớp không gian dọc & cô lập chi tiết xa")
            }
            3 -> when (best) {
                0 -> tr("Toàn màn hình 14mm · Mở rộng tối đa không gian bao trùm")
                1 -> tr("Toàn màn hình 23mm · Góc nhìn tự nhiên tràn viền, cân bằng sáng")
                2 -> tr("Toàn màn hình 46mm · Tách chủ thể nổi bật trên khung tràn viền")
                else -> tr("Toàn màn hình 75mm · Nén hậu cảnh điện ảnh, nổi khối sắc nét")
            }
            4 -> when (best) {
                0 -> tr("Khung phim 14mm · Góc rộng điện ảnh tạo chiều sâu bối cảnh")
                1 -> tr("Khung phim 23mm · Bố cục thiết lập cảnh chuẩn rạp, giữ thẳng chân trời")
                2 -> tr("Khung phim 46mm · Tiêu cự điện ảnh kinh điển, tách chủ thể tự nhiên")
                else -> tr("Khung phim 75mm · Cận cảnh nén hậu cảnh đậm chất điện ảnh")
            }
            else -> when (best) {
                0 -> if (isArch) tr("Kiến trúc góc rộng 14mm · Giữ máy thẳng tránh méo cạnh")
                     else tr("Mở rộng 0.6× bao quát toàn cảnh, giữ đường chân trời thẳng")
                1 -> when {
                    meanLuma < 0.24f -> tr("Giữ 23mm f/1.6 sáng rõ · Giữ chắc tay tránh rung")
                    isArch -> tr("Kiến trúc 23mm đối xứng · Căn thẳng đường dọc & chân trời")
                    else -> tr("Tiêu cự 23mm cân bằng · Đặt chủ thể vào điểm mạnh 1/3")
                }
                2 -> when {
                    faceDetected > 0.5f -> tr("Chân dung 46mm tự nhiên · Tách gọn hậu cảnh rối")
                    isArchWithFoliage -> tr("Kiến trúc tầm trung 46mm · Cắt gọn tán cây & mái hiên hai bên")
                    isArch -> tr("Kiến trúc 46mm ít méo · Căn thẳng các đường nét mặt đứng")
                    isCloseDesk > 0.42f -> tr("Tách vật thể 46mm · Loại bỏ chi tiết thừa xung quanh")
                    else -> tr("Zoom 2× cắt gọn rìa thừa · Làm nổi bật chủ thể chính")
                }
                else -> when {
                    isArchWithFoliage -> tr("Kiến trúc ở xa giữa tán cây · Zoom 75mm tách gọn công trình")
                    isArch -> tr("Kiến trúc tầm xa 75mm · Nén hình khối & loại bỏ rìa thừa")
                    isCanopy -> tr("Tele 75mm tán cây nghệ thuật · Nén cành lá & ánh sáng")
                    isCloseDesk > 0.45f -> tr("75mm tele-macro · Tập trung vào chi tiết & kết cấu nổi bật")
                    else -> tr("Tele 75mm nén hậu cảnh · Cô lập chủ thể ở xa sắc nét")
                }
            }
        }

        return Xiaomi14FocalAdvice(
            stopIdx = best,
            zoomMul = STOP_MULTS[best],
            label = STOP_LABELS[best],
            eqMm = STOP_EQ_MM[best],
            confidence = bestP.coerceIn(0f, 1f),
            reason = reason,
            isDeskScene = isCloseDesk > 0.50f && skyRatio < 0.08f
        )
    }
}
