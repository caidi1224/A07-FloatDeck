package com.a07.desktop.navi

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 控制开天版高德车机版（com.autonavi.amapautp）的「悬浮地图」。
 *
 * 原理（反编译确认，2026-12-06）：
 *   开天版插件 floatapp.ApplicationInitialization.init() 里动态注册了 ControlReceiver，
 *   监听三个 action：com.autonavi.plus.showmap / closemap / offset。
 *   showmap 带 x / y / w / h 四个 int extra：
 *     rect.left = x, rect.top = y, rect.right = w, rect.bottom = h
 *     → 窗口宽 = w - x，高 = h - y。**w/h 是右下角坐标，不是宽高。**
 *
 * 时序约束（很重要）：
 *   LifecycleCallbacks.onActivityStarted(MainMapActivity) → canShowOther=false + hideMap()
 *   LifecycleCallbacks.onActivityPaused (MainMapActivity) → canShowOther=true
 *   → 高德主界面在前台时发 showmap 无效；必须先让高德退到后台（按 Home 或切到我们桌面）。
 *
 * 权限：com.autonavi.amapautp 需要 SYSTEM_ALERT_WINDOW
 *   （adb shell appops set com.autonavi.amapautp SYSTEM_ALERT_WINDOW allow）
 */
object FloatWin {
    private const val TAG = "A07Float"

    /** 兜底包名（开天版）：只有在运行时探测不到任何目标时才用 */
    const val PKG = "com.autonavi.amapautp"

    /** 高德车机版主界面 Activity（各版本同名，不用动态探测） */
    const val MAIN = "com.autonavi.auto.MainMapActivity"

    /**
     * 当前实际要控制的包名。
     *
     * 原来是写死 [PKG] 的，2026-12-07 改成运行时解析（见 [NavTarget]）：
     * 用户可以在设置页里绑定任意一个带 floatapp 插件的导航应用，
     * 高德升级换包名、或者换装官方车机版都不会把我们打死。
     * 没绑定就自动挑一个（优先挑同时支持悬浮地图和导航广播的）。
     */
    private fun targetPkg(ctx: Context): String =
        NavTarget.resolve(ctx)?.takeIf { it.hasFloat }?.pkg ?: PKG

    private const val ACTION_SHOW = "com.autonavi.plus.showmap"
    private const val ACTION_CLOSE = "com.autonavi.plus.closemap"

    /** 最近一次下发的窗口矩形（左上 x/y + 宽高 w/h，已换算） */
    var lastX = -1
        private set
    var lastY = -1
        private set
    var lastW = -1
        private set
    var lastH = -1
        private set

    /** 最近一次下发的右下角坐标（原始 extra 值，用于去重） */
    private var lastRight = -1
    private var lastBottom = -1

    /**
     * 已缩成 1x1 隐藏态。
     *
     * **不能用 closemap 来隐藏**（2026-12-06 实机验证）：
     * 开天版收到 closemap 后会把 hideMap 的 canShowOther 置 false，
     * 之后再发 showmap 全部被丢弃，浮窗永远回不来（只能让 MainMapActivity
     * 重跑一次 onActivityStarted→onActivityPaused 才解）。
     * 而 showmap 给 0,0,1,1 只是把窗口缩成一个点，生命周期状态完全不动，
     * 恢复时发回正常几何即可立刻显形。
     */
    private var hidden = false

    fun hasFrame(): Boolean = lastW > 0 && lastH > 0

    /**
     * 下发浮窗几何（整屏像素，原点为屏幕左上角）。
     * @param x 左上角 X
     * @param y 左上角 Y
     * @param w 窗口宽（内部换算成右下角坐标 w = x + right）
     * @param h 窗口高
     */
    fun apply(ctx: Context, x: Int, y: Int, w: Int, h: Int): Boolean {
        if (w < 120 || h < 100) {
            Log.w(TAG, "尺寸过小，忽略 ${w}x$h")
            return false
        }
        val right = x + w
        val bottom = y + h
        // 隐藏态（1x1）不参与去重：这个分数上没有意义的"当前几何"，
        // 恢复时必须无条件重发一次，否则窗口留在 1x1 那个点上。
        if (!hidden && right == lastRight && bottom == lastBottom && x == lastX && y == lastY) {
            return true
        }
        val ok = sendShow(ctx, x, y, right, bottom)
        if (ok) {
            if (hidden) Log.i(TAG, "从 1x1 隐藏态恢复")
            hidden = false
            lastX = x; lastY = y; lastW = w; lastH = h
            lastRight = right; lastBottom = bottom
        }
        Log.i(TAG, "apply x=$x y=$y ${w}x$h -> right=$right bottom=$bottom ok=$ok")
        return ok
    }

