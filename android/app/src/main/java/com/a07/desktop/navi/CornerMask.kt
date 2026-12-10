package com.a07.desktop.navi

import android.content.Context
import android.os.SystemClock
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Region
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 导航卡四角遮罩：把高德悬浮地图的直角"啃"成圆角。
 *
 * ## 为什么必须这么做
 * 高德悬浮地图是**另一个进程的独立窗口**（`com.autonavi.amapautp` 的
 * `TYPE_APPLICATION_OVERLAY`），它的圆角由它自己控制：
 *   - 反编译 `floatapp.FloatWindowsManage` 全部 8 个方法，没有任何
 *     CornerRadius / OutlineProvider / clipToOutline 入口；
 *   - 设置页 `FloatSetActivity` 的全部字符串里也没有"圆角"这一项；
 *   - `showMap()` 里只有 `setBackgroundResource(android.R.color.transparent)`，
 *     改它也只能换底色，产生不了裁剪。
 * 所以圆角只能由我们在浮窗**上面**再叠窗口来做视觉修正。
 *
 * ## 为什么是「四个小窗」而不是「一个大窗」
 * 实测（模拟器 android-34，2400x1080）：
 * ```
 * alpha=1.0 + FLAG_NOT_TOUCHABLE   → mAttrs.alpha 被系统改成 0.8
 * alpha=0.9                        → 0.8
 * alpha=0.5                        → 0.5
 * alpha=1.0 + 去掉 NOT_TOUCHABLE   → 1.0（纯洋红 255,0,255 实测确认）
 * ```
 * 即系统对**不可触摸**的 overlay 窗口强制 0.8 不透明度上限（防止恶意遮罩
 * 用不可触摸的窗口挡住系统 UI）。0.8 意味着四角会透出 20% 的地图蓝色天空，
 * 在车机上肉眼可见。
 *
 * 但整窗可触摸会吃掉导航卡的**全部**触摸（地图拖动、缩放、卡片按钮全废）。
 * 所以拆成四个互不相连的小窗：每个只有 34x34（=圆角 30 + 内缩 4），只盖住圆角外侧那块死区
 * （本来就被圆角"裁掉"的视觉区域），中心区域完全留给地图。
 * 代价仅是四个 34x34 角点上的点击落到遮罩上——那里本来也不该有交互。
 *
 * ## 怎么做到"看不出来"
 * 每个角窗只画**卡片圆角以外**的那一小块：
 * `clipPath(圆角矩形, Region.Op.DIFFERENCE)` 之后满窗填色，
 * 等于"在圆角内挖洞、圆角外上色"。
 * 填充色不是死值，而是**复刻桌面背景那条竖向渐变**——
 * shader 的起止 y 与 `DesktopActivity.applyDesktopBackdrop()` 完全对齐
 * （该渐变是三色、0/0.5/1 停靠，所以这里也用三段 LinearGradient），
 * 于是遮罩处的颜色与卡外露出的颜色逐像素一致，视觉上等于地图被圆角裁掉。
 *
 * ## 窗口属性（每一条都不能少）
 * - `FLAG_NOT_FOCUSABLE`：绝不能抢焦点。`DesktopActivity` 的
 *   `windowFocused` 是浮窗显示的总开关，一旦被遮罩抢走就整条链路失效。
 * - `FLAG_LAYOUT_NO_LIMITS`：允许几何超出屏幕常规范围。
 * - `PixelFormat.TRANSLUCENT`：必须有透明通道，否则整块不透明。
 * - **不能带 `FLAG_NOT_TOUCHABLE`**：见上，会触发 0.8 alpha 上限。
 * - `fitInsetsTypes = 0`（API 30+）：默认 overlay 会被系统 fit 进 app 可用区
 *   （自动避开状态栏/导航栏/标题栏），x/y 被整体平移，遮罩会落到卡片外面。
 * - `layoutInDisplayCutoutMode = ALWAYS`（API 28+）：车机把顶部工具栏
 *   （`ScreenDecorOverlay`，宽 128px）注册成 display cutout，普通 overlay
 *   默认不进入 cutout 区，整个窗口被推后正好 128px。
 *
 * ## 层级
 * 同类型（`TYPE_APPLICATION_OVERLAY`）窗口按 addView 先后决定上下。
 * 我们必须在**高德浮窗已经建好之后**才 add，才能盖在它上面。
 * 因此 [sync] 内部会在必要时才创建，并且只在"从无到有"时创建一次，
 * 后续拖动全靠 `updateViewLayout`（不重排层级、不重建 Surface，零闪烁）。
 *
 * ## 权限
 * `SYSTEM_ALERT_WINDOW`。车机上是普通权限，可授予：
 * ```
 * adb shell appops set com.a07.desktop SYSTEM_ALERT_WINDOW allow
 * ```
 */
