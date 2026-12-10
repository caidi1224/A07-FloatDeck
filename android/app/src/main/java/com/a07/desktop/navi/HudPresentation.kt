package com.a07.desktop.navi

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.a07.desktop.core.LogDump

/**
 * 我们自己往 HUD 虚拟屏上画的 Presentation。
 *
 * 背景（2026-12-08 实测）：
 *  - display 1 = "VirtualDisplayHud"，1280x800 density 160，FLAG_PRESENTATION，
 *    owner = com.chinatsp.bufferqsurface
 *  - 原厂的 `ARHudPresentation`（WT_Navigation.apk 里的 `m7/a`）只在
 *    wecarnavi 自己 `RouteGuideManager.onStart` 时才 show，我方推的 HUD 消息完全不触发它
 *  - 结果：dpcservice 那头所有开关都回 state=1，但屏上一个字都没有
 *    （`dumpsys window` display 1 stacks=0、SurfaceFlinger queued-frames=0）
 *  - 但我方 Activity 用 `am start --display 1` 能画上去 → 这块屏是可写的
 *
 * 所以：不依赖原厂 Presentation，自己 show 一个。系统给它的窗口类型是
 * TYPE_PRESENTATION(2037)，和原厂一致。
 *
 * 显示时机（2026-12-08 用户改口：HUD 只留导航，歌词功能整体移除）：
 *  - 导航进行中才画；没有导航任务就清空 + 8 秒后收窗口，屏上恢复空白。
 *  - 原厂 `ARHudPresentation` 的歌词区不再由我们接管，也不再推 59/24 号事务。
 */
object HudPresentation {

    private const val TAG = "A07HudPres"
    private const val TARGET_DISPLAY_NAME = "VirtualDisplayHud"
    private const val HIDE_DELAY_MS = 8000L

    @Volatile
    private var pres: HUD? = null

    @Volatile
    var showing = false
        private set

    private var appCtx: Context? = null
    private var arrowView: TurnArrowView? = null
    private var distView: TextView? = null
    private var roadView: TextView? = null
    private var remainView: TextView? = null
    private var lastNavSig = ""

    /** 导航是否进行中（由 NaviBridge 推送驱动） */
    private var navActive = false

    private var idleAt = 0L
    private var hideToken = 0

    /**
     * 传给 Presentation 的 Context 必须是「能取到 window 的」，applicationContext 在
     * 部分机型上会抛 "Unable to add window -- token null is not for an application"。
     */
    fun attach(ctx: Context) {
        appCtx = ctx
    }

    private fun winCtx(): Context? {
        (appCtx as? android.app.Activity)?.let { if (!it.isFinishing) return it }
        com.a07.desktop.DesktopActivity.instance?.let { if (!it.isFinishing) return it }
        return appCtx
    }

    private fun findDisplay(ctx: Context): Display? {
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
        val all = dm.displays ?: return null
        LogDump.add(TAG, "枚举显示器 ${all.size} 个：" + all.joinToString { "#${it.displayId}=${it.name}" })
        all.firstOrNull { it.name == TARGET_DISPLAY_NAME }?.let { return it }
        all.firstOrNull {
            it.displayId != Display.DEFAULT_DISPLAY &&
                (it.flags and Display.FLAG_PRESENTATION) != 0
        }?.let { return it }
        return null
    }

    fun show(): Boolean {
        if (showing && pres != null) return true
        val ctx = winCtx() ?: run {
            LogDump.add(TAG, "show 失败：未 attach")
            return false
        }
        if (ctx is android.app.Activity && ctx.isDestroyed) {
            LogDump.add(TAG, "show 跳过：Activity 已销毁")
            return false
        }
        val display = findDisplay(ctx) ?: run {
            LogDump.add(TAG, "show 失败：找不到 $TARGET_DISPLAY_NAME")
            return false
        }
        return runCatching {
            val p = HUD(ctx, display)
            p.setOnShowListener { LogDump.add(TAG, "HUD Presentation onShow display=${display.displayId}") }
            p.setOnDismissListener { LogDump.add(TAG, "HUD Presentation onDismiss") }
            p.show()
            pres = p
            showing = true
            LogDump.add(TAG, "HUD Presentation 已 show → display=${display.displayId} ${display.name}")
            true
        }.getOrElse { t ->
            LogDump.add(TAG, "show 异常：${t.javaClass.simpleName}: ${t.message}")
            showing = false
            false
        }
    }

    fun hide() {
        runCatching { pres?.dismiss() }
        pres = null
        showing = false
        LogDump.add(TAG, "HUD Presentation 已 dismiss")
    }

