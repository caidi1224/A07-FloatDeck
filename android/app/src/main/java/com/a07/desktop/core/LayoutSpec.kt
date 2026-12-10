package com.a07.desktop.core

/**
 * 布局基准。
 *
 * 数值来自 2026-12-05 真机实测（启源 A07 / 车机型号 C236 / Android 11 / density 160）。
 * density 160 意味着 1dp = 1px，所以下面的 px 数就是 dp 数。
 *
 * 实测来源：adb shell dumpsys window windows
 *   TopCarSystemBar      [0,0][2560,160]      状态栏，压在所有应用之上
 *   LeftCardView         [0,0][40,1600]       左侧卡片收起态，只有 40px 宽，通高
 *   BottomNavigationBar  [24,1440][2536,1600] 底部巡航栏，左右各 24px
 *   launcher 根视图      [0,0][2560,1544]     底部被系统扣掉 56px，顶部没让
 *
 * 注意：应用窗口顶端从 y=0 开始（会盖在状态栏下面），底端到 1544。
 * 所以边距不能按 1600 算，见 contentMargins()。
 */
object LayoutSpec {

    // ---------- 屏幕基准 ----------
    const val SCREEN_W = 2560
    const val SCREEN_H = 1600

    // ---------- 系统栏实测 ----------
    /** 顶部状态栏高度（TopCarSystemBar） */
    const val STATUS_H = 160

    /** 底部巡航栏高度（BottomNavigationBar） */
    const val DOCK_H = 160

    /** 巡航栏左右外边距 */
    const val DOCK_MARGIN_X = 20

    /** 巡航栏上沿 y 坐标 = 1440 */
    const val DOCK_TOP = SCREEN_H - DOCK_H

    /** 左侧卡片收起态宽度（LeftCardView） */
    const val SIDEBAR_COLLAPSED_W = 40

    /** 左侧组件区展开态宽度（docs/02 的 screen_left_widget_width） */
    const val SIDEBAR_EXPANDED_W = 748

    // ---------- 内容安全区（屏幕坐标） ----------
    const val CONTENT_LEFT = SIDEBAR_COLLAPSED_W          // 40
    const val CONTENT_TOP = STATUS_H                      // 160
    const val CONTENT_RIGHT = SCREEN_W - DOCK_MARGIN_X    // 2536
    const val CONTENT_BOTTOM = DOCK_TOP                   // 1440

    const val CONTENT_W = CONTENT_RIGHT - CONTENT_LEFT    // 2496
    const val CONTENT_H = CONTENT_BOTTOM - CONTENT_TOP    // 1280

    // ---------- 比例（按 2560x1600 归一，仅作兜底） ----------
    const val STATUS_RATIO = STATUS_H.toFloat() / SCREEN_H              // 0.100
    const val DOCK_RATIO = DOCK_H.toFloat() / SCREEN_H                  // 0.100
    const val SIDEBAR_RATIO = SIDEBAR_EXPANDED_W.toFloat() / SCREEN_W   // 0.292

    /** 卡片之间的统一间距，跟巡航栏外边距保持一致 */
    const val GAP = DOCK_MARGIN_X

    /** 单卡最小宽度占比，低于此值内容会破版 */
    const val MIN_RATIO = 15f
    const val MAX_RATIO = 85f

    /** 吸附档位 */
    val SNAP_STOPS = floatArrayOf(0f, 35f, 50f, 65f, 100f)

    /**
     * 已知容器在屏幕上的实际位置和尺寸，反推四边应该留多少。
     *
     * 不要写死 160 或 104：容器可能从 y=0 开始（盖住状态栏），也可能从 y=160 开始；
     * 底部可能已被系统扣掉 56。这里一律用实测位置算。
     *
     * @param left   容器左上角在屏幕上的 x
     * @param top    容器左上角在屏幕上的 y
     * @param width  容器宽
     * @param height 容器高
     * @param leftInset 左侧巡航栏当前占的宽度：收起 40，展开 748
     */
    fun contentMargins(
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        leftInset: Int = CONTENT_LEFT
    ): Margins {
        val l = (leftInset - left).coerceAtLeast(0)
        val t = (CONTENT_TOP - top).coerceAtLeast(0)
        val r = ((left + width) - CONTENT_RIGHT).coerceAtLeast(0)
        val b = ((top + height) - CONTENT_BOTTOM).coerceAtLeast(0)
        return Margins(l, t, r, b)
    }

    data class Margins(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        override fun toString() = "l=$left t=$top r=$right b=$bottom"
    }
}
