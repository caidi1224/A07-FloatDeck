package com.a07.desktop.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 液态玻璃卡片，跟随系统深浅色。
 *
 * Android 11 没有 RenderEffect / Window blur（都是 API 31 才有），
 * 所以真实背景模糊做不了。这里用五层叠加逼近玻璃质感：
 *
 *   1. 投影：两层低透明度圆角矩形
 *   2. 主体：深色模式是暗底渐变，浅色模式是奶白底渐变
 *   3. 顶部高光细线
 *   4. 边缘描边：深色模式白边，浅色模式深边
 *   5. 底部内阴影
 *
 * 圆角 30px，与左侧巡航栏（LeftCardView）实测半径对齐。
 * 深浅色取 Configuration.UI_MODE_NIGHT，车机自动切换时直接跟着走。
 */
class SlotView(context: Context, title: String) : FrameLayout(context) {

    companion object {
        private const val INSET = Metrics.CARD_INSET
        private const val RADIUS = Metrics.CARD_RADIUS

        /** 顶部换位钮的实测尺寸（density=1，1dp=1px） */
        private const val KNOB_W = 108
        private const val KNOB_H = 40
    }

    private var night = true

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
    }
    private val innerBottomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f
    }
    private val rect = RectF()

    private val knob = SwapKnob(context)


    private var content: View? = null

    /** 把真实内容（比如媒体卡）放进这个窗口，替换掉占位文字 */
    fun setContent(view: View) {
        content = view
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        label.visibility = GONE
        view.bringToFront()
        knob.bringToFront()
    }

    /** 点顶部换位钮的回调 */
    var onSwapTap: (() -> Unit)? = null

    private val label = TextView(context).apply {
        text = title
        textSize = 24f
        gravity = Gravity.CENTER
        letterSpacing = 0.05f
    }

    init {
        setWillNotDraw(false)
        addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(
            knob,
            LayoutParams(KNOB_W, KNOB_H).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                // 让钮在"卡顶 → 封面顶"这段里垂直居中：
                // 媒体卡封面顶实测 y=64，卡顶 y=0（SlotView 内缩后），
                // 所以可居中区间是 0..64，钮高 40 → topMargin = 64/2 - 40/2 = 12。
                // 原来写 22，钮压在封面上沿、显得顶着卡顶，用户要求下移居中。
                topMargin = 12
            }
        )
        knob.setOnClickListener { onSwapTap?.invoke() }
        knob.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> knob.setPressedState(true)
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> knob.setPressedState(false)
            }
            false
        }
        night = isNight(context)
        knob.applyNight(night)
        applyLabelColors()
    }

    private fun isNight(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** 系统切换深浅色时调用 */
    fun applyNight(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        knob.applyNight(isNight)
        // 内容可能是媒体卡，也可能是导航/信息卡，都要跟着切
        when (val c = content) {
            is com.a07.desktop.media.MediaCardView -> c.applyNight(isNight)
            is InfoCardView -> c.applyNight(isNight)
            is NavCardView -> c.applyNight(isNight)
        }
        rebuild()
        invalidate()
    }

    private fun rebuild() {
        if (width == 0 || height == 0) return
        val top = INSET
        val bottom = height - INSET

        if (night) {
            // 对齐原厂深色巡航栏卡片：平均亮度 47.9，暗底 83%→89%
            scrimPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0xD40C1119.toInt(), 0xDC0C1119.toInt(), 0xE20C1119.toInt()),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            fillPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0x1CFFFFFF, 0x10FFFFFF, 0x08FFFFFF),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            strokePaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0x5AFFFFFF, 0x1EFFFFFF, 0x0AFFFFFF),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
            innerBottomPaint.shader = LinearGradient(
                0f, bottom - 48f, 0f, bottom,
                intArrayOf(0x00000000, 0x33000000),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        } else {
            // 浅色：奶白玻璃，对应原厂浅色巡航栏
            scrimPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0xF4FFFEFC.toInt(), 0xF7FFFDFA.toInt(), 0xFAFFFCF8.toInt()),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
            )
            fillPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0x22FFFFFF, 0x14FFFFFF, 0x0AFFFFFF),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            strokePaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0x4A1A222B, 0x261A222B, 0x121A222B),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
            innerBottomPaint.shader = LinearGradient(
                0f, bottom - 48f, 0f, bottom,
                intArrayOf(0x00000000, 0x14000000),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
        }

        highlightPaint.shader = LinearGradient(
            INSET + 60f, 0f, width - INSET - 60f, 0f,
            intArrayOf(0x00FFFFFF, if (night) 0x66FFFFFF else 0xC0FFFFFF.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        applyLabelColors()
    }

    private fun applyLabelColors() {
        if (night) {
            label.setTextColor(0xF2FFFFFF.toInt())
            label.setShadowLayer(10f, 0f, 2f, 0x99000000.toInt())
        } else {
            label.setTextColor(0xFF12191F.toInt())
            label.setShadowLayer(0f, 0f, 0f, 0)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuild()
    }

    override fun onDraw(canvas: Canvas) {
        val l = INSET
        val t = INSET
        val r = width - INSET
        val b = height - INSET

        // 投影必须四边等距向外扩，不能整体下移。
        //
        // 原来是 `l-2, t+7, r+2, b+7` 这种写法：左右各外扩 2px，顶部反而
        // **内缩** 7px，底部外扩 7px —— 也就是只有一条"往下甩"的阴影。
        // 车机实测（2560x1600，浅色）四边投影宽度：上 0px、左右 2px、下 7px，
        // 于是下边永远比另外三边多出一截灰带，两个下圆角看起来也和上边不一个形状。
        // 改成同心之后四边都是 2px，圆角形状自然一致。
        shadowPaint.color = if (night) 0x24000000 else 0x1A000000
        rect.set(l - 2f, t - 2f, r + 2f, b + 2f)
        canvas.drawRoundRect(rect, RADIUS, RADIUS, shadowPaint)

        shadowPaint.color = if (night) 0x1C000000 else 0x12000000
        rect.set(l - 1f, t - 1f, r + 1f, b + 1f)
        canvas.drawRoundRect(rect, RADIUS, RADIUS, shadowPaint)

        rect.set(l, t, r, b)
        canvas.drawRoundRect(rect, RADIUS, RADIUS, scrimPaint)
        canvas.drawRoundRect(rect, RADIUS, RADIUS, fillPaint)

        canvas.drawLine(l + RADIUS * 1.5f, t + 1f, r - RADIUS * 1.5f, t + 1f, highlightPaint)
        canvas.drawRoundRect(rect, RADIUS, RADIUS, strokePaint)

        canvas.save()
        canvas.clipRect(l, b - 48f, r, b)
        canvas.drawRoundRect(rect, RADIUS, RADIUS, innerBottomPaint)
        canvas.restore()

        super.onDraw(canvas)
    }
}
