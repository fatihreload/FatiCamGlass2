package com.xpanmode.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Pop-up giới thiệu Nút AI toàn màn hình (nền bo tròn, làm mờ hậu cảnh, có điểm nhấn Noel),
 * tích hợp tự động hiển thị ngay sau khi kết thúc intro khởi động.
 * Dùng icon vector vẽ sắc nét (Lá khẩu, Nút chụp, Khung AI), nhãn phím cứng trực quan (VOL + / VOL −)
 * và bố cục 2 cột rõ ràng, dễ đọc trên mọi tỉ lệ màn hình.
 */
class AiButtonIntroModal(ctx: Context) : FrameLayout(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn

    private val ease = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private var backdropTarget: View? = null
    private var onDismissCallback: (() -> Unit)? = null
    private var showing = false

    val isShowing: Boolean get() = showing

    private val scrim: View
    private val card: FrameLayout
    private val titleTv: TextView
    private val subtitleTv: TextView
    private val act1TitleTv: TextView
    private val act1SubTv: TextView
    private val act1KeyPill: TextView
    private val act2TitleTv: TextView
    private val act2SubTv: TextView
    private val act2KeyPill: TextView
    private val act3TitleTv: TextView
    private val act3SubTv: TextView
    private val act3KeyPill: TextView
    private val volUpLabelTv: TextView
    private val volDownLabelTv: TextView
    private val okBtn: TextView

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false

        scrim = View(ctx).apply {
            setBackgroundColor(0xB4000000.toInt())
            alpha = 0f
            setOnClickListener { dismiss() }
        }
        addView(scrim, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val isNoel = NoelEdition.ENABLED
        card = FrameLayout(ctx).apply {
            background = GlassDrawable(
                GradientDrawable.Orientation.TL_BR,
                if (isNoel) {
                    intArrayOf(0xFC1E141C.toInt(), 0xFC0E1018.toInt(), 0xFC090B12.toInt())
                } else {
                    intArrayOf(0xFA14161D.toInt(), 0xFA090A0E.toInt(), 0xFA06070A.toInt())
                }
            ).apply {
                cornerRadius = dpf(26f)
                setStroke(dp(1.2f).coerceAtLeast(1), if (isNoel) 0x52FFD9B0 else 0x33FFFFFF)
            }
            elevation = dpf(22f)
            clipToOutline = true
            isClickable = true
            isFocusable = true
        }

        // Lớp trang trí Noel nhẹ nhàng (bông tuyết góc, ánh đèn ấm mờ & dải tuyết mảnh trên mép thẻ — không che chữ)
        if (isNoel) {
            card.addView(
                NoelModalDecorView(ctx),
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
        }

        // Bố cục chính 2 cột song song
        val bodyRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.FILL
        }

        // ---- CỘT TRÁI ----
        val leftCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            setPadding(dp(22f), dp(18f), dp(6f), 0)
        }
        val titleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleTv = TextView(ctx).apply {
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            letterSpacing = -0.02f
            includeFontPadding = false
        }
        titleRow.addView(titleTv)
        if (isNoel) {
            val noelBadge = TextView(ctx).apply {
                text = "✦ NOEL"
                textSize = 9.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                letterSpacing = 0.08f
                setTextColor(0xFFFFE5B4.toInt())
                background = GlassDrawable().apply {
                    cornerRadius = dpf(10f)
                    setColor(0x36E82828)
                    setStroke(dp(1f).coerceAtLeast(1), 0x66FFD2A0)
                }
                setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            }
            titleRow.addView(noelBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8f)
            })
        }
        subtitleTv = TextView(ctx).apply {
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xC8D4DCEB.toInt())
            setPadding(0, dp(3f), 0, dp(8f))
        }
        leftCol.addView(titleRow)
        leftCol.addView(subtitleTv)

        val phoneWrap = FrameLayout(ctx)
        var phoneBtnUpYInIv = -1f
        var phoneBtnDownYInIv = -1f
        var syncLegendToPhone: (() -> Unit)? = null

        val phoneIv = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_ai_btn_phone)
            scaleType = ImageView.ScaleType.MATRIX
            addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
                val vw = (right - left).toFloat()
                val vh = (bottom - top).toFloat()
                val dr = (v as ImageView).drawable ?: return@addOnLayoutChangeListener
                val dw = dr.intrinsicWidth.toFloat()
                val dh = dr.intrinsicHeight.toFloat()
                if (vw > 0f && vh > 0f && dw > 0f && dh > 0f) {
                    val sc = min(vw / dw, vh / dh)
                    val dx = (vw - dw * sc) * 0.5f
                    // Đặt đáy hình điện thoại sát khít 100% mép dưới thẻ (+1.5dp để không bao giờ hở viền trên mọi tỷ lệ màn hình)
                    val dy = vh - dh * sc + dpf(1.5f)
                    val m = android.graphics.Matrix()
                    m.setScale(sc, sc)
                    m.postTranslate(dx, dy)
                    v.imageMatrix = m
                    // Tâm thực tế theo trục Y của 2 phím âm lượng (VOL + = 46.1%, VOL − = 58.6% chiều cao ảnh ic_ai_btn_phone)
                    phoneBtnUpYInIv = dy + dh * sc * 0.461f
                    phoneBtnDownYInIv = dy + dh * sc * 0.586f
                    syncLegendToPhone?.invoke()
                }
            }
        }
        phoneWrap.addView(phoneIv, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        leftCol.addView(phoneWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bodyRow.addView(leftCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.39f))

        // ---- CỘT PHẢI ----
        val rightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            clipChildren = false
            clipToPadding = false
            setPadding(dp(10f), dp(30f), dp(18f), dp(12f))
        }

        data class ActionCardRefs(
            val root: LinearLayout,
            val title: TextView,
            val sub: TextView,
            val keyPill: TextView
        )

        fun makeActionCard(
            iconKind: Int,
            accentColor: Int,
            pillFill: Int,
            pillStroke: Int
        ): ActionCardRefs {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GlassDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0x1EFFFFFF, 0x12FFFFFF)
                ).apply {
                    cornerRadius = dpf(14f)
                    setStroke(dp(1f).coerceAtLeast(1), 0x2EFFFFFF)
                }
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            }

            val iconView = AiActionIconView(ctx, iconKind, accentColor)
            row.addView(iconView, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply {
                marginEnd = dp(10f)
            })

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            val topLine = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val t1 = TextView(ctx).apply {
                textSize = 13.2f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val keyPill = TextView(ctx).apply {
                textSize = 9.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(accentColor)
                letterSpacing = 0.04f
                background = GlassDrawable().apply {
                    cornerRadius = dpf(8f)
                    setColor(pillFill)
                    setStroke(dp(1f).coerceAtLeast(1), pillStroke)
                }
                setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
                maxLines = 1
            }
            topLine.addView(t1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            topLine.addView(keyPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6f)
            })

            val t2 = TextView(ctx).apply {
                textSize = 10.8f
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                setTextColor(0xD8DCE4F2.toInt())
                setPadding(0, dp(2f), 0, 0)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
            textCol.addView(topLine)
            textCol.addView(t2)
            row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return ActionCardRefs(row, t1, t2, keyPill)
        }

        val c1 = makeActionCard(0, 0xFFFFD060.toInt(), 0x2EFFC845, 0x70FFD060)
        val c2 = makeActionCard(1, 0xFFFF5A4E.toInt(), 0x30FF463A, 0x72FF5A4E)
        val c3 = makeActionCard(2, 0xFFFF9A5A.toInt(), 0x2EFF7A3D, 0x70FF9A5A)
        act1TitleTv = c1.title; act1SubTv = c1.sub; act1KeyPill = c1.keyPill
        act2TitleTv = c2.title; act2SubTv = c2.sub; act2KeyPill = c2.keyPill
        act3TitleTv = c3.title; act3SubTv = c3.sub; act3KeyPill = c3.keyPill

        rightCol.addView(c1.root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(5f)
        })
        rightCol.addView(c2.root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(5f)
        })
        rightCol.addView(c3.root, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Hàng dưới: Chú thích 2 phím cứng rõ ràng bên trái + nút Đã hiểu 3D bên phải
        val bottomRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }

        val legendCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            clipChildren = false
            clipToPadding = false
        }

        fun makeLegendRow(dotColor: Int, tagTxt: String): Pair<LinearLayout, TextView> {
            val r = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val arrow = TextView(ctx).apply {
                text = "←"
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(dotColor)
                setPadding(0, 0, dp(4f), 0)
            }
            val keyBadge = TextView(ctx).apply {
                text = tagTxt
                textSize = 9.2f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(dotColor)
                background = GlassDrawable().apply {
                    cornerRadius = dpf(6f)
                    setColor((dotColor and 0x00FFFFFF) or 0x28000000)
                    setStroke(dp(1f).coerceAtLeast(1), (dotColor and 0x00FFFFFF) or 0x66000000)
                }
                setPadding(dp(5f), dp(1.5f), dp(5f), dp(1.5f))
            }
            val lbl = TextView(ctx).apply {
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(0xF0FFFFFF.toInt())
                setPadding(dp(6f), 0, 0, 0)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            r.addView(arrow)
            r.addView(keyBadge)
            r.addView(lbl)
            return r to lbl
        }

        val (volUpRow, upLbl) = makeLegendRow(0xFFFFD060.toInt(), "VOL +")
        val (volDownRow, downLbl) = makeLegendRow(0xFFFF6B45.toInt(), "VOL −")
        volUpLabelTv = upLbl
        volDownLabelTv = downLbl

        legendCol.addView(volUpRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(4f)
        })
        legendCol.addView(volDownRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        okBtn = TextView(ctx).apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            if (isNoel) {
                NoelUiStyle.apply3dRedButton(this, 18f)
            } else {
                setTextColor(0xFF0A0B0E.toInt())
                background = GlassDrawable().apply {
                    cornerRadius = dpf(16f)
                    setColor(Color.WHITE)
                }
            }
            setPadding(dp(20f), dp(8f), dp(20f), dp(8f))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                dismiss()
            }
        }

        // Tự động căn chỉnh đúng trục ngang giữa 2 dòng chú thích (← VOL + / ← VOL −) với đúng tâm 2 nút âm lượng trên hình điện thoại
        rightCol.addView(legendCol, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(9f)
        })

        syncLegendToPhone = {
            if (phoneBtnUpYInIv > 0f && phoneBtnDownYInIv > 0f && volUpRow.height > 0 && volDownRow.height > 0 && card.height > 0) {
                val phoneTopInCard = leftCol.top + phoneWrap.top + phoneIv.top
                val targetUpCenter = phoneTopInCard + phoneBtnUpYInIv
                val targetDownCenter = phoneTopInCard + phoneBtnDownYInIv

                val legendTopInCard = rightCol.top + legendCol.top
                val curUpCenter = legendTopInCard + volUpRow.top + volUpRow.height * 0.5f
                val curDownCenter = legendTopInCard + volDownRow.top + volDownRow.height * 0.5f

                // Kéo xuống đúng tâm 2 nút âm lượng, vẫn giữ khoảng an toàn không đè thẻ 3 ở trên và không tràn mép dưới thẻ
                val minUpCenter = legendTopInCard + volUpRow.height * 0.5f
                val maxDownCenter = card.height - dpf(12f) - volDownRow.height * 0.5f
                val clampedUpCenter = targetUpCenter.coerceAtLeast(minUpCenter)
                val minGap = (volUpRow.height + volDownRow.height) * 0.5f + dpf(4f)
                val clampedDownCenter = targetDownCenter.coerceIn(clampedUpCenter + minGap, maxDownCenter.coerceAtLeast(clampedUpCenter + minGap))

                volUpRow.translationY = clampedUpCenter - curUpCenter
                volDownRow.translationY = clampedDownCenter - curDownCenter
            }
        }
        legendCol.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncLegendToPhone?.invoke() }
        volDownRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncLegendToPhone?.invoke() }

        rightCol.addView(View(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bottomRow.gravity = Gravity.END or Gravity.BOTTOM
        bottomRow.addView(okBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rightCol.addView(bottomRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
        })

        bodyRow.addView(rightCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.61f))
        card.addView(bodyRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Nút đóng nhỏ gọn góc trên-phải
        val closeBtn = TextView(ctx).apply {
            text = "✕"
            textSize = 11.5f
            gravity = Gravity.CENTER
            setTextColor(0xDCFFFFFF.toInt())
            background = GlassDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x22FFFFFF)
                setStroke(dp(1f).coerceAtLeast(1), 0x36FFFFFF)
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                dismiss()
            }
        }
        card.addView(closeBtn, LayoutParams(dp(26f), dp(26f), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(11f)
            marginEnd = dp(11f)
        })

        val dm = resources.displayMetrics
        val initW = min((dm.widthPixels * 0.84f).toInt(), dp(620f)).coerceAtLeast(dp(360f))
        val initH = min((dm.heightPixels * 0.88f).toInt(), dp(348f)).coerceAtLeast(dp(264f))
        addView(card, LayoutParams(initW, initH, Gravity.CENTER))
        refreshTexts()
    }

    fun bindBackdrop(target: View) {
        backdropTarget = target
    }

    private fun refreshTexts() {
        val rawTitle = tr("Nút AI") + "."
        val spTitle = SpannableString(rawTitle)
        spTitle.setSpan(ForegroundColorSpan(0xFFFF4B3A.toInt()), rawTitle.length - 1, rawTitle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        titleTv.text = spTitle
        subtitleTv.text = tr("Thao tác nhanh")

        act1TitleTv.text = tr("Đổi lá khẩu")
        act1KeyPill.text = "VOL +"
        act1SubTv.text = tr("Nhấn: f/1.48–f/4 · Giữ: X2D II ↔ XPAN")

        act2TitleTv.text = tr("Chụp ảnh")
        act2KeyPill.text = "VOL − · 1×"
        act2SubTv.text = tr("Nhấn 1 lần để chụp ảnh")

        act3TitleTv.text = "Luna.Frame AI"
        act3KeyPill.text = "VOL − · HOLD"
        act3SubTv.text = tr("Giữ phím giảm âm") + " · " + tr("Phân tích bố cục & màu AI")

        volUpLabelTv.text = tr("Tăng âm lượng")
        volDownLabelTv.text = tr("Giảm âm lượng")
        okBtn.text = tr("Đã hiểu")
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val cw = min((w * 0.84f).toInt(), dp(620f)).coerceAtLeast(dp(360f))
        val ch = min((h * 0.88f).toInt(), dp(348f)).coerceAtLeast(dp(264f))
        val lp = card.layoutParams as LayoutParams
        if (lp.width != cw || lp.height != ch) {
            lp.width = cw
            lp.height = ch
            lp.gravity = Gravity.CENTER
            card.layoutParams = lp
        }
    }

    private fun setBackdropBlur(enable: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                backdropTarget?.setRenderEffect(
                    if (enable) RenderEffect.createBlurEffect(dpf(18f), dpf(18f), Shader.TileMode.CLAMP)
                    else null
                )
            } catch (_: Throwable) {}
        }
    }

    fun show(onDismiss: (() -> Unit)? = null) {
        if (showing) return
        showing = true
        onDismissCallback = onDismiss
        refreshTexts()
        visibility = VISIBLE
        bringToFront()
        setBackdropBlur(true)

        scrim.animate().cancel()
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(260L).setInterpolator(ease).start()

        card.animate().cancel()
        card.alpha = 0f
        card.scaleX = 0.90f
        card.scaleY = 0.90f
        card.translationY = dpf(16f)
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(320L)
            .setInterpolator(ease)
            .start()
    }

    fun dismiss(invokeCallback: Boolean = true) {
        if (!showing) return
        showing = false
        val cb = if (invokeCallback) onDismissCallback else null
        onDismissCallback = null

        scrim.animate().cancel()
        scrim.animate().alpha(0f).setDuration(210L).setInterpolator(ease).start()

        card.animate().cancel()
        card.animate()
            .alpha(0f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .translationY(dpf(12f))
            .setDuration(220L)
            .setInterpolator(ease)
            .withEndAction {
                setBackdropBlur(false)
                visibility = GONE
                cb?.invoke()
            }
            .start()
    }

    /**
     * Biểu tượng vector sắc nét, có chiều sâu 3D nhẹ cho 3 thẻ chức năng của Nút AI:
     *  - kind 0: Vòng lá khẩu 6 cánh (Đổi lá khẩu / Chuyển X2D II ↔ XPAN)
     *  - kind 1: Nút màn trập máy ảnh 2 vòng (Chụp ảnh nhanh)
     *  - kind 2: Ngôi sao AI 4 cánh trong khung ngắm (Luna.Frame AI)
     */
    private class AiActionIconView(
        ctx: Context,
        private val kind: Int,
        private val accent: Int
    ) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val starPath = Path()

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 2f || h <= 2f) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val rad = 10f * d

            // Nền hộp icon 3D nhẹ có ánh sáng ở đỉnh
            rect.set(0.8f * d, 0.8f * d, w - 0.8f * d, h - 0.8f * d)
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf((accent and 0x00FFFFFF) or 0x42000000, (accent and 0x00FFFFFF) or 0x1A000000),
                null, Shader.TileMode.CLAMP
            )
            c.drawRoundRect(rect, rad, rad, p)
            p.shader = null

            // Viền sáng mảnh
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.15f * d
            p.color = (accent and 0x00FFFFFF) or 0x88000000.toInt()
            c.drawRoundRect(rect, rad, rad, p)

            // Quầng sáng mềm phía sau biểu tượng
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                cx, cy, min(w, h) * 0.42f,
                intArrayOf((accent and 0x00FFFFFF) or 0x40000000, Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, min(w, h) * 0.42f, p)
            p.shader = null

            when (kind) {
                0 -> {
                    // Biểu tượng lá khẩu 6 cánh sáng rõ
                    val r = min(w, h) * 0.27f
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1.55f * d
                    p.strokeCap = Paint.Cap.ROUND
                    p.color = accent
                    c.drawCircle(cx, cy, r, p)

                    val innerR = r * 0.44f
                    p.strokeWidth = 1.25f * d
                    for (k in 0 until 6) {
                        val a1 = (k * 60.0) * PI / 180.0
                        val a2 = ((k * 60.0) + 74.0) * PI / 180.0
                        c.drawLine(
                            cx + cos(a1).toFloat() * innerR,
                            cy + sin(a1).toFloat() * innerR,
                            cx + cos(a2).toFloat() * r * 0.96f,
                            cy + sin(a2).toFloat() * r * 0.96f,
                            p
                        )
                    }
                    p.style = Paint.Style.FILL
                    p.color = Color.WHITE
                    c.drawCircle(cx, cy, r * 0.16f, p)
                }
                1 -> {
                    // Biểu tượng nút chụp máy ảnh 2 vòng rõ nét
                    val outerR = min(w, h) * 0.28f
                    val innerR = outerR * 0.64f
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1.65f * d
                    p.color = Color.WHITE
                    c.drawCircle(cx, cy, outerR, p)

                    p.style = Paint.Style.FILL
                    p.color = accent
                    c.drawCircle(cx, cy, innerR, p)

                    p.color = 0xAAFFFFFF.toInt()
                    c.drawCircle(cx - innerR * 0.28f, cy - innerR * 0.28f, innerR * 0.22f, p)
                }
                else -> {
                    // Biểu tượng khung ngắm + ngôi sao AI 4 cánh phát sáng
                    val b = min(w, h) * 0.29f
                    val arm = b * 0.46f
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = 1.4f * d
                    p.strokeCap = Paint.Cap.ROUND
                    p.color = 0xCCFFFFFF.toInt()
                    // 4 góc khung ngắm
                    c.drawLine(cx - b, cy - b + arm, cx - b, cy - b, p)
                    c.drawLine(cx - b, cy - b, cx - b + arm, cy - b, p)
                    c.drawLine(cx + b - arm, cy - b, cx + b, cy - b, p)
                    c.drawLine(cx + b, cy - b, cx + b, cy - b + arm, p)
                    c.drawLine(cx - b, cy + b - arm, cx - b, cy + b, p)
                    c.drawLine(cx - b, cy + b, cx - b + arm, cy + b, p)
                    c.drawLine(cx + b - arm, cy + b, cx + b, cy + b, p)
                    c.drawLine(cx + b, cy + b, cx + b, cy + b - arm, p)

                    // Ngôi sao 4 cánh AI ở tâm
                    val sr = b * 0.66f
                    val mr = sr * 0.28f
                    starPath.reset()
                    starPath.moveTo(cx, cy - sr)
                    starPath.quadTo(cx + mr * 0.4f, cy - mr * 0.4f, cx + sr, cy)
                    starPath.quadTo(cx + mr * 0.4f, cy + mr * 0.4f, cx, cy + sr)
                    starPath.quadTo(cx - mr * 0.4f, cy + mr * 0.4f, cx - sr, cy)
                    starPath.quadTo(cx - mr * 0.4f, cy - mr * 0.4f, cx, cy - sr)
                    starPath.close()
                    p.style = Paint.Style.FILL
                    p.color = accent
                    c.drawPath(starPath, p)
                    p.color = Color.WHITE
                    c.drawCircle(cx, cy, sr * 0.20f, p)
                }
            }
        }
    }

    /**
     * Trang trí Noel tinh tế trên nền hộp thoại Nút AI:
     * - Quầng đỏ ấm Giáng sinh nhẹ góc trên-trái & góc dưới-phải
     * - Viền tuyết trắng mỏng tự nhiên dọc mép trên thẻ
     * - Một vài bông tuyết 6 cánh tinh tế ở vùng trống các góc
     */
    private class NoelModalDecorView(ctx: Context) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val snowPath = Path()

        init {
            isClickable = false
            isFocusable = false
        }

        private fun drawSnowflake(c: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = (r * 0.11f).coerceAtLeast(1.0f)
            p.color = (alpha shl 24) or 0xEAF4FF
            for (k in 0 until 6) {
                val a = k * (PI / 3.0)
                val ca = cos(a).toFloat()
                val sa = sin(a).toFloat()
                c.drawLine(cx, cy, cx + ca * r, cy + sa * r, p)
                val bx = cx + ca * r * 0.56f
                val by = cy + sa * r * 0.56f
                val bl = r * 0.28f
                for (s in intArrayOf(-1, 1)) {
                    val ba = a + s * (PI / 3.2)
                    c.drawLine(bx, by, bx + cos(ba).toFloat() * bl, by + sin(ba).toFloat() * bl, p)
                }
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f || h <= 4f) return

            // Quầng ánh sáng đỏ-vàng Noel rất dịu ở góc trên-trái & dưới-phải
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                w * 0.12f, h * 0.08f, w * 0.36f,
                intArrayOf(0x28E82828, 0x0CFFB85C, 0x00000000),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w, h, p)

            p.shader = RadialGradient(
                w * 0.90f, h * 0.92f, w * 0.30f,
                intArrayOf(0x22E82828, 0x08FFD898, 0x00000000),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            c.drawRect(0f, 0f, w, h, p)
            p.shader = null

            // Dải sương tuyết trắng mỏng mềm dọc cạnh trên cùng của hộp thoại
            snowPath.reset()
            snowPath.moveTo(w * 0.04f, 0f)
            snowPath.lineTo(w * 0.78f, 0f)
            snowPath.cubicTo(w * 0.66f, 5.5f * d, w * 0.46f, 2.0f * d, w * 0.34f, 6.2f * d)
            snowPath.cubicTo(w * 0.22f, 9.0f * d, w * 0.12f, 3.0f * d, w * 0.04f, 0f)
            snowPath.close()
            p.shader = LinearGradient(
                0f, 0f, 0f, 9f * d,
                intArrayOf(0xD8FFFFFF.toInt(), 0x55E2F0FF),
                null, Shader.TileMode.CLAMP
            )
            c.drawPath(snowPath, p)
            p.shader = null

            // Vài bông tuyết & chấm bokeh sáng nhẹ ở rìa trống (tuyệt đối không đè lên thẻ & nhãn phím)
            drawSnowflake(c, w * 0.34f, h * 0.14f, 9.0f * d, 72)
            drawSnowflake(c, w * 0.05f, h * 0.38f, 7.5f * d, 58)
            drawSnowflake(c, w * 0.06f, h * 0.74f, 8.0f * d, 54)

            p.style = Paint.Style.FILL
            p.color = 0x55FFF2D6
            c.drawCircle(w * 0.31f, h * 0.22f, 1.8f * d, p)
            c.drawCircle(w * 0.92f, h * 0.25f, 1.6f * d, p)
            c.drawCircle(w * 0.44f, h * 0.08f, 1.5f * d, p)
        }
    }
}