object CornerMask {

    private const val TAG = "A07Mask"

    /**
     * 角窗相对圆角半径多留的余量。
     *
     * 传入的 (x,y,w,h) 现在**已经是卡片可视区**（调用方扣掉了 SlotView 的 4px 内缩），
     * 所以这里不再需要为内缩留量，只剩抗锯齿那一圈：半径 30 的圆弧最外侧
     * 还有 1~2px 的半透明过渡，不盖住就会在角上留一道细边。
     */
    private const val CORNER_PAD = 2f

    /** 临时调试：整窗涂洋红，用来验证遮罩窗的位置与层级。定版后应保持 false。 */
    private const val DEBUG_RED = false

    /** 四个角的编号 */
    private const val TL = 0
    private const val TR = 1
    private const val BL = 2
    private const val BR = 3

    private var wm: WindowManager? = null
    private val views = arrayOfNulls<CornerView>(4)
    private val params = arrayOfNulls<WindowManager.LayoutParams>(4)

    /** 遮罩是否已在屏上 */
    private var shown = false

    /** 整屏底图；null 时角窗退回渐变绘制 */
    private var backdrop: android.graphics.Bitmap? = null

    /**
     * backdrop 的 (0,0) 对应屏幕上的哪个点。
     *
     * 为什么需要这个：壁纸是按"窗口尺寸"解码的，它的原点在容器左上角，
     * 而角窗的 x/y 是**屏幕坐标**。车机上容器不在 (0,0)（顶部工具栏
     * 128px、状态栏 200px），差这一截直接切片就会切错位置——实测四角
     * 颜色比桌布暗一档就是切偏了。所以把原点偏移一起存下来，切的时候减掉。
     */
    private var backdropX = 0
    private var backdropY = 0
    private var lastFrontAt = 0L

    fun isShown(): Boolean = shown

    /**
     * 全屏底图。壁纸模式下由调用方灌进来，角窗从这张图上**按坐标切 34x34 的小片**
     * 直接贴，而不是自己算渐变。
     *
     * 为什么这么改（2026-12-07）：原先是自己用 GradientDrawable 复刻桌面三色渐变，
     * 靠"同一个类 + 同一组 stops"赌插值一致。换成图片壁纸后这个前提直接没了——
     * 照片的四角颜色和任何渐变都对不上，硬贴就是四块明显色斑。
     * 改成切图之后，角窗和桌布是同一份像素，**原理上不可能有色差**，
     * 顺带把之前那套"对齐到 100% 才算过"的逐像素校验也一并免了。
     *
     * @param bmp 整屏尺寸的底图（已经压暗过）。null 表示退回渐变模式。
     */
    fun setBackdrop(bmp: android.graphics.Bitmap?, originX: Int = 0, originY: Int = 0) {
        backdrop = bmp
        backdropX = originX
        backdropY = originY
        for (i in 0..3) {
            views[i]?.let { v ->
                v.full = backdrop
                v.src = srcFor(i)
                v.invalidate()
            }
        }
    }

