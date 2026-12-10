package com.a07.desktop.navi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * HUD 转向箭头。用 Path 画，不用字符——字符箭头在 1280x800 的 HUD 上
 * 粗细、拐角都不可控，不同字体渲染差别很大（实测 ↑ 细得像根针）。
 *
 * 坐标系：内部固定用 100x100 逻辑坐标作画，再等比缩放平移到控件里，
 * 换任何尺寸箭头比例都不变。所有笔画收敛在 12..88 的安全区内，避免被控件边界切掉
 * （第一版 LEFT 的箭头就被左边裁掉了一半）。
 *
 * 箭头三角用填充而非描边：线宽 11 的 V 字带圆角接头会糊成一坨疙瘩。
 * 角度约定：atan2(sin, cos) 且 **y 轴朝下**，所以"朝上"是 -90°、"朝右上" 是 -55°，
 * 而不是数学上的 +125°（第一版就这么写反了，右前方箭头变成了往左下戳的一坨）。
 */
class TurnArrowView(ctx: Context) : View(ctx) {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 11f
    }
    private val solid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private var shape = Shape.STRAIGHT

    enum class Shape {
        NONE, STRAIGHT, LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT,
        UTURN_LEFT, UTURN_RIGHT, ROUNDABOUT, ARRIVE, MERGE_LEFT, MERGE_RIGHT
    }

    /**
     * 高德 ICON/NEW_ICON → 箭头形状。
     *
     * 编码真值全部收在 [AmapIcon]（从高德 APK 的 `sou<N>_night` PNG 实解出来，
     * 与广播值是同一命名空间；**不是** landback 那套），这里只做转发。
     * 注意 icon=0 是**直行**，不是空态；空态走 [setNone]。
     */
    fun setIcon(icon: Int) {
        val s = AmapIcon.shape(icon)
        if (s == shape) return
        shape = s
        invalidate()
    }

    /** 导航结束/清空：画空白。必须与 setIcon(0) 区分，后者是直行。 */
    fun setNone() {
        if (shape == Shape.NONE) return
        shape = Shape.NONE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val side = minOf(w, h)
        canvas.save()
        canvas.translate((w - side) / 2f, (h - side) / 2f)
        canvas.scale(side / 100f, side / 100f)

        when (shape) {
            Shape.NONE -> Unit
            Shape.STRAIGHT -> {
                stroke(canvas, Path().apply { moveTo(50f, 90f); lineTo(50f, 36f) })
                head(canvas, 50f, 14f, -90f)
            }
            Shape.LEFT -> {
                stroke(canvas, Path().apply {
                    moveTo(56f, 90f); lineTo(56f, 54f)
                    quadTo(56f, 32f, 42f, 32f)
                })
                head(canvas, 24f, 32f, 180f)
            }
            Shape.RIGHT -> {
                stroke(canvas, Path().apply {
                    moveTo(44f, 90f); lineTo(44f, 54f)
                    quadTo(44f, 32f, 58f, 32f)
                })
                head(canvas, 76f, 32f, 0f)
            }
            Shape.SLIGHT_LEFT -> {
                stroke(canvas, Path().apply {
                    moveTo(56f, 90f); lineTo(56f, 56f); lineTo(42f, 42f)
                })
                head(canvas, 34f, 34f, -125f)
            }
            Shape.SLIGHT_RIGHT -> {
                stroke(canvas, Path().apply {
                    moveTo(44f, 90f); lineTo(44f, 56f); lineTo(58f, 42f)
                })
                head(canvas, 66f, 34f, -55f)
            }
            Shape.UTURN_LEFT -> {
                stroke(canvas, Path().apply {
                    moveTo(64f, 90f); lineTo(64f, 46f)
                    quadTo(64f, 20f, 42f, 20f)
                    quadTo(22f, 20f, 22f, 44f)
                })
                head(canvas, 22f, 58f, 90f)
            }
            Shape.UTURN_RIGHT -> {
                stroke(canvas, Path().apply {
                    moveTo(36f, 90f); lineTo(36f, 46f)
                    quadTo(36f, 20f, 58f, 20f)
                    quadTo(78f, 20f, 78f, 44f)
                })
                head(canvas, 78f, 58f, 90f)
            }
            Shape.ROUNDABOUT -> {
                // 环岛：开口在顶部、顺时针进入
                stroke(canvas, Path().apply {
                    addArc(RectF(22f, 22f, 78f, 78f), 300f, 315f)
                })
                head(canvas, 40.0f, 22.0f, -50f)
            }
            Shape.ARRIVE -> {
                // 到达：旗杆 + 三角旗
                stroke(canvas, Path().apply { moveTo(34f, 90f); lineTo(34f, 16f) })
                canvas.drawPath(Path().apply {
                    moveTo(34f, 18f); lineTo(74f, 30f); lineTo(34f, 42f); close()
                }, solid)
            }
            Shape.MERGE_LEFT -> {
                stroke(canvas, Path().apply {
                    moveTo(64f, 90f); lineTo(64f, 48f); lineTo(38f, 26f)
                })
                head(canvas, 34f, 24f, -125f)
            }
            Shape.MERGE_RIGHT -> {
                stroke(canvas, Path().apply {
                    moveTo(36f, 90f); lineTo(36f, 48f); lineTo(62f, 26f)
                })
                head(canvas, 66f, 24f, -55f)
            }
        }
        canvas.restore()
    }

    private fun stroke(canvas: Canvas, p: Path) = canvas.drawPath(p, stroke)

    /**
     * 填充三角箭头。tip 为尖端，angle 为指向（度，y 轴朝下）。
     * 前提：调用点已把 canvas 缩放到 100x100 逻辑坐标。
     */
    private fun head(canvas: Canvas, tipX: Float, tipY: Float, angle: Float) {
        val len = 18f
        val halfW = 12f
        val rad = Math.toRadians(angle.toDouble())
        val c = Math.cos(rad).toFloat()
        val s = Math.sin(rad).toFloat()
        val bx = tipX - c * len
        val by = tipY - s * len
        val px = -s * halfW
        val py = c * halfW
        canvas.drawPath(Path().apply {
            moveTo(tipX, tipY)
            lineTo(bx + px, by + py)
            lineTo(bx - px, by - py)
            close()
        }, solid)
    }
}
