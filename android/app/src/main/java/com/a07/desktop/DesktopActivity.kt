package com.a07.desktop

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.view.MotionEvent
import android.graphics.drawable.GradientDrawable
import android.media.session.MediaController
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import com.a07.desktop.core.LauncherPanel
import com.a07.desktop.core.WallpaperLoader
import com.a07.desktop.core.Wallpapers
import com.a07.desktop.core.LayoutSpec
import com.a07.desktop.media.LyricsFetcher
import com.a07.desktop.media.MediaCardView
import com.a07.desktop.media.MediaListenerService
import com.a07.desktop.core.LogDump
import com.a07.desktop.navi.CornerMask
import com.a07.desktop.navi.FloatWin
import com.a07.desktop.ui.DesktopRootView

/**
 * 全屏容器 + 两块等宽卡片。空调栏用原厂的，不接管。
 *
 * 布局基准见 LayoutSpec：内容区默认 [40,160]-[2536,1440]。
 * 左侧巡航栏（LeftCardView）由原厂 Launcher 的 MainPanelService 管，
 * 通过 onSlideWidgetShow(int) 通知开合，这里据此动态调整左边距：
 *   收起 40px  → 内容左边界 40
 *   展开 748px → 内容左边界 748
 */
class DesktopActivity : Activity() {

    private lateinit var panel: LauncherPanel
    private lateinit var root: DesktopRootView
    private lateinit var container: FrameLayout

    /** 左侧巡航栏当前占宽 */
    private var leftInset = LayoutSpec.CONTENT_LEFT

    private val prefs by lazy { getSharedPreferences("a07_desktop", MODE_PRIVATE) }

    /** 最近一次 onSlideWidgetShow 的原始值，便于排查语义 */
    private var lastSlideState = Int.MIN_VALUE

    /**
     * 上一次用于算边距的容器位置。
     *
     * 为什么必须记：窗口刚起来时容器常常还停在 (128,0) 这个瞬时几何上
     * （状态栏还没让位），此时 contentMargins 会算出 top=160；等系统把窗口
     * 稳定到 (128,200) 之后，那 160 就变成白给的偏移，内容区被顶到 360，
     * 卡片整体下沉一整个状态栏的高度、上面空出一条壁纸。
     *
     * 装高德之前窗口稳定得快，这个问题没暴露；装上高德后高德进程抢了一下
     * 首帧，窗口稳定变慢，就稳定复现了（实测 y=380 而不是 220）。
     */
    private var lastContainerX = Int.MIN_VALUE
    private var lastContainerY = Int.MIN_VALUE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 清掉 NaviBridge 单例里可能残留的上一轮导航数据，
        // 否则第一帧就把旧转向/红绿灯画出来，用户看到的是"闪一下 HUD 样子的信息"。
        runCatching { com.a07.desktop.navi.NaviBridge.reset() }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        LogDump.init(this)

        val dm = resources.displayMetrics
        val verName = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        LogDump.add(TAG, "v$verName display=${dm.widthPixels}x${dm.heightPixels} density=${dm.density}")