    private class HUD(ctx: Context, display: Display) : Presentation(ctx, display) {

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val fl = FrameLayout(context).apply {
                // 透明而不是黑底：这块屏原本是原厂 ARHudPresentation 的地盘，
                // 万一哪天真被 wecarnavi 拉起来，我们不该把它整块盖死。
                setBackgroundColor(Color.TRANSPARENT)
            }
            arrowView = TurnArrowView(context)
            distView = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 46f
                gravity = Gravity.CENTER_VERTICAL
            }
            roadView = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 32f
                gravity = Gravity.CENTER_VERTICAL
            }
            remainView = TextView(context).apply {
                setTextColor(0xFFB8C0C8.toInt())
                textSize = 26f
            }
            val lpArrow = FrameLayout.LayoutParams(200, 200).apply {
                gravity = Gravity.START or Gravity.TOP; leftMargin = 80; topMargin = 120
            }
            val lpDist = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.START or Gravity.TOP; leftMargin = 300; topMargin = 175 }
            val lpRoad = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.START or Gravity.TOP; leftMargin = 300; topMargin = 250 }
            val lpRemain = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.START or Gravity.TOP; leftMargin = 300; topMargin = 300 }
            fl.addView(arrowView, lpArrow)
            fl.addView(distView, lpDist)
            fl.addView(roadView, lpRoad)
            fl.addView(remainView, lpRemain)

            window?.apply {
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            }
            setContentView(fl)
            LogDump.add(TAG, "HUD onCreate view 已就绪")
        }
    }

    // ---------------- 导航 ----------------

    /**
     * 导航状态更新。st.active=false 把导航区清空，随后由 syncVisibility 决定
     * 何时收窗口（8 秒延迟，防止导航状态机短暂抖动导致窗口反复开关）。
     */
    /**
     * 调试钉住：打开后 render() 直接丢弃外部推送，只接受 debugRender 的数据。
     * 用途：实车导航在跑的时候，真实推送每秒几十条会立刻覆盖掉手发的测试 icon，
     * 导致"点一次广播只闪一帧、抓图抓不到"。钉住后 adb 发的值能稳稳停在屏上。
     */
    private var navHold = false
    private var heldState: NaviState? = null

    fun setNavHold(on: Boolean) {
        navHold = on
        if (!on) heldState = null
        LogDump.add(TAG, "navHold=$on")
    }

    fun debugRender(st: NaviState) {
        heldState = st
        navHold = true
        renderInternal(st)
    }

    fun render(st: NaviState) {
        if (navHold) {
            heldState?.let { renderInternal(it) }
            return
        }
        renderInternal(st)
    }

    private fun renderInternal(st: NaviState) {
        navActive = st.active
        if (!st.active) {
            runCatching { clearNav() }
            syncVisibility()
            return
        }
        if (!ensureShown()) return
        val a = arrowView ?: return
        val d = distView ?: return
        val r = roadView ?: return
        val rm = remainView ?: return

        val dist = st.segDis?.takeIf { it > 0 }?.let {
            if (it >= 1000) "%.1f km".format(it / 1000.0) else "$it m"
        } ?: ""
        val road = st.nextRoad ?: st.curRoad ?: ""
        val remain = buildString {
            st.routeDis?.takeIf { it > 0 }?.let { append(if (it >= 1000) "剩 %.1f km".format(it / 1000.0) else "剩 $it m") }
            st.routeTime?.takeIf { it > 0 }?.let {
                if (isNotEmpty()) append("  ")
                append("约 ${it / 60} 分钟")
            }
        }
        // 三项全空 = 这一帧没有任何可显示的导航信息（巡航空壳包 / 刚到达的归零包），
        // 不能画成空白帧挂在 HUD 上，直接按空闲处理。
        //
        // 2026-12-08 追加（实车「巡航时 HUD 显示 0 米 1 分钟」）：
        // 只判"三项全空"不够。巡航态高德会发真实当前路名（如「徐乡路」）但距离全 0，
        // 此时 dist="" remain="" road="徐乡路"，不是全空 → 会画出「箭头 + 徐乡路 + 空距离」，
        // 用户看到的就是一条没有意义的导航条。
        // 导航条的本体是**距离**，没有距离说明没有导航任务，只有一个当前路名而已。
        // 所以判据改成：dist 与 remain 同时为空 → 不画（哪怕有路名）。
        val hasDistance = dist.isNotEmpty() || remain.isNotEmpty()
        if (!hasDistance) {
            clearNav()
            navActive = false
            syncVisibility()
            return
        }
        val sig = "${st.icon}|$dist|$road|$remain"
        if (sig == lastNavSig) return
        lastNavSig = sig
        a.setIcon(st.icon)
        d.text = dist
        r.text = road
        rm.text = remain
        LogDump.add(TAG, "HUD 导航 $sig")
    }

    private fun clearNav() {
        if (lastNavSig == "idle") return
        lastNavSig = "idle"
        arrowView?.setNone()
        distView?.text = ""
        roadView?.text = ""
        remainView?.text = ""
        LogDump.add(TAG, "HUD 清空导航区")
    }

    // ---------------- 显隐 ----------------

    private fun ensureShown(): Boolean = showing || show()

    /**
     * 导航不需要了就收窗口。
     * idleAt 只在"刚转为空闲"时记一次：NaviBridge 的 watchdog 每 15s 会补推一次
     * active=false，每帧都刷新 idleAt 的话收起计时永远走不完。
     */
    private fun syncVisibility() {
        if (navActive) {
            idleAt = 0L
            return
        }
        if (!showing) return
        if (idleAt == 0L) idleAt = System.currentTimeMillis()
        val my = ++hideToken
        Handler(Looper.getMainLooper()).postDelayed({
            if (my == hideToken && !navActive &&
                idleAt > 0 && System.currentTimeMillis() - idleAt >= HIDE_DELAY_MS
            ) {
                hide()
            }
        }, HIDE_DELAY_MS)
    }
}
