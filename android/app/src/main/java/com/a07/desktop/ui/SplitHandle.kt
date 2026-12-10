package com.a07.desktop.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 两窗之间的拖拽控件。
 *
 * 分两层画：
 * 只有一根竖直居中的圆头柱子，10 × 220（拖动时 14 × 250）。
 * 用近黑实心：缝隙透出的是明亮壁纸，深色柱靠明度差就能立住。
 *
 * 命中区另有保障：DesktopRootView 在缝隙左右各 44px 内都会拦截拖拽。
 */
class SplitHandle(context: Context) : View(context) {

    companion object {
        private const val RAIL_W = 8f
        private const val RAIL_W_ACTIVE = 11f
        private const val RAIL_H = 220f
        private const val RAIL_H_ACTIVE = 250f
    }

    private var night = true
    private var dragging = false

    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        // 启动时就必须按当前主题初始化，否则先按深色画出来，浅色模式下会一直是深色柱
        night = (context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        refresh()
    }

    fun applyNight(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        refresh()
        invalidate()
    }

    fun setDragging(value: Boolean) {
        if (dragging == value) return
        dragging = value
        refresh()
        invalidate()
    }

    private fun refresh() {
        // 深色桌面（壁纸/渐变偏暗）→ 用浅灰柱，才在暗底上立得住；
        // 浅色桌面（奶白卡片 + 亮壁纸）→ 用中浅灰，别用近黑，压在奶白上太重
        //   之前浅色分支写成了 0xFF3A4350（近黑），和这里的设计意图正好相反，
        //   车机浅色模式下看上去就是"一根很重的黑柱"，所以用户说"颜色变不对了"。
        railPaint.color = when {
            night && dragging -> 0xFFC3CAD3.toInt()
            night -> 0xFF9AA3AD.toInt()
            dragging -> 0xFF66707C.toInt()
            else -> 0xFF8E98A4.toInt()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val half = (if (dragging) RAIL_W_ACTIVE else RAIL_W) / 2f
        val halfH = (if (dragging) RAIL_H_ACTIVE else RAIL_H) / 2f
        rect.set(cx - half, cy - halfH, cx + half, cy + halfH)
        canvas.drawRoundRect(rect, half, half, railPaint)
    }
}
