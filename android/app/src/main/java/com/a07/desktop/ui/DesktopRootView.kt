package com.a07.desktop.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout

/**
 * 双槽容器：左右两块玻璃卡 + 中间拖拽短柄。
 *
 * 交互：
 *   拖中间短柄      调宽度，松手吸附到档位
 *   点窗口顶部三点钮 带动画互换左右
 *   双击某张卡      该卡全屏，再双击退出全屏
 *
 * 档位用**绝对像素**定义，不是百分比。因为巡航栏弹出时可用宽度会从 2464 缩到 1756，
 * 按百分比算窗口会被等比压细，各档位对应的机型形态就失真了。
 *
 *   589px = 1280 / (2868/1320)  iPhone 18 Pro Max 竖握
 *   797px = 1280 / (2120/1320)  阔直板（华为 Pura X 内屏 16:10）
 *  1280px = 1280 / 1           正方 1:1
 *   右侧同样适用这两个档位（按拖动方向判定）
 *
 * 不在档位上的自由宽度，在巡航栏弹出时**按比例压缩**，保持相对关系。
 *
 * 宽度不够时只压左边那档能让步的：始终保证两侧都不小于 589。
 */
class DesktopRootView(ctx: Context) : LinearLayout(ctx) {

    companion object {
        private const val GAP_H = 8
        private const val GAP_V = 20
        private const val CARD_GAP = 16

        /** 卡片内容内缩（与 SlotView.INSET 同源，见 Metrics） */
        private const val CARD_INSET = Metrics.CARD_INSET

        /** iPhone 18 Pro Max：2868 × 1320 → 高宽比 2.1727 */
        private const val ASPECT_IPHONE = 2.172727f

        /** 阔直板 Pura X 内屏：2120 × 1320 → 高宽比 1.6061 */
        private const val ASPECT_PURA_X = 1.6060606f

        /** 尺寸还没测出来时的兜底可视高度：1280 - 2×20 - 2×4 = 1232 */
        private const val FALLBACK_CARD_H = 1232f

        /** 近档判定阈值：拖过档位一半就算跳档 */
        private const val SNAP_TOLERANCE = 24f

        /**
         * 拖拽命中半宽（像素）。
         * 视觉上的手柄只有 9px 宽，手指根本对不准，
         * 所以把判定放到容器层：缝隙左右各 44px 内都算抓住，命中区共 88px。
         */
        private const val HIT_HALF = 44f
    }

    private val leftSlot = SlotView(ctx, "导航")
    private val rightSlot = SlotView(ctx, "媒体")
    private val divider = SplitHandle(ctx)

    /** 左窗目标宽度（像素），真正的状态 */
    private var leftPx = 0f

    /** 用户还没动过布局时，每次都按当前高度重新落默认档（Pura X），避免多轮布局把默认值带偏 */
    private var userTouched = false

    /** 从存档恢复后，首次布局要把旧高度算出的像素贴到新档位上 */
    private var needSnapAfterRestore = false

    /** 由 leftPx 换算出来的权重百分比，仅用于 LinearLayout 分配 */
    private var ratio = 65f

    /** 导航卡自身的宽度百分比：交换位置时不变，宽度跟着卡片走 */
    private var navRatio = 65f

    /** 是否已经应用过保存的布局；有保存值就不再用默认档位覆盖 */
    private var hasSavedLayout = false

    /** 用户最后一次设定的比例（%），窗口尺寸变化时按它重算，避免"看起来回 5:5" */
    private var savedPct = -1f

    private var fullscreen = 0
    /** 全屏的两种形态：false = 窗口放大（保留卡片界面），true = 只显示歌词 */
    private var lyricsOnly = false
    /** 巡航栏隐藏：窗口吃满整屏高度时判定 */
    private var dockHidden = false
    private var swapped = false

    private var downX = 0f
    private var startLeftPx = 0f
    private var animating = false

    /** 手势回调，给上层写日志用 */
    var onGesture: ((String) -> Unit)? = null

    /** 布局状态发生变化（比例 / 互换 / 全屏），由 Activity 负责持久化 */
    var onStateChanged: (() -> Unit)? = null