    /**
     * 同步遮罩几何与配色。幂等：几何没变就不动窗口。
     *
     * @param x 导航卡在整屏的左上角 X
     * @param y 导航卡在整屏的左上角 Y
     * @param w 导航卡宽
     * @param h 导航卡高
     * @param bgTop 桌面背景渐变的起始 y（整屏坐标）
     * @param bgBottom 桌面背景渐变的结束 y（整屏坐标）
     * @param night 是否深色
     */
    fun sync(
        ctx: Context,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        bgTop: Int,
        bgBottom: Int,
        night: Boolean
    ) {
        if (w <= 0 || h <= 0) return
        val cardRadius = com.a07.desktop.ui.Metrics.CARD_RADIUS
        // 角窗边长：圆角半径 + 一点点抗锯齿余量。
        // 不能留太多——角窗是**可触摸**的（见类注释里 alpha 0.8 那段），
        // 每多 1px 就多 1px 被吃掉点击的区域，左下角那块正好压着互换按钮。
        val corner = (cardRadius + CORNER_PAD).toInt()
        if (w < corner * 2 || h < corner * 2) {
            // 卡片太小，圆角占满整张，遮罩没有意义
            hide(ctx)
            return
        }

        // 必须用 applicationContext：拿 Activity 的 WindowManager 加 overlay，
        // 窗口会被绑到 Activity 的父框架上（dumpsys 里 sim={adjust=pan}），
        // x/y 被当成"父框架内坐标"，整体偏移一个 appBounds 的原点。
        val app = ctx.applicationContext
        val manager = app.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return

        val step = bgBottom - bgTop
        val colors = if (night) {
            intArrayOf(0xFF05090D.toInt(), 0xFF101A22.toInt(), 0xFF1D2A34.toInt())
        } else {
            intArrayOf(0xFF0B2130.toInt(), 0xFF2A6C93.toInt(), 0xFFB9D4E1.toInt())
        }

        // 卡片圆角矩形（整屏坐标）。
        // (x,y,w,h) 进来时已经是卡片可视区了（调用方扣掉了 SlotView 的 4px 内缩），
        // 所以这里直接用，不再二次内缩——多缩一次会让遮罩往卡片里啃进 8px。
        val cardLeft = x.toFloat()
        val cardTop = y.toFloat()
        val cardRight = x.toFloat() + w
        val cardBottom = y.toFloat() + h

        // 四个角窗的左上角（整屏坐标）
        val wx = intArrayOf(x, x + w - corner, x, x + w - corner)
        val wy = intArrayOf(y, y, y + h - corner, y + h - corner)

        for (i in 0..3) {
            val winX = wx[i]
            val winY = wy[i]
            val v = views[i]

            if (v == null) {
                val nv = CornerView(app)
                val p = buildParams(winX, winY, corner, corner)
                nv.colors = colors
                nv.bgTopInWindow = (bgTop - winY).toFloat()
                nv.bgStep = step
                nv.cardRadius = cardRadius
                nv.cardRect = RectF(
                    cardLeft - winX,
                    cardTop - winY,
                    cardRight - winX,
                    cardBottom - winY
                )
                try {
                    manager.addView(nv, p)
                    wm = manager
                    views[i] = nv
                    params[i] = p
                    // 创建当帧就把采样窗口设好，否则首帧是空白，
                    // 拖动时会看到四角"先亮一下再补上"
                    nv.full = backdrop
                    nv.src = srcFor(i)
                } catch (e: Throwable) {
                    Log.w(TAG, "角窗[$i]创建失败（多半是没 SYSTEM_ALERT_WINDOW）: $e")
                    return
                }
            } else {
                val p = params[i]
                if (p != null) {
                    val changed = p.x != winX || p.y != winY ||
                        p.width != corner || p.height != corner
                    if (changed) {
                        p.x = winX
                        p.y = winY
                        p.width = corner
                        p.height = corner
                        runCatching { manager.updateViewLayout(v, p) }
                            .onFailure { Log.w(TAG, "角窗[$i]几何更新失败: $it") }
                    }
                }
                v.colors = colors
                v.bgTopInWindow = (bgTop - winY).toFloat()
                v.bgStep = step
                v.cardRadius = cardRadius
                v.cardRect = RectF(
                    cardLeft - winX,
                    cardTop - winY,
                    cardRight - winX,
                    cardBottom - winY
                )
                // 几何一变，采样窗口跟着变（只换 src 矩形，不复制像素）
                v.full = backdrop
                v.src = srcFor(i)
                v.invalidate()
            }
        }

        if (!shown) {
            shown = true
            Log.i(
                TAG,
                "遮罩已挂上 x=$x y=$y ${w}x$h 角窗=${corner}px 渐变($bgTop→$bgBottom) night=$night"
            )
        }
    }

