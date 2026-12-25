package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.*
import kotlin.random.Random

/**
 * Công tắc tổng cho hoạt ảnh khởi động chủ đề Năm Mới (`NewYearLaunchView`).
 * Khi muốn tắt chủ đề Năm Mới để quay về giao diện chuẩn, chỉ cần đặt `ENABLED = false`.
 */
object NewYearEdition {
    const val ENABLED = true
}

/**
 * Phong cách nút CTA đỏ-vàng kim 3D đặc trưng chủ đề Năm Mới cho `NewYearLaunchView`.
 */
object NewYearUiStyle {
    fun apply3dFestiveButton(btn: TextView, cornerRadiusDp: Float = 24f) {
        val d = btn.resources.displayMetrics.density
        val rad = cornerRadiusDp * d
        val strokePx = (1.35f * d).toInt().coerceAtLeast(1)

        val body = GlassDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFFFF5942.toInt(), 0xFFE31B23.toInt(), 0xFFA30B14.toInt())
        ).apply {
            cornerRadius = rad
            setStroke(strokePx, 0xCCFFE08A.toInt())
        }

        val topGloss = GlassDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x62FFF2C2, 0x1AFFE08A, 0x00FFFFFF)
        ).apply {
            cornerRadius = rad
        }

        val innerRim = GlassDrawable().apply {
            cornerRadius = (rad - 1.5f * d).coerceAtLeast(0f)
            setColor(Color.TRANSPARENT)
            setStroke((1.0f * d).toInt().coerceAtLeast(1), 0x60FFE79E)
        }

        val layers = LayerDrawable(arrayOf(body, topGloss, innerRim))
        val inset1 = (1.5f * d).toInt().coerceAtLeast(1)
        val insetBotGloss = (13f * d).toInt()
        layers.setLayerInset(1, inset1, inset1, inset1, insetBotGloss)
        layers.setLayerInset(2, inset1, inset1, inset1, inset1)

        btn.background = layers
        btn.setTextColor(Color.WHITE)
        btn.setShadowLayer(2.5f * d, 0f, 1.2f * d, 0x805A0A00.toInt())
        btn.elevation = 10f * d
        if (Build.VERSION.SDK_INT >= 28) {
            btn.outlineAmbientShadowColor = 0xFFFFB830.toInt()
            btn.outlineSpotShadowColor = 0xFFFF3B30.toInt()
        }
    }
}

/**
 * Bản sao hoạt ảnh khởi động Yume. toàn màn hình được trang trí riêng theo chủ đề **Năm Mới** (`newyearlaunch`):
 *  0. Nút khởi động đỏ-vàng kim ("Giữ để khởi động") với vòng tiến trình ánh kim & rung phản hồi.
 *  1. Logo "Yume." hiện dần trên nền đêm, chuyển đỏ-vàng kim rồi bị hút vào chấm đỏ đứng yên.
 *  2. Chấm đỏ lướt ra giữa màn hình, phóng lớn rồi xoay nhanh 1 vòng lóe sáng biến thành **icon tên lửa pháo hoa 3D**
 *     với ngòi lửa tia vàng cháy sống động; người dùng kéo tự do và thả vào vùng sáng đáy giữa.
 *  3. Tên lửa phóng vút lên trời cùng vệt lửa vàng, xoay đầu lao xuống đập mạnh vào cạnh đáy:
 *     -> **Bung chùm pháo hoa rực rỡ** bắn tỏa khắp bầu trời + **hiệu ứng gợn sóng màu Năm Mới** (vàng kim, đỏ son, cam đào, hồng tím)
 *     kèm tiếng nổ pháo hoa & rung lan tỏa.
 *  4. 16 ảnh mẫu trôi qua lại quanh vùng giữa, lời chào "Xin chào, nhiếp ảnh gia.", thanh chọn ngôn ngữ viền vàng kim,
 *     tương tác chạm bất kỳ đâu để bắn thêm pháo hoa, đèn lồng & tia sao ánh kim nhẹ nhàng xuyên suốt các slide đến khi vào camera.
 */
