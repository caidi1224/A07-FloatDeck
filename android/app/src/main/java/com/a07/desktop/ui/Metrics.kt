package com.a07.desktop.ui

/** 统一的视觉尺寸，避免各处圆角/间距各写一份 */
object Metrics {
    /** 卡片圆角：窗口、封面、内容裁切都用这一个值 */
    const val CARD_RADIUS = 30f

    /**
     * 卡片在 SlotView 里的内缩：卡片实际绘制区距 View 边缘 4px，
     * 这 4px 留给投影。
     *
     * 这个值以前三处各写一份（SlotView.INSET、DesktopRootView.CARD_INSET、
     * CornerMask.CARD_INSET），浮窗几何又忘了扣它，结果高德地图比卡片多铺
     * 4px，四条直边全被地图盖住、描边看不见，下边还多出一截。统一到这里。
     */
    const val CARD_INSET = 4f
}
