package com.a07.desktop.navi

import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.a07.desktop.core.LogDump

/**
 * HUD 投送桥。
 *
 * 链路：ServiceManager.getService("dpc_service") → IDpc.getDPCService("hud_interactive")
 *      → IHudInteractiveInterface → sendNavTurnInfo / setNavRemainInfo
 *
 * 实测（C236 车机，user 10，普通第三方应用）：
 *  - dpc_service 是 `com.omosoft.dpcmanager.binder.IDpc`，子服务工厂方法是 transaction code 12
 *  - hud_interactive 是 `...hudinteractive.binder.service.IHudInteractiveInterface`
 *  - 所有 send/set 方法都必须 reply=null + FLAG_ONEWAY，否则会卡住
 *  - onTransact 没有权限检查，普通 App 可直接调用
 */
object HudBridge {

    private const val TAG = "A07Hud"
    private const val DESCRIPTOR = "com.omosoft.dpcmanager.hudinteractive.binder.service.IHudInteractiveInterface"
    private const val IDPC_DESCRIPTOR = "com.omosoft.dpcmanager.binder.IDpc"

    // ---- transaction codes（由 Stub$Proxy 反汇编确认） ----
    private const val T_SET_HUD_SWITCH = 2
    private const val T_SET_HUD_DISPLAY_NAV = 20
    private const val T_SET_HUD_DISPLAY_MINIMAP = 26
    private const val T_SEND_NAV_TURN_INFO = 30
    private const val T_SEND_NAV_RUNNING_STATUS = 32
    private const val T_SET_HUD_DISPLAY_TBT = 37
    private const val T_SET_NAV_REMAIN_INFO = 45
    // 歌词相关的三个事务码（24 setHUDDisplayLyric / 25 getHUDDisplayLyricState
    // / 59 setCurrentMediaLyrics）在 2026-12-08 夜间版已随 HUD 歌词功能一并移除
    // （用户要求：HUD 只保留导航）。勿再启用。

    @Volatile
    private var hud: IBinder? = null
    @Volatile
    var available = false
        private set

    /** 上一次发送的内容，用于去重（TBT 在导航中高频刷新，避免刷爆 binder） */
    private var lastIcon = -1
    private var lastSegDis = -1
    private var lastRemainDis = -1
    private var lastRemainTime = -1
    private var lastActive = false

