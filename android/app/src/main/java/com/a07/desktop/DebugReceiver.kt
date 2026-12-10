package com.a07.desktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.a07.desktop.core.LauncherPanel
import com.a07.desktop.core.LogDump

/**
 * 调试用广播入口，方便用 adb 直接驱动，不用手点。
 *
 *   adb shell am broadcast -a com.a07.desktop.DEBUG --es op dock_on
 *   adb shell am broadcast -a com.a07.desktop.DEBUG --es op dock_off
 *   adb shell am broadcast -a com.a07.desktop.DEBUG --es op query
 *   adb shell am broadcast -a com.a07.desktop.DEBUG --es op screen_type --ei value 1
 *
 * 结果全部写 logcat，tag 为 A07Dock。
 */
class DebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val op = intent.getStringExtra("op") ?: "query"
        val value = intent.getIntExtra("value", 0)
        LogDump.init(context)
        LogDump.add("A07Dock", "广播 op=$op value=$value")

        // 桌面隐藏/恢复的调试入口（多指手势在车机上不好自动注入）
        //   adb shell am broadcast -a com.a07.desktop.DEBUG --es op hide
        //   adb shell am broadcast -a com.a07.desktop.DEBUG --es op unhide
        if (op == "hide" || op == "unhide") {
            val a = DesktopActivity.instance
            if (a == null) {
                LogDump.add("A07Dock", "桌面未在前台，忽略 op=$op")
            } else {
                a.debugSetHidden(op == "hide")
                LogDump.add("A07Dock", "已执行 op=$op")
            }
            return
        }

        // 语音播报调试入口（验证音频通道用）：
        //   adb shell am broadcast -a com.a07.desktop.DEBUG --es op speak --es text "前方三百米左转"
        if (op == "speak") {
            val t = intent.getStringExtra("text") ?: "前方三百米，左转"
            com.a07.desktop.navi.NaviVoice.speak(t)
            LogDump.add("A07Voice", "debug speak: $t")
            return
        }

        // HUD 转向标定入口（连上车机后用，逐个试 turnId 看 HUD 出什么箭头）：
        //   adb shell am broadcast -n com.dt.huihan/com.a07.desktop.DebugReceiver \
        //     -a com.a07.desktop.DEBUG --es op hud --ei turn 19 --ei dist 300
        // 说明：turn 是本项目 mapTurnIcon 的**输出**（HUD turnId），不是高德 icon。
        // 想扫全表就写个循环：
        //   for t in $(seq 0 83); do adb shell am broadcast -n ... --es op hud --ei turn $t --ei dist 300; sleep 3; done
        if (op == "hud") {
            val turn = intent.getIntExtra("turn", -1)
            val dist = intent.getIntExtra("dist", 300)
            if (turn < 0) {
                LogDump.add("A07Hud", "debug hud 缺少 --ei turn")
                return
            }
            com.a07.desktop.navi.HudBridge.debugSendTurn(turn, dist)
            LogDump.add("A07Hud", "debug hud turn=$turn dist=${dist}m")
            return
        }

        // 自己画的 HUD Presentation 调试入口：
        //   adb shell am broadcast -n com.dt.huihan/com.a07.desktop.DebugReceiver \
        //     -a com.a07.desktop.DEBUG --es op hudpres --es act show|hide
        //   adb shell am broadcast -n ... --a com.a07.desktop.DEBUG --es op hudpres \
        //     --es act test --ei turn 20 --ei dist 226
        if (op == "hudpres") {
            val act = intent.getStringExtra("act") ?: "show"
            LogDump.add("A07HudPres", "debug op=hudpres act=$act")
            com.a07.desktop.navi.HudPresentation.attach(context.applicationContext)
            when (act) {
                "show" -> LogDump.add("A07HudPres", "显示结果=" + com.a07.desktop.navi.HudPresentation.show())
                "hide" -> com.a07.desktop.navi.HudPresentation.hide()
                "test" -> {
                    if (!com.a07.desktop.navi.HudPresentation.show()) return
                    val turn = intent.getIntExtra("turn", 20)
                    val dist = intent.getIntExtra("dist", 226)
                    // 钉住，防真实导航推送覆盖（实车导航在跑时每秒几十条）
                    com.a07.desktop.navi.HudPresentation.debugRender(
                        com.a07.desktop.navi.NaviState(
                            active = true, icon = turn, segDis = dist,
                            routeDis = 3012, routeTime = 510,
                            nextRoad = "测试路"
                        )
                    )
                }
                // 扫描模式：按给定 id 列表逐个渲染并间隔抓图无法在 receiver 里做，
                // 这里只提供"钉住/解除"两个开关，扫描循环由 adb 侧驱动。
                //   --es act hold     钉住当前画面（之后 test 才生效）
                //   --es act release  解除钉住，回到真实推送
                "hold" -> com.a07.desktop.navi.HudPresentation.setNavHold(true)
                "release" -> com.a07.desktop.navi.HudPresentation.setNavHold(false)
                "idle" -> {
                    if (!com.a07.desktop.navi.HudPresentation.show()) return
                    com.a07.desktop.navi.HudPresentation.render(com.a07.desktop.navi.NaviState())
                }
                // 歌词相关的 act（lyric / lyricoff）已随 HUD 歌词功能移除
            }
            return
        }

        // 全屏状态调试入口：adb shell am broadcast -a com.a07.desktop.DEBUG --es op fs --ei value 1|2|0
        if (op == "fs") {
            val a = DesktopActivity.instance
            if (a == null) {
                LogDump.add("A07Dock", "桌面未在前台，忽略 op=fs")
            } else {
                a.debugForceState(value, intent.getBooleanExtra("lyrics", false))
                LogDump.add("A07Dock", "已执行 op=fs value=$value")
            }
            return
        }

        val panel = LauncherPanel(context.applicationContext)
        panel.onStateChanged = { connected ->
            LogDump.add("A07Dock", "回调 connected=$connected")
            if (connected) {
                when (op) {
                    "dock_on" -> report(panel, "设置 dock=on", panel.setDockBarShown(true))
                    "dock_off" -> report(panel, "设置 dock=off", panel.setDockBarShown(false))
                    "screen_type" -> report(panel, "设置 screenType=$value", panel.setScreenShowType(value))
                    "screen_type_get" -> LogDump.add(
                        "A07Dock", "screenShowType=${panel.getScreenShowType()}"
                    )
                    else -> LogDump.add("A07Dock", "当前 dockBarShown=${panel.isDockBarShown()}")
                }
                panel.unbind()
            }
        }
        panel.bind()
    }

    private fun report(panel: LauncherPanel, what: String, result: Boolean?) {
        LogDump.add("A07Dock", "$what -> $result，回读 dockBarShown=${panel.isDockBarShown()}")
    }
}
