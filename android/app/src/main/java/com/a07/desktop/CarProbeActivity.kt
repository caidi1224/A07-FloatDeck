package com.a07.desktop

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.util.Log

/**
 * 探针：看这台车机给普通应用开放了多少车辆数据能力。
 *
 * 1. Android Automotive 的 CarPropertyManager 能不能拿到属性列表
 * 2. 厂商的 chinatsp.vehicle.network 服务能不能 bind
 */
class CarProbeActivity : Activity() {

    companion object { private const val TAG = "A07CarProbe" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1) AAOS 属性框架（android.car 是系统 API，只能反射）
        try {
            val carClass = Class.forName("android.car.Car")
            var car: Any? = null
            // 先试 createCar(Context, Handler)，再退回 createCar(Context)
            car = try {
                carClass.getMethod("createCar", Context::class.java, android.os.Handler::class.java)
                    .invoke(null, this, null)
            } catch (e: NoSuchMethodException) {
                carClass.getMethod("createCar", Context::class.java).invoke(null, this)
            }
            val connected = carClass.getMethod("isConnected").invoke(car) as Boolean
            Log.i(TAG, "Car 连接=$connected")
            if (connected && car != null) {
                val pm = carClass.getMethod("getCarManager", String::class.java)
                    .invoke(car, "property")
                Log.i(TAG, "CarPropertyManager=$pm")
                if (pm != null) {
                    val list = pm.javaClass.getMethod("getPropertyList").invoke(pm) as? List<*>
                    Log.i(TAG, "属性数量=${list?.size}")
                    // 直接打 toString，里面带属性名与 ID
                    list?.take(6)?.forEach { p -> Log.i(TAG, "样本: " + p.toString().take(160)) }
                    list?.forEach { p ->
                        val txt = p.toString()
                        if (txt.contains("TIRE", true) || txt.contains("BATTERY", true) ||
                            txt.contains("SPEED", true) || txt.contains("GEAR", true) ||
                            txt.contains("DOOR", true) || txt.contains("RANGE", true) ||
                            txt.contains("CHARGE", true) || txt.contains("FUEL", true)
                        ) {
                            Log.i(TAG, "  属性: " + txt.take(140))
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            var c: Throwable? = t
            while (c?.cause != null) c = c.cause
            Log.e(TAG, "CarProperty 失败: ${c?.javaClass?.name} ${c?.message}")
        }

        // 2) 厂商车辆网络服务
        try {
            val intent = Intent("chinatsp.vehicle.network").setPackage("com.chinatsp.vehiclenetwork")
            val ok = bindService(
                intent,
                object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        Log.i(TAG, "chinatsp.vehicle.network 已连接: ${service?.interfaceDescriptor}")
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        Log.i(TAG, "chinatsp.vehicle.network 断开")
                    }
                },
                Context.BIND_AUTO_CREATE
            )
            Log.i(TAG, "bind chinatsp.vehicle.network = $ok")
        } catch (t: Throwable) {
            Log.e(TAG, "bind 失败: ${t.javaClass.simpleName} ${t.message}")
        }

        finish()
    }
}