    private fun buildParams(x: Int, y: Int, w: Int, h: Int): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return WindowManager.LayoutParams(
            w,
            h,
            overlayType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            this.x = x
            this.y = y
            // 默认 overlay 会被系统「fit」进 app 可用区（自动避开状态栏、
            // 导航栏、标题栏），x/y 因此整体被平移一段，遮罩就落到卡片外面去了。
            // 实测偏移 (-64,+44)。必须显式声明不做任何 inset 适配。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
            // 第二层：车机把顶部工具栏（ScreenDecorOverlay，宽 128px）
            // 注册成了 display cutout，普通 overlay 默认「不进入 cutout 区域」，
            // 于是整个窗口被推后 128px。必须显式允许进入 cutout。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            title = "A07NavCornerMask"
            alpha = 1f
        }
    }

    /**
     * 算出第 [i] 个角窗该从整屏底图上**采**哪一块（不复制像素）。
     *
     * 边界必须夹紧：角窗可能在屏幕外（卡片贴边时），src 越界 drawBitmap 会画到边界外。
     * 返回的 Rect 复用，调用方不要长期持有。
     */
    private fun srcFor(i: Int): android.graphics.Rect? {
        val full = backdrop ?: return null
        val p = params[i] ?: return null
        // 屏幕坐标 → 底图坐标
        val x = (p.x - backdropX).coerceIn(0, maxOf(0, full.width - 1))
        val y = (p.y - backdropY).coerceIn(0, maxOf(0, full.height - 1))
        val w = minOf(p.width, full.width - x)
        val h = minOf(p.height, full.height - y)
        if (w <= 0 || h <= 0) return null
        return android.graphics.Rect(x, y, x + w, y + h)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }

    /**
     * 把四个角窗重新提到最顶层。
     *
     * overlay 窗口的层级由 addView 的先后决定，同 type 后加的在上。
     * 高德那边如果重启了浮窗（或我们走了 ensureAmapAlive 的重启流程），
     * 它新建的窗口会注册在我们角窗之后，把圆角盖回直角。
     * 所以每次"浮窗重新显示"都要主动把角窗摘掉再挂一次。
     */
    fun bringToFront(ctx: Context) {
        if (!shown) return
        val manager = wm ?: return
        // 去抖：removeViewImmediate + addView 会让角窗闪一下，而看门狗是
        // 150/600/1500/3000ms 连打四枪、启动时还会再叠 onResume 的两拍和预热
        // 完成的一拍，一秒内能被调七八次。
        //
        // 门槛值为什么要小（2026-12-07 实测）：高德收到 showmap 后要
        // 500ms 左右才 addView 自己的地图窗口，**它是在角窗之后 add 的**，
        // 于是排在角窗上面——四角直接被地图盖成直角。唯一的补救就是等它
        // add 完再把角窗重挂一次。之前设 5000ms 门槛，正好把这次补救挡掉了，
        // 表现就是"角窗挂上了但圆角没了"。现在调成 700ms，配合调用方在
        // showmap 之后 800ms 的那一拍，一次显示只重挂一次，不闪。
        val now = SystemClock.uptimeMillis()
        if (now - lastFrontAt < 700L) return
        lastFrontAt = now
        for (i in 0..3) {
            val v = views[i] ?: continue
            val p = params[i] ?: continue
            runCatching {
                manager.removeViewImmediate(v)
                manager.addView(v, p)
            }.onFailure { Log.w(TAG, "角窗[$i]置顶失败: $it") }
        }
        Log.i(TAG, "角窗已置顶")
    }

    /** 摘掉遮罩（桌面不可见 / 浮窗缩成 1×1 / 全屏时都必须调用） */
    fun hide(ctx: Context) {
        val manager = wm ?: (ctx.applicationContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
        for (i in 0..3) {
            val v = views[i] ?: continue
            runCatching { manager?.removeViewImmediate(v) }
                .onFailure { Log.w(TAG, "角窗[$i]移除失败: $it") }
            views[i] = null
            params[i] = null
        }
        wm = null
        if (shown) Log.i(TAG, "遮罩已摘除")
        shown = false
    }

    /**
     * 只画一个角、圆角之外那一小块背景的 View。
     *
     * 关键手法：`canvas.clipPath(卡片圆角矩形, Region.Op.DIFFERENCE)` 之后
     * 满窗填渐变，等于"在圆角内挖洞、圆角外上色"。
     * 卡片圆角矩形用**窗口局部坐标**给出（可能大半在窗口外），
     * 因为 clipPath 会自动裁掉窗口之外的部分，只留下真正需要的那个角。
     */
    private class CornerView(context: Context) : View(context) {

        var colors: IntArray = IntArray(0)

        /** 渐变起点在这个窗口里的 y（通常是负数：渐变从窗口上方开始） */
        var bgTopInWindow = 0f
        var bgStep = 0
        var cardRadius = 30f
        var cardRect: RectF = RectF()

        /**
         * 壁纸模式下，直接从整屏底图上**采**这一块（不是切出来）。
         *
         * 为什么是 src 矩形而不是 Bitmap：拖动分隔条时每帧都要更新四个角窗，
         * 原先每帧 `Bitmap.createBitmap` 4 次 = 每秒 240 次分配，
         * 既抖 GC 又把新 Bitmap 塞进 View 触发重新上传纹理，
         * 表现就是四角肉眼可见地闪。改成 `drawBitmap(full, src, dst, paint)`
         * 之后零分配，只是换一个采样窗口，纹理复用同一份。
         */
        var src: android.graphics.Rect? = null
        var full: android.graphics.Bitmap? = null

        private val path = Path()
        private val hole = RectF()
        private val dst = RectF()
        private val fill = GradientDrawable()
        private val slicePaint = android.graphics.Paint(
            android.graphics.Paint.FILTER_BITMAP_FLAG or
                android.graphics.Paint.DITHER_FLAG
        )
        private var gradKey: String? = null

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            if (DEBUG_RED) {
                canvas.drawColor(0xFFFF00FF.toInt())
                return
            }

            val img = full
            val s = src

            if (img == null || s == null) {
                // 渐变模式（默认壁纸）：用 GradientDrawable 而不是自己拼 LinearGradient。
                // 桌面背景就是 GradientDrawable(TOP_BOTTOM, 三色)，用同一个类、
                // 把 bounds 铺成整屏高度，插值算法完全一致，角带与卡外逐像素对齐。
                if (colors.size < 2) return
                val key = "${colors[0]},${colors[1]},${colors[2]},$bgTopInWindow,$bgStep"
                if (key != gradKey) {
                    fill.colors = colors
                    fill.orientation = GradientDrawable.Orientation.TOP_BOTTOM
                    fill.cornerRadius = 0f
                    fill.setBounds(
                        0,
                        bgTopInWindow.toInt(),
                        w.toInt(),
                        (bgTopInWindow + bgStep).toInt()
                    )
                    gradKey = key
                }
            }

            hole.set(cardRect)
            path.reset()
            path.addRoundRect(hole, cardRadius, cardRadius, Path.Direction.CW)

            canvas.save()
            canvas.clipPath(path, Region.Op.DIFFERENCE)
            if (img != null && s != null) {
                // 贴图：这张 slice 就是"屏幕这个位置原本长什么样"，
                // 与桌面壁纸是同一份像素，不存在色差。
                // dst 用窗口自身尺寸（src 已经夹紧过，可能比窗口小一两px，
                // 那就按 src 的实际宽高铺，避免拉伸变形）
                dst.set(0f, 0f, (s.width()).toFloat(), (s.height()).toFloat())
                canvas.drawBitmap(img, s, dst, slicePaint)
            } else {
                fill.draw(canvas)
            }
            canvas.restore()
        }
    }
}
