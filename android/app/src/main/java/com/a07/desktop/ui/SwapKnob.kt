package com.a07.desktop.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * 窗口顶部居中的换位钮：一枚小胶囊，里面横排三个点。
 *
 * 深浅色分开配色，都走"薄玻璃片"的路子，不用实底：
 *   浅色 → 奶白半透 + 极细深边，点是中灰
 *   深色 → 白 12% + 细亮边，点是白
 * 这样贴在白卡 / 暗卡上都不会糊成一坨。
 */
class SwapKnob(context: Context) : View(context) {

    companion object {
        private const val PILL_W = 108f
        private const val PILL_H = 40f
        private const val DOT_R = 4.2f
        private const val DOT_GAP = 17f
    }

    private var night = true
    private var pressed = false

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true
        refresh()
    }

    fun applyNight(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        refresh()
        invalidate()
    }

    fun setPressedState(value: Boolean) {
        if (pressed == value) return
        pressed = value
        refresh()
        invalidate()
    }

    private fun refresh() {
        // 只留三个点，不要胶囊底和描边。平时很淡，按住时加深一档。
        if (night) {
            dotPaint.color = if (pressed) 0xF2FFFFFF.toInt() else 0xA6FFFFFF.toInt()
        } else {
            dotPaint.color = if (pressed) 0xA6162029.toInt() else 0x73162029
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val halfW = PILL_W / 2f
        val halfH = PILL_H / 2f

        for (i in -1..1) {
            canvas.drawCircle(cx + i * DOT_GAP, cy, DOT_R, dotPaint)
        }
    }
}