    /** 连接 dpc_service，成功返回 true */
    fun connect(): Boolean {
        if (hud != null) return true
        runCatching {
            val sm = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String::class.java)
                .invoke(null, "dpc_service") as? IBinder ?: run {
                LogDump.add(TAG, "dpc_service 不可用")
                return false
            }
            val d = Parcel.obtain()
            val r = Parcel.obtain()
            val sub: IBinder? = try {
                d.writeInterfaceToken(IDPC_DESCRIPTOR)
                d.writeString("hud_interactive")
                sm.transact(12, d, r, 0)
                r.readException()
                r.readStrongBinder()
            } finally {
                d.recycle(); r.recycle()
            }
            if (sub == null) {
                LogDump.add(TAG, "hud_interactive 不可用")
                return false
            }
            hud = sub
            available = true
            LogDump.add(TAG, "HUD 接口已连接 desc=${runCatching { sub.interfaceDescriptor }.getOrNull()}")
            return true
        }.onFailure { LogDump.add(TAG, "HUD 连接失败: $it") }
        return false
    }

    /** oneway 发 int 参数 */
    private fun ow(code: Int, vararg ints: Int): Boolean {
        val h = hud ?: return false
        val p = Parcel.obtain()
        return try {
            p.writeInterfaceToken(DESCRIPTOR)
            for (v in ints) p.writeInt(v)
            h.transact(code, p, null, android.os.IBinder.FLAG_ONEWAY)
        } catch (e: Throwable) {
            LogDump.add(TAG, "ow($code) 失败: $e"); false
        } finally { p.recycle() }
    }

    /** 打开 HUD 的 TBT 显示开关 */
    fun enableTbt() {
        if (!connect()) return
        LogDump.add(
            TAG, "开启 TBT 开关: sw=${ow(T_SET_HUD_SWITCH, 1)}" +
                " tbt=${ow(T_SET_HUD_DISPLAY_TBT, 1)}" +
                " nav=${ow(T_SET_HUD_DISPLAY_NAV, 1)}"
        )
    }

    fun disableTbt() {
        if (hud == null) return
        ow(T_SET_HUD_DISPLAY_TBT, 0)
    }

    /**
     * 调试用：绕过 NaviBridge 直接发一次转向，用来逐个标定 HUD 的 turnId 语义。
     * turnId 语义见 [turnIdOf]：23=左掉头（2026-12-08 实车 TurnInfo 日志锚定），
     * 其余按 shape 等价类。HUD 端最终画成什么箭头仍以实车肉眼为准。
     *
     * 用法：
     *   adb shell am broadcast -n com.dt.huihan/com.a07.desktop.DebugReceiver \
     *     -a com.a07.desktop.DEBUG --es op hud --ei turn 19 --ei dist 300
     *   扫全表：
     *   for t in $(seq 0 83); do adb shell am broadcast -n com.dt.huihan/com.a07.desktop.DebugReceiver \
     *     -a com.a07.desktop.DEBUG --es op hud --ei turn $t --ei dist 300; sleep 3; done
     *
     * 注意：调用前必须先 enableTbt()（push 里 active=true 时会自动调），
     * 否则 HUD 的 TBT 区是关的，发了也看不见。
     */
    fun debugSendTurn(turnId: Int, distance: Int) {
        if (!available && !connect()) {
            LogDump.add(TAG, "debugSendTurn 失败：HUD 未连接")
            return
        }
        enableTbt()
        ow(T_SEND_NAV_TURN_INFO, turnId, distance)
        LogDump.add(TAG, "debug 发送转向 turnId=$turnId dist=${distance}m")
    }

    // ================= 歌词（已移除） =================
    //
    // 2026-12-08：用户明确要求最新版**去掉 HUD 歌词功能**，这里原本的
    //   setHUDDisplayLyric(24) / getHUDDisplayLyricState(25) / setCurrentMediaLyrics(59)
    // 三个事务封装、IStateListener 回调、LYRIC_* 常量与 lyricSwitchOn 状态全部删除。
    // HUD 现在只画导航（转向箭头 / 距离 / 路名 / 剩余里程与时间），由
    // [com.a07.desktop.navi.HudPresentation] 自己挂 Presentation 绘制。
    //
    // 如果将来要恢复，反汇编结论仍有效：歌词正文走 59 → CURRENTMEDIA_LYRICS
    // protobuf → msgId 0x68 → ISC 通道 9；开关走 24 → HU_DISPLAYLYRIC → 0x6a。
    // 但车机实测 HUD 端收不到 59 的内容，真恢复应继续走自绘那条路。

    /**
     * 推送一次导航状态到 HUD。
     * @param st NaviBridge 的状态
     */
    fun push(st: NaviState) {
        if (!available && !connect()) return

        if (st.active != lastActive) {
            lastActive = st.active
            // eNaviRunStatus: INVALID=0 APP_NOT_OPEN=1 CRUISE=2 NAVIGATION_ON=3 SIMULATING=4
            // 原厂传 1 会被 HUD 当成"导航App没开"→ 导航/TBT 区不显示，必须传 3
            ow(T_SEND_NAV_RUNNING_STATUS, if (st.active) 3 else 0)
            if (st.active) enableTbt()
            LogDump.add(TAG, if (st.active) "导航开始 → HUD" else "导航结束 → HUD")
        }
        if (!st.active) return

        // 转向图标 + 到下一个路口的距离
        val segDis = st.segDis ?: -1
        if (st.icon != lastIcon || segDis != lastSegDis) {
            lastIcon = st.icon
            lastSegDis = segDis
            val id1 = mapTurnIcon(st.icon)
            if (id1 >= 0 && segDis >= 0) {
                ow(T_SEND_NAV_TURN_INFO, id1, segDis)
                LogDump.add(TAG, "HUD 转向 icon=${st.icon}→$id1 dist=${segDis}m")
            }
        }

        // 剩余里程 / 剩余时间 / 预计到达
        val rd = st.routeDis ?: -1
        val rt = st.routeTime ?: -1
        if (rd != lastRemainDis || rt != lastRemainTime) {
            lastRemainDis = rd
            lastRemainTime = rt
            if (rd >= 0 || rt >= 0) {
                val arrive = (System.currentTimeMillis() / 1000L + (rt.coerceAtLeast(0))).toInt()
                ow(T_SET_NAV_REMAIN_INFO, rd.coerceAtLeast(0), rt.coerceAtLeast(0), arrive)
                LogDump.add(TAG, "HUD 剩余 ${rd}m / ${rt}s")
            }
        }
    }

    /**
     * 高德广播 ICON/NEW_ICON -> HUD turnId。
     *
     * ## 2026-12-08 实车取证推翻旧结论
     *
     * 旧版本以为"高德 icon 编码与车机 TurnIcon 同域，可直接套用原厂 p7.a.a(I)I 跳表"，
     * 于是把高德 icon 原值直接丢进那张 106 项跳表。**这是错的**：两套编码域完全不同。
     * 反例（实车 20:54 掉头时抓的原厂日志）：
     *   `Double-NavigateProxy: send TurnInfo 23 94` + 同一秒 TTS"请在适当位置掉头"
     *   ⇒ 原厂 turnId 23 = 左掉头；而高德 icon 23 是"环岛行驶"。
     * 旧表把高德 8（掉头）查成 16（直行），把高德 4（左前方）查成 23（掉头），
     * 19 项抽样错 16 项——HUD 箭头长期不对就是这里。
     *
     * ## 现在的做法
     *
     * 先经 [AmapIcon.shape] 把高德 icon 归一成 [TurnArrowView.Shape]（唯一真值表，
     * 由高德 APK 的 sou<N>_night 资源实解 + 实车 TTS 校验得出），再由 Shape 查
     * 原厂 turnId。分层后两套编码域彻底解耦，任一侧改编码都不会串。
     *
     * turnId 侧语义由实车日志锚定：23=左掉头（20:54:11 掉头段实测），
     * 其余按原厂跳表在 shape 域上的等价类取值。
     */
    fun mapTurnIcon(amapIcon: Int): Int = turnIdOf(AmapIcon.shape(amapIcon))

    /** [TurnArrowView.Shape] -> HUD turnId。 */
    fun turnIdOf(shape: TurnArrowView.Shape): Int = when (shape) {
        TurnArrowView.Shape.NONE -> 0
        TurnArrowView.Shape.STRAIGHT -> 16
        TurnArrowView.Shape.LEFT -> 19
        TurnArrowView.Shape.RIGHT -> 20
        TurnArrowView.Shape.SLIGHT_LEFT -> 18
        TurnArrowView.Shape.SLIGHT_RIGHT -> 17
        TurnArrowView.Shape.UTURN_LEFT -> 23          // 实车锚定：TurnInfo 23 + TTS 掉头
        TurnArrowView.Shape.UTURN_RIGHT -> 24
        TurnArrowView.Shape.MERGE_LEFT -> 18          // 靠左汇入 == 左前方
        TurnArrowView.Shape.MERGE_RIGHT -> 17         // 靠右汇入 == 右前方
        TurnArrowView.Shape.ROUNDABOUT -> 53          // 进入环岛
        TurnArrowView.Shape.ARRIVE -> 3               // 终点
    }
}