    /**
     * 布局动画结束、位置真正稳定。
     *
     * 换位用 translationX 做滑动，动画期间 `getLocationOnScreen` 会把位移算进去，
     * 那时推给高德浮窗的坐标是错的（会盖住中间分隔柱）。这个回调用于动画结束后
     * 补一次正确几何。
     */
    var onLayoutSettled: (() -> Unit)? = null

    /** 是否正在跑换位动画（此时推浮窗几何会拿到偏移坐标） */
    fun isAnimating(): Boolean = animating

    /**
     * 拖动分隔条时每帧都会调用。
     *
     * 参数是这一帧算好的左窗宽（px），调用方可以据此**立即**推出浮窗几何，
     * 不必等 NavCardView 重新布局（布局要下一帧才发生，高德浮窗会落后于手指）。
     */
    var onDragStep: ((Int) -> Unit)? = null

    /**
     * 给定"这一帧"的左窗宽，算出导航卡在本容器内的矩形（不依赖布局是否已完成）。
     *
     * 拖动分隔条时 leftPx 已是最新值，但子 View 的位置要等下一帧重新布局才更新，
     * 那时读 navCard.getLocationOnScreen() 拿到的是上一帧的旧值 —— 浮窗因此滞后。
     * 返回 intArrayOf(left, top, width, height)，坐标相对本容器左上角。
     */
    fun navRectNow(leftPxPx: Int): IntArray {
        val avail = availableWidth()
        val h = (height - paddingTop - paddingBottom).coerceAtLeast(1)
        val navW = if (swapped) (avail - leftPxPx).toInt() else leftPxPx
        val left = if (swapped) (paddingLeft + leftPxPx + CARD_GAP) else paddingLeft
        return intArrayOf(left, paddingTop, navW.coerceAtLeast(1), h)
    }

