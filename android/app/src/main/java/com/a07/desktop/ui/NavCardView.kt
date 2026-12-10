package com.a07.desktop.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.a07.desktop.navi.AmapIcon
import com.a07.desktop.navi.NaviBridge
import com.a07.desktop.navi.NaviState
import com.a07.desktop.navi.NaviVoice

/**
 * 导航卡（悬浮窗版）：
 *
 * 卡内不再自绘地图。左侧巡航栏的玻璃底由 SlotView 绘制，本卡只负责三件事：
 *
 *   1. 给高德悬浮窗留一块「洞」——`frameRect()` 返回这块区域的像素几何，
 *      DesktopActivity 通过 FloatWin 下发给高德，让浮窗正好落进来；
 *   2. 显示高德广播带过来的导航信息（转向、距离、路名、限速、车速、红绿灯），
 *      浮窗只画地图，文字层由我们排版，字号可以做得比高德自己更大；
 *   3. 提供入口：点一下就打开高德。
 *
 * 没有地图就没有 Camera、没有 Marker、没有导航引擎，改白名单包名也不会再崩。
 */
class NavCardView(context: Context) : FrameLayout(context) {

    /** 车内外温度胶囊：开关，改 true 就回来 */
    private val SHOW_TEMP = false

    // 顶部指引面板：箭头 + 距离 + 路名
    private val banner = LinearLayout(context)
    private val arrow = TextView(context)
    private val distance = TextView(context)
    private val road = TextView(context)
    private val sub = TextView(context)

    // 底部小胶囊
    private val chipRow = LinearLayout(context)
    private val limitChip = TextView(context)
    private val speedChip = TextView(context)
    private val lightChip = TextView(context)

    // 右上角温度
    private val tempChip = TextView(context)

    /**
     * 当前是否深色。**必须按系统 uiMode 初始化**，不能默认 false。
     * 踩过的坑：默认 false 时 applyColors() 会用浅色面板(0xE6FFFFFF)，
     * 而 root.applyNight() 只在「深浅色切换」时被调用、启动时从不调用，
     * 结果从图标点进来第一帧闪一块大白底 + 导航转向 + 红绿灯胶囊，非常刺眼。
     */
    private var night = isSystemNight(context)
    /** 最近一次有效坐标，天气按这个位置查 */
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var locationManager: android.location.LocationManager? = null
    private val locationListener = object : android.location.LocationListener {
        override fun onLocationChanged(loc: android.location.Location) {
            lastLat = loc.latitude
            lastLon = loc.longitude
        }
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
        @Deprecated("Compat")
        override fun onStatusChanged(p: String?, st: Int, ex: android.os.Bundle?) {}
    }

    // 悬浮地图容器：留一个框，把高德浮窗对进去
    private var frameX = 40f
    private var frameY = 90f
    private var frameW = 600f
    private var frameH = 460f