/**
 * Chỉ báo HUD ở chính giữa khung ngắm khi thao tác bằng phím cứng:
 * - Đổi lá khẩu (f/1.48, f/1.8, f/2.8, f/4) bằng bấm 1 lần Tăng âm lượng.
 * - Chuyển giao diện X2D II ↔ XPAN bằng giữ phím Tăng âm lượng.
 * - Chụp ảnh bằng bấm 1 lần Giảm âm lượng · Giữ Giảm âm lượng để mở Luna.Frame.
 * Có hiệu ứng trượt + mờ chuyển êm ái và tự ẩn sau 1.15 giây.
 */
class HardwareApertureHudView(ctx: Context) : View(ctx) {

    private val dn = resources.displayMetrics.density
    private val easeOut = PathInterpolator(0.16f, 1f, 0.30f, 1f)
    private val easeFadeOut = PathInterpolator(0.40f, 0f, 0.20f, 1f)

    private var currentLabel = ""
    private var currentSub = ""
    private var prevLabel = ""
    private var switchProg = 1f
    private var hudAlpha = 0f
    private var cachedW = 0
    private var cachedH = 0
    private var cachedBaseSize = 0f
    private var cachedMainFmAscent = 0f
    private var cachedMainFmDescent = 0f

    private var switchAnim: ValueAnimator? = null
    private var fadeAnim: ValueAnimator? = null
    private val hideRunnable = Runnable { fadeOut() }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        letterSpacing = 0.03f
    }

    private val textShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        letterSpacing = 0.03f
    }

    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = 0xE6F5B841.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.14f
    }

    private val subShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.14f
    }

    init {
        visibility = INVISIBLE
        alpha = 0f
        isClickable = false
        isFocusable = false
        elevation = 0f
        outlineProvider = null
    }

    private fun ensureMetrics(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == cachedW && h == cachedH && cachedBaseSize > 0f) return
        cachedW = w
        cachedH = h
        val bs = (min(w, h) * 0.145f).coerceIn(26f * dn, 42f * dn)
        cachedBaseSize = bs
        textPaint.textSize = bs
        textShadowPaint.textSize = bs
        val fm = textPaint.fontMetrics
        cachedMainFmAscent = fm.ascent
        cachedMainFmDescent = fm.descent
        val ss = (bs * 0.30f).coerceIn(10f * dn, 13f * dn)
        subPaint.textSize = ss
        subShadowPaint.textSize = ss
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ensureMetrics(w, h)
    }

    fun showStop(label: String) = showInternal(label, "")

    fun showMode(title: String, subtitle: String) = showInternal(title, subtitle)

    private fun showInternal(label: String, subtitle: String) {
        removeCallbacks(hideRunnable)
        val wasVisible = visibility == VISIBLE && hudAlpha > 0.05f && currentLabel.isNotEmpty()
        currentSub = subtitle
        switchAnim?.cancel()
        if (wasVisible && currentLabel != label) {
            prevLabel = currentLabel
            currentLabel = label
            switchProg = 0f
            switchAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 260L
                interpolator = easeOut
                addUpdateListener {
                    switchProg = it.animatedValue as Float
                    postInvalidateOnAnimation()
                }
                start()
            }
        } else {
            prevLabel = ""
            currentLabel = label
            switchProg = 0f
            switchAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = easeOut
                addUpdateListener {
                    switchProg = it.animatedValue as Float
                    postInvalidateOnAnimation()
                }
                start()
            }
        }

        visibility = VISIBLE
        fadeAnim?.cancel()
        if (hudAlpha < 0.99f) {
            val fromA = hudAlpha
            alpha = fromA
            fadeAnim = ValueAnimator.ofFloat(fromA, 1f).apply {
                duration = 220L
                interpolator = easeOut
                addUpdateListener {
                    hudAlpha = it.animatedValue as Float
                    alpha = hudAlpha
                }
                start()
            }
        } else {
            hudAlpha = 1f
            alpha = 1f
        }
        postInvalidateOnAnimation()
        postDelayed(hideRunnable, 1150L)
    }

    private fun fadeOut() {
        fadeAnim?.cancel()
        val fromA = hudAlpha
        fadeAnim = ValueAnimator.ofFloat(fromA, 0f).apply {
            duration = 380L
            interpolator = easeFadeOut
            addUpdateListener {
                hudAlpha = it.animatedValue as Float
                alpha = hudAlpha
                if (hudAlpha <= 0.004f) {
                    alpha = 0f
                    visibility = INVISIBLE
                    prevLabel = ""
                    currentSub = ""
                }
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(hideRunnable)
        switchAnim?.cancel()
        fadeAnim?.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        if (currentLabel.isEmpty()) return
        ensureMetrics(width, height)
        if (cachedBaseSize <= 0f) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val shift = 14f * dn
        val p = switchProg.coerceIn(0f, 1f)
        val hasSub = currentSub.isNotEmpty()
        val centerOffsetY = if (hasSub) -6f * dn else 0f
        val baseY = cy + centerOffsetY - (cachedMainFmAscent + cachedMainFmDescent) * 0.5f
        val shDy = 1.6f * dn

        // Chữ cũ trượt nhẹ lên trên và tan mượt (không setShadowLayer động -> 0 bóng ma, 0 giật)
        if (prevLabel.isNotEmpty() && p < 0.995f) {
            val oldA = (1f - p).coerceIn(0f, 1f)
            if (oldA > 0.01f) {
                val oldScale = 1f - 0.06f * p
                textShadowPaint.alpha = (oldA * 96f).toInt()
                textPaint.alpha = (oldA * 255f).toInt()
                canvas.save()
                canvas.translate(0f, -shift * p)
                canvas.scale(oldScale, oldScale, cx, cy + centerOffsetY)
                canvas.drawText(prevLabel, cx, baseY + shDy, textShadowPaint)
                canvas.drawText(prevLabel, cx, baseY, textPaint)
                canvas.restore()
            }
        }

        // Chữ mới trượt từ dưới lên giữa và mở nhẹ bằng GPU canvas.scale
        val newA = if (prevLabel.isNotEmpty()) p else (0.30f + 0.70f * p)
        if (newA > 0.01f) {
            val newScale = 0.94f + 0.06f * p
            textShadowPaint.alpha = (newA * 105f).toInt()
            textPaint.alpha = (newA * 255f).toInt()
            canvas.save()
            canvas.translate(0f, shift * (1f - p))
            canvas.scale(newScale, newScale, cx, cy + centerOffsetY)
            canvas.drawText(currentLabel, cx, baseY + shDy, textShadowPaint)
            canvas.drawText(currentLabel, cx, baseY, textPaint)
            if (hasSub) {
                subShadowPaint.alpha = (newA * 96f).toInt()
                subPaint.alpha = (newA * 240f).toInt()
                val subY = baseY + cachedMainFmDescent + 12f * dn
                canvas.drawText(currentSub, cx, subY + 1.2f * dn, subShadowPaint)
                canvas.drawText(currentSub, cx, subY, subPaint)
            }
            canvas.restore()
        }
    }
}
