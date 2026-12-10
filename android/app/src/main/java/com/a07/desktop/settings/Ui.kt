package com.a07.desktop.settings

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * 设置页的通用控件。
 *
 * 为什么手写而不上 AppCompat/Material：
 * 这个 APK 刻意不带 support 库（包体小、加载快、避免与车机 systemui 的
 * 版本冲突）。所以一切控件都用 framework 原生的，样式自己画。
 *
 * 视觉基线对齐桌面卡片：深色底 `0xFF0C0E12`、圆角 30（= Metrics.CARD_RADIUS 的 60%，
 * 设置页不铺满整屏，圆角可以收一点）、标题 26sp、正文 20sp。
 */
object Ui {

    const val BG = 0xFF0C0E12.toInt()
    const val CARD = 0xFF12151A.toInt()
    const val TEXT = 0xFFE9ECEF.toInt()
    const val DIM = 0xFF8B939E.toInt()
    const val ACCENT = 0xFF4C8DFF.toInt()
    const val OK = 0xFF3DDC84.toInt()
    const val WARN = 0xFFFFB74D.toInt()
    const val BAD = 0xFFEF5350.toInt()

    fun px(ctx: Context, dp: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, ctx.resources.displayMetrics)
            .toInt()

    fun roundRect(radius: Float, color: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = radius
            setColor(color)
        }

