package com.a07.desktop.navi

/**
 * 高德广播 ICON / NEW_ICON → 语义的唯一权威表。
 *
 * ## 这张表的真值来源（不是猜的，别再动它）
 *
 * 广播里的 ICON/NEW_ICON 整数，**直接就是高德 APK 内 `sou<N>_night` 资源的序号**。
 * 证据链：
 *  1. 车机上的高德 APK（`/tmp/amap.apk`，167MB）用 aapt2 dump 出
 *     `drawable/sou0_night .. sou28_night` 与 `sou50_night .. sou71_night` 共 50 个资源；
 *  2. 把 50 张 PNG 全部解出来逐张目视（见 `/tmp/sou_grid.png`、`/tmp/sou_zoom.png`、
 *     `/tmp/sou_zoom2.png`），得到 N → 图形 → 含义；
 *  3. 两个独立第三方产品（Navi-Link、amap-companion）解析高德广播时都是
 *     `getIdentifier("sou" + icon + "_night", "drawable", pkg)`，与本表同域，
 *     且它们的映射（2=左转 3=右转 8=掉头 9=直行）与 PNG 目视结论一致。
 *
 * ## 历史坑（务必保留这段警告）
 *
 * 早期版本用 `navistate_landback_<id>` 那套 PNG 反推映射，**那是另一个命名空间**
 * （高德自己导航卡片上画的图标组，与广播值无关）。两者在 3、4、5 上碰巧相同，
 * 但在 **8/9/10 上完全相反**：landback_8 是右掉头、而广播 8 是左掉头；
 * landback_9 是掉头、而广播 9 是**直行**。照 landback 表写的结果就是
 * "左转右转都对，一遇到掉头就画成别的箭头甚至不画"——这正是实车反馈的 bug。
 *
 * 另一个坑：0 在广播里是**无转向信息/起点自车图标**，不是"左转"也不是"无导航"。
 * 这里映射成 STRAIGHT 是刻意的视觉兜底（实车直行路段高德长期只发 0，
 * 画一个直行箭头比留白更像话）；真正的空态由 [TurnArrowView.setNone] 表达。
 */
object AmapIcon {

    /**
     * 65/66 的例外（有实车取证，别删）。
     *
     * 50..71 段里，sou50..sou69 是高德自己画的"环岛第 1..10 出口"图，
     * 但第三方产品 amap-companion 在真车上看到 **NEW_ICON=65/66 表示
     * "进入/继续在主路行驶"**，不是环岛第 6 出口。它对此做了显式改写：
     * 65→4（左前方）、66→5（右前方）。
     * 这里只采纳这两个已知例外，其余 50..71 仍按 sou 图语义给环岛。
     */
    private fun normalize(icon: Int): Int = when (icon) {
        65 -> 4
        66 -> 5
        else -> icon
    }

    /** 高德广播 ICON → 转向形状 */
    fun shape(rawIcon: Int): TurnArrowView.Shape = shapeOf(normalize(rawIcon))

    private fun shapeOf(icon: Int): TurnArrowView.Shape = when (icon) {
        0 -> TurnArrowView.Shape.STRAIGHT           // 无转向信息 / 起点（视觉兜底为直行）
        1 -> TurnArrowView.Shape.STRAIGHT           // sou 无此资源，保守按直行
        2 -> TurnArrowView.Shape.LEFT               // ↰ 左转
        3 -> TurnArrowView.Shape.RIGHT              // ↱ 右转
        4 -> TurnArrowView.Shape.SLIGHT_LEFT        // ↖ 左前方
        5 -> TurnArrowView.Shape.SLIGHT_RIGHT       // ↗ 右前方
        6 -> TurnArrowView.Shape.LEFT               // 左转（急/进岔路变体）
        7 -> TurnArrowView.Shape.RIGHT              // 右转（急/进岔路变体）
        8 -> TurnArrowView.Shape.UTURN_LEFT         // ⤺ **掉头（左掉头）** ← 实车 bug 点
        9 -> TurnArrowView.Shape.STRAIGHT           // ↑ 直行
        10 -> TurnArrowView.Shape.ARRIVE            // 目的地 / 终点 pin
        13, 14 -> TurnArrowView.Shape.STRAIGHT      // 服务区（P/咖啡、休息区）
        15 -> TurnArrowView.Shape.ARRIVE            // 终点（格子旗）
        16 -> TurnArrowView.Shape.STRAIGHT          // 隧道
        19 -> TurnArrowView.Shape.UTURN_RIGHT       // ⤻ 右掉头
        20 -> TurnArrowView.Shape.STRAIGHT          // 直行（虚线，可变车道前）
        11, 12, 17, 18 -> TurnArrowView.Shape.ROUNDABOUT   // 进/出环岛
        in 21..28 -> TurnArrowView.Shape.ROUNDABOUT        // 环岛各出口
        in 50..59 -> TurnArrowView.Shape.ROUNDABOUT        // 右环岛 出口 1..10
        in 60..69 -> TurnArrowView.Shape.ROUNDABOUT        // 左环岛 出口 1..10
        70 -> TurnArrowView.Shape.MERGE_RIGHT       // 匝道/靠右汇入
        71 -> TurnArrowView.Shape.MERGE_LEFT        // 匝道/靠左汇入
        // 未覆盖编码一律按直行兜底。
        // 注意：这里**不能**再回头调 HudBridge.mapTurnIcon —— 2026-12-08 改成
        // HudBridge.mapTurnIcon = turnIdOf(AmapIcon.shape())，反向调用会无限递归。
        else -> TurnArrowView.Shape.STRAIGHT
    }