    init {
        // 卡片圆角由 SlotView 画，这里只把子视图裁进圆角
        clipToOutline = true
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, Metrics.CARD_RADIUS)
            }
        }

        // ---------- 顶部指引面板 ----------
        banner.orientation = LinearLayout.HORIZONTAL
        banner.gravity = Gravity.CENTER_VERTICAL
        banner.setPadding(28, 18, 32, 18)
        banner.background = pill()

        arrow.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 62f)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        distance.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 52f)
            gravity = Gravity.START
            includeFontPadding = false
        }
        road.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 28f)
            gravity = Gravity.START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        sub.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            gravity = Gravity.START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = GONE
        }

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textCol.addView(distance, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        textCol.addView(road, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        textCol.addView(sub, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        banner.addView(arrow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = 26
        })
        banner.addView(textCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        addView(
            banner,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
                .apply { topMargin = 22; marginStart = 22; marginEnd = 22 }
        )

        // ---------- 底部胶囊 ----------
        listOf(limitChip, speedChip, lightChip).forEach {
            it.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            it.gravity = Gravity.CENTER
            it.setPadding(20, 6, 20, 6)
            it.background = pill()
            it.visibility = GONE
        }
        chipRow.orientation = LinearLayout.HORIZONTAL
        chipRow.gravity = Gravity.CENTER_VERTICAL
        chipRow.addView(limitChip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        chipRow.addView(lightChip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = 12
        })
        chipRow.addView(speedChip, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = 12
        })
        addView(
            chipRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
                .apply { bottomMargin = 96; marginStart = 22 }
        )

        // ---------- 右上角温度胶囊 ----------
        tempChip.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            gravity = Gravity.CENTER
            setPadding(22, 8, 22, 8)
            background = pill()
            text = "车外 --"
        }
        addView(
            tempChip,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
                .apply { topMargin = 22; marginEnd = 22 }
        )
        tempChip.visibility = if (SHOW_TEMP) VISIBLE else GONE

        runCatching {
            Typeface.createFromFile("/system/fonts/Alibaba-PuHuiTi-Bold.ttf")?.let {
                distance.typeface = it
            }
            Typeface.createFromFile("/system/fonts/Alibaba-PuHuiTi-Medium.ttf")?.let {
                road.typeface = it
                sub.typeface = it
                limitChip.typeface = it
                speedChip.typeface = it
                lightChip.typeface = it
            }
        }

        postDelayed(object : Runnable {
            override fun run() {
                refreshTemp()
                postDelayed(this, 5000L)
            }
        }, 500L)

        setWillNotDraw(false)

        tempChip.elevation = 8f
        banner.elevation = 8f

        NaviBridge.onUpdate = { st ->
            post { render(st) }
            // 同步投送到 HUD（车机 HUD 只吃 TBT：箭头 / 剩余里程 / 剩余时间）
            com.a07.desktop.navi.HudBridge.push(st)
            // 原厂 Presentation 只在 wecarnavi 自己开导航时才 show，我方消息不触发它
            // （2026-12-08 实测：dpc 那头开关全 state=1，但 HUD 屏 SurfaceFlinger queued-frames=0）。
            // 所以我们自己往那块虚拟屏画一份，不走原厂。
            com.a07.desktop.navi.HudPresentation.render(st)
        }
        clearAll()
        applyColors()
    }

    /** 空闲时只取定位给天气用，不再驱动地图 */
    fun startLocation() {
        runCatching {
            val ctx = context
            if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return
            val lm = ctx.getSystemService(android.content.Context.LOCATION_SERVICE)
                as android.location.LocationManager
            locationManager = lm
            lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?.let { lastLat = it.latitude; lastLon = it.longitude }
            lm.requestLocationUpdates(
                android.location.LocationManager.GPS_PROVIDER, 5000L, 20f, locationListener
            )
        }
    }

    fun stopLocation() {
        runCatching { locationManager?.removeUpdates(locationListener) }
    }

    private fun refreshTemp() {
        com.a07.desktop.ui.CarClimate.refreshOutside(lastLat, lastLon)
        val out = com.a07.desktop.ui.CarClimate.outside()
        val inT = com.a07.desktop.ui.CarClimate.cabin()
        val o = if (out != null && !out.isNaN()) String.format(java.util.Locale.CHINA, "%.1f°", out) else "--"
        val i = if (inT != null && !inT.isNaN()) String.format(java.util.Locale.CHINA, "%.1f°", inT) else "--"
        val text = if (inT != null && !inT.isNaN()) "车外 $o   车内 $i" else "车外 $o"
        if (tempChip.text != text) tempChip.text = text
    }

    fun debugRender(s: NaviState) = render(s)
    fun debugClear() = clearAll()

    private fun pill(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = Metrics.CARD_RADIUS
    }

    private fun clearAll() {
        banner.visibility = GONE
        chipRow.visibility = GONE
    }

    private fun render(s: NaviState) {
        if (!s.active) {
            clearAll()
            return
        }
        banner.visibility = VISIBLE
        chipRow.visibility = if (
            (s.limitSpeed ?: 0) > 0 || (s.curSpeed ?: 0) > 0 || (s.lightNum ?: 0) > 0 || s.lightCountdown != null
        ) VISIBLE else GONE

        arrow.text = turnArrow(s.icon)
        distance.text = s.segDis?.takeIf { it > 0 }?.let { formatDistance(it) } ?: "行驶中"
        road.text = when {
            s.nextRoad != null -> s.nextRoad
            s.curRoad != null -> s.curRoad
            else -> ""
        } ?: ""
        val bits = mutableListOf<String>()
        // 0 值不显示：巡航态/到达态高德会发全 0 的空壳包，直接跳过而不是画成「0 米 · 0 分钟」
        s.routeDis?.takeIf { it > 0 }?.let { bits.add("全程 " + formatDistance(it)) }
        s.routeTime?.takeIf { it > 0 }?.let { bits.add(formatDuration(it)) }
        sub.text = bits.joinToString(" · ")
        sub.visibility = if (bits.isEmpty()) GONE else VISIBLE

        limitChip.visibility = if ((s.limitSpeed ?: 0) > 0) VISIBLE else GONE
        limitChip.text = "限速 ${s.limitSpeed}"
        speedChip.visibility = if ((s.curSpeed ?: 0) > 0) VISIBLE else GONE
        speedChip.text = "${s.curSpeed} km/h"
        val lightText = when {
            s.lightCountdown != null -> "红灯 ${s.lightCountdown}s"
            (s.lightNum ?: 0) > 0 -> "红绿灯 ${s.lightNum}"
            else -> null
        }
        lightChip.visibility = if (lightText != null) VISIBLE else GONE
        lightChip.text = lightText ?: ""

        s.carLat?.let { lat -> s.carLon?.let { lon -> lastLat = lat; lastLon = lon } }
        NaviVoice.onGuide(s)
        applyColors()
    }

    private fun formatDistance(m: Int): String =
        if (m >= 1000) String.format(java.util.Locale.CHINA, "%.1f 公里", m / 1000f) else "$m 米"

    private fun formatDuration(sec: Int): String {
        val min = (sec + 30) / 60
        return if (min >= 60) "${min / 60} 小时 ${min % 60} 分" else "$min 分钟"
    }

    private fun turnArrow(icon: Int): String = AmapIcon.glyph(icon)

    fun applyNight(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        applyColors()
    }

    // 框以卡片为基准的比例保存，卡片变宽/变窄时自动按比例伸缩
    // 铺满整张卡：卡内控件已全部去掉，地图自己就是内容
    private var fwRatio = 1.0f
    private var fhRatio = 1.0f
    private var fxRatio = 0.0f
    private var fyRatio = 0.0f

    private fun clampFrame(w: Int, h: Int) {
        // 布局初期卡片只有几十像素，宽/高不够就跳过，避免空区间崩溃
        if (w < 220 || h < 200) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        frameW = (wf * fwRatio).coerceIn(minOf(200f, wf), wf)
        frameH = (hf * fhRatio).coerceIn(minOf(160f, hf), hf)
        frameX = (wf * fxRatio).coerceIn(0f, (wf - frameW).coerceAtLeast(0f))
        frameY = (hf * fyRatio).coerceIn(0f, (hf - frameH).coerceAtLeast(0f))
    }

    /** 校准微调后回写比例，保证下次换比例时仍按相对位置排布 */
    private fun syncFrameRatios(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        fwRatio = (frameW / w).coerceIn(0.15f, 1f)
        fhRatio = (frameH / h).coerceIn(0.15f, 1f)
        fxRatio = (frameX / w).coerceIn(0f, 1f)
        fyRatio = (frameY / h).coerceIn(0f, 1f)
    }

    var onFrameChanged: (() -> Unit)? = null

    /** 浮窗框有变化时回调（参数为相对本卡左上角的 x/y/w/h，单位 px） */
    var onFrameMoved: ((Int, Int, Int, Int) -> Unit)? = null

    /** 把浮窗框换算成相对本卡左上角的整数像素 */
    fun frameRect(): IntArray {
        clampFrame(width, height)
        return intArrayOf(frameX.toInt(), frameY.toInt(), frameW.toInt(), frameH.toInt())
    }

    fun frameSnapshot(): FloatArray = floatArrayOf(frameX, frameY, frameW, frameH)

    fun setFrame(v: FloatArray) {
        if (v.size != 4) return
        frameX = v[0]; frameY = v[1]; frameW = v[2]; frameH = v[3]
        syncFrameRatios(width, height)
        invalidate()
    }

    /** 当前比例参数，供落盘 */
    fun frameRatios(): FloatArray = floatArrayOf(fxRatio, fyRatio, fwRatio, fhRatio)

    /** 比例参数恢复（与卡片大小无关，换比例也不会走样） */
    fun setFrameRatios(r: FloatArray) {
        if (r.size != 4) return
        fxRatio = r[0]; fyRatio = r[1]; fwRatio = r[2]; fhRatio = r[3]
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 卡片尺寸定了才知道浮窗框的实际像素，这里补推一次。
        // 必须只等下一帧（post）而不是 postDelayed：拖分隔条时每帧都在变尺寸，
        // 加固定延时会让浮窗明显落后于手指（缩小导航卡时尤其严重，浮窗还盖着分隔条）。
        if (oldw != w || oldh != h) {
            post {
                val r = frameRect()
                onFrameMoved?.invoke(r[0], r[1], r[2], r[3])
            }
        }
    }

    private fun applyColors() {
        val ink = if (night) 0xFFFFFFFF.toInt() else 0xFF16202B.toInt()
        val subColor = if (night) 0xB3FFFFFF.toInt() else 0xB316202B.toInt()
        val panel = if (night) 0xCC1C1C1E.toInt() else 0xE6FFFFFF.toInt()
        val chipBg = if (night) 0xCC1C1C1E.toInt() else 0xE6FFFFFF.toInt()

        (banner.background as? GradientDrawable)?.setColor(panel)

        (tempChip.background as? GradientDrawable)?.setColor(chipBg)
        tempChip.setTextColor(ink)

        listOf(limitChip, speedChip, lightChip).forEach {
            (it.background as? GradientDrawable)?.setColor(chipBg)
            it.setTextColor(ink)
        }
        arrow.setTextColor(if (night) 0xFFFFFFFF.toInt() else 0xFF0A84FF.toInt())
        distance.setTextColor(ink)
        road.setTextColor(ink)
        sub.setTextColor(subColor)

    }

    companion object {
        /** 读系统深浅色。与 SlotView / MediaCardView 用同一判据，保证三张卡同步。 */
        private fun isSystemNight(ctx: Context): Boolean =
            (ctx.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
    }
}
