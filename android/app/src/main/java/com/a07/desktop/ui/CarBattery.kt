package com.a07.desktop.ui

import android.content.Context
import android.os.Handler
import android.util.Log

/**
 * 车机数据（目前只有电量）。
 * 信息卡撤掉后，电量由媒体卡的时间模式使用，所以单独抽出来。
 */
object CarBattery {

    private const val TAG = "A07Car"
    private const val PROP_SOC = 0x2140e35e      // TRIP_BCUSOCDISP，放大 10 倍
    private const val PROP_EV_LEVEL = 0x11600309 // EV_BATTERY_LEVEL，单位不统一，仅兜底

    private var manager: Any? = null
    private var lastSoc: Int? = null

    fun init(context: Context) {
        if (manager != null) return
        // android.car 不在公开 SDK 里，走反射
        runCatching {
            val carClass = Class.forName("android.car.Car")
            val car = try {
                carClass.getMethod("createCar", Context::class.java, Handler::class.java)
                    .invoke(null, context, null)
            } catch (e: NoSuchMethodException) {
                carClass.getMethod("createCar", Context::class.java).invoke(null, context)
            }
            manager = carClass.getMethod("getCarManager", String::class.java)
                .invoke(car, "property")
            Log.i(TAG, "车辆属性管理器就绪")
        }.onFailure { Log.w(TAG, "初始化失败: " + it.message) }
    }

    /** 读到就缓存，读不到返回上次的值 */
    fun soc(): Int? {
        val v = readProp(PROP_SOC)?.let { raw ->
            val f = (raw as? Number)?.toFloat() ?: return@let null
            (if (f > 100f) f / 10f else f).coerceIn(0f, 100f)
        } ?: readProp(PROP_EV_LEVEL)?.let { raw ->
            val f = (raw as? Number)?.toFloat() ?: return@let null
            (when {
                f > 1000f -> f / 1000f
                f > 100f -> f / 10f
                else -> f
            }).coerceIn(0f, 100f)
        }
        if (v != null) lastSoc = v.toInt()
        return lastSoc
    }

    private fun readProp(id: Int): Any? {
        val mgr = manager ?: return null
        return runCatching {
            val wrapped = mgr.javaClass
                .getMethod(
                    "getProperty",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                .invoke(mgr, id, 0)
            // 返回 CarPropertyValue，要再取一次 getValue()
            runCatching {
                wrapped?.javaClass?.getMethod("getValue")?.invoke(wrapped)
            }.getOrNull() ?: wrapped
        }.getOrNull()
    }
}