    /** 高德 ICON → 语音播报用语（TTS / 文案） */
    fun text(rawIcon: Int): String = textOf(normalize(rawIcon))

    private fun textOf(icon: Int): String = when (icon) {
        0 -> "直行"
        1 -> "直行"
        2 -> "左转"
        3 -> "右转"
        4 -> "左前方行驶"
        5 -> "右前方行驶"
        6 -> "左转"
        7 -> "右转"
        8 -> "掉头"
        9 -> "直行"
        10 -> "到达目的地"
        13, 14 -> "服务区"
        15 -> "到达目的地"
        16 -> "进入隧道"
        19 -> "向右掉头"
        20 -> "直行"
        11, 12, 17, 18 -> "进入环岛"
        21, 22, 23, 24, 25, 26, 27, 28 -> "环岛行驶"
        in 50..59 -> "环岛第" + (icon - 49) + "出口"
        in 60..69 -> "环岛第" + (icon - 59) + "出口"
        70 -> "靠右行驶"
        71 -> "靠左行驶"
        else -> textOfShape(shapeOf(icon))
    }

    /** Shape 级的兜底文案。与 [shapeOf] 同源，不再经 HudBridge 中转（避免循环依赖）。 */
    private fun textOfShape(s: TurnArrowView.Shape): String = when (s) {
        TurnArrowView.Shape.NONE -> "继续直行"
        TurnArrowView.Shape.STRAIGHT -> "直行"
        TurnArrowView.Shape.LEFT -> "左转"
        TurnArrowView.Shape.RIGHT -> "右转"
        TurnArrowView.Shape.SLIGHT_LEFT -> "靠左行驶"
        TurnArrowView.Shape.SLIGHT_RIGHT -> "靠右行驶"
        TurnArrowView.Shape.UTURN_LEFT, TurnArrowView.Shape.UTURN_RIGHT -> "掉头"
        TurnArrowView.Shape.MERGE_LEFT -> "靠左汇入"
        TurnArrowView.Shape.MERGE_RIGHT -> "靠右汇入"
        TurnArrowView.Shape.ROUNDABOUT -> "进入环岛"
        TurnArrowView.Shape.ARRIVE -> "到达目的地"
    }

    /** 高德 ICON → 桌面导航卡上的 unicode 字形（卡片空间小，用字符比自绘轻） */
    fun glyph(rawIcon: Int): String = glyphOf(normalize(rawIcon))

    private fun glyphOf(icon: Int): String = when (icon) {
        0, 1 -> "↑"
        2, 6 -> "↰"
        3, 7 -> "↱"
        4 -> "↖"
        5 -> "↗"
        8 -> "⤺"
        9 -> "↑"
        10, 15 -> "⚑"
        13, 14 -> "Ⓟ"
        16 -> "↥"
        19 -> "⤻"
        20 -> "↑"
        in 50..59, in 60..69, in 21..28, 11, 12, 17, 18 -> "⟳"
        70 -> "↗"
        71 -> "↖"
        else -> glyphOfShape(shapeOf(icon))
    }

    /** Shape 级的兜底字形。同样不经 HudBridge，避免循环依赖。 */
    private fun glyphOfShape(s: TurnArrowView.Shape): String = when (s) {
        TurnArrowView.Shape.NONE -> ""
        TurnArrowView.Shape.STRAIGHT -> "↑"
        TurnArrowView.Shape.LEFT -> "↰"
        TurnArrowView.Shape.RIGHT -> "↱"
        TurnArrowView.Shape.SLIGHT_LEFT -> "↖"
        TurnArrowView.Shape.SLIGHT_RIGHT -> "↗"
        TurnArrowView.Shape.UTURN_LEFT, TurnArrowView.Shape.UTURN_RIGHT -> "⤺"
        TurnArrowView.Shape.MERGE_LEFT -> "↖"
        TurnArrowView.Shape.MERGE_RIGHT -> "↗"
        TurnArrowView.Shape.ROUNDABOUT -> "⟳"
        TurnArrowView.Shape.ARRIVE -> "⚑"
    }
}