    private fun sendShow(ctx: Context, x: Int, y: Int, right: Int, bottom: Int): Boolean {
        return try {
            val i = Intent(ACTION_SHOW).apply {
                setPackage(targetPkg(ctx))
                putExtra("x", x)
                putExtra("y", y)
                putExtra("w", right)
                putExtra("h", bottom)
            }
            ctx.sendBroadcast(i)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "showmap 发送失败: $e")
            false
        }
    }

    /**
     * 只拉浮窗、不换几何（沿用上次高德自己记住的矩形）。
     *
     * **必须先清掉 hidden 标记**（2026-12-07 实车复现的 bug）：
     * 双指下滑隐藏 → 上滑恢复 → 再下滑隐藏，第二次浮窗挂在屏上不消失。
     * 原因是恢复时走的是本方法，它绕过 [apply] 直接发 showmap，
     * 于是 hidden 还是 true；下次 [shrink] 一进来就 `if (hidden) return`
     * 早退了，1x1 那个 showmap 压根没发出去。
     *
     * 顺带把几何脏标记也打上，让后续 [apply] 不再被去重挡掉。
     */
    fun show(ctx: Context) {
        if (hidden) Log.i(TAG, "从 1x1 隐藏态恢复（show 路径）")
        hidden = false
        lastRight = -1
        lastBottom = -1
        val x = if (lastX >= 0) lastX else 48
        val y = if (lastY >= 0) lastY else 180
        val w = if (lastW > 0) lastW else 767
        val h = if (lastH > 0) lastH else 1324
        sendShow(ctx, x, y, x + w, y + h)
    }

    /**
     * 缩成 1x1 隐藏（可恢复）。
     *
     * 与 [hide] 的区别：不破坏高德的生命周期状态，随时能再显形。
     * 媒体全屏 / 歌词全屏 / 卡片不在屏上时用这个。
     */
    fun shrink(ctx: Context) {
        // 只认"真的已经缩成 1x1"才早退：lastRight 是缩小的判据。
        // 光看 hidden 不够——恢复走 [show] 时若漏清标记，会给下一次 shrink
        // 留下一颗死雷（第二次隐藏浮窗不消失，实车复现过）。
        if (hidden && lastRight == 1 && lastBottom == 1) return
        // 先把几何脏标记打上：恢复时 apply() 才会真的重发一次
        lastRight = 1
        lastBottom = 1
        hidden = true
        runCatching { sendShow(ctx, 0, 0, 1, 1) }
            .onFailure { Log.e(TAG, "shrink 失败: $it") }
        Log.i(TAG, "shrink 1x1 隐藏（保留可恢复状态）")
    }

    /** 是否处于 1x1 隐藏态 */
    fun isHidden(): Boolean = hidden

    /**
     * 强制重新下发一次当前几何（跳过去重缓存）。
     *
     * 用于「外部界面退出后浮窗该回来却没回来」的场景：
     * 360 全景、应用列表、系统弹窗这类全屏 Surface 抢过焦点之后，
     * 高德那边可能把 canShowOther 打回 false，单次 showmap 会被静默丢弃。
     * 这里不看 lastRight/lastBottom，无条件发一次，配合外部看门狗重试即可自愈。
     */
    fun reassert(ctx: Context) {
        if (hidden) return
        if (lastW <= 0 || lastH <= 0) return
        sendShow(ctx, lastX, lastY, lastRight, lastBottom)
    }

    /** 收起悬浮地图（会让高德锁死 canShowOther，恢复必须走 ensure 流程） */
    fun hide(ctx: Context) {
        runCatching {
            ctx.sendBroadcast(Intent(ACTION_CLOSE).apply { setPackage(targetPkg(ctx)) })
            lastRight = -1
            lastBottom = -1
            hidden = true
        }.onFailure { Log.e(TAG, "closemap 发送失败: $it") }
    }

    /** 打开高德主界面（用户点入口条时） */
    fun launch(ctx: Context): Boolean = runCatching {
        val i = Intent().apply {
            setClassName(targetPkg(ctx), MAIN)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        ctx.startActivity(i)
        true
    }.getOrElse {
        Log.e(TAG, "launch 失败: $it")
        false
    }

    /** 目标导航应用是否装着 */
    fun installed(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(targetPkg(ctx), 0) != null
    }.getOrDefault(false)
}