        instance = this
        // 启动第一件事：把可能残留在屏幕上的高德浮窗收掉。
        // 上一轮桌面被强杀（force-stop / 划掉最近任务 / 系统回收）时，
        // onPause/onStop/onDestroy 都不会执行，浮窗就成了孤儿挂在原厂桌面上。
        // 这里无条件下发一次 closemap 重置状态，随后 onResume 会按需重新拉起。
        runCatching { FloatWin.shrink(this) }
        root = DesktopRootView(this)
        // 用子类接管 dispatchTouchEvent，能在子 View 消费事件之前观察多指手势
        container = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                observeDesktopGesture(ev)
                super.dispatchTouchEvent(ev)
                // 必须恒返回 true：卡片隐藏后按在空白背景上，super 会返回 false，
                // 而 Android 一旦在 ACTION_DOWN 得到 false，就不再派发这一串的
                // POINTER_DOWN / MOVE / UP —— 双指上滑恢复会完全失效。
                return true
            }
        }
        container.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        root.onGesture = { LogDump.add(TAG, "手势: " + it) }
        bindStateSaving()
        applyDesktopBackdrop()
        setContentView(container)

        restoreLayoutState()

        panel = LauncherPanel(applicationContext)
        panel.onStateChanged = { connected ->
            LogDump.add(TAG, "MainPanelService connected=$connected")
            if (connected) {
                val ok = panel.registerListener()
                LogDump.add(
                    TAG,
                    "注册巡航栏回调=$ok，空调栏状态 isDockBarShown=${panel.isDockBarShown()}"
                )
                // 重连时巡航栏可能是收起态，但上次的 leftInset 还记着展开值。
                // 服务没有"当前是否展开"的查询接口，这里先复位到收起，真有滑出事件会再纠正。
                leftInset = LayoutSpec.SIDEBAR_COLLAPSED_W
                LogDump.add(TAG, "重连复位 leftInset=${leftInset}（screenShowType=${panel.getScreenShowType()}）")
                applyMetrics("连上服务")
            }
        }
        panel.onSlideWidgetShow = { state ->
            lastSlideState = state
            // 实测语义：0 = 收起，-1 = 滑出（其他值先按滑出处理）
            leftInset = if (state == SLIDE_HIDDEN) {
                LayoutSpec.SIDEBAR_COLLAPSED_W
            } else {
                LayoutSpec.SIDEBAR_EXPANDED_W
            }
            LogDump.add(TAG, "收到 onSlideWidgetShow=$state → leftInset=$leftInset")
            applyMetrics("侧栏 state=$state")
        }
        panel.onDockBarShow = { shown ->
            LogDump.add(TAG, "收到 onDockBarShow=$shown")
        }

        container.post { applyMetrics("首次布局") }

        // 窗口位置会变：刚起来时可能停在 (128,0)（还没给状态栏让位），
        // 系统稳定后挪到 (128,200)。边距是"按容器实际位置反推"的，
        // 所以位置一变就必须重算，否则会多扣一个状态栏高度（实测卡片下沉 160px）。
        container.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            val scr = IntArray(2)
            container.getLocationOnScreen(scr)
            val moved = scr[0] != lastContainerX || scr[1] != lastContainerY
            val resized = (r - l) != (or - ol) || (b - t) != (ob - ot)
            if (moved || resized) {
                LogDump.add(
                    TAG,
                    "容器几何变化 位置(${scr[0]},${scr[1]}) 尺寸${(r - l)}x${b - t} → 重算边距"
                )
                doApplyMetrics("几何变化", 0)
            }
        }

        applySystemBars()
        setupMediaCard()

        LogDump.add(TAG, "content set, expect 2 slots")
    }

    /** 按当前左侧巡航栏宽度重算四边距并应用。可在任意线程调用，内部切主线程。 */
    private fun applyMetrics(reason: String) {
        root.post { doApplyMetrics(reason, 0) }
    }

    private fun doApplyMetrics(reason: String, attempt: Int) {
        if (container.width == 0) {
            // 刚启动时可能还没量完，短延迟重试两次
            if (attempt < 3) {
                root.postDelayed({ doApplyMetrics(reason, attempt + 1) }, 100)
            } else {
                LogDump.add(TAG, "[$reason] 跳过：容器尚未布局 (${container.width}x${container.height})")
            }
            return
        }
        val loc = IntArray(2)
        container.getLocationOnScreen(loc)
        val m = LayoutSpec.contentMargins(
            loc[0], loc[1], container.width, container.height, leftInset
        )
        lastContainerX = loc[0]
        lastContainerY = loc[1]

        val lp = root.layoutParams as FrameLayout.LayoutParams
        lp.setMargins(m.left, m.top, m.right, m.bottom)
        root.layoutParams = lp


        LogDump.add(TAG, "[$reason] 容器(${loc[0]},${loc[1]}) ${container.width}x${container.height} " +
            "leftInset=$leftInset → 边距 $m")

        root.post {
            val rloc = IntArray(2)
            root.getLocationOnScreen(rloc)
            LogDump.add(TAG, "  内容区 (${rloc[0]},${rloc[1]}) ${root.width}x${root.height}")
        }
    }

    override fun onResume() {
        super.onResume()
        navCard.startLocation()
        ensureAmapAlive()
        // 从高德切回桌面这一刻，高德 MainMapActivity 刚走完 onActivityPaused
        // → 它的 canShowOther 才变 true，此时发 showmap 才会生效。
        // 延迟 300ms 让生命周期回调先跑完。
        navCard.postDelayed({ pushFloatFrame(force = true) }, 300)
        navCard.postDelayed({ pushFloatFrame(force = true) }, 1200)
        scheduleFloatReassert()
    }

    /**
     * 保证开天版高德进程活着，但不让它前台显示。
     *
     * 为什么要它活着：浮窗是 com.autonavi.amapautp 自己画的 OVERLAY，它的进程被回收后，
     * 我们发 showmap 广播没人接，导航卡就只剩留洞、没有地图。
     *
     * 怎么做到"活着但不上前台"：startActivity 后立刻按一次 Home —— 高德会走
     * onActivityStarted → onActivityPaused，此时它的 canShowOther 变 true，
     * 正好是我们需要发 showmap 的状态。整个过程用户看不到高德界面。
     *
     * 只在「没有浮窗几何 / 进程不在」时才做，避免每次 onResume 都去拉一次。
     *
     * 【2026-12-07 修的关键 bug：主题必须不透明】
     * 高德 floatapp 的生命周期语义（反编译 `floatapp.LifecycleCallbacks` 确认）：
     *    onActivityStarted(MainMapActivity) → setCanShowOther(false) + hideMap()
     *    onActivityPaused (MainMapActivity) → setCanShowOther(true)
     * 我们的 DesktopActivity 原来用 `Theme.A07.Transparent`（windowIsTranslucent=true），
     * 于是压在高德上面时，高德 MainMapActivity 会「可见但未 resume」→ 走 onActivityStarted
     * → canShowOther 被按死成 false → 之后所有 showmap 全被静默丢弃 → 导航卡整块变白，
     * 而且因为没有 resume 过就永远不会有 pause，这辈子回不来（只能强制重启高德进程）。
     * 修法：DesktopActivity 改用不透明的 `Theme.A07`，下面那个 Activity 不再「可见」，
     * 就不会再走 onActivityStarted。桌面本来就整窗铺了背景（applyDesktopBackdrop），
     * 不透明在视觉上和原来完全一样。
     */
    private fun ensureAmapAlive() {
        if (!com.a07.desktop.navi.FloatWin.installed(this)) return
        if (amapWarmed) return
        amapWarmed = true
        val alive = runCatching {
            val out = java.io.File("/proc").listFiles() ?: return@runCatching false
            out.any { p ->
                runCatching {
                    java.io.File(p, "cmdline").readText().trim().startsWith(com.a07.desktop.navi.FloatWin.PKG)
                }.getOrDefault(false)
            }
        }.getOrDefault(false)
        if (alive) {
            LogDump.add(TAG, "高德进程已在，跳过后台预热")
            return
        }
        LogDump.add(TAG, "高德进程不在 → 后台预热（启动后立刻回桌面，不显示界面）")
        com.a07.desktop.navi.FloatWin.launch(this)
        // 为什么要等 2600ms 而不是 250ms（实测教训）：
        // 高德冷启动时 lanuncher 那个 `com.autonavi.auto.MainMapActivity` 只是个
        // 引导壳，它会再 start 真正的 `com.autonavi.amapauto.MainMapActivity`。
        // 实测时间线：51.564 壳 created → 51.598 真 Activity START → 51.811 我们拉回桌面
        // → 52.411 壳 destroyed。真 Activity 只活了 170ms，**没走到 resume 就被顶掉了**，
        // 于是 canShowOther 一直是初始值 false，showMap 全被丢弃，导航卡只剩白底。
        // 必须让真 MainMapActivity 完整走一次 resume → 再被我拉回（触发它的 pause），
        // canShowOther 才会变 true。2600ms 是模拟器上量出来的稳定值。
        //
        // 注意：这里**不能**发 CATEGORY_HOME —— 我们已放弃 HOME 声明，
        // 系统会把它派给原厂 launcher，桌面直接被顶到后台。
        // 必须显式把本 Activity 拉回前台（launchMode=singleTask 会复用现有 task）。
        navCard.postDelayed({
            runCatching {
                val i = android.content.Intent(this, DesktopActivity::class.java)
                i.addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                startActivity(i)
            }
            LogDump.add(TAG, "预热完成 → 回到本桌面")
            navCard.postDelayed({ pushFloatFrame(force = true) }, 900)
            scheduleFloatReassert()
        }, 2600)
    }

    /**
     * 浮窗只在「我们真的是最前那个窗口」时才允许显示。
     *
     * 踩过的坑：打开原厂应用列表（com.omosoft.applist）时，我们收到的是 onResume
     * 而不是 onPause（它的 task 是独立的、不走同一栈），于是 onResume 里的
     * pushFloatFrame 又把高德浮窗拉起来，浮窗是 TYPE_APPLICATION_OVERLAY 永远最上层，
     * 结果应用列表只画出右半边，左半边被浮窗地图占着。
     * → 用窗口焦点作为唯一判据：有焦点才算我们在前台。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
        LogDump.add(TAG, "窗口焦点=$hasFocus → 浮窗${if (hasFocus) "显示" else "收起"}")
        if (hasFocus) {
            navCard.post { pushFloatFrame(force = true) }
            // 焦点回来后再补几次：360 全景、应用列表这类全屏 Surface 退出后，
            // 高德的 canShowOther 可能还没回 true，第一次 showmap 会被静默丢弃。
            // 用几次递增延迟的强制重发兜住，不需要用户再点一次桌面。
            scheduleFloatReassert()
        } else if (!desktopHidden) {
            // 焦点丢了不等于"我们被盖住了"。
            //
            // 2026-12-08 实测：点底栏喇叭弹出的音量面板是 com.android.systemui 的
            // ty=VOLUME_OVERLAY 焦点型小窗（660x850、mBaseLayer=211000），它一出现
            // 我们就 onWindowFocusChanged(false) → 把浮窗收成 1x1 → 导航卡变成空白。
            // 音量条盖住的只是右卡的一小块，用户看到的是"地图没了"。
            //
            // 区分办法：看自己的窗口可见性。音量面板这类浮层在上时，我们的窗口仍然
            // VISIBLE；而应用列表 / 360 全景这类全屏界面压上来时，系统会把我们的
            // 窗口置成 INVISIBLE。所以只有窗口真的不可见了才收浮窗。
            // 300ms 后再判断：焦点回调这一刻系统还没把窗口层级重排完。
            // 窗口仍然 VISIBLE → 只是被一个浮层（音量条这种小窗）抢了焦点，
            //   浮窗按原几何留着不动，角窗也不用重 sync（拖动中重 sync 会闪）。
            // 窗口已经不可见 → 真被全屏界面盖住了，照旧收起。
            val token = ++focusGen
            root.postDelayed({
                if (token != focusGen || windowFocused || desktopHidden) return@postDelayed
                val vis = window?.decorView?.windowVisibility ?: android.view.View.GONE
                if (vis == android.view.View.VISIBLE) {
                    LogDump.add(TAG, "焦点丢失但窗口仍可见（浮层类，如音量条）→ 保留浮窗")
                } else {
                    LogDump.add(TAG, "焦点丢失且窗口已不可见（全屏界面压上）→ 收起浮窗")
                    FloatWin.shrink(this@DesktopActivity)
                    CornerMask.hide(this@DesktopActivity)
                }
            }, 300)
        }
    }

    /** 焦点回调的去抖代号：每次 onWindowFocusChanged 自增，让过期的延时判断自己退出 */
    private var focusGen = 0

    /**
     * 焦点回来后的看门狗：按递增间隔强制重发几次浮窗几何。
     *
     * 为什么需要：单次 showmap 可能恰好落在高德 canShowOther 还是 false 的窗口期
     * （它要等 MainMapActivity 的 onActivityPaused 回调才会置 true）。
     * 这里多打几枪，任意一枪命中就能把地图拉回来，用户无感。
     */
    private var reassertRun: Runnable? = null
    private fun scheduleFloatReassert() {
        reassertRun?.let { navCard.removeCallbacks(it) }
        val delays = longArrayOf(150L, 600L, 1500L, 3000L)
        val r = object : Runnable {
            private var i = 0
            override fun run() {
                if (windowFocused && !desktopHidden && root.isNavOnScreen()) {
                    pushFloatFrame(force = true)
                }
                i++
                if (i < delays.size) navCard.postDelayed(this, delays[i] - delays[i - 1])
            }
        }
        reassertRun = r
        navCard.postDelayed(r, delays[0])
    }

    override fun onPause() {
        super.onPause()
        // 切到别的界面（应用列表 com.omosoft.applist、高德主界面、任何第三方 App）时
        // 必须收起浮窗，否则它是 TYPE_APPLICATION_OVERLAY，永远浮在最上层，
        // 会把别人刚打开的界面整个盖住。回到桌面时 onResume 里的 pushFloatFrame 会重新拉起。
        if (!desktopHidden && FloatWin.hasFrame()) {
            FloatWin.shrink(this)
            CornerMask.hide(this)
            LogDump.add(TAG, "onPause → 收起浮窗（切到其他界面）")
        }
    }

    /** 供 DebugReceiver 用 adb 驱动「隐藏/恢复」，绕过手摸多指手势 */
    fun debugSetHidden(hidden: Boolean) {
        runOnUiThread { setDesktopHidden(hidden) }
    }

    /** 供 DebugReceiver 用 adb 直接切全屏状态（双击在车上不好注入） */
    fun debugForceState(fs: Int, onlyLyrics: Boolean) {
        runOnUiThread {
            root.forceState(fs, onlyLyrics)
            LogDump.add(TAG, "debug 全屏 state=$fs 歌词单屏=$onlyLyrics")
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        LogDump.add(TAG, "系统切换深浅色 → ${if (night) "深色" else "浅色"}")
        root.applyNight(night)
        applyDesktopBackdrop()
        applySystemBars()
        applyMetrics("深浅色切换")
        // 遮罩配色是"复刻桌面渐变"的，深浅色一换就必须重新同步，
        // 否则四个角会残留上一个模式的亮/暗色块（实测夜间切过来时
        // 右下角留着两块浅蓝）。这里强制重推一次浮窗几何 + 遮罩。
        pushFloatFrame(force = true)
    }

    /**
     * 车顶状态栏是 SystemUI 的 TopCarSystemBar（TRANSLUCENT）。
     * 我们这层窗口是透明的，但没声明状态栏颜色时它会按默认填充成黑色，
     * 浅色模式下看着就是"一片黑"。这里显式设透明，并按深浅色切图标明暗。
     */
    private fun applySystemBars() {
        // 让窗口覆盖到 y=0（含状态栏那 160px），否则状态栏会透出后面的应用，
        // 从应用列表进来时是白底 + 白图标，直接没法看。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        }
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        // 图标一律用白色：无论深浅色，壁纸顶部那片天空都是深蓝 (28,66,95)，
        // 深色图标压在上面完全看不清。原厂桌面这块也是白图标。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            window.insetsController?.setSystemBarsAppearance(0, mask)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = 0
        }
        LogDump.add(TAG, "状态栏透明 + 白色图标")
    }

    /** 包名 → 音源名称，卡片上显示一行小字 */
    private fun sourceNameOf(pkg: String?): String = when {
        pkg == null -> ""
        pkg.contains("netease") -> "网易云音乐"
        pkg.contains("qqmusic") || pkg.contains("tencent") && pkg.contains("music") -> "QQ音乐"
        pkg.contains("kugou") -> "酷狗音乐"
        pkg.contains("ximalaya") -> "喜马拉雅"
        pkg.contains("bluetooth") -> "蓝牙"
        pkg.contains("spotify") -> "Spotify"
        else -> pkg.substringAfterLast('.')
    }

    private fun bindMediaController(c: MediaController) {
        if (mediaController === c) {
            refreshMediaCard(true)
            return
        }
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = c
        c.registerCallback(mediaCallback)
        LogDump.add(TAG, "媒体卡绑定：${c.packageName}")
        refreshMediaCard(true)
        mediaHandler.removeCallbacks(mediaTick)
        mediaHandler.post(mediaTick)
    }

    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) {
            refreshMediaCard(true)
        }

        override fun onPlaybackStateChanged(state: android.media.session.PlaybackState?) {
            refreshMediaCard(true)
        }

        override fun onSessionEvent(event: String, extras: android.os.Bundle?) {
            if (extras == null) return
            if (event.contains("lyric", true)) {
                // 在线 LRC 已经有了就无视车机三行 —— 它没有时间轴，
                // 覆盖上去只会把滚动打回死图。
                if (hasRealLyrics) return
                val arr = extras.getStringArray("lyric")
                if (arr != null && arr.isNotEmpty()) {
                    val now = mediaController?.playbackState?.let { ps ->
                        var p = ps.position
                        if (ps.state == android.media.session.PlaybackState.STATE_PLAYING) {
                            p += ((android.os.SystemClock.elapsedRealtime() -
                                ps.lastPositionUpdateTime) * ps.playbackSpeed).toLong()
                        }
                        p
                    } ?: 0L
                    mediaCard.setSystemLyrics(arr.toList(), now)
                }
            }
        }
    }


    // 导航应用固定为高德车机版（悬浮窗方案，不再需要用户选择）
    override fun onStart() {
        super.onStart()
        if (!wallpaperReceiverOn) {
            // 只用 RECEIVER_NOT_EXPORTED：这个广播是我们自己发的，
            // 不需要外部应用能触发（API 33+ 必须显式声明导出性）
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(wallpaperReceiver, IntentFilter(WALLPAPER_ACTION), RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    registerReceiver(wallpaperReceiver, IntentFilter(WALLPAPER_ACTION))
                }
                wallpaperReceiverOn = true
            }.onFailure { LogDump.add(TAG, "壁纸广播注册失败: $it") }
        }
        panel.bind()
        // 恢复浮窗框比例
        prefs.getString(PREF_FRAME, null)?.split(",")?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == 4 }?.let { navCard.setFrameRatios(it.toFloatArray()) }
        navCard.onFrameChanged = {
            val r = navCard.frameRatios()
            prefs.edit().putString(PREF_FRAME, r.joinToString(",") { it.toString() }).apply()
            pushFloatFrame()
        }
        navCard.onFrameMoved = { _, _, _, _ -> pushFloatFrame() }
        // 拖分隔条时布局要等下一帧才生效，浮窗会明显落后于手指。
        // 这里直接用这一帧算出的左窗宽推出几何，不等 onSizeChanged。
        root.onDragStep = { leftPx -> pushFloatFrameNow(leftPx) }
        val wantTimeMode = prefs.getBoolean(PREF_MEDIA_TIME, false)
        android.util.Log.i("A07Time", "启动读取时间模式=" + wantTimeMode)
        if (wantTimeMode) {
            root.postDelayed({ mediaCard.setTimeMode(true) }, 600)
        }
        com.a07.desktop.ui.CarBattery.init(this)
        com.a07.desktop.ui.CarClimate.init(this)
        root.postDelayed({ com.a07.desktop.ui.CarClimate.dumpRaw() }, 2500)
        runCatching {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), 1001)
            }
        }
        com.a07.desktop.navi.NaviVoice.init(this)
        com.a07.desktop.navi.NaviBridge.start(this)
        // HUD 导航指示：原厂的 ARHudPresentation 只在 wecarnavi 自己 onStart 时 show，
        // 我方 dpc 消息不触发它 → 自己挂一个 Presentation 到 VirtualDisplayHud。
        // 只在导航进行中才占屏（见 HudPresentation.render），启动时只 attach 不 show。
        // HUD 歌词已于 2026-12-08 按用户要求整体移除，这里不再有 HudLyrics。
        com.a07.desktop.navi.HudPresentation.attach(this)
        registerSessionListener()
        // 调试：--ez lyrics true 直接进歌词全屏
        // 调试：--es coverq "歌名|艺人" 直接跑一次封面抓取
        intent?.getStringExtra("coverq")?.let { q ->
            val parts = q.split("|")
            LyricsFetcher.fetchCover(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }, 0L) { bmp ->
                android.util.Log.i("A07CoverTest", "结果=" + (bmp?.width ?: 0) + "x" + (bmp?.height ?: 0))
            }
        }
        if (intent?.getBooleanExtra("coverskip", false) == true) {
            LyricsFetcher.skipNetease = true
        }
        // 调试：--ez naviprobe true 抓高德发出来的导航广播
        if (intent?.getBooleanExtra("naviprobe", false) == true) {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: android.content.Context, i: android.content.Intent) {
                    val b = i.extras ?: return
                    val sb = StringBuilder("广播 ${i.action} ")
                    for (k in b.keySet()) sb.append("[").append(k).append("=").append(b.get(k)).append("] ")
                    android.util.Log.i("A07NaviProbe", sb.toString())
                }
            }
            registerReceiver(
                r,
                android.content.IntentFilter("com.autonavi.amapauto.AUTONAVI_STANDARD_BROADCAST_SEND")
            )
            android.util.Log.i("A07NaviProbe", "已注册监听 AUTONAVI_STANDARD_BROADCAST_SEND")
        }
        intent?.getIntExtra("leftpx", -1)?.let { px ->
            if (px > 0) root.postDelayed({ root.forceRatio(px) }, 150)
        }
        if (intent?.getBooleanExtra("pura", false) == true) {
            root.postDelayed({ root.requestPuraRatio() }, 1200)
        }
        if (intent?.getBooleanExtra("navitest", false) == true) {
            root.postDelayed({
                // 假数据只挂 8 秒，随后自动清空，避免看起来"一直显示科技路"
                root.postDelayed({ navCard.debugClear() }, 8000)
                navCard.debugRender(
                    com.a07.desktop.navi.NaviState(
                        active = true, naviType = 0, curRoad = "港城大道", nextRoad = "科技路",
                        icon = 4, segDis = 280, segTime = 45, routeDis = 8200, routeTime = 720,
                        limitSpeed = 60, curSpeed = 43, lightNum = 3,
                        carLat = 37.6459, carLon = 120.5265, bearing = 90
                    )
                )
            }, 1800)
        }
        if (intent?.getBooleanExtra("timemode", false) == true) {
            root.postDelayed({ mediaCard.setTimeMode(true) }, 1500)
        }
        if (intent?.getBooleanExtra("lyrics", false) == true) {
            root.postDelayed({ root.forceState(2, true) }, 1200)
        } else if (intent?.getBooleanExtra("cardwide", false) == true) {
            root.postDelayed({ root.forceState(2, false) }, 1200)
        }
        probeMediaSessions()
    }

    /**
     * 探测当前活跃的媒体会话。
     *
     * 读取 getActiveSessions 需要 MEDIA_CONTENT_CONTROL（系统级），
     * 但持有"通知使用权"的应用同样可读，所以走 MediaListenerService 这个组件。
     */
    private val mediaCard by lazy {
        MediaCardView(this).apply {
            onPrev = { mediaController?.transportControls?.skipToPrevious() }
            onPlayPause = {
                val tc = mediaController?.transportControls
                if (tc != null) {
                    if (isPlaying) tc.pause() else tc.play()
                }
            }
            onNext = { mediaController?.transportControls?.skipToNext() }
            socProvider = { com.a07.desktop.ui.CarBattery.soc() }
            onTimeModeChanged = { on ->
                prefs.edit().putBoolean(PREF_MEDIA_TIME, on).commit()
                android.util.Log.i("A07Time", "已保存时间模式=" + on)
            }
            // 恢复上次的模式：看时钟 或 播放
            val restoreTimeMode = prefs.getBoolean(PREF_MEDIA_TIME, false)
            onSeek = { ms ->
                android.util.Log.i("A07Seek", "跳转到 ms=" + ms + " 有控制器=" + (mediaController != null))
                mediaController?.transportControls?.seekTo(ms)
            }
        }
    }

    private var mediaController: MediaController? = null
    private var lastMetaKeys: Set<String> = emptySet()
    private var lastSongKey = ""

    /**
     * 当前歌是否已拿到带时间轴的在线 LRC。
     *
     * 车机每 5 秒推一次三行歌词（不带时间轴），如果拿它覆盖在线 LRC，
     * 歌词就永远停在同一句 —— 这正是"歌词时间不对"的根因。
     * 只有在线 LRC 抓不到（lines 为空）时才允许车机三行兜底。
     */
    private var hasRealLyrics = false
    private var isPlaying = false
    private val mediaHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val mediaTick = object : Runnable {
        override fun run() {
            refreshMediaCard(rebindAll = false)
            mediaHandler.postDelayed(this, 250)
        }
    }


    private val navCard by lazy { com.a07.desktop.ui.NavCardView(this) }

    private fun setupMediaCard() {
        root.setContentFor("媒体", mediaCard)
        root.setContentFor("导航", navCard)
        // 首次进入必须显式同步深浅色：applyNight 平时只在 onConfigurationChanged 里调，
        // 启动路径不经过它，卡片会用构造时的默认配色画出第一帧。
        mediaCard.applyNight(isNightNow())
        root.applyNight(isNightNow())
    }

    /** 读取当前会话并刷新卡片 */
    private fun refreshMediaCard(rebindAll: Boolean) {
        val c = mediaController ?: return
        val md = c.metadata
        val ps = c.playbackState
        val playing = ps?.state == android.media.session.PlaybackState.STATE_PLAYING
        isPlaying = playing
        val duration = md?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        var pos = ps?.position ?: 0L
        if (playing && ps != null) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime
            pos += (elapsed * (ps.playbackSpeed)).toLong()
        }
        val meta = md
        val songTitle = md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
        val songArtist = md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val durationForLyrics = md?.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val songKey = "${songTitle}|$songArtist|$durationForLyrics"
        if (songKey != lastSongKey) {
            lastSongKey = songKey
            if (!songTitle.isNullOrEmpty()) {
                mediaCard.showSong(songTitle, songArtist ?: "")
                val hasArt = md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART) != null ||
                    md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART) != null
                if (!hasArt) {
                    LyricsFetcher.fetchCover(songTitle, songArtist ?: "", durationForLyrics) { bmp ->
                        if (bmp != null) mediaCard.setArtwork(bmp)
                    }
                }
                // 换歌即视作没歌词，等抓取结果回来再定
                hasRealLyrics = false
                LyricsFetcher.fetch(songTitle, songArtist ?: "", durationForLyrics) { lines ->
                    LogDump.add(
                        TAG,
                        "歌词行数=${lines.size} 首句=${lines.firstOrNull()?.text}" +
                            " 带时间轴=${lines.count { it.timeMs > 0 }}"
                    )
                    if (lines.isNotEmpty()) {
                        hasRealLyrics = true
                        mediaCard.setLyrics(lines)
                    }
                }
            }
        }

        if (meta != null) {
            val keys = meta.keySet()
            if (lastMetaKeys != keys) {
                lastMetaKeys = keys
                LogDump.add(
                    TAG,
                    "元数据键=$keys 媒体ID=${meta.getString(android.media.MediaMetadata.METADATA_KEY_MEDIA_ID)}" +
                        " 专辑=${meta.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM)}"
                )
            }
        }
        mediaCard.bind(
            md?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE),
            md?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: md?.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART),
            sourceNameOf(c.packageName),
            pos.coerceAtMost(duration),
            duration,
            playing
        )
    }

    private var pendingSessions: List<MediaController> = emptyList()
    private val evaluateRunnable = object : Runnable {
        override fun run() = pickFromPending(0)
    }

    /** 逐个重试评估：MediaController 刚拿到时状态是空的，需要等它连上 */
    private fun pickFromPending(round: Int) {
        if (pendingSessions.isEmpty()) return
        val playing = pendingSessions.firstOrNull {
            it.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING
        }
        if (playing != null) {
            if (mediaController?.sessionToken?.equals(playing.sessionToken) != true) {
                LogDump.add(TAG, "选中正在播放的会话: ${playing.packageName}")
            }
            bindMediaController(playing)
            return
        }
        if (round < 6) {
            mediaHandler.postDelayed({ pickFromPending(round + 1) }, 350)
        } else {
            val withTitle = pendingSessions.firstOrNull {
                it.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) != null
            }
            if (withTitle != null) bindMediaController(withTitle)
        }
    }

    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener {
        LogDump.add(TAG, "会话列表变化，重新挑选音源")
        probeMediaSessions()
    }

    private fun registerSessionListener() {
        try {
            val msm = getSystemService(MediaSessionManager::class.java)
            val comp = ComponentName(this, MediaListenerService::class.java)
            msm.addOnActiveSessionsChangedListener(sessionListener, comp)
            LogDump.add(TAG, "已监听媒体会话变化")
        } catch (e: Exception) {
            LogDump.add(TAG, "监听会话失败: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun probeMediaSessions() {
        try {
            val msm = getSystemService(MediaSessionManager::class.java)
            val comp = ComponentName(this, MediaListenerService::class.java)
            val list = msm.getActiveSessions(comp)
            LogDump.add(TAG, "媒体会话数=${list.size}")
            // 挑一个真正有内容的会话（优先正在播放的）
            pendingSessions = list
            mediaHandler.removeCallbacks(evaluateRunnable)
            pickFromPending(0)

            list.take(3).forEach { c ->
                val md = c.metadata
                LogDump.add(
                    TAG,
                    "  会话: pkg=${c.packageName} 标题=${md?.getString(MediaMetadata.METADATA_KEY_TITLE)} " +
                        "艺人=${md?.getString(MediaMetadata.METADATA_KEY_ARTIST)} 播放=${c.playbackState}"
                )
            }
        } catch (e: Exception) {
            LogDump.add(TAG, "读媒体会话失败: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    override fun onStop() {
        if (wallpaperReceiverOn) {
            runCatching { unregisterReceiver(wallpaperReceiver) }
            wallpaperReceiverOn = false
        }
        panel.unregisterListener()
        panel.unbind()
        // 桌面退到后台：浮窗是 TYPE_APPLICATION_OVERLAY，别人盖不住它。
        // onPause 那份已有兜底，这里再收一次，覆盖「onPause 之后进程没死但界面不再可见」的情况。
        hideFloatQuietly("onStop")
        super.onStop()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        // 用户从最近任务里划掉、或系统回收：必须把浮窗收走，
        // 否则桌面没了、高德浮窗还孤零零挂在原厂桌面上，非常碍事。
        hideFloatQuietly("onDestroy")
        // HUD Presentation 绑的是 Activity 的 window token，Activity 一死就成孤儿
        runCatching { com.a07.desktop.navi.HudPresentation.hide() }
        LogDump.flushNow()
        super.onDestroy()
    }

    /**
     * 收浮窗并记日志，幂等（没显示时发一遍 closemap 也无害，高德侧直接 return）。
     *
     * 为什么要单独抽出来：onPause / onStop / onDestroy 三处都要收，
     * 但只有「我们本来在显示」时才值得记一条日志，避免日志被刷。
     */
    private fun hideFloatQuietly(where: String) {
        val wasShown = FloatWin.hasFrame()
        FloatWin.shrink(this)
        CornerMask.hide(this)
        if (wasShown) LogDump.add(TAG, "$where → 收起浮窗（桌面已不可见）")
    }

    /**
     * 桌面自带背景。
     *
     * 窗口是 translucent 的，如果不铺底，背后的应用（应用列表、地图等）会直接从卡片间透出来，
     * 状态栏也会跟着后面应用的明暗变。所以这里用一条天空渐变把整窗填满，
     * 视觉上接近原来透壁纸的效果，但完全可控。
     */
    private fun applyDesktopBackdrop() {
        val night = isNightNow()
        val width = container.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val height = container.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

        val wallId = Wallpapers.currentId(this)
        val custom = Wallpapers.customFile(this)
        val dimPct = Wallpapers.dim(this)
        val preset = Wallpapers.current(this)

        // 壁纸模式下先垫一层"预设兜底渐变"，图解码完再换成照片。
        // 这样冷启动不会先白一下再出图。
        val fallback = if (wallId == "default" && custom == null) {
            // 没选壁纸：保持老行为，跟随系统深浅色
            if (night) intArrayOf(0xFF05090D.toInt(), 0xFF101A22.toInt(), 0xFF1D2A34.toInt())
            else intArrayOf(0xFF0B2130.toInt(), 0xFF2A6C93.toInt(), 0xFFB9D4E1.toInt())
        } else {
            preset.colors
        }
        container.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, fallback)
        // 兜底模式下角窗跟着用渐变（非壁纸）
        CornerMask.setBackdrop(null)

        if (wallId == "default" && custom == null) {
            LogDump.add(TAG, "桌面背景：${if (night) "夜色渐变" else "天空渐变"}（未选壁纸）")
            return
        }

        WallpaperLoader.load(this, wallId, custom, width, height, dimPct) { drawable ->
            if (drawable == null) {
                LogDump.add(TAG, "壁纸加载失败，保留渐变兜底")
                return@load
            }
            container.background = drawable
            LogDump.add(TAG, "桌面壁纸：$wallId ${width}x$height 压暗${dimPct}%")

            // 角窗从同一张底图上切像素：这样圆角处和桌布是同源色，
            // 换任何壁纸都不会出现"四角色块"。
            //
            // 坐标系要对齐：CornerMask 拿到的 x/y 是**屏幕坐标**，
            // 而 bitmap 是从容器左上角开始铺的。容器通常正好贴 (0,0)，
            // 但侧栏展开/系统栏偏移时可能不是，所以这里显式把图
            // 平移容器原点那么远，让 (0,0) 落在屏幕左上角。
            (drawable as? BitmapDrawable)?.bitmap?.let { bmp ->
                // 底图原点 = 容器的屏幕位置。上一版这里把整图平移到
                // "屏幕坐标系"里再交给遮罩，白白多一次整图拷贝（1400 万像素），
                // 而且平移方向还容易搞反。现在直接告诉遮罩原点在哪，
                // 由它在切那 34x34 的时候减掉，零拷贝、不会错。
                val loc = IntArray(2)
                container.getLocationOnScreen(loc)
                CornerMask.setBackdrop(bmp, loc[0], loc[1])
                // 角窗已经挂上了的话，重新同步一次让 slice 生效
                if (CornerMask.isShown()) pushFloatFrame(force = true)
            }
        }
    }

    // ---------- 三指下滑隐藏全部窗口 ----------

    /**
     * 设置页改了壁纸后广播过来，这里立刻重绘。
     *
     * 为什么要广播：桌面常常一直在前台（用户从桌面顶上滑出设置），
     * 只靠 onResume 重读会等很久。广播最直接。
     */
    private val wallpaperReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) {
            LogDump.add(TAG, "收到壁纸变更广播，重绘背景")
            applyDesktopBackdrop()
        }
    }
    private var wallpaperReceiverOn = false

    private var desktopHidden = false

    /** 我们是否持有窗口焦点（= 真是最前那个界面）。浮窗只在有焦点时显示。 */
    private var windowFocused = false

    /** 本次桌面实例是否已经做过高德后台预热，避免 onResume 反复拉起 */
    private var amapWarmed = false
    private var threeFingerStartY = -1f
    private var downRawX = 0f
    private var downRawY = 0f

    /**
     * 三指下滑 → 两个窗口下沉淡出，只剩桌面背景；此时点一下任意位置恢复。
     *
     * 在这里观察而不是给某个子 View 挂监听，是因为卡片自己会消费触摸，
     * 只有 dispatchTouchEvent 能稳定看到全部多指事件。
     */
    private fun observeDesktopGesture(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                threeFingerStartY = -1f
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount >= FINGER_COUNT && threeFingerStartY < 0f) {
                    // 记下多指落齐时的平均 Y。用平均值而不是 rawY，
                    // 是因为两指落点高低不一时 rawY 只反映最后一根手指。
                    threeFingerStartY = averageRawY(ev)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (threeFingerStartY < 0f || ev.pointerCount < FINGER_COUNT) return
                val dy = averageRawY(ev) - threeFingerStartY
                if (!desktopHidden && dy > SWIPE_THRESHOLD) {
                    setDesktopHidden(true)
                } else if (desktopHidden && dy < -SWIPE_THRESHOLD) {
                    setDesktopHidden(false)
                }
            }

            MotionEvent.ACTION_UP -> {
                // 兜底：万一多指手势在车机上不好做，隐藏后轻点一下也能恢复
                if (desktopHidden) {
                    val moved = kotlin.math.abs(ev.rawX - downRawX) +
                        kotlin.math.abs(ev.rawY - downRawY)
                    if (moved < 40f) {
                        setDesktopHidden(false)
                        LogDump.add(TAG, "单击恢复窗口（兜底）")
                    }
                }
                threeFingerStartY = -1f
            }

            MotionEvent.ACTION_CANCEL -> threeFingerStartY = -1f
        }
    }

    /**
     * 隐藏 / 恢复全部窗口，并让高德悬浮地图跟着走。
     *
     * 高德的浮窗是独立窗口（APPLICATION_OVERLAY），不随我们的 View 树一起动，
     * 所以必须自己发广播：隐藏时 closemap，恢复时 showmap 把记住的几何带回去。
     */
    private fun setDesktopHidden(hidden: Boolean) {
        if (desktopHidden == hidden) return
        desktopHidden = hidden
        root.setSlotsVisible(!hidden, true)
        if (hidden) {
            FloatWin.shrink(this)
            CornerMask.hide(this)
            LogDump.add(TAG, "${FINGER_COUNT} 指下滑：隐藏全部窗口 + 收起浮窗")
        } else {
            FloatWin.show(this)
            // 恢复时必须重推一次几何：show() 只拉浮窗不动几何，
            // 而遮罩层是跟着 pushFloatFrame 走的，不推就会缺四个角（实测）。
            // 注意只能延后推、不能立刻推——setSlotsVisible 的淡入动画刚开始时
            // isAnimating() 还是 false，立刻推会拿到动画中间态的 y（实测偏 180px，
            // 遮罩会在错位处闪一下）。等动画走完再推两拍即可。
            navCard.postDelayed({ pushFloatFrame(force = true) }, 420)
            navCard.postDelayed({ pushFloatFrame(force = true) }, 900)
            LogDump.add(TAG, "${FINGER_COUNT} 指上滑：恢复窗口 + 拉起浮窗")
        }
    }

    private fun averageRawY(ev: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until ev.pointerCount) sum += ev.getY(i)
        return sum / ev.pointerCount
    }

    /** 恢复上次的比例 / 互换 / 全屏状态 */
    private fun restoreLayoutState() {
        val pct = prefs.getFloat(PREF_LEFT_PCT, -1f)
        if (pct > 0f) {
            root.restorePct(pct, prefs.getBoolean(PREF_SWAPPED, false), prefs.getInt(PREF_FULLSCREEN, 0))
            LogDump.add(TAG, "按百分比恢复比例=" + pct)
            return
        }
        val px = prefs.getFloat(PREF_LEFT_PX, -1f)
        if (px <= 0f) {
            LogDump.add(TAG, "无历史布局状态，用默认")
            return
        }
        val swapped = prefs.getBoolean(PREF_SWAPPED, false)
        val full = prefs.getInt(PREF_FULLSCREEN, 0)
        root.restore(px, swapped, full)
        LogDump.add(TAG, "恢复布局：leftPx=${px.toInt()} 互换=$swapped 全屏=$full")
    }

    /** 布局一变就落盘，避免退出时来不及 */
    private fun bindStateSaving() {
        root.onStateChanged = {
            val (px, sw, full) = root.snapshot()
            prefs.edit()
                .putFloat(PREF_LEFT_PCT, root.ratioPercent())
                .putFloat(PREF_LEFT_PX, px)
                .putBoolean(PREF_SWAPPED, sw)
                .putInt(PREF_FULLSCREEN, full)
                .apply()
            LogDump.add(TAG, "保存布局：leftPx=${px.toInt()} 互换=$sw 全屏=$full")
            // 布局变了，浮窗框在屏幕上的位置也变了 → 重新对齐高德浮窗。
            // 但换位动画期间 translationX 会让 getLocationOnScreen 带上偏移，
            // 那时推过去会把浮窗挪错（盖住中间分隔柱），所以动画中跳过，
            // 等 root.onLayoutSettled 那一刻再推。
            navCard.post {
                if (!root.isAnimating()) pushFloatFrame()
            }
        }
        // 换位动画结束、位置稳定后再对齐一次（动画期间那次推的是偏移坐标）
        root.onLayoutSettled = {
            navCard.post { pushFloatFrame() }
        }
    }

    /**
     * 把导航卡里的浮窗框换算成整屏坐标，下发给高德浮窗。
     *
     * 坐标换算：`getLocationOnScreen` 给的是本卡在整屏中的位置（含状态栏偏移），
     * 框的 x/y 是相对本卡内容区的，两者相加即浮窗应落的位置。
     */
    fun pushFloatFrame(force: Boolean = false) {
        // 换位动画会让 translationX 扰动 getLocationOnScreen，
        // 这时算出来的坐标带偏移，会把浮窗推歪（盖住中间分隔柱）。
        // 统一在这里拦截，动画结束后由 root.onLayoutSettled 补推一次。
        if (root.isAnimating()) {
            LogDump.add(TAG, "推浮窗几何 跳过（换位动画中）")
            return
        }
        // 没有窗口焦点说明我们在别人后面（应用列表、设置、360 等），
        // 这时绝不能把浮窗拉起来，否则它会盖住那个界面。
        if (!windowFocused || desktopHidden) {
            CornerMask.hide(this)
            return
        }
        // 媒体全屏（含歌词全屏）时导航整块不在屏上，浮窗必须收起，
        // 否则高德 overlay 会留在歌词上面盖住画面。
        if (!root.isNavOnScreen()) {
            // 必须用 shrink（缩 1x1）而不是 hide（closemap）：
            // closemap 会让高德锁死 canShowOther，之后再 showmap 全被丢弃，
            // 浮窗永远回不来。shrink 只是缩成一点，随时可恢复。
            FloatWin.shrink(this)
            CornerMask.hide(this)
            return
        }
        val r = navCard.frameRect()
        if (r[2] <= 0 || r[3] <= 0) return
        val loc = IntArray(2)
        navCard.getLocationOnScreen(loc)
        // 浮窗必须落在**卡片可视区**里，不能铺满整个 View。
        //
        // SlotView 画卡片时是往里缩 4px 的（那 4px 留给投影），而 frameRect()
        // 给的是整个 View 的框。直接拿它发 showmap，高德地图就比卡片多铺了 4px，
        // 四条直边上的描边被整条盖掉 —— 车机实测顶部 y=180..183、底部
        // y=1416..1419 全是地图像素（19432 个），只有四个角被角窗挡住，
        // 看着就是"圆角只有四个角是对的，边不对"。扣掉内缩后地图刚好贴着描边内侧。
        val v = cardVisible(r)
        val x = loc[0] + v[0]
        val y = loc[1] + v[1]
        val ok = if (force) {
            // force=true：绕过几何去重，无论如何重发一次。
            // 从 360 全景 / 应用列表这类全屏界面退回来时，几何数值往往和
            // 之前一模一样（卡片没动过），apply() 会命中去重直接 return，
            // 一次 showmap 都不发；而高德那边可能已经把浮窗状态清掉了，
            // 结果就是「切出去再回来地图没了」。
            com.a07.desktop.navi.FloatWin.apply(this, x, y, v[2], v[3])
            com.a07.desktop.navi.FloatWin.reassert(this)
            true
        } else {
            com.a07.desktop.navi.FloatWin.apply(this, x, y, v[2], v[3])
        }
        syncCornerMask(x, y, v[2], v[3])
        // 角窗必须等地map窗口 add 完再挤到最顶层。
        //
        // 时间线（2026-12-07 模拟器实测，这条是本轮圆角失效的直接原因）：
        //   51.148  A07Mask 遮罩已挂上（角窗 addView）
        //   51.545  高德 showMap: add view success   ← 地图窗口后 add，压在角窗上面
        //   51.697+ 后续 update view 只改几何，不重排层级
        // 于是在 showmap 之后立刻调 bringToFront 是没用的（那时地图还没 add），
        // 必须在 800ms 后再重挂一次。CornerMask 里 700ms 去抖负责压掉
        // 看门狗连打四枪带来的重复调用。
        navCard.postDelayed({
            if (windowFocused && !desktopHidden && CornerMask.isShown()) {
                CornerMask.bringToFront(this)
            }
        }, 800)
        val ra = navCard.frameRatios()
        if (VERBOSE_GEO) LogDump.add(
            TAG,
            "推浮窗几何 屏幕($x,$y) ${r[2]}x${r[3]} ok=$ok 卡位置(${loc[0]},${loc[1]}) " +
                "卡尺寸=${navCard.width}x${navCard.height} 比例=${ra.joinToString(",")}"
        )
    }

    /**
     * 拖动分隔条时的即时推送：直接用这一帧的 leftPx 算导航卡矩形，
     * 不等子 View 重新布局（那样浮窗会落后手指一帧甚至更多）。
     */
    private fun pushFloatFrameNow(leftPx: Int) {
        if (root.isAnimating()) return
        val n = root.navRectNow(leftPx)
        val base = IntArray(2)
        root.getLocationOnScreen(base)
        val r = navCard.frameRect()
        val inset = com.a07.desktop.ui.Metrics.CARD_INSET.toInt()
        // n 是槽位矩形（相对容器），r 是浮窗框（相对卡片 View）。
        // 两者相加再扣掉 SlotView 的 4px 内缩，才是卡片真正的可视区。
        val x = base[0] + n[0] + r[0] + inset
        val y = base[1] + n[1] + r[1] + inset
        val w = r[2] - inset * 2
        val h = r[3] - inset * 2
        if (w < 120 || h < 100) return
        com.a07.desktop.navi.FloatWin.apply(this, x, y, w, h)
        syncCornerMask(x, y, w, h)
    }

    /**
     * 把 NavCardView 的整框换算成「卡片可视区」（扣掉 SlotView 的 4px 内缩）。
     *
     * 返回 intArrayOf(dx, dy, w, h)：dx/dy 是相对整框左上角的偏移。
     * 浮窗（高德地图）和角窗都要按这个矩形走，否则地图会比卡片多铺 4px，
     * 四条直边的描边全被盖住 —— 车机实测就是这样，只有四个角是对的。
     */
    private fun cardVisible(frame: IntArray): IntArray {
        val inset = com.a07.desktop.ui.Metrics.CARD_INSET.toInt()
        val w = (frame[2] - inset * 2).coerceAtLeast(1)
        val h = (frame[3] - inset * 2).coerceAtLeast(1)
        return intArrayOf(frame[0] + inset, frame[1] + inset, w, h)
    }

    /**
     * 让四角遮罩跟浮窗贴合同一个矩形。
     *
     * 浮窗是高德那个进程的独立窗口，圆角只能靠我们叠一层遮罩画回来
     * （高德侧 FloatWindowsManage 没有任何圆角入口，见 CornerMask 类注释）。
     * 遮罩必须与浮窗逐帧同步，否则拖动分隔条时会露出一条直角边。
     */
    private fun syncCornerMask(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        // 遮罩要复刻容器那条竖向渐变，所以必须把「渐变在整屏上的真实范围」传进去。
        // 注意不能假设从 0 开始：车机上我们的窗口并不贴屏幕顶部（原生分辨率
        // 2560x1600，窗口 frame 从 (128,200) 起），差这一段会让遮罩颜色跟旁边
        // 露出的桌面底色对不上，四个角就会显出淡淡的方块。
        val loc = IntArray(2)
        container.getLocationOnScreen(loc)
        CornerMask.sync(
            this, x, y, w, h,
            bgTop = loc[1],
            bgBottom = loc[1] + container.height,
            night = isNightNow()
        )
    }

    private fun isNightNow(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    companion object {
        /** 设置页改了壁纸后发的广播 */
        private const val WALLPAPER_ACTION = "com.a07.desktop.WALLPAPER_CHANGED"

        /** 打印每次推浮窗几何的详细日志（拖动时每帧一条，默认关） */
        private const val VERBOSE_GEO = false
        private const val PREF_MEDIA_TIME = "media_time_mode"
        private const val PREF_LEFT_PCT = "left_pct"
        private const val PREF_FRAME = "float_frame_ratios"
        private const val TAG = "A07Desktop"

        /** onSlideWidgetShow 的收起值 */
        private const val SLIDE_HIDDEN = 0

        /** 触发隐藏/恢复的手指数 */
        /** 当前活着的桌面实例，DebugReceiver 通过它驱动隐藏/恢复 */
        @Volatile
        var instance: DesktopActivity? = null
            private set

        private const val FINGER_COUNT = 2
        /** 多指滑动的触发位移（px）；2560x1600@160dpi 下 90px 偏小，易误触 */
        private const val SWIPE_THRESHOLD = 120f

        private const val PREF_LEFT_PX = "left_px"
        private const val PREF_SWAPPED = "swapped"
        private const val PREF_FULLSCREEN = "fullscreen"

    }
}
