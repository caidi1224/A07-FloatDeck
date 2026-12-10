package com.a07.desktop.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 导航窗的占位信息卡：时间 + 日期 + 电量 + 档位。
 *
 * 车辆数据走 Android Automotive 的 CarPropertyManager（系统 API，反射调用）：
 *   0x2140e35e  TRIP_BCUSOCDISP  显示电量
 *   0x2140f051  VCUGEARPOSN      档位
 * 读不到就显示 "—"，不影响其它部分。
 */
class InfoCardView(context: Context) : LinearLayout(context) {

    private val timeView = TextView(context)
    private val dateView = TextView(context)
    /** 最近一次读到的电量百分比，供媒体卡的时间模式使用 */
    var socPercent: Int? = null

    private val socView = TextView(context)
    private val gearView = TextView(context)
    private val speedView = TextView(context)
    private val chargeView = TextView(context)

    private val fmtTime = SimpleDateFormat("HH:mm", Locale.CHINA)
    private val fmtDate = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)
    private val handler = Handler(Looper.getMainLooper())

    private var carManager: Any? = null
    private var night = false

    private val tick = object : Runnable {
        override fun run() {
            val now = Date()
            timeView.text = fmtTime.format(now)
            dateView.text = fmtDate.format(now)
            readCar()
            handler.postDelayed(this, 1000)
        }
    }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(56, 48, 56, 48)
        night = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

        timeView.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 150f)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        dateView.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 34f)
            gravity = Gravity.CENTER
        }

        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        val chip = GradientDrawable().apply { cornerRadius = Metrics.CARD_RADIUS }

        socView.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 40f)
            gravity = Gravity.CENTER
            setPadding(34, 18, 34, 18)
            background = GradientDrawable().apply { cornerRadius = Metrics.CARD_RADIUS }
        }
        gearView.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 40f)
            gravity = Gravity.CENTER
            setPadding(34, 18, 34, 18)
            background = GradientDrawable().apply { cornerRadius = Metrics.CARD_RADIUS }
        }
        speedView.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 40f)
            gravity = Gravity.CENTER
            setPadding(34, 18, 34, 18)
            background = GradientDrawable().apply { cornerRadius = Metrics.CARD_RADIUS }
        }
        chargeView.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 40f)
            gravity = Gravity.CENTER
            setPadding(34, 18, 34, 18)
            background = GradientDrawable().apply { cornerRadius = Metrics.CARD_RADIUS }
        }

        row.addView(socView)



        addView(timeView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(dateView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = 10
        })
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = 46
        })


        connectCar()
        applyColors()
    }

    private fun connectCar() {
        try {
            val carClass = Class.forName("android.car.Car")
            val car = try {
                carClass.getMethod("createCar", Context::class.java, Handler::class.java)
                    .invoke(null, context, null)
            } catch (e: NoSuchMethodException) {
                carClass.getMethod("createCar", Context::class.java).invoke(null, context)
            }
            val connected = carClass.getMethod("isConnected").invoke(car) as Boolean
            if (connected) {
                carManager = carClass.getMethod("getCarManager", String::class.java)
                    .invoke(car, "property")
                Log.i(TAG, "车辆属性管理器就绪")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "连不上车辆服务: ${t.javaClass.simpleName}")
        }
    }

    /** 读一条全局属性 */
    private fun readProp(id: Int): Any? {
        val mgr = carManager ?: run {
            Log.w(TAG, "carManager 为空，读不了 0x${Integer.toHexString(id)}")
            return null
        }
        return try {
            val wrapped = mgr.javaClass
                .getMethod("getProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(mgr, id, 0)
            // 返回的是 CarPropertyValue 包装对象，要再取一次 getValue()
            val inner = runCatching {
                wrapped?.javaClass?.getMethod("getValue")?.invoke(wrapped)
            }.getOrNull()
            inner ?: wrapped
        } catch (t: Throwable) {
            var c: Throwable? = t
            while (c?.cause != null) c = c.cause
            Log.w(TAG, "0x${Integer.toHexString(id)} 读取异常: ${c?.javaClass?.name} ${c?.message}")
            null
        }
    }

    private fun readCar() {
        val soc = (readProp(PROP_SOC) ?: readProp(PROP_SOC2))?.let { (it as? Number)?.toInt() }

        // 车机给的是 659 这种放大 10 倍的整数
        // 厂商值（659 → 65.9%）最可靠；标准属性单位不统一，只作兜底并归一化
        val vendorSoc = soc?.let { if (it > 100) it / 10f else it.toFloat() }
        val standardSoc = (readProp(PROP_EV_LEVEL) as? Number)?.toFloat()?.let {
            when {
                it > 1000f -> it / 1000f
                it > 100f -> it / 10f
                else -> it
            }
        }
        val socPct = (vendorSoc ?: standardSoc)?.coerceIn(0f, 100f)
        socPercent = socPct?.roundToInt()
        socView.text = if (socPct != null) "电量 ${socPct.roundToInt()}%" else "电量 —"

    }

    /** 档位编码 → P/R/N/D，未知就给数字 */
    /**
     * Android VehicleGear 位标志：
     * 1=空挡 2=倒挡 4=驻车 8=前进 16=低速 32=1挡 64=2挡 128=3挡 256=4挡
     */
    private fun gearName(raw: Int?): String = when (raw) {
        null, 0 -> "—"
        1 -> "N"
        2 -> "R"
        4 -> "P"
        8 -> "D"
        16 -> "L"
        32 -> "1"
        64 -> "2"
        128 -> "3"
        256 -> "4"
        else -> raw.toString()
    }

    fun applyNight(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        applyColors()
    }

    /** 胶囊圆角统一规则：等于自身高度的一半（与媒体卡一致） */
    private fun makeCapsule(v: android.view.View) {
        v.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            (view.background as? GradientDrawable)?.cornerRadius = view.height / 2f
        }
    }

    private fun applyColors() {
        val ink = if (night) 0xFFFFFFFF.toInt() else 0xFF16202B.toInt()
        val sub = if (night) 0x99FFFFFF.toInt() else 0x9916202B.toInt()
        val chipBg = if (night) 0x1FFFFFFF else 0x0F000000

        timeView.setTextColor(ink)
        dateView.setTextColor(sub)
        socView.setTextColor(ink)
        gearView.setTextColor(ink)
        speedView.setTextColor(ink)
        chargeView.setTextColor(ink)
        (socView.background as? GradientDrawable)?.setColor(chipBg)
        (gearView.background as? GradientDrawable)?.setColor(chipBg)
        (speedView.background as? GradientDrawable)?.setColor(chipBg)
        (chargeView.background as? GradientDrawable)?.setColor(chipBg)
        // 用普惠体，和媒体卡保持一致
        font("Alibaba-PuHuiTi-Bold.ttf")?.let { timeView.typeface = it }
        font("Alibaba-PuHuiTi-Medium.ttf")?.let {
            dateView.typeface = it
            socView.typeface = it
            gearView.typeface = it
            speedView.typeface = it
            chargeView.typeface = it
        }
    }

    private fun font(name: String): Typeface? = runCatching {
        Typeface.createFromFile("/system/fonts/$name")
    }.getOrNull()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.post(tick)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TAG = "A07InfoCard"
        private const val PROP_SOC = 0x2140e35e     // TRIP_BCUSOCDISP 显示电量
        private const val PROP_SOC2 = 0x2140f078    // VCU_BCUBATTSOC 备用
        private const val PROP_GEAR = 0x2140f051    // VCUGEARPOSN 档位
        private const val PROP_GEAR2 = 0x2140f046   // VCUGEARPOSNSTSGB 备用
        private const val PROP_EV_LEVEL = 0x11600309  // EV_BATTERY_LEVEL 标准电量
        private const val PROP_SPEED = 0x11600207     // PERF_VEHICLE_SPEED 车速
        private const val PROP_CHARGING = 0x1120030b  // EV_CHARGE_PORT_CONNECTED
    }
}