    private val dividerGesture = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            if (fullscreen != 0) return false
            downX = e.rawX
            startLeftPx = leftPx
            divider.setDragging(true)
            return true
        }

        override fun onScroll(
            e1: MotionEvent?,
            e2: MotionEvent,
            distanceX: Float,
            distanceY: Float
        ): Boolean {
            if (fullscreen != 0) return false
            val avail = availableWidth()
            leftPx = (startLeftPx + (e2.rawX - downX))
                .coerceIn(minWindowW(), (avail - minWindowW()).coerceAtLeast(minWindowW()))
            updateRatio()
            applyLayout()
            onDragStep?.invoke(leftPx.toInt())
            return true
        }
    })

    init {
        setOnApplyWindowInsetsListener { _, insets ->
            android.util.Log.i(
                "A07Inset",
                "bottom=" + insets.systemWindowInsetBottom +
                    " 高=" + height +
                    " 屏高=" + resources.displayMetrics.heightPixels
            )
            insets
        }
        orientation = HORIZONTAL
        weightSum = 100f
        setPadding(GAP_H, GAP_V, GAP_H, GAP_V)
        clipChildren = false
        clipToPadding = false

        divider.setDragging(false)
        divider.setOnTouchListener { _, e ->
            dividerGesture.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                snapToStop()
                divider.setDragging(false)
            } else if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
                divider.setDragging(false)
            }
            true
        }

        attachDoubleTap(leftSlot, 1)
        attachDoubleTap(rightSlot, 2)
        leftSlot.onSwapTap = { animateSwap() }
        rightSlot.onSwapTap = { animateSwap() }

        updateRatio()
        rebuildChildren()
    }

    // ---------- 大命中区拖拽 ----------

    private var activeDrag = false

    /** 缝隙中心的 x（相对本容器） */
    private fun dividerCenterX(): Float {
        val d = divider
        if (d.width == 0) return width / 2f
        return d.x + d.width / 2f
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            activeDrag = fullscreen == 0 &&
                kotlin.math.abs(ev.x - dividerCenterX()) <= HIT_HALF
            if (activeDrag) {
                userTouched = true
                onGesture?.invoke("接手拖拽：downX=${ev.x.toInt()} 缝隙中心=${dividerCenterX().toInt()}")
                downX = ev.rawX
                startLeftPx = leftPx
                divider.setDragging(true)
            }
        }
        return activeDrag
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!activeDrag) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val avail = availableWidth()
                userTouched = true
                hasSavedLayout = true
                leftPx = (startLeftPx + (ev.rawX - downX))
                    .coerceIn(minWindowW(), (avail - minWindowW()).coerceAtLeast(minWindowW()))
                updateRatio()
                applyLayout()
                onDragStep?.invoke(leftPx.toInt())
            }
            MotionEvent.ACTION_UP -> {
                onGesture?.invoke("拖拽结束 leftPx=${leftPx.toInt()}")
                snapToStop()
                divider.setDragging(false)
                activeDrag = false
            }
            MotionEvent.ACTION_CANCEL -> {
                divider.setDragging(false)
                activeDrag = false
            }
        }
        return true
    }

    // ---------- 宽度与档位 ----------

    /** 卡片可视高度：容器高 - 上下内边距 - 卡片自身内缩 */
    private fun cardHeight(): Float {
        val h = height - paddingTop - paddingBottom - CARD_INSET * 2
        return if (h > 0) h.toFloat() else FALLBACK_CARD_H
    }

    /** 单窗最小宽度：按 iPhone 比例由当前高度算出 */
    private fun minWindowW(): Float = cardHeight() / ASPECT_IPHONE

    /** 三个档位的目标宽度：由当前卡片高度按对应机型的比例反算 */
    private fun stopPixels(): FloatArray {
        val h = cardHeight()
        return floatArrayOf(h / ASPECT_IPHONE, h / ASPECT_PURA_X, h)
    }

    /** 可用宽度（扣掉左右 padding 和缝隙） */
    private fun availableWidth(): Float =
        (width - paddingLeft - paddingRight - CARD_GAP).toFloat().coerceAtLeast(1f)

    /** 由 leftPx 反算权重 */
    private fun updateRatio() {
        val availNow = availableWidth()
        if (availNow > 0) savedPct = (leftPx / availNow * 100f).coerceIn(1f, 99f)
        val avail = availableWidth()
        ratio = (leftPx / avail * 100f).coerceIn(1f, 99f)
        // leftPx 是"屏幕左侧"的宽度；换算成"导航卡自己"的宽度
        navRatio = if (swapped) (100f - ratio) else ratio
    }

    /**
     * 屏幕上第一个子 View（= 屏幕左侧窗口）应该分到多少权重。
     *
     * **必须恒等于 ratio**：leftPx 的语义就是"屏幕左窗宽"，而 rebuildChildren() 保证
     * 第 0 个子 View 一定是屏幕左侧那张卡。以前这里写成 `if (swapped) 100-navRatio else navRatio`，
     * 和 updateRatio() 里的 `navRatio = if (swapped) 100-ratio else ratio` 正好互相抵消，
     * 表面上看恒等于 ratio —— 但 applyLayout() 按"卡片身份"（leftSlot/rightSlot）而不是
     * "子 View 序号"去设权重，一旦 swapped 变化而没 rebuildChildren()，
     * 权重就落到了错误的那张卡上，表现就是"拖左边右边动 / 方向反"。
     */
    private fun firstWeight(): Float = ratio

    /** 当前宽度下，某个窗口能落脚的档位（像素） */
    private fun stopsForCurrentWidth(): FloatArray {
        val avail = availableWidth()
        val minW = minWindowW()
        val maxLeft = (avail - minW).coerceAtLeast(minW)
        val fixed = stopPixels().filter { it in minW..maxLeft }
        return (fixed + minW + maxLeft).distinct().sorted().toFloatArray()
    }

    /**
     * 松手吸附。
     *
     * 档位是"窗口宽度 = 589 / 797 / 1280"，对左右两个窗口都成立：
     *   往左拖 → 收缩的是左窗，按左窗宽度吸附
     *   往右拖 → 收缩的是右窗，按右窗宽度吸附，再换算回左窗
     * 否则右窗永远只能拿"剩余宽度"，到不了 Pura X 那档。
     */
    private fun snapToStop() {
        if (fullscreen != 0) return
        val avail = availableWidth()
        val minW = minWindowW()
        val maxLeft = (avail - minW).coerceAtLeast(minW)
        val stops = stopsForCurrentWidth()

        // 两个候选：把左窗吸附到最近档 vs 把右窗吸附到最近档，谁跳得少用谁。
        // 只按拖动方向判断会出错：右窗已经压到最小时，用户往左拖是想把右窗放大到 Pura X，
        // 这时的"方向"是向左，但真正在吸的是右窗。
        val rightNow = avail - leftPx
        val leftCand = stops.minByOrNull { kotlin.math.abs(it - leftPx) } ?: leftPx
        val rightStop = stops.minByOrNull { kotlin.math.abs(it - rightNow) } ?: rightNow
        val rightCand = (avail - rightStop).coerceIn(minWindowW(), maxLeft)

        val target = if (kotlin.math.abs(leftCand - leftPx) <= kotlin.math.abs(rightCand - leftPx)) {
            leftCand
        } else {
            rightCand
        }

        if (target == leftPx) return
        leftPx = target
        updateRatio()
        applyLayout()
        onStateChanged?.invoke()
        onGesture?.invoke(
            "吸附 左${leftPx.toInt()} / 右${(avail - leftPx).toInt()}px（${ratio.toInt()}%）"
        )
    }

    /** 重置到 Pura X 档（中间档）并落盘 */
    private var pendingPura = false

    /** 请求恢复到 Pura X 档；等下次布局算完再落位，避免拿到错误的高度 */
    /** 调试：强制某个宽度档，用来逐档验证版式 */
    fun forceRatio(px: Int) {
        userTouched = true
        hasSavedLayout = true
        post {
            leftPx = px.toFloat().coerceIn(minWindowW(), (availableWidth() - minWindowW()).coerceAtLeast(minWindowW()))
            updateRatio()
            applyLayout()
            onStateChanged?.invoke()
        }
    }

    fun requestPuraRatio() {
        userTouched = true
        hasSavedLayout = true
        val apply = Runnable {
            leftPx = stopPixels().getOrNull(1) ?: minWindowW()
            leftPx = leftPx.coerceIn(minWindowW(), (availableWidth() - minWindowW()).coerceAtLeast(minWindowW()))
            updateRatio()
            applyLayout()
            onStateChanged?.invoke()
            android.util.Log.i("A07Desktop", "重置到 Pura X 档 leftPx=" + leftPx.toInt())
        }
        if (height > 0) post(apply) else pendingPura = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)

        // 巡航栏隐藏时窗口会吃满整屏（平时 1544）；启动/切换时高度会跳变，需防抖
        postDelayed({
            val settled = height
            val hidden = settled >= 1590
            if (hidden != dockHidden) {
                dockHidden = hidden
                android.util.Log.i("A07Dock", "巡航栏隐藏=" + hidden + " 稳定高=" + settled)
                syncLyricsMode()
            }
        }, 800)
        if (w == oldw) return
        post {
            val avail = availableWidth()
            val minW = minWindowW()
            val maxLeft = (avail - minW).coerceAtLeast(minW)
            val before = leftPx

            if (!userTouched && !hasSavedLayout) {
                // 还没交互过：每次布局都重新落 Pura X 档，保证默认值是当前高度下的正确像素
                leftPx = stopPixels().getOrNull(1) ?: minW
            } else {
                val oldAvailRaw = (oldw - paddingLeft - paddingRight - CARD_GAP).toFloat()
                val oldAvail = oldAvailRaw.coerceAtLeast(1f)
                // 停在档位上（或另一侧正好是最小宽）→ 保住绝对宽度；其余按比例压缩
                val onStop = stopPixels().any { kotlin.math.abs(it - leftPx) < 4f } ||
                    kotlin.math.abs((oldAvail - leftPx) - minW) < 4f
                leftPx = when {
                    savedPct > 0f -> avail * savedPct / 100f          // 有百分比就按百分比，绝不漂移
                    oldAvailRaw > 200f -> leftPx / oldAvail * avail
                    else -> leftPx
                }
            }

            if (pendingPura) {
                pendingPura = false
                leftPx = stopPixels().getOrNull(1) ?: minW
            }

            leftPx = leftPx.coerceIn(minW, maxLeft)


            updateRatio()
            applyLayout()
            onGesture?.invoke(
                "宽度变化 avail=${avail.toInt()} leftPx=${leftPx.toInt()} " +
                    "min=${minW.toInt()} 档位=" + stopPixels().joinToString("/") { it.toInt().toString() } +
                    if (before == leftPx) " 未变" else ""
            )
        }
    }

    // ---------- 布局 ----------

    private fun rebuildChildren() {
        val first = if (swapped) rightSlot else leftSlot
        val second = if (swapped) leftSlot else rightSlot
        val firstFull = (fullscreen == 1 && first === leftSlot) ||
            (fullscreen == 2 && first === rightSlot)

        removeAllViews()
        when (fullscreen) {
            0 -> {
                val fw = firstWeight()
                addView(first, LayoutParams(0, LayoutParams.MATCH_PARENT, fw))
                addView(divider, LayoutParams(CARD_GAP, LayoutParams.MATCH_PARENT))
                addView(second, LayoutParams(0, LayoutParams.MATCH_PARENT, 100f - fw))
                divider.visibility = VISIBLE
                first.visibility = VISIBLE
                second.visibility = VISIBLE
            }
            else -> {
                addView(first, LayoutParams(0, LayoutParams.MATCH_PARENT, if (firstFull) 100f else 0f))
                addView(divider, LayoutParams(0, LayoutParams.MATCH_PARENT))
                addView(second, LayoutParams(0, LayoutParams.MATCH_PARENT, if (firstFull) 0f else 100f))
                divider.visibility = GONE
                first.visibility = if (firstFull) VISIBLE else GONE
                second.visibility = if (firstFull) GONE else VISIBLE
            }
        }
    }

    /**
     * 子 View 顺序是否与当前 swapped 一致。
     *
     * 不变量：fullscreen==0 时 child0 必须是"屏幕左侧"那张卡、child2 是右侧。
     * 这是整个布局的唯一真相来源 —— 权重按下标设，下标又由 swapped 决定。
     */
    private fun orderMatches(): Boolean {
        if (fullscreen != 0) return true
        if (childCount != 3) return false
        val wantFirst = if (swapped) rightSlot else leftSlot
        return getChildAt(0) === wantFirst && getChildAt(2) !== wantFirst
    }

    /**
     * 按"子 View 下标"下发权重。
     *
     * 以前这里按卡片身份（leftSlot / rightSlot）去找 layoutParams，
     * 但 restorePct() 只调 applyLayout() 不调 rebuildChildren()，
     * swapped 变了而顺序没变 → 权重被设到错误的那张卡上，
     * 表现就是"拖动分隔条时屏幕上动的是另一张卡 / 方向反"。
     * 现在顺序不一致就先重建，再按下标设权重。
     */
    private fun applyLayout() {
        if (fullscreen != 0) return
        if (!orderMatches()) {
            rebuildChildren()
            return
        }
        val fw = firstWeight()
        val c0 = getChildAt(0)
        val c2 = getChildAt(2)
        (c0.layoutParams as LayoutParams).weight = fw
        (c2.layoutParams as LayoutParams).weight = 100f - fw
        c0.requestLayout()
        c2.requestLayout()
        // 分隔条的点击/拖拽命中区靠它自己的位置，重建后要跟着刷新
        divider.requestLayout()
    }

    /**
     * 比例钮循环：567 → 767 → 1232 → **吃满另一块**（窗口模式，保留界面）→ 回到 567。
     * side = 1 左窗 / 2 右窗，决定"吃满"时谁放大。
     */
    fun cycleRatio(side: Int) {
        val stops = intArrayOf(567, 767, 1232)
        val avail = availableWidth()

        // 当前处于全屏：先退出，回到最大档
        if (fullscreen != 0) {
            fullscreen = 0
            lyricsOnly = false
            leftPx = 1232f.coerceIn(minWindowW(), (avail - minWindowW()).coerceAtLeast(minWindowW()))
            userTouched = true
            updateRatio()
            rebuildChildren()
            syncLyricsMode()
            applyLayout()
            onStateChanged?.invoke()
            onGesture?.invoke("退出全屏，回到 1232")
            return
        }

        val cur = leftPx.toInt()
        val idx = stops.indexOfFirst { kotlin.math.abs(it - cur) < 40 }

        // 已在最大档：再点就吃掉另一块
        if (idx == stops.lastIndex || (idx < 0 && cur >= 1200)) {
            fullscreen = side
            lyricsOnly = false
            userTouched = true
            rebuildChildren()
            syncLyricsMode()
            onStateChanged?.invoke()
            onGesture?.invoke("吃满另一块（窗口全屏 side=$side）")
            return
        }

        val next = stops[if (idx < 0) 0 else idx + 1]
        leftPx = next.toFloat().coerceIn(minWindowW(), (avail - minWindowW()).coerceAtLeast(minWindowW()))
        userTouched = true
        updateRatio()
        applyLayout()
        onStateChanged?.invoke()
        onGesture?.invoke("比例切换：${leftPx.toInt()}px（${ratio.toInt()}%）")
    }

    /** 供卡片内部（如封面区域）触发的双击，行为与窗口双击一致 */
    fun handleCardDoubleTap(isMedia: Boolean) {

        // 槽位标识固定：1=左槽(导航) 2=右槽(媒体)，与是否互换无关
        val side = if (isMedia) 2 else 1
        val isMediaSlot = isMedia
        when {
            fullscreen != side -> { fullscreen = side; lyricsOnly = false }
            !lyricsOnly && isMediaSlot -> lyricsOnly = true
            else -> { fullscreen = 0; lyricsOnly = false }
        }
        rebuildChildren()
        syncLyricsMode()
        onStateChanged?.invoke()
        onGesture?.invoke(
            when {
                fullscreen == 0 -> "双击：退出全屏"
                lyricsOnly -> "双击：歌词全屏"
                else -> "双击：窗口全屏"
            }
        )
    }

    /** 调试用：直接把布局切到指定状态 */
    fun forceState(fs: Int, onlyLyrics: Boolean) {
        fullscreen = fs
        lyricsOnly = onlyLyrics
        rebuildChildren()
        syncLyricsMode()
        onStateChanged?.invoke()
        android.util.Log.i("A07Force", "强制状态 fullscreen=" + fs + " lyricsOnly=" + onlyLyrics)
    }

    // ---------- 手势 ----------

    /** 双击卡片：进 / 出全屏 */
    private fun attachDoubleTap(view: View, side: Int) {
        var lastTapAt = 0L
        var lastX = 0f
        var lastY = 0f
        var downX0 = 0f
        var downY0 = 0f
        view.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                downX0 = e.rawX
                downY0 = e.rawY
            }
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val dx = e.rawX - downX0
                val dy = e.rawY - downY0
                // 位移超过 20px 就不算点击，避免拖动被当成双击
                if (kotlin.math.abs(dx) > 20f || kotlin.math.abs(dy) > 20f) {
                    lastTapAt = 0L
                    return@setOnTouchListener true
                }
                val now = System.currentTimeMillis()
                val near = kotlin.math.abs(e.rawX - lastX) < 80f &&
                    kotlin.math.abs(e.rawY - lastY) < 80f
                if (now - lastTapAt < 500L && near) {
                    lastTapAt = 0L
                    // 媒体永远在 rightSlot，与是否互换无关
                    val isMediaSlot = view === rightSlot
                    when {
                        // 没全屏 → 窗口全屏（保留界面）
                        fullscreen != side -> {
                            fullscreen = side
                            lyricsOnly = false
                        }
                        // 已是窗口全屏：媒体窗再双击一次变歌词全屏；其它窗直接退出
                        !lyricsOnly && isMediaSlot -> lyricsOnly = true
                        // 其余情况：退出全屏
                        else -> {
                            fullscreen = 0
                            lyricsOnly = false
                        }
                    }
                    rebuildChildren()
                    syncLyricsMode()
                    onStateChanged?.invoke()
                    onGesture?.invoke(
                        when {
                            fullscreen == 0 -> "双击：退出全屏"
                            lyricsOnly -> "双击：歌词全屏"
                            else -> "双击：窗口全屏"
                        }
                    )
                } else {
                    lastTapAt = now
                    lastX = e.rawX
                    lastY = e.rawY
                }
            }
            true
        }
    }

    /**
     * 带过渡动画的左右互换：先滑开淡出，交换顺序，再从反方向滑入淡入。
     *
     * 不连贯的两个原因（2026-12-07 修）：
     * 1. 中段 `swapSlots()` 拿着**换位前**的 ratio 去 `rebuildChildren()`，
     *    第一帧权重是旧的、下一帧才被 updateRatio/applyLayout 纠正 → 看到"错位一闪"。
     *    已改成 swapSlots 内部先 updateRatio 再重建。
     * 2. 滑动距离写死 `density*56`（=56px），而两张卡宽 1900 / 568，
     *    56px 的位移在 1900px 的卡上几乎看不出来，只剩"淡出又淡入"，
     *    读起来就是"闪了一下"而不是"换位"。改成按各自卡宽的比例滑动。
     */
    private fun animateSwap() {
        if (animating) return
        if (fullscreen != 0 || childCount < 3) {
            swapSlots()
            return
        }
        animating = true
        val first = getChildAt(0)
        val second = getChildAt(2)
        // 位移按各自卡宽取 18%，并夹在 [56, 260]：小卡不飘走，大卡也能看出方向
        val dFirst = (first.width * 0.18f).coerceIn(56f, 260f)
        val dSecond = (second.width * 0.18f).coerceIn(56f, 260f)

        val out = ValueAnimator.ofFloat(0f, 1f).apply { duration = 180 }
        out.addUpdateListener {
            val t = it.animatedValue as Float
            first.translationX = -dFirst * t
            first.alpha = 1f - t
            second.translationX = dSecond * t
            second.alpha = 1f - t
        }
        out.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                first.translationX = 0f
                first.alpha = 1f
                second.translationX = 0f
                second.alpha = 1f

                swapSlots()

                val n1 = getChildAt(0)
                val n2 = getChildAt(2)
                val eFirst = (n1.width * 0.18f).coerceIn(56f, 260f)
                val eSecond = (n2.width * 0.18f).coerceIn(56f, 260f)
                n1.translationX = eFirst
                n1.alpha = 0f
                n2.translationX = -eSecond
                n2.alpha = 0f

                val enter = ValueAnimator.ofFloat(0f, 1f).apply { duration = 200 }
                enter.addUpdateListener {
                    val t = it.animatedValue as Float
                    n1.translationX = eFirst * (1f - t)
                    n1.alpha = t
                    n2.translationX = -eSecond * (1f - t)
                    n2.alpha = t
                }
                enter.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) {
                        animating = false
                        onGesture?.invoke("三点钮换位完成")
                        // 动画结束后再推一次浮窗几何（动画期间 translateX 会污染坐标）
                        post { onLayoutSettled?.invoke() }
                    }
                })
                enter.start()
            }
        })
        out.start()
    }

    private fun swapSlots() {
        // 宽度由每张卡自己的 navRatio 决定，交换位置不会改变各自宽度。
        // leftPx 的语义是"屏幕左窗宽"，换位后左窗换成了另一张卡，
        // 必须同步换算，否则 updateRatio() 会把 navRatio 算反：
        //   换位后第一次 updateRatio() → ratio = leftPx/avail（错值）→ navRatio 跟着错，
        //   等到 onSizeChanged / 下次启动读 savedPct 时，导航卡就被压成媒体卡的宽度。
        val avail = availableWidth()
        val navW = avail * (navRatio / 100f)
        swapped = !swapped
        val minW = minWindowW()
        val maxLeft = (avail - minW).coerceAtLeast(minW)
        leftPx = (if (swapped) (avail - navW) else navW).coerceIn(minW, maxLeft)
        // 顺序：先把 leftPx/ratio 算对，再重建子树。
        // 反过来的话 rebuildChildren() 会拿着换位前的旧 ratio 设权重，
        // 先闪一帧错位，再被 updateRatio/applyLayout 纠正 —— 这就是"换位动画不连贯"。
        updateRatio()
        rebuildChildren()
        onStateChanged?.invoke()
        android.util.Log.i(
            "A07Desktop",
            "换位后 swapped=" + swapped + " navRatio=" + navRatio.toInt() +
                "% 左侧=" + (if (swapped) "媒体" else "导航") +
                " 左权重=" + firstWeight().toInt()
        )
    }

    /** 是否处于"只剩背景"的隐藏态 */
    var slotsHidden = false
        private set

    /**
     * 整组窗口的显示/隐藏（三指下滑 / 点击恢复）。
     *
     * 隐藏时下沉并淡出，最后置为 INVISIBLE，这样点击会落到背景上，
     * 不会误触到看不见的卡片。
     */
    fun setSlotsVisible(visible: Boolean, animate: Boolean) {
        if (slotsHidden == !visible) return
        slotsHidden = !visible
        // 上一段动画还可能在跑（隐藏后立刻上滑恢复），先掐掉，否则两段
        // ValueAnimator 同时改 alpha/translationY，会互相打架表现为"没反应"。
        slotsAnim?.cancel()
        slotsAnim = null
        val views = listOf(leftSlot, rightSlot, divider)
        val from = if (visible) 0f else 1f
        val to = if (visible) 1f else 0f
        val dy = resources.displayMetrics.density * 48f

        if (!animate) {
            views.forEach {
                it.alpha = to
                it.translationY = if (visible) 0f else dy
                it.visibility = if (visible) VISIBLE else INVISIBLE
            }
            return
        }

        views.forEach { it.visibility = VISIBLE }
        val anim = ValueAnimator.ofFloat(from, to).apply {
            duration = 220
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                views.forEach {
                    it.alpha = t
                    it.translationY = dy * (1f - t)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (!visible) views.forEach { it.visibility = INVISIBLE }
                }
            })
        }
        slotsAnim = anim
        anim.start()
    }

    private var slotsAnim: ValueAnimator? = null

    /** 把"是否全屏"传给媒体卡：全屏时歌词只显示三行 */
    private fun syncLyricsMode() {
        (mediaContent as? com.a07.desktop.media.MediaCardView)
            ?.setLyricsCompact(fullscreen != 0 && (lyricsOnly || dockHidden))
        (mediaContent as? com.a07.desktop.media.MediaCardView)
            ?.setCardWide(fullscreen != 0)
    }

    private var mediaContent: View? = null

    /** 往指定窗口塞真实内容（"导航" / "媒体"） */
    fun setContentFor(slotName: String, view: View) {
        when (slotName) {
            "导航" -> leftSlot.setContent(view)
            "媒体" -> {
                (view as? com.a07.desktop.media.MediaCardView)?.onDoubleTap = {
                    handleCardDoubleTap(true)
                }
                rightSlot.setContent(view)
                mediaContent = view
                syncLyricsMode()
            }
        }
    }

    fun applyNight(night: Boolean) {
        leftSlot.applyNight(night)
        rightSlot.applyNight(night)
        divider.applyNight(night)
    }

    /** 当前状态快照：左窗宽度、是否互换、全屏状态 */
    fun snapshot(): Triple<Float, Boolean, Int> = Triple(leftPx, swapped, fullscreen)

    /**
     * 导航卡此刻是否真的在屏上。
     * 全屏 2 时导航整块让位给媒体（歌词全屏也走这条），浮窗必须一起收掉，
     * 否则高德 overlay 会孤零零盖在歌词上面。
     */
    fun isNavOnScreen(): Boolean = fullscreen == 0 || fullscreen == 1

    /** 恢复上次状态（宽度会在首次布局后按可用宽自动夹紧） */
    fun restorePct(pct: Float, sw: Boolean, fs: Int) {
        savedPct = pct.coerceIn(1f, 99f)
        userTouched = true
        hasSavedLayout = true
        swapped = sw
        fullscreen = fs
        post {
            val avail = availableWidth()
            if (avail > 0) leftPx = (avail * savedPct / 100f)
                .coerceIn(minWindowW(), (avail - minWindowW()).coerceAtLeast(minWindowW()))
            updateRatio()
            applyLayout()
        }
    }

    fun ratioPercent(): Float = if (savedPct > 0f) savedPct else ratio

    fun restore(leftPxPx: Float, sw: Boolean, fs: Int) {
        userTouched = true
        hasSavedLayout = true
        needSnapAfterRestore = true
        leftPx = leftPxPx
        swapped = sw
        fullscreen = fs
        updateRatio()
        rebuildChildren()
    }

    fun currentRatioText(): String = "${leftPx.toInt()}px / ${ratio.toInt()}%"
}