    fun roundStroke(radius: Float, fill: Int, stroke: Int, width: Float): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = radius
            setColor(fill)
            setStroke(width.toInt(), stroke)
        }

    /** 页面根：深色底 + 滚动 */
    fun page(ctx: Context): Pair<FrameLayout, LinearLayout> {
        val root = FrameLayout(ctx)
        root.setBackgroundColor(BG)
        val scroll = ScrollView(ctx)
        scroll.isFillViewport = true
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // 底部留白给到 140dp：车机底部常年浮着原厂的空调/导航条
            // （约 200px），留少了最后一行永远被压住，实测 48dp 时
            // "日志"那一行完全看不见。
            setPadding(px(ctx, 28f), px(ctx, 24f), px(ctx, 28f), px(ctx, 140f))
        }
        scroll.addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        root.addView(scroll, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        return root to col
    }

    /** 大标题 */
    fun title(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        setTextColor(TEXT)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        letterSpacing = 0.04f
    }

    /** 小节标题 */
    fun section(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(DIM)
        letterSpacing = 0.14f
        setPadding(px(ctx, 6f), px(ctx, 26f), 0, px(ctx, 10f))
    }

    /** 卡片容器（左右留边距、圆角、内边距） */
    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = roundRect(px(ctx, 20f).toFloat(), CARD)
        setPadding(px(ctx, 18f), px(ctx, 8f), px(ctx, 18f), px(ctx, 8f))
    }

    /**
     * 一行设置项：左边标题 + 副标题，右边挂控件。
     * @param onClick 点击整行时的行为（右侧控件自己有监听的话不会触发到这里）
     */
    fun row(
        ctx: Context,
        titleText: String,
        subText: String? = null,
        onClick: (() -> Unit)? = null
    ): Triple<LinearLayout, TextView, LinearLayout> {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(ctx, 10f), px(ctx, 16f), px(ctx, 10f), px(ctx, 16f))
            // 行之间一条极淡的分隔线，靠 padding 撑开而不是加 divider view
            minimumHeight = px(ctx, 74f)
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val t = TextView(ctx).apply {
            text = titleText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(TEXT)
        }
        texts.addView(t, LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (subText != null) {
            val s = TextView(ctx).apply {
                text = subText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(DIM)
                setPadding(0, px(ctx, 4f), 0, 0)
            }
            texts.addView(s, LinearLayout.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(
            texts,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val right = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(right, LinearLayout.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (onClick != null) {
            row.isClickable = true
            row.setOnClickListener { onClick() }
        }
        return Triple(row, t, right)
    }

    /** 行间细分隔线 */
    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(0x14FFFFFF)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, px(ctx, 1f)
        ).apply { leftMargin = px(ctx, 10f); rightMargin = px(ctx, 10f) }
    }

    /** 开关 */
    fun toggle(ctx: Context, checked: Boolean, onChange: (Boolean) -> Unit): Switch =
        Switch(ctx).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }

    /**
     * 胶囊按钮。size = 文字字号 sp。
     * @param filled true 为实心（主按钮），false 为描边（次按钮）
     */
    fun button(
        ctx: Context,
        label: String,
        filled: Boolean = false,
        tint: Int = ACCENT,
        size: Float = 16f,
        onClick: (() -> Unit)? = null
    ): TextView = TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        gravity = Gravity.CENTER
        setTextColor(if (filled) 0xFF0C0E12.toInt() else tint)
        setPadding(px(ctx, 22f), px(ctx, 11f), px(ctx, 22f), px(ctx, 11f))
        background = if (filled) {
            roundRect(px(ctx, 22f).toFloat(), tint)
        } else {
            roundStroke(px(ctx, 22f).toFloat(), 0x00000000, tint, px(ctx, 1.2f).toFloat())
        }
        isClickable = true
        if (onClick != null) setOnClickListener { onClick() }
    }

    /** 横向可滚动的胶囊组（用于单选，比如壁纸列表） */
    fun chipRow(ctx: Context): LinearLayout {
        val h = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(ctx, 6f), 0, px(ctx, 6f), 0)
        }
        return h
    }

    /**
     * 单选胶囊。选中态实心、未选中描边。
     * 注意返回的 TextView 自带一个 `setSelectedChip(sel)` 的行为由 [chips] 统一管理。
     */
    fun chip(ctx: Context, label: String, selected: Boolean): TextView = TextView(ctx).apply {
        text = label
        tag = selected
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(px(ctx, 18f), px(ctx, 9f), px(ctx, 18f), px(ctx, 9f))
        gravity = Gravity.CENTER
        paintChip(this, selected)
    }

    fun paintChip(v: TextView, selected: Boolean) {
        v.tag = selected
        v.setTextColor(if (selected) 0xFF0C0E12.toInt() else TEXT)
        v.background = if (selected) {
            roundRect(v.resources.displayMetrics.density * 20f, ACCENT)
        } else {
            roundStroke(
                v.resources.displayMetrics.density * 20f,
                0x14FFFFFF, 0x33FFFFFF,
                v.resources.displayMetrics.density * 1.1f
            )
        }
    }

    /** 一组单选胶囊（横向滚动）。返回容器 + 刷新选中态的方法 */
    class ChipGroup(val view: HorizontalScrollView, val row: LinearLayout) {
        private val items = ArrayList<Pair<String, TextView>>()
        private var onPick: ((String) -> Unit)? = null

        fun add(id: String, label: String) {
            val ctx = row.context
            val v = chip(ctx, label, false)
            v.setOnClickListener {
                select(id)
                onPick?.invoke(id)
            }
            items.add(id to v)
            row.addView(v, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = px(ctx, 10f) })
        }

        fun select(id: String) {
            for ((k, v) in items) paintChip(v, k == id)
        }

        fun onPick(f: (String) -> Unit) {
            onPick = f
        }
    }

    fun chipGroup(ctx: Context): ChipGroup {
        val row = chipRow(ctx)
        val sc = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        return ChipGroup(sc, row)
    }

    /** 小色标（壁纸预览用） */
    fun swatch(ctx: Context, colors: IntArray, selected: Boolean, sizeDp: Float = 44f): View =
        View(ctx).apply {
            val d = px(ctx, sizeDp).toFloat()
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, colors
            ).apply {
                cornerRadius = d * 0.28f
                if (selected) setStroke(px(ctx, 2.4f), Color.WHITE)
                else setStroke(px(ctx, 1f), 0x33FFFFFF)
            }
        }

    /** 说明性小字 */
    fun note(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(DIM)
        setLineSpacing(px(ctx, 4f).toFloat(), 1f)
        setPadding(px(ctx, 10f), px(ctx, 12f), px(ctx, 10f), px(ctx, 14f))
    }

    /** 状态徽标：可用 / 不可用 */
    fun badge(ctx: Context, text: String, color: Int): TextView = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(color)
        setPadding(px(ctx, 12f), px(ctx, 5f), px(ctx, 12f), px(ctx, 5f))
        background = roundRect(px(ctx, 12f).toFloat(), (color and 0x00FFFFFF) or 0x22000000)
    }
}
