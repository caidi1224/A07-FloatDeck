package com.a07.desktop.ui

import android.content.Context
import android.os.Handler
import android.util.Log

/**
 * 车内外温度。android.car 不在公开 SDK，全部走反射。
 * 车外：ENV_OUTSIDE_TEMPERATURE (0x11600703)
 * 车内：HVAC_TEMPERATURE_SET (0x15600503)，即空调设定温度（车机没有实测舱温属性）
 */
object CarClimate {

    private const val TAG = "A07Climate"
    private const val PROP_OUTSIDE = 0x11600703
    private const val PROP_HVAC_SET = 0x15600503

    private var manager: Any? = null
    private var lastOutside: Float? = null
    private var lastCabin: Float? = null
    private var lastFetchAt = 0L
    private var fetching = false
    private var fetchLat: Double? = null
    private var fetchLon: Double? = null

    fun init(context: Context) {
        if (manager != null) return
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
            Log.i(TAG, "温度管理器就绪")
        }.onFailure { Log.w(TAG, "初始化失败: " + it.message) }
    }

    /** 调试：把所有候选属性的原始值打出来，确认哪个才是车外/车内 */
    fun dumpRaw() {
        val mgr = manager ?: return
        for (id in intArrayOf(PROP_OUTSIDE, PROP_HVAC_SET)) {
            for (area in 0..6) {
                val raw = runCatching {
                    val w = mgr.javaClass
                        .getMethod("getProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                        .invoke(mgr, id, area)
                    val v = runCatching { w?.javaClass?.getMethod("getValue")?.invoke(w) }.getOrNull() ?: w
                    v.toString()
                }.getOrElse { "ERR:" + it.javaClass.simpleName }
                Log.i(TAG, "id=0x" + Integer.toHexString(id) + " area=$area → $raw")
            }
        }
    }

    /** 车外温度：车机没有开放车外传感器，只能走天气接口 */
    fun outside(): Float? = lastOutside

    /** 后台拉一次室外气温，缓存 10 分钟 */
    fun refreshOutside(lat: Double?, lon: Double?) {
        val now = System.currentTimeMillis()
        val movedFar = lat != null && lon != null && fetchLat != null && fetchLon != null &&
            (kotlin.math.abs(lat - fetchLat!!) > 0.3 || kotlin.math.abs(lon - fetchLon!!) > 0.3)
        if (!movedFar && now - lastFetchAt < 10 * 60_000L) return
        if (fetching) return
        fetching = true
        lastFetchAt = now
        Thread {
            runCatching {
                val la = lat ?: 37.64
                val lo = lon ?: 120.52
                val url = "https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo&current=temperature_2m"
                val text = java.net.URL(url).openConnection().apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                }.let { c ->
                    (c as java.net.HttpURLConnection).requestMethod = "GET"
                    c.getInputStream().bufferedReader().readText()
                }
                fetchLat = la
                fetchLon = lo
                val m = Regex("\"temperature_2m\"\\s*:\\s*(-?[0-9.]+)").find(text)
                m?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    lastOutside = it
                    Log.i(TAG, "室外气温=" + it)
                }
            }.onFailure { Log.w(TAG, "取天气失败: " + it.message) }
            fetching = false
        }.start()
    }

    /**
     * 车内温度。
     * 本车没有开放 HVAC 实际温度（读 HVAC_TEMPERATURE_SET 会 SecurityException），
     * 但 0x11600703 读出来正好等于空调设定值（用户实测 25°），所以用它当"车内"。
     */
    fun cabin(): Float? {
        val v = readProp(PROP_OUTSIDE, 0)
        if (v != null && !v.isNaN()) lastCabin = v
        return lastCabin
    }

    private fun readProp(id: Int, areaId: Int = 0): Float? {
        val mgr = manager ?: return null
        return runCatching {
            val wrapped = mgr.javaClass
                .getMethod("getProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(mgr, id, areaId)
            val value = runCatching {
                wrapped?.javaClass?.getMethod("getValue")?.invoke(wrapped)
            }.getOrNull() ?: wrapped
            when (value) {
                is Float -> normalize(value)
                is Int -> normalize(value.toFloat())
                is Double -> normalize(value.toFloat())
                else -> null
            }
        }.getOrNull()
    }

    /** 有的车机把温度放大 10 倍传上来 */
    private fun normalize(raw: Float): Float {
        val v = if (raw > 100f) raw / 10f else raw
        return if (v > 80f || v < -40f) Float.NaN else v
    }
}