class NewYearLaunchView(
    ctx: Context,
    private val prefs: Prefs,
    private val onPrepareModeBlur: () -> Unit,
    private val onComplete: (chooseX2d: Boolean, langChanged: Boolean) -> Unit
) : FrameLayout(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn

    private val initialLang = prefs.lang
    private var selectedLangId = prefs.lang

    private val stageView: IntroCanvasView
    private val holdOverlay: FrameLayout
    private val holdBtnView: HoldStartButtonView
    private val holdHintTv: TextView
    private val langOverlay: FrameLayout
    private val centerCol: LinearLayout
    private val greetingText: TextView
    private val langScrollWrap: FrameLayout
    private val langScroll: HorizontalScrollView
    private val langRow: LinearLayout
    private val doneBtn: TextView
    private val tapFireworkHintTv: TextView
    private val tapFireworkHintBg: GradientDrawable
    private var tapFireworkHintAnim: ValueAnimator? = null
    private val modeOverlay: FrameLayout
    private val modeTitleTv: TextView
    private val blackCurtain: View
    private val fireworksOverlay: NewYearFireworksOverlayView

    private val langChips = LinkedHashMap<Int, TextView>()
    private var introStarted = false
    private var greetingTriggered = false
    private var finished = false
    private var greetingAnimSeq = 0
    private var featureTourView: IntroFeatureTourView? = null
    private var updateQrOverlay: View? = null
    private var whatsNewOverlay: View? = null
    private var widgetShowcaseOverlay: View? = null
    private var modePicked = false
    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapFireworkSeq = 0

    init {
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)

        // 1. Canvas hoạt ảnh chính
        stageView = IntroCanvasView(ctx)
        addView(stageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 2. Màn hình nút đỏ-vàng kim "Giữ để khởi động" ngay giữa màn hình
        holdOverlay = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = false
            clipToPadding = false
        }
        val holdCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        holdBtnView = HoldStartButtonView(ctx) {
            onHoldActivated()
        }
        holdCol.addView(holdBtnView, LinearLayout.LayoutParams(dp(124f), dp(124f)))

        holdHintTv = TextView(ctx).apply {
            text = localizedHoldHint()
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFD6C8B4.toInt())
            letterSpacing = 0.04f
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        }
        holdCol.addView(holdHintTv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        holdOverlay.addView(holdCol, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(holdOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 3. Lớp phủ lời chào + thanh chọn ngôn ngữ viền vàng kim Năm Mới + nút Xong
        langOverlay = FrameLayout(ctx).apply {
            visibility = GONE
            alpha = 0f
            clipChildren = false
            clipToPadding = false
            setPadding(dp(24f), dp(14f), dp(24f), dp(14f))
        }

        centerCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }

        greetingText = TextView(ctx).apply {
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 2
            setLineSpacing(dpf(4f), 1f)
            alpha = 0f
            translationY = dpf(20f)
            setShadowLayer(dpf(14f), 0f, dpf(2f), 0xE6000000.toInt())
        }
        centerCol.addView(
            greetingText,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16f)
            }
        )

        // Thanh chọn ngôn ngữ dạng ngang viền ánh vàng kim Năm Mới
        val barH = dp(56f)
        langScrollWrap = FrameLayout(ctx).apply {
            alpha = 0f
            translationY = dpf(16f)
            visibility = GONE
            background = GlassDrawable().apply {
                cornerRadius = dpf(28f)
                setColor(0xEE141016.toInt())
                setStroke(dp(1.2f).coerceAtLeast(1), 0x58FFD268)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        langScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(26f), 0, dp(26f), 0)
        }
        langRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        langScroll.addView(langRow, LayoutParams(LayoutParams.WRAP_CONTENT, barH))
        langScrollWrap.addView(langScroll, LayoutParams(LayoutParams.MATCH_PARENT, barH))

        val fadeW = dp(38f)
        val leftFade = View(ctx).apply {
            isClickable = false
            isFocusable = false
            background = GlassDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF141016.toInt(), 0xD8141016.toInt(), 0x00141016)
            )
        }
        val rightFade = View(ctx).apply {
            isClickable = false
            isFocusable = false
            background = GlassDrawable(
                GradientDrawable.Orientation.RIGHT_LEFT,
                intArrayOf(0xFF141016.toInt(), 0xD8141016.toInt(), 0x00141016)
            )
        }
        langScrollWrap.addView(leftFade, LayoutParams(fadeW, barH, Gravity.START or Gravity.CENTER_VERTICAL))
        langScrollWrap.addView(rightFade, LayoutParams(fadeW, barH, Gravity.END or Gravity.CENTER_VERTICAL))

        val maxBarW = min(dp(540f), (resources.displayMetrics.widthPixels * 0.72f).toInt())
        centerCol.addView(langScrollWrap, LinearLayout.LayoutParams(maxBarW, barH))

        langOverlay.addView(
            centerCol,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        // Ghi chú nhỏ phát sáng vàng ấm phía dưới slide chọn ngôn ngữ (chạm bất kỳ để bắn pháo hoa)
        tapFireworkHintBg = GlassDrawable().apply {
            cornerRadius = dpf(18f)
            setColor(0xC21D1114.toInt())
            setStroke(dp(1.3f).coerceAtLeast(1), 0xDDFFD970.toInt())
        }
        tapFireworkHintTv = TextView(ctx).apply {
            text = "✦  " + tr("Chạm bất kỳ để bắn pháo hoa")
            textSize = 12.2f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFFFF4D6.toInt())
            letterSpacing = 0.03f
            gravity = Gravity.CENTER
            background = tapFireworkHintBg
            setPadding(dp(16f), dp(7f), dp(16f), dp(7f))
            setShadowLayer(dpf(10f), 0f, 0f, 0xFFFFB830.toInt())
            elevation = dpf(8f)
            alpha = 0f
            translationY = dpf(10f)
            visibility = GONE
        }
        langOverlay.addView(
            tapFireworkHintTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(34f)
            }
        )

        // Nút Xong đỏ-vàng kim 3D ở góc phải bên dưới
        doneBtn = TextView(ctx).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            NewYearUiStyle.apply3dFestiveButton(this, 24f)
            setPadding(dp(26f), dp(12f), dp(26f), dp(12f))
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
            visibility = GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                IntroSfx.hapticConfirm(context)
                transitionToFeatureTour()
            }
        }
        langOverlay.addView(
            doneBtn,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(8f)
                bottomMargin = dp(8f)
            }
        )
        addView(langOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        buildLanguageChips()
        applyGreetingTextImmediate(1f)
        doneBtn.text = tr("Xong")

        // 4. Lớp phủ chọn chế độ trang trí chủ đề Năm Mới
        modeOverlay = FrameLayout(ctx).apply {
            visibility = GONE
            alpha = 0f
            setBackgroundColor(Color.BLACK)
            setPadding(dp(24f), dp(14f), dp(24f), dp(14f))
        }
        val modeCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        modeTitleTv = TextView(ctx).apply {
            text = tr("Chọn chế độ")
            textSize = 23f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(dpf(10f), 0f, dpf(2f), 0xAA000000.toInt())
        }
        modeCol.addView(
            modeTitleTv,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(20f)
            }
        )

        val cardsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        cardsRow.addView(
            buildModeCard(R.drawable.cam_xpan, "XPan 64:24", false),
            LinearLayout.LayoutParams(dp(236f), LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(18f) }
        )
        cardsRow.addView(
            buildModeCard(R.drawable.cam_x2d, "X2D 4:3", true),
            LinearLayout.LayoutParams(dp(236f), LayoutParams.WRAP_CONTENT)
        )
        modeCol.addView(cardsRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        modeOverlay.addView(modeCol, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(modeOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 4b. Lớp phủ pháo hoa, đèn lồng góc & tia sáng vàng kim Năm Mới (không chặn chạm nút)
        fireworksOverlay = NewYearFireworksOverlayView(ctx)
        addView(fireworksOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 5. Màn đen chuyển cảnh mượt vào camera
        blackCurtain = View(ctx).apply {
            setBackgroundColor(Color.BLACK)
            visibility = GONE
            alpha = 0f
        }
        addView(blackCurtain, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Né vùng camera nốt ruồi (cutout) ở mọi cạnh
        setOnApplyWindowInsetsListener { _, insets ->
            val cut = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            val padL = max(dp(24f), (cut?.safeInsetLeft ?: 0) + dp(12f))
            val padR = max(dp(24f), (cut?.safeInsetRight ?: 0) + dp(12f))
            val padT = max(dp(14f), (cut?.safeInsetTop ?: 0) + dp(8f))
            val padB = max(dp(14f), (cut?.safeInsetBottom ?: 0) + dp(8f))
            langOverlay.setPadding(padL, padT, padR, padB)
            modeOverlay.setPadding(padL, padT, padR, padB)
            insets
        }
    }

    private fun onHoldActivated() {
        if (introStarted) return
        introStarted = true
        IntroSfx.playHoldComplete()
        triggerHaptic(confirm = true)

        holdOverlay.animate()
            .alpha(0f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .withEndAction {
                holdOverlay.visibility = GONE
                stageView.startTimeline()
            }
            .start()
    }

    private fun triggerHaptic(confirm: Boolean) {
        try {
            performHapticFeedback(
                if (confirm) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CLOCK_TICK
            )
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    if (confirm) {
                        vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 26L, 38L, 18L), intArrayOf(0, 220, 0, 160), -1))
                    } else {
                        vib.vibrate(VibrationEffect.createOneShot(22L, 175))
                    }
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(if (confirm) 35L else 18L)
                }
            }
        } catch (_: Throwable) {}
    }

    /**
     * Rung nhiều đợt liên hoàn mô phỏng đúng nhịp pháo hoa nổ:
     * - Cú đập mạnh ban đầu + đài phun đáy (0–160ms).
     * - Loạt 7 đợt nổ pháo hoa tầm cao nối tiếp (~340–1160ms).
     * - Đuôi rung lách tách nhẹ dần khi các chùm sao tan (1210–1420ms).
     */
    private fun triggerWaveImpactHaptic() {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    val timings = longArrayOf(
                        0L,
                        46L, 42L, 28L, 195L,   // Đập đáy mạnh + đài phun
                        42L, 108L,             // Quả 1 (lớn giữa)
                        36L, 96L,              // Quả 2 (trái)
                        38L, 104L,             // Quả 3 (phải)
                        32L, 92L,              // Quả 4
                        32L, 98L,              // Quả 5
                        26L, 84L,              // Quả 6
                        24L, 62L,              // Quả 7
                        18L, 46L, 16L, 38L, 14L // Lách tách cuối
                    )
                    val amplitudes = intArrayOf(
                        0,
                        255, 0, 210, 0,
                        248, 0,
                        228, 0,
                        236, 0,
                        205, 0,
                        200, 0,
                        178, 0,
                        162, 0,
                        126, 0, 102, 0, 82
                    )
                    vib.vibrate(VibrationEffect.createWaveform(timings, amplitudes, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(longArrayOf(0L, 46L, 42L, 28L, 195L, 42L, 108L, 36L, 96L, 38L, 104L, 32L, 92L, 32L, 98L, 26L, 84L, 24L), -1)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun localizedHoldHint(): String = when (I18n.activeLang) {
        I18n.VI -> "Giữ để khởi động"
        I18n.ES -> "Mantén pulsado para iniciar"
        I18n.RU -> "Удерживайте для запуска"
        I18n.AR -> "اضغط مطولاً للبدء"
        I18n.ID -> "Tahan untuk memulai"
        I18n.MS -> "Tahan untuk bermula"
        I18n.ZH -> "长按以启动"
        I18n.TH -> "กดค้างเพื่อเริ่มต้น"
        I18n.FA -> "برای شروع نگه دارید"
        I18n.JA -> "長押しで起動"
        I18n.TR -> "Başlatmak için basılı tutun"
        else -> "Hold to start"
    }

    private fun buildModeCard(resId: Int, label: String, isX2d: Boolean): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GlassDrawable().apply {
                cornerRadius = dpf(22f)
                setColor(0xD818131A.toInt())
                setStroke(dp(1.2f).coerceAtLeast(1), 0x58FFD268)
            }
            setPadding(dp(16f), dp(16f), dp(16f), dp(14f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (modePicked) return@setOnClickListener
                IntroSfx.hapticConfirm(context)
                modePicked = true
                IntroSfx.playModeSelect()
                it.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).withEndAction {
                    it.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                }.start()
                showBeta2WhatsNewStep(isX2d)
            }
        }
        val iv = ImageView(context).apply {
            setImageResource(resId)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = false
        }
        card.addView(iv, LinearLayout.LayoutParams(dp(184f), dp(116f)))
        val tv = TextView(context).apply {
            text = label
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        }
        card.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildLanguageChips() {
        langRow.removeAllViews()
        langChips.clear()

        fun addChip(id: Int, label: String) {
            val tv = TextView(context).apply {
                text = label
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(15f), dp(8f), dp(15f), dp(8f))
                setOnClickListener {
                    if (selectedLangId == id) return@setOnClickListener
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    IntroSfx.hapticTick(context)
                    IntroSfx.playLangTick()
                    selectedLangId = id
                    prefs.lang = id
                    I18n.init(id)
                    updateChipStyles(animatedId = id)
                    scrollChipToCenter(this)
                    animateLanguageSwitch()
                }
            }
            langChips[id] = tv
            langRow.addView(
                tv,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(4f)
                    marginEnd = dp(4f)
                }
            )
        }

        addChip(I18n.AUTO, tr("Tự động"))
        for (item in I18n.LANGUAGES) {
            addChip(item.id, item.nativeName)
        }
        updateChipStyles(animatedId = null)
    }

    private fun scrollChipToCenter(chip: View) {
        langScroll.post {
            val targetX = (chip.left + chip.width / 2) - langScroll.width / 2
            langScroll.smoothScrollTo(max(0, targetX), 0)
        }
    }

    private fun updateChipStyles(animatedId: Int?) {
        langChips[I18n.AUTO]?.text = tr("Tự động")
        for ((id, tv) in langChips) {
            val active = id == selectedLangId
            tv.setTextColor(if (active) 0xFFFFF7E0.toInt() else 0xFFD0D0D8.toInt())
            tv.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
            tv.background = GlassDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(if (active) 0x4CE31B23 else 0x1AFFFFFF)
                setStroke(
                    dp(if (active) 1.5f else 1f).coerceAtLeast(1),
                    if (active) 0xFFFFCC52.toInt() else 0x26FFFFFF
                )
            }
            if (animatedId != null && id == animatedId) {
                tv.animate().cancel()
                tv.scaleX = 0.92f
                tv.scaleY = 0.92f
                tv.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(1.3f))
                    .start()
            }
        }
    }

    private fun localizedGreeting(): String = when (I18n.activeLang) {
        I18n.VI -> "Xin chào, nhiếp ảnh gia."
        I18n.ES -> "Hola, fotógrafo."
        I18n.RU -> "Привет, фотограф."
        I18n.AR -> "مرحباً أيها المصور."
        I18n.ID -> "Halo, fotografer."
        I18n.MS -> "Helo, jurugambar."
        I18n.ZH -> "你好，摄影师。"
        I18n.TH -> "สวัสดี ช่างภาพ."
        I18n.FA -> "سلام، عکاس."
        I18n.JA -> "こんにちは、フォトグラファー。"
        I18n.TR -> "Merhaba, fotoğrafçı."
        else -> "Hello, photographer."
    }

    private fun buildGreetingSpannable(dotAlpha: Float): SpannableString {
        val full = localizedGreeting()
        val span = SpannableString(full)
        val dotA = (dotAlpha.coerceIn(0f, 1f) * 255f).toInt()
        val dotColor = (dotA shl 24) or 0xFFCC44
        if (full.isNotEmpty()) {
            span.setSpan(ForegroundColorSpan(dotColor), full.length - 1, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return span
    }

    private fun applyGreetingTextImmediate(dotAlpha: Float) {
        greetingText.text = buildGreetingSpannable(dotAlpha)
    }

    private fun animateLanguageSwitch() {
        val seq = ++greetingAnimSeq
        greetingText.animate().cancel()
        greetingText.animate()
            .alpha(0f)
            .translationY(-dpf(6f))
            .setDuration(115L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .withEndAction {
                if (seq != greetingAnimSeq) return@withEndAction
                val trAnim = AutoTransition().apply {
                    duration = 260L
                    interpolator = DecelerateInterpolator(2.0f)
                }
                TransitionManager.beginDelayedTransition(centerCol, trAnim)
                applyGreetingTextImmediate(1f)
                doneBtn.text = tr("Xong")
                tapFireworkHintTv.text = "✦  " + tr("Chạm bất kỳ để bắn pháo hoa")
                modeTitleTv.text = tr("Chọn chế độ")

                greetingText.translationY = dpf(8f)
                greetingText.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator(2.0f))
                    .start()
            }
            .start()
    }

    private fun triggerGreetingAndLanguageUi() {
        if (greetingTriggered) return
        greetingTriggered = true
        langOverlay.visibility = VISIBLE
        langOverlay.alpha = 1f
        applyGreetingTextImmediate(0f)

        greetingText.alpha = 0f
        greetingText.translationY = dpf(24f)
        greetingText.animate()
            .alpha(1f)
            .translationY(dpf(14f))
            .setDuration(520L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()

        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = 340L
            duration = 500L
            addUpdateListener { anim ->
                applyGreetingTextImmediate(anim.animatedValue as Float)
            }
            start()
        }

        postDelayed({
            if (finished) return@postDelayed
            val trAnim = AutoTransition().apply {
                duration = 460L
                interpolator = DecelerateInterpolator(2.2f)
            }
            TransitionManager.beginDelayedTransition(centerCol, trAnim)

            greetingText.animate()
                .translationY(0f)
                .setDuration(460L)
                .setInterpolator(DecelerateInterpolator(2.2f))
                .start()

            langScrollWrap.visibility = VISIBLE
            langScrollWrap.alpha = 0f
            langScrollWrap.translationY = dpf(14f)
            langScrollWrap.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(460L)
                .setInterpolator(DecelerateInterpolator(2.2f))
                .start()

            doneBtn.visibility = VISIBLE
            doneBtn.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(440L)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()

            tapFireworkHintTv.visibility = VISIBLE
            tapFireworkHintTv.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(460L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .withEndAction { startTapFireworkHintGlow() }
                .start()

            langChips[selectedLangId]?.let { scrollChipToCenter(it) }
        }, 1120L)
    }

    private fun startTapFireworkHintGlow() {
        tapFireworkHintAnim?.cancel()
        if (finished || langOverlay.visibility != VISIBLE) return
        tapFireworkHintAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 820L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { a ->
                val v = a.animatedValue as Float
                tapFireworkHintTv.alpha = 0.56f + 0.44f * v
                val sc = 0.985f + 0.045f * v
                tapFireworkHintTv.scaleX = sc
                tapFireworkHintTv.scaleY = sc
                val strokeA = (145 + (110 * v).toInt()).coerceIn(0, 255)
                val strokeCol = (strokeA shl 24) or (if (v > 0.5f) 0xFFE588 else 0xFFAE34)
                tapFireworkHintBg.setStroke(dp(1.2f + 0.6f * v).coerceAtLeast(1), strokeCol)
                val fillA = (178 + (48 * v).toInt()).coerceIn(0, 255)
                tapFireworkHintBg.setColor((fillA shl 24) or 0x1E1014)
                val glowA = (155 + (100 * v).toInt()).coerceIn(0, 255)
                tapFireworkHintTv.setShadowLayer(dpf(5f + 9f * v), 0f, 0f, (glowA shl 24) or 0xFFB830)
            }
            start()
        }
    }

    private fun transitionToFeatureTour() {
        doneBtn.isEnabled = false
        tapFireworkHintAnim?.cancel()
        tapFireworkHintAnim = null
        langOverlay.animate()
            .alpha(0f)
            .setDuration(260L)
            .withEndAction { langOverlay.visibility = GONE }
            .start()
        stageView.animate()
            .alpha(0f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                stageView.stopAndRelease()
                stageView.visibility = GONE
            }
            .start()

        // Giảm nhẹ tần suất pháo hoa nền trên các slide tính năng để ảnh mẫu rõ nét nhất
        fireworksOverlay.ambientSoftMode = true

        val tour = IntroFeatureTourView(context) {
            showUpdateQrStep()
        }
        tour.alpha = 0f
        featureTourView = tour
        val insertIdx = indexOfChild(modeOverlay).coerceAtLeast(0)
        addView(tour, insertIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        tour.requestApplyInsets()
        tour.startTour()
        tour.animate()
            .alpha(1f)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    private fun showUpdateQrStep() {
        IntroSfx.playUpdatePopup()
        featureTourView?.let { tour ->
            tour.animate()
                .alpha(0f)
                .setDuration(260L)
                .withEndAction {
                    tour.stopAndCleanup()
                    removeView(tour)
                    featureTourView = null
                }
                .start()
        }

        val rootQr = CommunityGroup.buildView(context, tr("Xong")) {
            IntroSfx.playLangTick()
            showModePickerOverlay()
        }

        rootQr.alpha = 0f
        rootQr.scaleX = 0.94f
        rootQr.scaleY = 0.94f
        rootQr.translationY = dpf(20f)
        updateQrOverlay = rootQr
        val insertIdx = indexOfChild(modeOverlay).coerceAtLeast(0)
        addView(rootQr, insertIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rootQr.requestApplyInsets()
        rootQr.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setStartDelay(100L)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
    }

    private fun showModePickerOverlay() {
        updateQrOverlay?.let { qr ->
            qr.animate()
                .alpha(0f)
                .scaleX(0.95f)
                .scaleY(0.95f)
                .setDuration(220L)
                .withEndAction {
                    removeView(qr)
                    updateQrOverlay = null
                }
                .start()
        }
        onPrepareModeBlur()
        modeTitleTv.text = tr("Chọn chế độ")

        featureTourView?.let { tour ->
            tour.animate()
                .alpha(0f)
                .setDuration(320L)
                .withEndAction {
                    tour.stopAndCleanup()
                    removeView(tour)
                    featureTourView = null
                }
                .start()
        }

        modeOverlay.visibility = VISIBLE
        modeOverlay.alpha = 0f
        modeOverlay.scaleX = 0.95f
        modeOverlay.scaleY = 0.95f
        modeOverlay.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(120L)
            .setDuration(380L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    private fun showBeta2WhatsNewStep(isX2d: Boolean) {
        if (whatsNewOverlay != null) return
        modeOverlay.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(220L)
            .withEndAction { modeOverlay.visibility = GONE }
            .start()

        val wn = WhatsNew.buildView(context, tr("Tiếp tục ›")) {
            IntroSfx.hapticTick(context)
            showWidgetShowcaseStep(isX2d)
        }
        wn.alpha = 0f
        wn.scaleX = 0.96f
        wn.scaleY = 0.96f
        wn.translationY = dpf(18f)
        whatsNewOverlay = wn
        val curtainIdx = indexOfChild(fireworksOverlay).coerceAtLeast(0)
        addView(wn, curtainIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        wn.requestApplyInsets()
        wn.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setStartDelay(90L)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
    }

    private fun showWidgetShowcaseStep(isX2d: Boolean) {
        if (widgetShowcaseOverlay != null) return
        whatsNewOverlay?.let { wn ->
            wn.animate()
                .alpha(0f)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .setDuration(220L)
                .withEndAction {
                    removeView(wn)
                    whatsNewOverlay = null
                }
                .start()
        }

        val root = IntroHighlightsView(context) {
            finishWithMode(isX2d)
        }
        root.alpha = 0f
        widgetShowcaseOverlay = root
        val curtainIdx = indexOfChild(fireworksOverlay).coerceAtLeast(0)
        addView(root, curtainIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        root.animate()
            .alpha(1f)
            .setStartDelay(80L)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    private fun finishWithMode(isX2d: Boolean) {
        if (finished) return
        finished = true
        // Đưa lớp pháo hoa ánh kim lên trên cùng để tan dần mượt mà khi chuyển vào màn hình camera
        fireworksOverlay.bringToFront()
        fireworksOverlay.beginGentleFadeOut(1600L) {
            post { (parent as? ViewGroup)?.removeView(this@NewYearLaunchView) }
        }
        blackCurtain.visibility = VISIBLE
        blackCurtain.alpha = 0f
        blackCurtain.animate()
            .alpha(1f)
            .setDuration(250L)
            .withEndAction {
                isClickable = false
                isFocusable = false
                stageView.visibility = GONE
                langOverlay.visibility = GONE
                modeOverlay.visibility = GONE
                whatsNewOverlay?.let { removeView(it); whatsNewOverlay = null }
                widgetShowcaseOverlay?.let { removeView(it); widgetShowcaseOverlay = null }
                val langChanged = prefs.lang != initialLang
                onComplete(isX2d, langChanged)
                blackCurtain.animate()
                    .alpha(0f)
                    .setStartDelay(100L)
                    .setDuration(360L)
                    .setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            blackCurtain.visibility = GONE
                        }
                    })
                    .start()
            }
            .start()
    }

    private fun isPointInView(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != VISIBLE || v.alpha < 0.05f) return false
        val loc = IntArray(2)
        val selfLoc = IntArray(2)
        getLocationInWindow(selfLoc)
        v.getLocationInWindow(loc)
        val left = (loc[0] - selfLoc[0]).toFloat()
        val top = (loc[1] - selfLoc[1]).toFloat()
        return x >= left && x <= left + v.width && y >= top && y <= top + v.height
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // Trên màn hình "Xin chào, nhiếp ảnh gia.", chạm vào bất kỳ vùng trống nào sẽ bắn ngay 1 chùm pháo hoa Năm Mới!
        if (!finished && langOverlay.visibility == VISIBLE && featureTourView == null) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tapDownX = ev.x
                    tapDownY = ev.y
                }
                MotionEvent.ACTION_UP -> {
                    val moved = hypot(ev.x - tapDownX, ev.y - tapDownY)
                    if (moved < dpf(18f) && !isPointInView(langScrollWrap, ev.x, ev.y) && !isPointInView(doneBtn, ev.x, ev.y)) {
                        fireworksOverlay.triggerTapFirework(ev.x, ev.y)
                        IntroSfx.playFireworkPop(++tapFireworkSeq)
                        IntroSfx.hapticTick(context)
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        tapFireworkHintAnim?.cancel()
        tapFireworkHintAnim = null
        holdBtnView.stop()
        featureTourView?.stopAndCleanup()
        fireworksOverlay.stopAndRelease()
        stageView.stopAndRelease()
    }

    // ------------------------------------------------------------------ Nút đỏ-vàng kim "Giữ để khởi động"

    private inner class HoldStartButtonView(
        ctx: Context,
        private val onCompleted: () -> Unit
    ) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arcRect = RectF()
        private var progress = 0f
        private var holding = false
        private var done = false
        private var holdStartMs = 0L
        private var breathStartMs = SystemClock.uptimeMillis()
        private var active = true
        private val holdDurationMs = 650f

        fun stop() {
            active = false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (done) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    holding = true
                    holdStartMs = SystemClock.uptimeMillis() - (progress * holdDurationMs).toLong()
                    IntroSfx.playHoldPress()
                    triggerHaptic(confirm = false)
                    animate().scaleX(0.91f).scaleY(0.91f).setDuration(110L).start()
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (holding && !done) {
                        holding = false
                        animate().scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(OvershootInterpolator(1.2f)).start()
                        invalidate()
                    }
                    return true
                }
            }
            return true
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val now = SystemClock.uptimeMillis()

            if (holding && !done) {
                progress = ((now - holdStartMs) / holdDurationMs).coerceIn(0f, 1f)
                if (progress >= 1f) {
                    done = true
                    holding = false
                    post { onCompleted() }
                }
            } else if (!done && progress > 0f) {
                progress = max(0f, progress - 0.06f)
            }

            val tSec = (now - breathStartMs) / 1000f
            val breath = 0.5f + 0.5f * sin(tSec * 2.85f)
            val btnR = min(w, h) * 0.29f

            // Hào quang đỏ-vàng kim Năm Mới thở nhẹ phía sau nút
            val auraR = btnR * (1.62f + 0.16f * breath + 0.28f * progress)
            val auraA = (74 + (42 * breath).toInt() + (65 * progress).toInt()).coerceIn(0, 230)
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                cx, cy, auraR,
                intArrayOf((auraA shl 24) or 0xFFD45C, ((auraA * 2 / 3) shl 24) or 0xFF3E26, ((auraA / 4) shl 24) or 0xC81020, 0x00C81020),
                floatArrayOf(0f, 0.36f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, auraR, p)
            p.shader = null

            // 8 tia sao vàng li ti xoay rất chậm quanh vòng nút
            val ringR = btnR + dpf(9.5f)
            p.style = Paint.Style.FILL
            for (k in 0 until 8) {
                val ang = k * (PI / 4.0) + tSec * 0.45
                val spR = ringR + dpf(5.5f) + dpf(2f) * sin(tSec * 3.5f + k)
                val sx = cx + cos(ang).toFloat() * spR
                val sy = cy + sin(ang).toFloat() * spR
                val sa = ((70f + 110f * (0.5f + 0.5f * sin(tSec * 4.2f + k * 1.1f))).toInt()).coerceIn(0, 220)
                p.color = (sa shl 24) or 0xFFE38A
                c.drawCircle(sx, sy, dpf(1.35f), p)
            }

            // Vòng viền nền mờ ánh kim
            p.style = Paint.Style.STROKE
            p.strokeWidth = dpf(2.4f)
            p.strokeCap = Paint.Cap.ROUND
            p.color = 0x3DFFE090
            c.drawCircle(cx, cy, ringR, p)

            // Vòng tiến trình giữ màu vàng kim sáng rực
            if (progress > 0.005f) {
                p.color = 0xFFFFD15C.toInt()
                p.strokeWidth = dpf(3.4f)
                arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
                c.drawArc(arcRect, -90f, 360f * progress, false, p)
            }

            // Nút tròn đỏ son 3D bóng mượt
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                cx - btnR * 0.28f, cy - btnR * 0.28f, btnR * 1.38f,
                intArrayOf(0xFFFF6D52.toInt(), 0xFFE31B23.toInt(), 0xFF990A14.toInt()),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, btnR, p)
            p.shader = null

            // Vòng sáng mảnh ánh kim trong lõi nút
            p.style = Paint.Style.STROKE
            p.strokeWidth = dpf(1.3f)
            p.color = 0x70FFE599
            c.drawCircle(cx, cy, btnR - dpf(4f), p)

            if (active && !done) {
                postInvalidateOnAnimation()
            }
        }
    }

    // ------------------------------------------------------------------ Canvas hoạt ảnh ngang (Tên lửa pháo hoa + Gợn sóng Năm Mới)

    private inner class IntroCanvasView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val clipPath = Path()
        private val rocketPath = Path()
        private val tmpRect = RectF()
        private val imgMatrix = Matrix()
        private val shaderMatrix = Matrix()

        private var timelineActive = false
        private var sfxLogoPlayed = false
        private var sfxSuckPlayed = false
        private var waveImpactVibrated = false
        private var fireworkBurstTriggered = false
        private var prevDragX = 0f
        private var rocketTiltDeg = 0f
        private var running = true
        private var startMs = 0L
        private var lastFrameMs = 0L

        // 0 = Logo Yume -> hút vào chấm đỏ; 1 = Tên lửa pháo hoa ở giữa, kéo tự do; 2 = Phóng lên -> đập đáy -> bung pháo hoa & gợn sóng màu Năm Mới
        private var stagePhase = 0
        private var interactiveStartMs = 0L
        private var launchStartMs = 0L

        private var dotPosInit = false
        private var dragX = 0f
        private var dragY = 0f
        private var dragOffX = 0f
        private var dragOffY = 0f
        private var dragging = false
        private var wasInTriggerZone = false
        private var edgeGlow = 0f
        private var hintAlpha = 1f
        private var curDotR = 0f

        private var launchX0 = 0f
        private var launchY0 = 0f
        private var launchR0 = 0f

        private val sampleBitmaps = ArrayList<Bitmap>()
        private val floaters = ArrayList<FloatingPhoto>()
        private var floatersInit = false
        private var nextFloaterBmp = 0
        private var centerMaskShader: RadialGradient? = null
        private var maskW = 0
        private var maskH = 0

        private val letters = arrayOf("Y", "u", "m", "e")
        private val letterWidths = FloatArray(4)
        private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val srcRect = Rect()
        private val dstRect = RectF()
        private val yumeCuts = floatArrayOf(0f, 0.3236f, 0.4819f, 0.8056f, 1f)
        private var yumeWordmark: Bitmap? = null
        private var yumeGlow: Bitmap? = null
        private val yumeLetterGlows = arrayOfNulls<Bitmap>(4)
        private val yumeGlowPadFx = floatArrayOf(0.4828f, 0.9825f, 0.4828f, 0.8000f)
        private val yumeGlowPadFy = 0.3182f

        init {
            try {
                yumeWordmark = BitmapFactory.decodeResource(resources, R.drawable.yume_wordmark_white)
                yumeGlow = BitmapFactory.decodeResource(resources, R.drawable.yume_wordmark_glow)
                val lgIds = intArrayOf(R.drawable.yume_glow_0, R.drawable.yume_glow_1, R.drawable.yume_glow_2, R.drawable.yume_glow_3)
                for (i in 0..3) yumeLetterGlows[i] = BitmapFactory.decodeResource(resources, lgIds[i])
            } catch (_: Throwable) {}
            val resIds = intArrayOf(
                R.drawable.intro_p1, R.drawable.intro_p2, R.drawable.intro_p3, R.drawable.intro_p4,
                R.drawable.intro_p5, R.drawable.intro_p6, R.drawable.intro_p7, R.drawable.intro_p8,
                R.drawable.intro_p9, R.drawable.intro_p10, R.drawable.intro_p11, R.drawable.intro_p12,
                R.drawable.intro_p13, R.drawable.intro_p14, R.drawable.intro_p15, R.drawable.intro_p16
            )
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            for (id in resIds) {
                try {
                    BitmapFactory.decodeResource(resources, id, opts)?.let { sampleBitmaps.add(it) }
                } catch (_: Throwable) {}
            }
        }

        fun startTimeline() {
            timelineActive = true
            stagePhase = 0
            dotPosInit = false
            dragging = false
            wasInTriggerZone = false
            edgeGlow = 0f
            hintAlpha = 0f
            waveImpactVibrated = false
            fireworkBurstTriggered = false
            startMs = SystemClock.uptimeMillis()
            lastFrameMs = startMs
            postInvalidateOnAnimation()
        }

        fun stopAndRelease() {
            running = false
            for (b in sampleBitmaps) {
                if (!b.isRecycled) b.recycle()
            }
            sampleBitmaps.clear()
            yumeWordmark?.let { if (!it.isRecycled) it.recycle() }; yumeWordmark = null
            yumeGlow?.let { if (!it.isRecycled) it.recycle() }; yumeGlow = null
            for (i in 0..3) { yumeLetterGlows[i]?.let { if (!it.isRecycled) it.recycle() }; yumeLetterGlows[i] = null }
        }

        private fun ss(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private fun blendColor(c0: Int, c1: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            val r = (((c0 shr 16) and 255) + (((c1 shr 16) and 255) - ((c0 shr 16) and 255)) * k).toInt()
            val g = (((c0 shr 8) and 255) + (((c1 shr 8) and 255) - ((c0 shr 8) and 255)) * k).toInt()
            val b = ((c0 and 255) + ((c1 and 255) - (c0 and 255)) * k).toInt()
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun isInBottomCenterTriggerZone(x: Float, y: Float, w: Float, h: Float): Boolean {
            if (w <= 0f || h <= 0f) return false
            val cx = w * 0.5f
            return abs(x - cx) <= w * 0.25f && y >= h * 0.74f
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!timelineActive || stagePhase != 1) return false
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return false
            val shortSide = min(w, h)
            val interactiveR = shortSide * 0.056f
            val grabR = max(interactiveR * 2.9f, dpf(58f))

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val dist = hypot(event.x - dragX, event.y - dragY)
                    if (dist <= grabR) {
                        dragging = true
                        dragOffX = dragX - event.x
                        dragOffY = dragY - event.y
                        IntroSfx.hapticTick(context)
                        parent?.requestDisallowInterceptTouchEvent(true)
                        postInvalidateOnAnimation()
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    val margin = max(interactiveR * 0.85f, dpf(14f))
                    dragX = (event.x + dragOffX).coerceIn(margin, w - margin)
                    dragY = (event.y + dragOffY).coerceIn(margin, h - margin * 0.65f)
                    val inZone = isInBottomCenterTriggerZone(dragX, dragY, w, h)
                    if (inZone && !wasInTriggerZone) {
                        IntroSfx.hapticTick(context)
                    }
                    wasInTriggerZone = inZone
                    postInvalidateOnAnimation()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    val inZone = event.actionMasked == MotionEvent.ACTION_UP &&
                        isInBottomCenterTriggerZone(dragX, dragY, w, h)
                    wasInTriggerZone = false
                    if (inZone) {
                        stagePhase = 2
                        launchStartMs = SystemClock.uptimeMillis()
                        launchX0 = dragX
                        launchY0 = dragY
                        launchR0 = if (curDotR > 1f) curDotR else interactiveR
                        IntroSfx.hapticTick(context)
                    }
                    postInvalidateOnAnimation()
                    return true
                }
            }
            return dragging
        }

        private fun initFloaters(w: Float, h: Float) {
            floaters.clear()
            if (sampleBitmaps.isEmpty()) return
            val count = min(8, sampleBitmaps.size)
            nextFloaterBmp = count % sampleBitmaps.size
            for (i in 0 until count) {
                val fp = FloatingPhoto(i)
                spawnFloater(fp, w, h, initial = true, slot = i)
                floaters.add(fp)
            }
            floatersInit = true
        }

        private fun spawnFloater(fp: FloatingPhoto, w: Float, h: Float, initial: Boolean, slot: Int = 0) {
            val rng = Random(SystemClock.uptimeMillis() + fp.bmpIdx * 9973L + slot * 31L)
            val shortSide = min(w, h)
            val baseSize = shortSide * (0.27f + rng.nextFloat() * 0.08f)
            fp.w = baseSize * 1.18f
            fp.h = baseSize * 0.96f
            fp.rot = (rng.nextFloat() - 0.5f) * 12f
            fp.rotVel = (rng.nextFloat() - 0.5f) * 3.8f
            fp.lifeAlpha = 0f

            val lane = if (initial) slot % 4 else rng.nextInt(4)
            val laneYNorm = when (lane) {
                0 -> 0.13f + rng.nextFloat() * 0.05f
                1 -> 0.24f + rng.nextFloat() * 0.04f
                2 -> 0.76f + rng.nextFloat() * 0.04f
                else -> 0.87f + rng.nextFloat() * 0.05f
            }
            fp.baseY = h * laneYNorm
            fp.bobAmp = dpf(7f + rng.nextFloat() * 9f)
            fp.bobFreq = 0.80f + rng.nextFloat() * 0.65f
            fp.phase = rng.nextFloat() * 2f * PI.toFloat()

            val dir = if (lane % 2 == 0) 1f else -1f
            val spd = dpf(46f + rng.nextFloat() * 36f)
            fp.vx = dir * spd
            fp.vy = (rng.nextFloat() - 0.5f) * dpf(5f)

            if (initial) {
                val pairIdx = slot / 4
                fp.x = w * (0.16f + pairIdx * 0.64f + (rng.nextFloat() - 0.5f) * 0.16f)
            } else {
                fp.x = if (dir > 0f) -fp.w * 0.30f else w + fp.w * 0.30f
            }
            fp.y = fp.baseY + sin(fp.phase) * fp.bobAmp
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawColor(Color.BLACK)
            if (!timelineActive) return

            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
            lastFrameMs = now
            val t = (now - startMs) / 1000f

            val cx = w * 0.5f
            val cy = h * 0.5f
            val shortSide = min(w, h)

            val wm = yumeWordmark?.takeIf { !it.isRecycled }
            val gw = yumeGlow?.takeIf { !it.isRecycled }
            val logoSize = shortSide * 0.138f
            val wordH: Float
            val wordW: Float
            val dotR0: Float
            val wordLeft: Float
            val wordTop: Float
            val baselineY: Float
            val dotX0: Float
            val dotY0: Float
            if (wm != null) {
                wordH = shortSide * 0.215f
                wordW = wordH * (wm.width.toFloat() / wm.height.coerceAtLeast(1).toFloat())
                dotR0 = (wordH * 0.046f).coerceAtLeast(dpf(4.2f))
                val dotOffX = wordW * 0.0572f
                val fullW = wordW + dotOffX + dotR0
                wordLeft = cx - fullW * 0.5f
                wordTop = cy - wordH * 0.5f
                baselineY = wordTop + wordH * 0.68f
                dotX0 = wordLeft + wordW + dotOffX
                dotY0 = wordTop + wordH * 0.630f
            } else {
                textPaint.textSize = logoSize
                val fm = textPaint.fontMetrics
                baselineY = cy - (fm.ascent + fm.descent) * 0.5f
                var totalW = 0f
                for (i in 0..3) {
                    letterWidths[i] = textPaint.measureText(letters[i])
                    totalW += letterWidths[i]
                }
                wordH = logoSize
                wordW = totalW
                dotR0 = logoSize * 0.088f
                val dotGap = logoSize * 0.14f
                val fullW = totalW + dotGap + dotR0 * 2f
                wordLeft = cx - fullW * 0.5f
                wordTop = cy - logoSize * 0.5f
                dotX0 = wordLeft + totalW + dotGap + dotR0
                dotY0 = baselineY - dotR0 * 1.15f
            }
            val interactiveR = shortSide * 0.056f

            // SFX đồng bộ pha 0
            if (stagePhase == 0) {
                if (t >= 0.03f && !sfxLogoPlayed) {
                    sfxLogoPlayed = true
                    IntroSfx.playLogoBloom()
                }
                if (t >= 0.94f && !sfxSuckPlayed) {
                    sfxSuckPlayed = true
                    IntroSfx.playLetterSuck(context)
                }
                if (t >= 1.98f) {
                    stagePhase = 1
                    interactiveStartMs = now
                    dotPosInit = true
                    dragX = dotX0
                    dragY = dotY0
                    prevDragX = dotX0
                    rocketTiltDeg = 0f
                }
            }

            // ----------------------------------------------------------
            // PHA 0: Logo Yume. hiện dần -> đỏ-vàng kim -> hút vào chấm đỏ
            // ----------------------------------------------------------
            if (stagePhase == 0) {
                val fadeIn = ss(0f, 0.52f, t)
                val redMix = ss(0.76f, 1.18f, t)
                val col = blendColor(Color.WHITE, 0xFFFF382E.toInt(), redMix)
                val logoScale = 0.95f + 0.05f * fadeIn

                if (wm != null) {
                    val wmW = wm.width
                    val wmH = wm.height
                    val wordCy = wordTop + wordH * 0.5f
                    if (t < 1.22f) {
                        val wordCx = wordLeft + wordW * 0.5f
                        c.save()
                        c.translate(wordCx, wordCy)
                        c.scale(logoScale, logoScale)
                        if (gw != null && redMix > 0.01f) {
                            val gHalfW = wordW * (0.5f + 0.1237f)
                            val gHalfH = wordH * (0.5f + yumeGlowPadFy)
                            dstRect.set(-gHalfW, -gHalfH, gHalfW, gHalfH)
                            glowPaint.colorFilter = PorterDuffColorFilter(0xFFFF3A28.toInt(), PorterDuff.Mode.SRC_IN)
                            glowPaint.alpha = (fadeIn * redMix * 230f).toInt().coerceIn(0, 255)
                            c.drawBitmap(gw, null, dstRect, glowPaint)
                        }
                        dstRect.set(-wordW * 0.5f, -wordH * 0.5f, wordW * 0.5f, wordH * 0.5f)
                        logoPaint.colorFilter = PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN)
                        logoPaint.alpha = (fadeIn * 255f).toInt().coerceIn(0, 255)
                        c.drawBitmap(wm, null, dstRect, logoPaint)
                        c.restore()
                    } else {
                        for (i in 0..3) {
                            val f0 = yumeCuts[i]
                            val f1 = yumeCuts[i + 1]
                            val segW = wordW * (f1 - f0)
                            val lx0 = wordLeft + wordW * (f0 + f1) * 0.5f
                            val order = 3 - i
                            val s0 = 1.22f + order * 0.085f
                            val s1 = s0 + 0.42f
                            val sp = ss(s0, s1, t)
                            val pull = sp * sp
                            val a = fadeIn * (1f - ss(0.68f, 1.0f, sp))
                            if (a > 0.01f) {
                                val px = lx0 + (dotX0 - lx0) * pull
                                val py = wordCy + (dotY0 - wordCy) * pull
                                val sc = logoScale * (1f - 0.92f * pull)

                                c.save()
                                c.translate(px, py)
                                c.scale(sc, sc)

                                val lg = yumeLetterGlows[i]?.takeIf { !it.isRecycled }
                                if (lg != null && redMix > 0.01f) {
                                    val gHalfW = segW * (0.5f + yumeGlowPadFx[i])
                                    val gHalfH = wordH * (0.5f + yumeGlowPadFy)
                                    dstRect.set(-gHalfW, -gHalfH, gHalfW, gHalfH)
                                    glowPaint.colorFilter = PorterDuffColorFilter(0xFFFF3A28.toInt(), PorterDuff.Mode.SRC_IN)
                                    glowPaint.alpha = (a * redMix * 225f).toInt().coerceIn(0, 255)
                                    c.drawBitmap(lg, null, dstRect, glowPaint)
                                }

                                val sx0 = (wmW * f0).toInt().coerceIn(0, wmW - 1)
                                val sx1 = (wmW * f1).toInt().coerceIn(sx0 + 1, wmW)
                                srcRect.set(sx0, 0, sx1, wmH)
                                dstRect.set(-segW * 0.5f, -wordH * 0.5f, segW * 0.5f, wordH * 0.5f)
                                logoPaint.colorFilter = PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN)
                                logoPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                                c.drawBitmap(wm, srcRect, dstRect, logoPaint)
                                c.restore()
                            }
                        }
                    }
                } else {
                    var xCur = wordLeft
                    for (i in 0..3) {
                        val lw = letterWidths[i]
                        val lx0 = xCur + lw * 0.5f
                        xCur += lw
                        val order = 3 - i
                        val s0 = 1.22f + order * 0.085f
                        val s1 = s0 + 0.42f
                        val sp = ss(s0, s1, t)
                        val pull = sp * sp
                        val a = fadeIn * (1f - ss(0.68f, 1.0f, sp))
                        if (a > 0.01f) {
                            val px = lx0 + (dotX0 - lx0) * pull
                            val py = baselineY + (dotY0 + logoSize * 0.30f - baselineY) * pull
                            val sc = logoScale * (1f - 0.92f * pull)
                            c.save()
                            c.translate(px, py)
                            c.scale(sc, sc)
                            textPaint.color = col
                            textPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                            c.drawText(letters[i], 0f, 0f, textPaint)
                            c.restore()
                        }
                    }
                }
                val absorbPulse = sin(ss(1.22f, 1.88f, t) * PI.toFloat())
                val rNow = dotR0 * (1f + 0.38f * absorbPulse)
                val glowNow = max(redMix * 0.55f, ss(1.55f, 1.95f, t))
                drawGlowingDot(c, dotX0, dotY0, rNow, fadeIn, glowNow)
            }

            // ----------------------------------------------------------
            // PHA 1 (TƯƠNG TÁC): Chấm đỏ lướt ra giữa -> xoay 1 vòng hóa thành ICON TÊN LỬA PHÁO HOA 3D
            // ----------------------------------------------------------
            if (stagePhase == 1) {
                val itSec = (now - interactiveStartMs) / 1000f
                val settle = ss(0f, 0.48f, itSec)
                if (!dotPosInit) {
                    dragX = dotX0
                    dragY = dotY0
                    dotPosInit = true
                }
                if (!dragging) {
                    if (itSec < 0.48f) {
                        dragX = dotX0 + (cx - dotX0) * settle
                        dragY = dotY0 + (cy - dotY0) * settle
                    } else {
                        val follow = min(1f, dt * 8.5f)
                        dragX += (cx - dragX) * follow
                        dragY += (cy - dragY) * follow
                    }
                }

                val proxX = 1f - ss(w * 0.16f, w * 0.28f, abs(dragX - cx))
                val proxY = ss(h * 0.58f, h * 0.84f, dragY)
                val targetGlow = if (dragging) (proxX * proxY).coerceIn(0f, 1f) else 0f
                edgeGlow += (targetGlow - edgeGlow) * min(1f, dt * 12f)

                val targetHint = if (dragging || itSec < 0.34f) 0f else 1f
                hintAlpha += (targetHint - hintAlpha) * min(1f, dt * 6.5f)

                // 1. Ánh sáng bệ phóng vàng-đỏ ở cạnh đáy giữa khi kéo tên lửa lại gần
                if (edgeGlow > 0.01f) {
                    drawBottomEdgeActivationGlow(c, cx, h, w, h, edgeGlow, itSec)
                }

                // 2. Chỉ báo hoạt ảnh không ngôn ngữ (vòng sóng vàng-đỏ + 4 mũi tên hướng)
                if (hintAlpha > 0.01f) {
                    drawFreeDragAffordance(c, dragX, dragY, interactiveR, hintAlpha * settle, itSec)
                }

                // 3. Quả cầu đỏ phóng to xong -> xoay nhanh 1 vòng bùng tia sáng vàng hóa thành ICON TÊN LỬA PHÁO HOA
                val breath = sin(itSec * 3.1f)
                val inZone = dragging && isInBottomCenterTriggerZone(dragX, dragY, w, h)
                val zoneBoost = if (inZone) 1.14f + 0.05f * sin(itSec * 14f) else if (dragging) 1.08f else (1f + 0.035f * breath)
                curDotR = (dotR0 + (interactiveR - dotR0) * settle) * zoneBoost
                val glowStr = if (inZone) 1.50f else if (dragging) 1.26f else (1.05f + 0.16f * breath)

                val dragVelX = if (dt > 0.001f) ((dragX - prevDragX) / dt) else 0f
                prevDragX = dragX
                val targetTilt = (dragVelX / dpf(860f)).coerceIn(-1f, 1f) * 24f
                rocketTiltDeg += (targetTilt - rocketTiltDeg) * min(1f, dt * 11f)

                val spinStart = 0.50f
                val spinDur = 0.44f
                val spinU = ((itSec - spinStart) / spinDur).coerceIn(0f, 1f)
                if (itSec < spinStart) {
                    drawGlowingDot(c, dragX, dragY, curDotR, 1f, glowStr)
                } else if (spinU < 1f) {
                    val easeSpin = 1f - (1f - spinU).pow(2.2f)
                    val flipCos = cos(easeSpin * PI.toFloat() * 2f)
                    val sx = abs(flipCos).coerceAtLeast(0.10f)
                    val popScale = 1f + 0.18f * sin(easeSpin * PI.toFloat())
                    val flashEnv = (1f - abs(spinU - 0.50f) * 3.8f).coerceIn(0f, 1f)
                    if (flashEnv > 0.01f) {
                        val fr = curDotR * (2.3f + 2.5f * spinU)
                        val fa = (flashEnv * 235f).toInt().coerceIn(0, 255)
                        paint.style = Paint.Style.FILL
                        paint.shader = RadialGradient(
                            dragX, dragY, max(1f, fr),
                            intArrayOf((fa shl 24) or 0xFFF5B8, ((fa * 2 / 3) shl 24) or 0xFFB02E, ((fa / 3) shl 24) or 0xE82828, 0x00E82828),
                            floatArrayOf(0f, 0.38f, 0.72f, 1f), Shader.TileMode.CLAMP
                        )
                        c.drawCircle(dragX, dragY, fr, paint)
                        paint.shader = null
                    }
                    c.save()
                    c.translate(dragX, dragY)
                    c.rotate(sin(easeSpin * PI.toFloat() * 2f) * 16f)
                    c.scale(sx * popScale, popScale)
                    if (spinU < 0.50f) {
                        drawGlowingDot(c, 0f, 0f, curDotR, 1f, glowStr * 1.15f)
                    } else {
                        drawFireworkRocketIcon(c, 0f, 0f, curDotR, 1f, glowStr * 1.2f, itSec, boosterFlame = 0.45f)
                    }
                    c.restore()
                } else {
                    c.save()
                    c.translate(dragX, dragY)
                    c.rotate(rocketTiltDeg + sin(itSec * 2.4f) * 3.2f)
                    drawFireworkRocketIcon(
                        c, 0f, 0f, curDotR, 1f, glowStr, itSec,
                        boosterFlame = if (inZone) 1.0f else if (dragging) 0.55f else 0.30f
                    )
                    c.restore()
                }
            }

            // ----------------------------------------------------------
            // PHA 2 (SAU KHI THẢ TAY TẠI ĐÁY GIỮA):
            // Tên lửa pháo hoa phóng vút lên -> lộn đầu lao xuống đập cạnh đáy ->
            // BUNG PHÁO HOA RỰC RỠ + HIỆU ỨNG GỢN SÓNG MÀU NĂM MỚI + lời chào
            // ----------------------------------------------------------
            if (stagePhase == 2) {
                val lt = (now - launchStartMs) / 1000f

                // 16 ảnh mẫu trôi qua lại + lớp mặt nạ tròn đen mịn (từ lt >= 1.32s)
                if (lt >= 1.32f) {
                    if (!floatersInit || (maskW != 0 && maskW != width)) {
                        initFloaters(w, h)
                    }
                    val galleryReveal = ss(1.38f, 2.30f, lt)
                    val safeRx = w * 0.36f
                    val safeRy = h * 0.30f
                    val edgePad = dpf(14f)

                    for (fp in floaters) {
                        fp.x += fp.vx * dt
                        fp.baseY += fp.vy * dt
                        fp.phase += fp.bobFreq * dt
                        fp.y = fp.baseY + sin(fp.phase) * fp.bobAmp
                        fp.rot += fp.rotVel * dt
                        if (fp.rot > 12f || fp.rot < -12f) fp.rotVel = -fp.rotVel
                        fp.lifeAlpha = min(1f, fp.lifeAlpha + dt * 1.35f)

                        val dx = (fp.x - cx) / safeRx
                        val dy = (fp.y - cy) / safeRy
                        val d2 = dx * dx + dy * dy
                        if (d2 < 1.22f && d2 > 0.001f) {
                            val pushDirY = if (fp.y < cy) -1f else 1f
                            fp.baseY += pushDirY * (1.22f - d2) * dpf(52f) * dt
                        }

                        val distX = min(fp.x, w - fp.x)
                        val distY = min(fp.y, h - fp.y)
                        val edgeAlphaX = ss(-fp.w * 0.32f, edgePad + fp.w * 0.42f, distX)
                        val edgeAlphaY = ss(-fp.h * 0.20f, edgePad + fp.h * 0.35f, distY)
                        val a = galleryReveal * fp.lifeAlpha * edgeAlphaX * edgeAlphaY * 0.84f

                        val outX = (fp.vx > 0f && fp.x > w + fp.w * 0.40f) || (fp.vx < 0f && fp.x < -fp.w * 0.40f)
                        val outY = fp.y < -fp.h * 0.35f || fp.y > h + fp.h * 0.35f
                        if (outX || outY) {
                            if (sampleBitmaps.size > floaters.size) {
                                fp.bmpIdx = nextFloaterBmp % sampleBitmaps.size
                                nextFloaterBmp = (nextFloaterBmp + 1) % sampleBitmaps.size
                            }
                            spawnFloater(fp, w, h, initial = false)
                            continue
                        }
                        if (a > 0.01f && fp.bmpIdx < sampleBitmaps.size) {
                            val bmp = sampleBitmaps[fp.bmpIdx]
                            if (!bmp.isRecycled) {
                                c.save()
                                c.translate(fp.x, fp.y)
                                c.rotate(fp.rot)
                                tmpRect.set(-fp.w * 0.5f, -fp.h * 0.5f, fp.w * 0.5f, fp.h * 0.5f)
                                clipPath.reset()
                                clipPath.addRoundRect(tmpRect, dpf(12f), dpf(12f), Path.Direction.CW)
                                c.clipPath(clipPath)
                                imgPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                                val sc = max(fp.w / bmp.width, fp.h / bmp.height)
                                imgMatrix.reset()
                                imgMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
                                imgMatrix.postScale(sc, sc)
                                c.drawBitmap(bmp, imgMatrix, imgPaint)
                                c.restore()
                            }
                        }
                    }

                    if (centerMaskShader == null || maskW != width || maskH != height) {
                        maskW = width; maskH = height
                        val mr = max(w * 0.44f, h * 0.60f)
                        centerMaskShader = RadialGradient(
                            cx, cy, mr,
                            intArrayOf(
                                0xFF000000.toInt(),
                                0xFC000000.toInt(),
                                0xE8000000.toInt(),
                                0x99000000.toInt(),
                                0x38000000,
                                0x00000000
                            ),
                            floatArrayOf(0f, 0.38f, 0.56f, 0.74f, 0.89f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    paint.alpha = 255
                    paint.style = Paint.Style.FILL
                    shaderMatrix.reset()
                    shaderMatrix.setScale(1.18f, 0.86f, cx, cy)
                    centerMaskShader?.setLocalMatrix(shaderMatrix)
                    paint.shader = centerMaskShader
                    c.drawRect(0f, 0f, w, h, paint)
                    paint.shader = null
                }

                // Quỹ đạo vòng cung mượt sang phải (T = 0.90s):
                // Tên lửa bay từ dưới lên theo vòng cung nhẹ sang phải, đồng thời xoay đầu liên tục mượt mà
                // (ngửa dần 6° -> 99° qua đỉnh -> 192° chúi đầu rơi xuống cạnh đáy giữa) rồi bung pháo hoa!
                val flightDur = 0.90f
                val apexY = h * 0.16f
                val arcBow = min(w * 0.145f, h * 0.25f)
                val sigNorm0 = 1f / (1f + exp(6.6f * 0.47f))
                val sigNorm1 = 1f / (1f + exp(-6.6f * 0.53f))
                val sigSpan = max(1e-4f, sigNorm1 - sigNorm0)
                val startTilt = rocketTiltDeg.coerceIn(-18f, 18f)

                fun arcX(uRaw: Float): Float {
                    val u = uRaw.coerceIn(0f, 1f)
                    val base = launchX0 + (cx - launchX0) * (u * u * (3f - 2f * u))
                    val swell = sin(PI.toFloat() * u.pow(0.86f))
                    return (base + arcBow * swell).coerceIn(w * 0.12f, w * 0.88f)
                }

                fun arcY(uRaw: Float): Float {
                    val u = uRaw.coerceIn(0f, 1f)
                    return if (u < 0.48f) {
                        val a = u / 0.48f
                        launchY0 + (apexY - launchY0) * (1f - (1f - a) * (1f - a))
                    } else {
                        val b = (u - 0.48f) / 0.52f
                        apexY + (h + launchR0 * 0.35f - apexY) * (b * b)
                    }
                }

                fun arcAngle(uRaw: Float): Float {
                    val u = uRaw.coerceIn(0f, 1f)
                    val sig = ((1f / (1f + exp(-6.6f * (u - 0.47f)))) - sigNorm0) / sigSpan
                    val naturalAng = 0.22f * (6f + 184f * u) + 0.78f * (6f + 186f * sig)
                    val startBlend = ss(0f, 0.16f, u)
                    return startTilt + (naturalAng - startTilt) * startBlend
                }

                if (lt < flightDur + 0.04f) {
                    val uNow = (lt / flightDur).coerceIn(0f, 1f)
                    val dotX = arcX(uNow)
                    val dotY = arcY(uNow)
                    val flightAngle = arcAngle(uNow)
                    val dotR = launchR0 * (1f - 0.14f * uNow + 0.06f * sin(uNow * PI.toFloat()))
                    val dotA = 1f - ss(0.90f, 1f, uNow)
                    val flamePow = 1.15f + 0.30f * abs(cos(uNow * PI.toFloat()))

                    // Dải lửa & tia sao vàng-đỏ uốn lượn bám khít phía sau đuôi tên lửa dọc theo vòng cung
                    val trailSamples = 9
                    for (k in trailSamples downTo 1) {
                        val tu = (uNow - k * 0.024f).coerceAtLeast(0f)
                        if (tu <= 0.002f && uNow < 0.04f) continue
                        val pRad = Math.toRadians(arcAngle(tu).toDouble())
                        val pR = launchR0 * (1f - 0.14f * tu + 0.06f * sin(tu * PI.toFloat()))
                        val jitter = sin(lt * 46f + k * 2.3f) * dpf(1.8f) * (k / trailSamples.toFloat())
                        val tailX = arcX(tu) - sin(pRad).toFloat() * pR * 0.88f + jitter
                        val tailY = arcY(tu) + cos(pRad).toFloat() * pR * 0.88f + jitter * 0.5f
                        val tr = pR * (0.44f - k * 0.036f).coerceAtLeast(0.08f)
                        val tAlpha = ((1f - k.toFloat() / (trailSamples + 1f)) * 0.72f * dotA)
                        val ta = (tAlpha * 255f).toInt().coerceIn(0, 255)
                        if (ta <= 2) continue
                        val coreHex = if (k <= 3) 0xFFF5BE else if (k <= 6) 0xFFC142 else 0xFF592E
                        paint.style = Paint.Style.FILL
                        paint.shader = RadialGradient(
                            tailX, tailY, max(1f, tr * 2.3f),
                            intArrayOf((ta shl 24) or coreHex, ((ta / 2) shl 24) or 0xFF6B24, 0x00E82828),
                            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
                        )
                        c.drawCircle(tailX, tailY, tr * 2.3f, paint)
                        paint.shader = null
                    }

                    if (dotA > 0.01f) {
                        c.save()
                        c.translate(dotX, dotY)
                        c.rotate(flightAngle)
                        drawFireworkRocketIcon(c, 0f, 0f, dotR, dotA, 1.48f, lt, boosterFlame = flamePow)
                        c.restore()
                    }
                }

                // Đập xuống cạnh đáy -> Âm thanh nổ nhiều đợt + Rung liên hoàn + Bung pháo hoa lớn rực rỡ + Gợn sóng màu Năm Mới
                if (lt >= 0.86f && !waveImpactVibrated) {
                    waveImpactVibrated = true
                    IntroSfx.playDotDropImpact(context)
                    IntroSfx.playNewYearFireworkBurst()
                    post { triggerWaveImpactHaptic() }
                }
                if (lt >= 0.86f && !fireworkBurstTriggered) {
                    fireworkBurstTriggered = true
                    post { fireworksOverlay.triggerImpactBurst(cx, h) }
                }
                if (lt in 0.87f..3.18f) {
                    val u = ((lt - 0.87f) / 2.31f).coerceIn(0f, 1f)
                    val fadeEnv = ss(0f, 0.08f, u) * (1f - ss(0.46f, 1.0f, u))
                    if (fadeEnv > 0.004f) {
                        drawNewYearFestiveWave(c, cx, h, w, h, u, fadeEnv)
                    }
                }

                if (lt >= 1.84f && !greetingTriggered) {
                    post { triggerGreetingAndLanguageUi() }
                }
            }

            if (running) {
                postInvalidateOnAnimation()
            }
        }

        private fun drawFreeDragAffordance(c: Canvas, x: Float, y: Float, r: Float, alpha: Float, tSec: Float) {
            val a = alpha.coerceIn(0f, 1f)
            if (a <= 0.01f) return

            paint.style = Paint.Style.STROKE
            paint.shader = null
            for (k in 0..1) {
                val cycle = ((tSec * 0.58f + k * 0.5f) % 1f)
                val ringR = r * (1.42f + 1.50f * cycle)
                val ringA = (a * (1f - cycle) * (1f - cycle) * 125f).toInt().coerceIn(0, 255)
                if (ringA > 2) {
                    paint.strokeWidth = dpf(1.45f)
                    paint.color = (ringA shl 24) or (if (k == 0) 0xFFD96B else 0xFF6B5B)
                    c.drawCircle(x, y, ringR, paint)
                }
            }

            val pulse = 0.5f + 0.5f * sin(tSec * 3.2f)
            val dist = r * (1.92f + 0.34f * pulse)
            val arm = dpf(5.2f)
            val chevA = (a * (95f + 95f * pulse)).toInt().coerceIn(0, 255)
            paint.strokeWidth = dpf(1.9f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = (chevA shl 24) or 0xFFF2C8

            val dirs = arrayOf(
                floatArrayOf(-1f, 0f),
                floatArrayOf(0f, -1f),
                floatArrayOf(1f, 0f),
                floatArrayOf(0f, 1f)
            )
            for (dVec in dirs) {
                val dx = dVec[0]
                val dy = dVec[1]
                val tipX = x + dx * dist
                val tipY = y + dy * dist
                val px = -dy
                val py = dx
                val p1x = tipX - dx * arm + px * arm * 0.85f
                val p1y = tipY - dy * arm + py * arm * 0.85f
                val p2x = tipX - dx * arm - px * arm * 0.85f
                val p2y = tipY - dy * arm - py * arm * 0.85f
                c.drawLine(p1x, p1y, tipX, tipY, paint)
                c.drawLine(p2x, p2y, tipX, tipY, paint)
            }
            paint.strokeCap = Paint.Cap.BUTT
            paint.strokeJoin = Paint.Join.MITER
            paint.alpha = 255
        }

        private fun drawBottomEdgeActivationGlow(c: Canvas, cx: Float, bottomY: Float, w: Float, h: Float, glow: Float, tSec: Float) {
            val g = glow.coerceIn(0f, 1f)
            val shimmer = 0.92f + 0.08f * sin(tSec * 7.5f)
            val e = (g * shimmer).coerceIn(0f, 1f)
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            val rx = w * (0.24f + 0.14f * g)
            val ry = h * (0.18f + 0.14f * g)
            val aCore = (e * 230f).toInt().coerceIn(0, 255)
            val aMid = (e * 155f).toInt().coerceIn(0, 255)
            val aEdge = (e * 68f).toInt().coerceIn(0, 255)
            val sGlow = RadialGradient(
                cx, bottomY, max(1f, ry),
                intArrayOf(
                    (aCore shl 24) or 0xFFF3B0,
                    (aMid shl 24) or 0xFF9624,
                    (aEdge shl 24) or 0xE31B36,
                    0x00E31B36
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(rx / max(1f, ry), 1f, cx, bottomY)
            sGlow.setLocalMatrix(shaderMatrix)
            paint.shader = sGlow
            c.drawRect(0f, bottomY - ry * 1.4f, w, bottomY, paint)

            val barHalfW = w * (0.17f + 0.08f * g)
            val barH = dpf(4.8f)
            val barA = (e * 240f).toInt().coerceIn(0, 255)
            paint.shader = LinearGradient(
                cx - barHalfW, bottomY, cx + barHalfW, bottomY,
                intArrayOf(0x00FFE27E, (barA shl 24) or 0xFFEA9E, 0x00FFE27E),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(cx - barHalfW, bottomY - barH, cx + barHalfW, bottomY, paint)
            paint.shader = null
        }

        private fun drawGlowingDot(c: Canvas, x: Float, y: Float, r: Float, alpha: Float, glowStrength: Float) {
            val a = alpha.coerceIn(0f, 1f)
            if (a <= 0.01f) return
            paint.alpha = 255
            if (glowStrength > 0.01f) {
                val gr = r * (2.6f + 1.4f * glowStrength)
                val ga = (a * glowStrength * 140f).toInt().coerceIn(0, 255)
                paint.style = Paint.Style.FILL
                paint.shader = RadialGradient(
                    x, y, max(1f, gr),
                    intArrayOf((ga shl 24) or 0xFFB84D, ((ga / 2) shl 24) or 0xE82828, 0x00E82828),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(x, y, gr, paint)
                paint.shader = null
            }
            val coreA = (a * 255f).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                x - r * 0.28f, y - r * 0.28f, max(1f, r * 1.35f),
                intArrayOf((coreA shl 24) or 0xFF7A58, (coreA shl 24) or 0xE82828, (coreA shl 24) or 0xA40E18),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(x, y, r, paint)
            paint.shader = null
        }

        /**
         * Vẽ **Icon Tên Lửa Pháo Hoa 3D** chủ đề Năm Mới:
         * - Hào quang lễ hội vàng kim & đỏ son xung quanh.
         * - Đầu chóp nón ánh kim đỏ-vàng có điểm sáng specular.
         * - Thân tên lửa sơn đỏ son sọc chéo vàng kim Năm Mới + cánh đuôi 2 bên.
         * - Que đẩy gỗ + ngòi lửa phun tia vàng nhấp nháy sống động theo thời gian thực.
         */
        private fun drawFireworkRocketIcon(
            c: Canvas,
            x: Float,
            y: Float,
            r: Float,
            alpha: Float,
            glowStrength: Float,
            tSec: Float,
            boosterFlame: Float = 0.35f
        ) {
            val a = alpha.coerceIn(0f, 1f)
            if (a <= 0.01f) return
            val coreA = (a * 255f).toInt().coerceIn(0, 255)
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            // 1. Hào quang vàng kim + đỏ rực bao quanh tên lửa
            if (glowStrength > 0.01f) {
                val shimmer = 0.93f + 0.07f * sin(tSec * 6.5f)
                val grOuter = r * (3.1f + 1.55f * glowStrength) * shimmer
                val gaOuter = (a * glowStrength * 145f).toInt().coerceIn(0, 255)
                paint.shader = RadialGradient(
                    x, y, max(1f, grOuter),
                    intArrayOf(
                        (gaOuter shl 24) or 0xFFE68A,
                        ((gaOuter * 3 / 4) shl 24) or 0xFF8A1F,
                        ((gaOuter / 3) shl 24) or 0xE31B36,
                        0x00E31B36
                    ),
                    floatArrayOf(0f, 0.28f, 0.62f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(x, y, grOuter, paint)
                paint.shader = null
            }

            c.save()
            c.translate(x, y)

            val bodyW = r * 0.82f
            val bodyHalfW = bodyW * 0.5f
            val bodyTop = -r * 0.42f
            val bodyBot = r * 0.56f
            val coneTipY = -r * 1.18f

            // 2. Que dẫn hướng mảnh ở đuôi (hơi lệch sang phải kiểu pháo thăng thiên truyền thống)
            val stickX = bodyHalfW * 0.42f
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = max(1.6f, r * 0.095f)
            paint.color = (coreA shl 24) or 0xD4A259
            c.drawLine(stickX, bodyBot - r * 0.05f, stickX, bodyBot + r * 0.72f, paint)
            paint.strokeCap = Paint.Cap.BUTT

            // 3. Ngọn lửa / tia lửa cháy lách tách ở đuôi tên lửa
            val fl = boosterFlame.coerceIn(0.2f, 1.5f)
            val flicker = 0.82f + 0.28f * sin(tSec * 31f)
            val flameH = r * (0.48f + 0.52f * fl) * flicker
            val flameW = bodyHalfW * (0.68f + 0.22f * fl)
            paint.style = Paint.Style.FILL
            rocketPath.reset()
            rocketPath.moveTo(-flameW * 0.65f, bodyBot)
            rocketPath.quadTo(0f, bodyBot + flameH * 1.25f, flameW * 0.65f, bodyBot)
            rocketPath.close()
            paint.shader = LinearGradient(
                0f, bodyBot, 0f, bodyBot + flameH,
                intArrayOf((coreA shl 24) or 0xFFF8D6, (coreA shl 24) or 0xFFB72B, ((coreA * 2 / 3) shl 24) or 0xFF3B1F, 0x00FF2A1A),
                floatArrayOf(0f, 0.35f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(rocketPath, paint)
            paint.shader = null

            // Tia sao nhỏ bắn ra quanh ngòi lửa
            for (k in 0..4) {
                val pCycle = ((tSec * 3.6f + k * 0.21f) % 1f)
                val spAng = (k - 2) * 0.34f + sin(tSec * 12f + k) * 0.12f
                val dist = r * (0.20f + pCycle * (0.65f + 0.35f * fl))
                val sx = sin(spAng) * dist * 0.75f
                val sy = bodyBot + cos(spAng) * dist
                val sa = (a * (1f - pCycle) * 240f).toInt().coerceIn(0, 255)
                paint.color = (sa shl 24) or (if (k % 2 == 0) 0xFFEE96 else 0xFF9636)
                c.drawCircle(sx, sy, max(1.1f, r * 0.085f * (1f - pCycle * 0.5f)), paint)
            }

            // 4. Hai cánh đuôi ổn định (đỏ đậm viền vàng kim)
            for (sign in intArrayOf(-1, 1)) {
                rocketPath.reset()
                rocketPath.moveTo(sign * bodyHalfW * 0.92f, bodyBot - r * 0.42f)
                rocketPath.lineTo(sign * (bodyHalfW + r * 0.38f), bodyBot + r * 0.14f)
                rocketPath.lineTo(sign * (bodyHalfW + r * 0.10f), bodyBot + r * 0.18f)
                rocketPath.lineTo(sign * bodyHalfW * 0.88f, bodyBot - r * 0.04f)
                rocketPath.close()
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(
                    sign * bodyHalfW, bodyBot - r * 0.42f, sign * (bodyHalfW + r * 0.38f), bodyBot + r * 0.18f,
                    intArrayOf((coreA shl 24) or 0xE8242C, (coreA shl 24) or 0x9C0A16),
                    null, Shader.TileMode.CLAMP
                )
                c.drawPath(rocketPath, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = max(1f, r * 0.045f)
                paint.color = ((a * 195f).toInt().coerceIn(0, 255) shl 24) or 0xFFD870
                c.drawPath(rocketPath, paint)
            }

            // 5. Thân trụ tên lửa đỏ son + sọc chéo vàng kim lấp lánh (cắt clip theo bo tròn thân)
            c.save()
            tmpRect.set(-bodyHalfW, bodyTop, bodyHalfW, bodyBot)
            clipPath.reset()
            clipPath.addRoundRect(tmpRect, r * 0.14f, r * 0.14f, Path.Direction.CW)
            c.clipPath(clipPath)

            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                -bodyHalfW, 0f, bodyHalfW, 0f,
                intArrayOf(
                    (coreA shl 24) or 0xA30D18,
                    (coreA shl 24) or 0xF22830,
                    (coreA shl 24) or 0xFF5E47,
                    (coreA shl 24) or 0xD41422,
                    (coreA shl 24) or 0x7D0812
                ),
                floatArrayOf(0f, 0.25f, 0.45f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(tmpRect, paint)

            // 2 dải sọc chéo vàng kim Năm Mới trên thân tên lửa
            paint.shader = LinearGradient(
                -bodyHalfW, bodyTop, bodyHalfW, bodyBot,
                intArrayOf((coreA shl 24) or 0xFFF0A6, (coreA shl 24) or 0xFFC136, (coreA shl 24) or 0xC88318),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            val stripeH = r * 0.18f
            for (syOff in floatArrayOf(-r * 0.06f, r * 0.28f)) {
                rocketPath.reset()
                rocketPath.moveTo(-bodyHalfW - r * 0.1f, syOff + r * 0.16f)
                rocketPath.lineTo(bodyHalfW + r * 0.1f, syOff - r * 0.14f)
                rocketPath.lineTo(bodyHalfW + r * 0.1f, syOff - r * 0.14f + stripeH)
                rocketPath.lineTo(-bodyHalfW - r * 0.1f, syOff + r * 0.16f + stripeH)
                rocketPath.close()
                c.drawPath(rocketPath, paint)
            }

            // Vệt bóng sáng dọc thân trụ 3D
            val specA = (a * 125f).toInt().coerceIn(0, 255)
            paint.shader = LinearGradient(
                -bodyHalfW * 0.65f, 0f, -bodyHalfW * 0.05f, 0f,
                intArrayOf(0x00FFFFFF, (specA shl 24) or 0xFFF8E0, 0x00FFFFFF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(-bodyHalfW * 0.65f, bodyTop, -bodyHalfW * 0.05f, bodyBot, paint)
            paint.shader = null
            c.restore()

            // Khớp nối vòng vàng kim dưới thân & cổ chóp nón
            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                -bodyHalfW, 0f, bodyHalfW, 0f,
                intArrayOf((coreA shl 24) or 0x9E6B18, (coreA shl 24) or 0xFFEE9E, (coreA shl 24) or 0x8C5B12),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            tmpRect.set(-bodyHalfW * 0.96f, bodyBot - r * 0.09f, bodyHalfW * 0.96f, bodyBot + r * 0.04f)
            c.drawRoundRect(tmpRect, r * 0.04f, r * 0.04f, paint)
            paint.shader = null

            // 6. Chóp nón tên lửa nhọn bén (vàng kim pha đỏ rực 3D)
            val coneHalfW = bodyHalfW * 1.24f
            rocketPath.reset()
            rocketPath.moveTo(0f, coneTipY)
            rocketPath.quadTo(coneHalfW * 0.72f, (coneTipY + bodyTop) * 0.52f, coneHalfW, bodyTop + r * 0.06f)
            rocketPath.lineTo(-coneHalfW, bodyTop + r * 0.06f)
            rocketPath.quadTo(-coneHalfW * 0.72f, (coneTipY + bodyTop) * 0.52f, 0f, coneTipY)
            rocketPath.close()

            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                -coneHalfW, coneTipY, coneHalfW, bodyTop + r * 0.06f,
                intArrayOf(
                    (coreA shl 24) or 0xFFF4B8,
                    (coreA shl 24) or 0xFFC238,
                    (coreA shl 24) or 0xE32828,
                    (coreA shl 24) or 0x8F0B14
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawPath(rocketPath, paint)
            paint.shader = null

            // Viền sáng sắc nét quanh chóp nón
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1f, r * 0.045f)
            paint.color = ((a * 215f).toInt().coerceIn(0, 255) shl 24) or 0xFFEEAA
            c.drawPath(rocketPath, paint)

            // Ngôi sao 4 cánh lấp lánh ngay trên đầu chóp tên lửa
            val starA = (a * (155f + 90f * (0.5f + 0.5f * sin(tSec * 7.2f)))).toInt().coerceIn(0, 255)
            val starR = r * 0.22f
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = max(1.1f, r * 0.055f)
            paint.color = (starA shl 24) or 0xFFFBE6
            c.drawLine(0f, coneTipY - starR, 0f, coneTipY + starR, paint)
            c.drawLine(-starR * 0.85f, coneTipY, starR * 0.85f, coneTipY, paint)
            paint.strokeCap = Paint.Cap.BUTT

            c.restore()
            paint.alpha = 255
        }

        /**
         * Hiệu ứng **Gợn Sóng Màu Năm Mới** lan tỏa toàn màn hình khi tên lửa đập xuống cạnh đáy:
         * - Lõi ánh sáng vàng kim champagne & đỏ son bùng nở.
         * - 2 vòng gợn sóng đồng tâm sắc nét (vàng kim + đỏ hồng lễ hội) có quầng sáng mềm.
         * - Dải sóng mây đa sắc Năm Mới (đỏ son -> vàng hoàng kim -> cam đào -> tím hồng pháo hoa) lan rộng hai cánh.
         */
        private fun drawNewYearFestiveWave(c: Canvas, cx: Float, bottomY: Float, w: Float, h: Float, u: Float, env: Float) {
            val spread = 1f - (1f - u).pow(2.1f)
            val fullDiag = hypot(w, h)
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            // 1. Lõi bùng sáng vàng kim champagne -> cam vàng -> đỏ son
            val baseR = max(1f, fullDiag * (0.26f + 1.05f * spread))
            val aCore = (env * 215f).toInt().coerceIn(0, 255)
            val aMid = (env * 155f).toInt().coerceIn(0, 255)
            val aSoft = (env * 88f).toInt().coerceIn(0, 255)
            val s1 = RadialGradient(
                cx, bottomY, baseR,
                intArrayOf(
                    (aCore shl 24) or 0xFFF4BE,
                    (aMid shl 24) or 0xFFB52E,
                    (aSoft shl 24) or 0xE31B36,
                    0x00A80D24
                ),
                floatArrayOf(0f, 0.28f, 0.64f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.24f, 1.06f, cx, bottomY)
            s1.setLocalMatrix(shaderMatrix)
            paint.shader = s1
            c.drawRect(0f, 0f, w, h, paint)

            // 2. Dải gợn sóng màu đa sắc Năm Mới dâng cao phủ mượt toàn màn hình (đỏ son -> vàng kim -> hồng pháo hoa -> tím hoàng gia)
            val waveR = max(1f, fullDiag * (0.20f + 1.18f * spread))
            val wPeak = (env * 150f).toInt().coerceIn(0, 255)
            val wEdge = (env * 86f).toInt().coerceIn(0, 255)
            val s2 = RadialGradient(
                cx, bottomY, waveR,
                intArrayOf(
                    0x00E31B36,
                    0x00E31B36,
                    (wEdge shl 24) or 0xE31B36,
                    (wPeak shl 24) or 0xFFC93C,
                    (wEdge shl 24) or 0xFF3E78,
                    ((wEdge / 2) shl 24) or 0x9C29B8,
                    0x009C29B8
                ),
                floatArrayOf(0f, 0.18f, 0.36f, 0.56f, 0.74f, 0.88f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.30f, 1.04f, cx, bottomY)
            s2.setLocalMatrix(shaderMatrix)
            paint.shader = s2
            c.drawRect(0f, 0f, w, h, paint)

            // 3. Hai cánh mây ánh sáng Năm Mới bên trái (vàng hoàng kim - cam đào) và bên phải (đỏ ruby - hồng cánh sen)
            val lobeR = max(1f, fullDiag * (0.26f + 0.80f * spread))
            val lobeA = (env * 112f).toInt().coerceIn(0, 255)
            val lobeOffX = w * (0.20f + 0.18f * spread)
            val lobeY = bottomY - h * (0.08f + 0.38f * spread)

            val lx1 = cx - lobeOffX
            val sLeft = RadialGradient(
                lx1, lobeY, lobeR,
                intArrayOf((lobeA shl 24) or 0xFFBF36, ((lobeA / 2) shl 24) or 0xFF592E, 0x00FF592E),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.20f, 0.94f, lx1, lobeY)
            sLeft.setLocalMatrix(shaderMatrix)
            paint.shader = sLeft
            c.drawRect(0f, 0f, w, h, paint)

            val lx2 = cx + lobeOffX
            val sRight = RadialGradient(
                lx2, lobeY, lobeR,
                intArrayOf((lobeA shl 24) or 0xFF2F68, ((lobeA / 2) shl 24) or 0xB829A8, 0x00B829A8),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.20f, 0.94f, lx2, lobeY)
            sRight.setLocalMatrix(shaderMatrix)
            paint.shader = sRight
            c.drawRect(0f, 0f, w, h, paint)
            paint.shader = null

            // 4. Hai vòng gợn sóng ánh sáng đồng tâm lan rộng sắc nét (tạo cảm giác sóng xung kích pháo hoa!)
            paint.style = Paint.Style.STROKE
            val ringConfigs = arrayOf(
                floatArrayOf(0.0f, 1.10f),
                floatArrayOf(0.10f, 0.94f)
            )
            for (idx in ringConfigs.indices) {
                val delay = ringConfigs[idx][0]
                val speed = ringConfigs[idx][1]
                val ru = ((u - delay) / (1f - delay)).coerceIn(0f, 1f)
                if (ru <= 0.005f) continue
                val rSpread = 1f - (1f - ru).pow(2.0f)
                val ringR = fullDiag * (0.06f + speed * rSpread)
                val ringEnv = ss(0f, 0.08f, ru) * (1f - ss(0.32f, 0.96f, ru)) * env
                val raGlow = (ringEnv * 92f).toInt().coerceIn(0, 255)
                val raCore = (ringEnv * 190f).toInt().coerceIn(0, 255)
                val rgb = if (idx == 0) 0xFFE588 else 0xFF466E
                if (raGlow > 2) {
                    paint.strokeWidth = dpf(14f * (1f - 0.35f * ru))
                    paint.color = (raGlow shl 24) or rgb
                    c.drawCircle(cx, bottomY, ringR, paint)
                }
                if (raCore > 3) {
                    paint.strokeWidth = dpf(2.8f * (1f - 0.3f * ru))
                    paint.color = (raCore shl 24) or (if (idx == 0) 0xFFFBE0 else 0xFF9AB0)
                    c.drawCircle(cx, bottomY, ringR, paint)
                }
            }
            paint.style = Paint.Style.FILL
        }
    }

    private class FloatingPhoto(var bmpIdx: Int) {
        var x = 0f
        var y = 0f
        var baseY = 0f
        var bobAmp = 0f
        var bobFreq = 1f
        var phase = 0f
        var vx = 0f
        var vy = 0f
        var w = 0f
        var h = 0f
        var rot = 0f
        var rotVel = 0f
        var lifeAlpha = 0f
    }
}

/**
 * Lớp phủ pháo hoa & trang trí chủ đề Năm Mới thời gian thực (60 FPS, tối ưu không tạo rác bộ nhớ):
 * - Bùng nổ chùm pháo hoa lớn nhiều tầng khi tên lửa đập xuống cạnh đáy (tên lửa phóng lên + nổ tia lấp lánh + pháo giấy kim tuyến).
 * - Tương tác chạm tay bắn pháo hoa tại đúng điểm chạm trên màn hình lời chào.
 * - Pháo hoa nền nhẹ nhàng định kỳ + bụi sao vàng bay lên + đèn lồng đỏ-vàng kim trang trí tinh tế ở 2 góc trên.
 */
class NewYearFireworksOverlayView(ctx: Context) : View(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dpf(v: Float) = v * dn

    private val rng = Random(SystemClock.uptimeMillis() xor 0x2027CAFE)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tmpRect = RectF()

    private class RocketShell {
        var active = false
        var x = 0f; var y = 0f
        var px = 0f; var py = 0f
        var vx = 0f; var vy = 0f
        var targetY = 0f
        var delay = 0f
        var colorPrimary = 0xFFFFD866.toInt()
        var colorSecondary = 0xFFFF384C.toInt()
        var sparkCount = 44
        var burstPower = 1f
    }

    private class Spark {
        var active = false
        var x = 0f; var y = 0f
        var px = 0f; var py = 0f
        var vx = 0f; var vy = 0f
        var age = 0f; var life = 1f
        var size = 2f
        var color = 0xFFFFD866.toInt()
        var twinkleFreq = 18f
        var twinklePhase = 0f
        var drag = 2.4f
        var gravityMul = 1f
    }

    private class Confetti {
        var active = false
        var x = 0f; var y = 0f
        var vx = 0f; var vy = 0f
        var rot = 0f; var rotVel = 0f
        var flip = 0f; var flipVel = 0f
        var w = 6f; var h = 3f
        var age = 0f; var life = 2.5f
        var color = 0xFFFFD252.toInt()
    }

    private class AmbientEmber {
        var x = 0f; var y = 0f
        var vx = 0f; var vy = 0f
        var size = 2f
        var phase = 0f; var freq = 2f
        var alpha = 0.4f
        var isStar = false
        var color = 0xFFFFE082.toInt()
    }

    private class BurstFlash {
        var active = false
        var x = 0f; var y = 0f
        var maxR = 120f
        var age = 0f; var life = 0.42f
        var color = 0xFFFFD866.toInt()
    }

    private val shells = Array(20) { RocketShell() }
    private val sparks = Array(720) { Spark() }
    private val confettis = Array(115) { Confetti() }
    private val flashes = Array(12) { BurstFlash() }
    private val embers = Array(38) { AmbientEmber() }
    private var embersInit = false

    private val nyPalettes = arrayOf(
        intArrayOf(0xFFFFE57F.toInt(), 0xFFFF9824.toInt()), // Vàng hoàng kim & cam hổ phách
        intArrayOf(0xFFFF3B54.toInt(), 0xFFFFD460.toInt()), // Đỏ son & vàng kim
        intArrayOf(0xFFFF5CA8.toInt(), 0xFFFFE6A8.toInt()), // Hồng đào & champagne
        intArrayOf(0xFF4CE8FF.toInt(), 0xFFFFDF78.toInt()), // Xanh ngọc sáng & vàng sao
        intArrayOf(0xFFFF7238.toInt(), 0xFFFFF0A8.toInt())  // Cam đỏ & vàng sáng
    )

    private var active = false
    private var running = false
    private var fadingOut = false
    private var fadeStartMs = 0L
    private var fadeDurationMs = 1500L
    private var onFadeOutFinished: (() -> Unit)? = null
    private var lastFrameMs = 0L
    private var ambientTimer = 1.6f
    private var decorReveal = 0f

    var ambientSoftMode: Boolean = false

    init {
        isClickable = false
        isFocusable = false
        elevation = dpf(24f)
    }

    private fun ensureRunning() {
        if (!active) {
            active = true
            fadingOut = false
            lastFrameMs = SystemClock.uptimeMillis()
        }
        if (!running) {
            running = true
            postInvalidateOnAnimation()
        }
    }

    private fun initEmbers(w: Float, h: Float) {
        embersInit = true
        for (e in embers) {
            e.x = rng.nextFloat() * w
            e.y = rng.nextFloat() * h
            e.vx = (rng.nextFloat() - 0.5f) * dpf(14f)
            e.vy = -dpf(12f + rng.nextFloat() * 26f)
            e.size = dpf(1.2f + rng.nextFloat() * 2.2f)
            e.phase = rng.nextFloat() * 6.283f
            e.freq = 1.8f + rng.nextFloat() * 2.8f
            e.alpha = 0.25f + rng.nextFloat() * 0.48f
            e.isStar = rng.nextFloat() < 0.35f
            e.color = when (rng.nextInt(3)) {
                0 -> 0xFFFFE484.toInt()
                1 -> 0xFFFFB246.toInt()
                else -> 0xFFFF6678.toInt()
            }
        }
    }

    /** Kích hoạt màn bung pháo hoa LỚN đa tầng rực rỡ khi tên lửa đập xuống cạnh đáy! */
    fun triggerImpactBurst(cx: Float, bottomY: Float) {
        val w = width.toFloat().takeIf { it > 10f } ?: resources.displayMetrics.widthPixels.toFloat()
        val h = height.toFloat().takeIf { it > 10f } ?: resources.displayMetrics.heightPixels.toFloat()
        ensureRunning()
        if (!embersInit) initEmbers(w, h)
        decorReveal = 0.01f

        // 1. Vầng lóe sáng + đài pháo hoa vàng-đỏ phun bùng mạnh ngay tại điểm va chạm đáy giữa
        spawnFlash(cx, bottomY - dpf(14f), min(w, h) * 0.36f, 0xFFFFD868.toInt())
        spawnFountainSparks(cx, bottomY - dpf(4f), 92)
        spawnConfettiVolley(cx, bottomY - dpf(14f), 46, strong = true)

        // 2. Bắn 7 quả pháo hoa tầm cao cỡ lớn nổ liên hoàn phủ kín bầu trời
        val targets = arrayOf(
            floatArrayOf(0.50f, 0.24f, 0.00f, 1.44f, 92f),
            floatArrayOf(0.22f, 0.29f, 0.13f, 1.28f, 74f),
            floatArrayOf(0.78f, 0.27f, 0.23f, 1.32f, 74f),
            floatArrayOf(0.35f, 0.19f, 0.38f, 1.20f, 66f),
            floatArrayOf(0.66f, 0.20f, 0.50f, 1.22f, 66f),
            floatArrayOf(0.12f, 0.21f, 0.64f, 1.12f, 56f),
            floatArrayOf(0.88f, 0.22f, 0.76f, 1.14f, 56f)
        )
        for (i in targets.indices) {
            val pal = nyPalettes[i % nyPalettes.size]
            launchShell(
                startX = cx + (targets[i][0] - 0.5f) * w * 0.32f,
                startY = bottomY,
                targetX = w * targets[i][0],
                targetY = h * targets[i][1],
                delaySec = targets[i][2],
                power = targets[i][3],
                count = targets[i][4].toInt(),
                c1 = pal[0],
                c2 = pal[1]
            )
        }
        ambientTimer = 2.8f
    }

    /** Chạm tay bắn ngay một bông pháo hoa Năm Mới cỡ lớn đa tầng tại điểm chạm. */
    fun triggerTapFirework(x: Float, y: Float) {
        if (fadingOut) return
        ensureRunning()
        val pal = nyPalettes[rng.nextInt(nyPalettes.size)]
        detonateBurst(x, y, count = 68, power = 1.18f, c1 = pal[0], c2 = pal[1])
        spawnConfettiVolley(x, y, 16, strong = false)
    }

    fun beginGentleFadeOut(durationMs: Long = 1600L, onFinished: () -> Unit) {
        if (!active) {
            onFinished()
            return
        }
        fadingOut = true
        fadeStartMs = SystemClock.uptimeMillis()
        fadeDurationMs = durationMs.coerceAtLeast(350L)
        onFadeOutFinished = onFinished
        if (!running) {
            running = true
            postInvalidateOnAnimation()
        }
    }

    fun stopAndRelease() {
        running = false
        active = false
        onFadeOutFinished = null
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    private fun launchShell(
        startX: Float, startY: Float,
        targetX: Float, targetY: Float,
        delaySec: Float, power: Float, count: Int,
        c1: Int, c2: Int
    ) {
        val sh = shells.firstOrNull { !it.active } ?: return
        val flightSec = 0.34f + rng.nextFloat() * 0.14f
        val grav = dpf(380f)
        sh.active = true
        sh.x = startX; sh.y = startY
        sh.px = startX; sh.py = startY
        sh.vx = (targetX - startX) / flightSec
        sh.vy = (targetY - startY - 0.5f * grav * flightSec * flightSec) / flightSec
        sh.targetY = targetY
        sh.delay = delaySec
        sh.colorPrimary = c1
        sh.colorSecondary = c2
        sh.sparkCount = count
        sh.burstPower = power
    }

    private fun spawnFountainSparks(cx: Float, y: Float, count: Int) {
        var n = 0
        for (sp in sparks) {
            if (sp.active) continue
            val ang = -PI.toFloat() * (0.14f + rng.nextFloat() * 0.72f)
            val spd = dpf(190f + rng.nextFloat() * 340f)
            sp.active = true
            sp.x = cx + (rng.nextFloat() - 0.5f) * dpf(24f)
            sp.y = y
            sp.px = sp.x; sp.py = sp.y
            sp.vx = cos(ang) * spd
            sp.vy = sin(ang) * spd
            sp.age = 0f
            sp.life = 0.65f + rng.nextFloat() * 0.65f
            sp.size = dpf(1.7f + rng.nextFloat() * 1.9f)
            sp.color = when (rng.nextInt(4)) {
                0 -> 0xFFFFEE96.toInt()
                1 -> 0xFFFFB52E.toInt()
                2 -> 0xFFFF3D52.toInt()
                else -> 0xFFFF784A.toInt()
            }
            sp.twinkleFreq = 18f + rng.nextFloat() * 16f
            sp.twinklePhase = rng.nextFloat() * 6.283f
            sp.drag = 2.0f + rng.nextFloat() * 0.9f
            sp.gravityMul = 1.25f
            if (++n >= count) break
        }
    }

    private fun spawnFlash(cx: Float, cy: Float, maxR: Float, color: Int) {
        val fl = flashes.firstOrNull { !it.active } ?: return
        fl.active = true
        fl.x = cx
        fl.y = cy
        fl.maxR = maxR
        fl.age = 0f
        fl.life = 0.44f
        fl.color = color
    }

    /** Nổ pháo hoa 3 tầng (vòng ngoài đại hoa cúc + vòng trong sáng rực + chùm bụi sao rủ kiểu liễu rủ) kèm vầng lóe sáng bầu trời. */
    private fun detonateBurst(cx: Float, cy: Float, count: Int, power: Float, c1: Int, c2: Int) {
        val baseDim = min(width, height).toFloat().takeIf { it > 10f } ?: dpf(360f)
        spawnFlash(cx, cy, baseDim * (0.20f + 0.14f * power), c1)

        var n = 0
        val outerRing = (count * 0.42f).toInt()
        val innerRing = (count * 0.28f).toInt()
        val ring2End = outerRing + innerRing
        for (sp in sparks) {
            if (sp.active) continue
            val isOuter = n < outerRing
            val isInner = !isOuter && n < ring2End
            val ang = when {
                isOuter -> (n.toFloat() / max(1, outerRing)) * 6.283185f + (rng.nextFloat() - 0.5f) * 0.09f
                isInner -> ((n - outerRing).toFloat() / max(1, innerRing)) * 6.283185f + 0.12f + (rng.nextFloat() - 0.5f) * 0.12f
                else -> rng.nextFloat() * 6.283185f
            }
            val spdBase = when {
                isOuter -> 238f + rng.nextFloat() * 52f
                isInner -> 132f + rng.nextFloat() * 36f
                else -> 55f + rng.nextFloat() * 215f
            }
            val spd = dpf(spdBase * power)
            sp.active = true
            sp.x = cx; sp.y = cy
            sp.px = cx; sp.py = cy
            sp.vx = cos(ang) * spd
            sp.vy = sin(ang) * spd
            sp.age = 0f
            sp.life = when {
                isOuter -> (1.12f + rng.nextFloat() * 0.58f) * (0.90f + 0.18f * power)
                isInner -> (0.86f + rng.nextFloat() * 0.42f) * (0.90f + 0.18f * power)
                else -> (0.95f + rng.nextFloat() * 0.68f) * (0.88f + 0.20f * power)
            }
            sp.size = dpf(when {
                isOuter -> 2.7f + rng.nextFloat() * 1.4f
                isInner -> 2.2f + rng.nextFloat() * 1.0f
                else -> 1.6f + rng.nextFloat() * 1.2f
            })
            sp.color = when {
                isOuter -> if (n % 4 == 0) 0xFFFFF8DC.toInt() else c1
                isInner -> if (n % 3 == 0) 0xFFFFFFFF.toInt() else c2
                else -> if (n % 2 == 0) c1 else c2
            }
            sp.twinkleFreq = 18f + rng.nextFloat() * 18f
            sp.twinklePhase = rng.nextFloat() * 6.283f
            sp.drag = if (isOuter) (2.15f + rng.nextFloat() * 0.65f) else (2.45f + rng.nextFloat() * 0.9f)
            sp.gravityMul = if (isOuter) 0.92f else 0.72f
            if (++n >= count) break
        }
    }

    private fun spawnConfettiVolley(cx: Float, cy: Float, count: Int, strong: Boolean) {
        var n = 0
        for (cf in confettis) {
            if (cf.active) continue
            val ang = if (strong) (-PI.toFloat() * (0.16f + rng.nextFloat() * 0.68f)) else (rng.nextFloat() * 6.283185f)
            val spd = dpf(if (strong) (160f + rng.nextFloat() * 250f) else (70f + rng.nextFloat() * 130f))
            cf.active = true
            cf.x = cx + (rng.nextFloat() - 0.5f) * dpf(16f)
            cf.y = cy
            cf.vx = cos(ang) * spd
            cf.vy = sin(ang) * spd - (if (strong) dpf(60f) else dpf(40f))
            cf.rot = rng.nextFloat() * 360f
            cf.rotVel = (rng.nextFloat() - 0.5f) * 280f
            cf.flip = rng.nextFloat() * 6.283f
            cf.flipVel = 5.5f + rng.nextFloat() * 6.5f
            cf.w = dpf(4.8f + rng.nextFloat() * 3.8f)
            cf.h = dpf(2.4f + rng.nextFloat() * 1.8f)
            cf.age = 0f
            cf.life = 1.9f + rng.nextFloat() * 1.4f
            cf.color = when (rng.nextInt(4)) {
                0 -> 0xFFFFD862.toInt()
                1 -> 0xFFFF364A.toInt()
                2 -> 0xFFFFB240.toInt()
                else -> 0xFFFF76A6.toInt()
            }
            if (++n >= count) break
        }
    }

    /** Vẽ cặp đèn lồng Năm Mới đỏ-vàng kim thanh lịch ở 2 góc trên màn hình (độ mờ dịu, không che nút hay chữ). */
    private fun drawCornerFestiveLanterns(c: Canvas, w: Float, h: Float, masterAlpha: Float, tSec: Float) {
        val a = (masterAlpha * decorReveal * (if (ambientSoftMode) 0.42f else 0.72f)).coerceIn(0f, 1f)
        if (a <= 0.02f) return
        val coreA = (a * 255f).toInt().coerceIn(0, 255)
        val unit = min(w, h) * 0.052f

        for (side in intArrayOf(-1, 1)) {
            val anchorX = if (side < 0) w * 0.048f else w * 0.952f
            val cordLen = unit * 0.85f
            val sway = sin(tSec * 1.55f + (if (side < 0) 0f else 1.8f)) * 4.5f

            c.save()
            c.translate(anchorX, 0f)
            c.rotate(sway)

            // Dây treo ánh kim
            paint.shader = null
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1f, dpf(1.2f))
            paint.color = ((a * 170f).toInt().coerceIn(0, 255) shl 24) or 0xFFD873
            c.drawLine(0f, 0f, 0f, cordLen, paint)

            val ly = cordLen + unit * 0.62f
            val rx = unit * 0.56f
            val ry = unit * 0.48f

            // Quầng sáng ấm nhẹ quanh đèn lồng
            paint.style = Paint.Style.FILL
            val glowR = unit * 1.95f
            val ga = (a * 72f).toInt().coerceIn(0, 255)
            paint.shader = RadialGradient(
                0f, ly, max(1f, glowR),
                intArrayOf((ga shl 24) or 0xFFA838, ((ga / 3) shl 24) or 0xE31B36, 0x00E31B36),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(0f, ly, glowR, paint)

            // Thân đèn lồng đỏ son
            paint.shader = RadialGradient(
                -rx * 0.25f, ly - ry * 0.2f, max(1f, rx * 1.5f),
                intArrayOf((coreA shl 24) or 0xFF7A45, (coreA shl 24) or 0xE31B26, (coreA shl 24) or 0x8C0A14),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            tmpRect.set(-rx, ly - ry, rx, ly + ry)
            c.drawOval(tmpRect, paint)
            paint.shader = null

            // Đường gân vàng kim tinh tế trên thân đèn
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(0.9f, dpf(0.9f))
            paint.color = ((a * 145f).toInt().coerceIn(0, 255) shl 24) or 0xFFDA78
            tmpRect.set(-rx * 0.52f, ly - ry, rx * 0.52f, ly + ry)
            c.drawOval(tmpRect, paint)

            // Nắp trên/dưới vàng kim + tua rua mảnh
            paint.style = Paint.Style.FILL
            paint.color = (coreA shl 24) or 0xFFCC4C
            tmpRect.set(-rx * 0.46f, ly - ry - dpf(2.2f), rx * 0.46f, ly - ry + dpf(2.4f))
            c.drawRoundRect(tmpRect, dpf(1.5f), dpf(1.5f), paint)
            tmpRect.set(-rx * 0.42f, ly + ry - dpf(2.0f), rx * 0.42f, ly + ry + dpf(2.2f))
            c.drawRoundRect(tmpRect, dpf(1.5f), dpf(1.5f), paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1.1f, dpf(1.3f))
            paint.color = ((a * 205f).toInt().coerceIn(0, 255) shl 24) or 0xFFC94C
            c.drawLine(0f, ly + ry + dpf(2f), 0f, ly + ry + unit * 0.55f, paint)
            c.restore()
        }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!active) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
        lastFrameMs = now
        val tSec = now / 1000f

        var masterAlpha = 1f
        if (fadingOut) {
            val u = ((now - fadeStartMs).toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
            masterAlpha = 1f - u * u * (3f - 2f * u)
            if (u >= 1f) {
                active = false
                running = false
                val cb = onFadeOutFinished
                onFadeOutFinished = null
                cb?.invoke()
                return
            }
        } else {
            decorReveal = min(1f, decorReveal + dt * 0.9f)
        }

        if (!embersInit) initEmbers(w, h)

        // 0. Pháo hoa nền định kỳ (chỉ bắn ở rìa trên/trái/phải để không che chữ giữa màn hình)
        if (!fadingOut) {
            ambientTimer -= dt
            if (ambientTimer <= 0f) {
                ambientTimer = if (ambientSoftMode) (3.4f + rng.nextFloat() * 2.4f) else (2.1f + rng.nextFloat() * 1.8f)
                val sideLeft = rng.nextBoolean()
                val tx = if (sideLeft) w * (0.10f + rng.nextFloat() * 0.22f) else w * (0.68f + rng.nextFloat() * 0.22f)
                val ty = h * (0.14f + rng.nextFloat() * 0.24f)
                val pal = nyPalettes[rng.nextInt(nyPalettes.size)]
                launchShell(
                    startX = tx + (rng.nextFloat() - 0.5f) * w * 0.08f,
                    startY = h + dpf(8f),
                    targetX = tx,
                    targetY = ty,
                    delaySec = 0f,
                    power = if (ambientSoftMode) 0.80f else 1.10f,
                    count = if (ambientSoftMode) 36 else 56,
                    c1 = pal[0],
                    c2 = pal[1]
                )
            }
        }

        // 1. Đèn lồng đỏ-vàng kim trang trí 2 góc trên
        drawCornerFestiveLanterns(c, w, h, masterAlpha, tSec)

        // 2. Bụi sao & đốm sáng vàng kim bay nhẹ lên trời
        paint.shader = null
        val emberMul = masterAlpha * (if (ambientSoftMode) 0.55f else 1f)
        for (e in embers) {
            e.x += (e.vx + sin(tSec * 1.2f + e.phase) * dpf(8f)) * dt
            e.y += e.vy * dt
            if (e.y < -dpf(12f)) {
                e.y = h + dpf(8f)
                e.x = rng.nextFloat() * w
            }
            if (e.x < -dpf(12f)) e.x = w + dpf(8f)
            else if (e.x > w + dpf(12f)) e.x = -dpf(8f)

            val tw = 0.45f + 0.55f * sin(tSec * e.freq + e.phase)
            val ea = (e.alpha * tw * emberMul * 255f).toInt().coerceIn(0, 255)
            if (ea <= 3) continue
            if (e.isStar) {
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeWidth = max(1f, e.size * 0.42f)
                paint.color = (ea shl 24) or (e.color and 0xFFFFFF)
                val arm = e.size * 1.45f
                c.drawLine(e.x - arm, e.y, e.x + arm, e.y, paint)
                c.drawLine(e.x, e.y - arm, e.x, e.y + arm, paint)
            } else {
                paint.style = Paint.Style.FILL
                paint.color = (ea shl 24) or (e.color and 0xFFFFFF)
                c.drawCircle(e.x, e.y, e.size, paint)
            }
        }

        // 3. Quả pháo hoa đang bay lên (đến độ cao mục tiêu -> bung nổ!)
        val gravShell = dpf(380f)
        for (sh in shells) {
            if (!sh.active) continue
            if (sh.delay > 0f) {
                sh.delay -= dt
                continue
            }
            sh.px = sh.x; sh.py = sh.y
            sh.vy += gravShell * dt
            sh.x += sh.vx * dt
            sh.y += sh.vy * dt

            // Vẽ đuôi sao chổi bay lên
            val sa = (masterAlpha * 235f).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = dpf(2.4f)
            paint.color = (sa shl 24) or (sh.colorPrimary and 0xFFFFFF)
            c.drawLine(sh.px - sh.vx * 0.025f, sh.py - sh.vy * 0.025f, sh.x, sh.y, paint)
            paint.style = Paint.Style.FILL
            paint.color = (sa shl 24) or 0xFFF8DC
            c.drawCircle(sh.x, sh.y, dpf(2.4f), paint)

            if (sh.y <= sh.targetY || sh.vy >= 0f) {
                sh.active = false
                detonateBurst(sh.x, sh.y, sh.sparkCount, sh.burstPower, sh.colorPrimary, sh.colorSecondary)
                if (!ambientSoftMode) {
                    spawnConfettiVolley(sh.x, sh.y, 7, strong = false)
                }
            }
        }

        // 3b. Vầng lóe sáng bầu trời khi quả pháo hoa bung nổ
        paint.style = Paint.Style.FILL
        for (fl in flashes) {
            if (!fl.active) continue
            fl.age += dt
            if (fl.age >= fl.life) {
                fl.active = false
                continue
            }
            val u = (fl.age / fl.life).coerceIn(0f, 1f)
            val radNow = max(1f, fl.maxR * (0.28f + 0.72f * (1f - (1f - u) * (1f - u))))
            val aPeak = ((1f - u) * (1f - u) * masterAlpha * 165f).toInt().coerceIn(0, 255)
            if (aPeak > 2) {
                val rgb = fl.color and 0xFFFFFF
                paint.shader = RadialGradient(
                    fl.x, fl.y, radNow,
                    intArrayOf((aPeak shl 24) or 0xFFFBE2, ((aPeak / 2) shl 24) or rgb, 0x00000000),
                    floatArrayOf(0f, 0.42f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(fl.x, fl.y, radNow, paint)
                paint.shader = null
            }
        }

        // 4. Các tia pháo hoa bung tỏa có vệt sáng dài & lấp lánh
        val gravSpark = dpf(235f)
        paint.strokeCap = Paint.Cap.ROUND
        for (sp in sparks) {
            if (!sp.active) continue
            sp.age += dt
            if (sp.age >= sp.life) {
                sp.active = false
                continue
            }
            sp.px = sp.x; sp.py = sp.y
            val drag = exp((-sp.drag * dt).toDouble()).toFloat()
            sp.vx *= drag
            sp.vy = sp.vy * drag + gravSpark * sp.gravityMul * dt
            sp.x += sp.vx * dt
            sp.y += sp.vy * dt

            val u = (sp.age / sp.life).coerceIn(0f, 1f)
            val fade = (1f - u) * (1f - u * 0.55f)
            val twinkle = if (u > 0.45f) (0.50f + 0.50f * sin(sp.age * sp.twinkleFreq + sp.twinklePhase)) else 1f
            val sa = (fade * twinkle * masterAlpha * 255f).toInt().coerceIn(0, 255)
            if (sa <= 3) continue
            val rgb = sp.color and 0xFFFFFF

            // Vệt đuôi tia sáng dài rực hơn + lõi sáng rõ hơn cho cảm giác pháo hoa lớn thực tế
            val tailX = sp.x - sp.vx * 0.052f
            val tailY = sp.y - sp.vy * 0.052f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = sp.size * (1.12f - 0.38f * u)
            paint.color = (((sa * 3) / 4) shl 24) or rgb
            c.drawLine(tailX, tailY, sp.x, sp.y, paint)

            // Lõi sáng trắng-vàng ở đầu tia
            paint.style = Paint.Style.FILL
            paint.color = (sa shl 24) or rgb
            c.drawCircle(sp.x, sp.y, sp.size * 0.72f, paint)
            if (u < 0.55f) {
                val coreA = ((sa * 0.85f).toInt()).coerceIn(0, 255)
                paint.color = (coreA shl 24) or 0xFFFFFF
                c.drawCircle(sp.x, sp.y, sp.size * 0.36f, paint)
            }
        }
        paint.strokeCap = Paint.Cap.BUTT

        // 5. Mảnh pháo giấy kim tuyến rơi xoay 3D nhẹ nhàng
        val gravConf = dpf(145f)
        paint.style = Paint.Style.FILL
        for (cf in confettis) {
            if (!cf.active) continue
            cf.age += dt
            if (cf.age >= cf.life || cf.y > h + dpf(24f)) {
                cf.active = false
                continue
            }
            val drag = exp((-1.9 * dt).toDouble()).toFloat()
            cf.vx = cf.vx * drag + sin(cf.age * 3.8f + cf.flip) * dpf(22f) * dt
            cf.vy = min(dpf(120f), cf.vy * drag + gravConf * dt)
            cf.x += cf.vx * dt
            cf.y += cf.vy * dt
            cf.rot += cf.rotVel * dt
            cf.flip += cf.flipVel * dt

            val u = (cf.age / cf.life).coerceIn(0f, 1f)
            val ca = ((1f - u * u) * masterAlpha * 235f).toInt().coerceIn(0, 255)
            if (ca <= 3) continue
            val sx = abs(cos(cf.flip)).coerceAtLeast(0.18f)
            c.save()
            c.translate(cf.x, cf.y)
            c.rotate(cf.rot)
            c.scale(1f, sx)
            paint.color = (ca shl 24) or (cf.color and 0xFFFFFF)
            tmpRect.set(-cf.w * 0.5f, -cf.h * 0.5f, cf.w * 0.5f, cf.h * 0.5f)
            c.drawRoundRect(tmpRect, dpf(0.8f), dpf(0.8f), paint)
            c.restore()
        }

        if (running) {
            postInvalidateOnAnimation()
        }
    }
}
