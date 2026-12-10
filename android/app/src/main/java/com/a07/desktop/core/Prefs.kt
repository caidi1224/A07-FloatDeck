package com.a07.desktop.core

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("a07_desktop", Context.MODE_PRIVATE)

    /** 给需要在别处自定义 key 的模块直接拿 SharedPreferences（只读键名约定，不做封装） */
    val raw: android.content.SharedPreferences get() = sp

    var ratio: Float
        get() = sp.getFloat("ratio", 65f)
        set(v) = sp.edit().putFloat("ratio", v).apply()

    var sidebarVisible: Boolean
        get() = sp.getBoolean("sidebar", true)
        set(v) = sp.edit().putBoolean("sidebar", v).apply()
}
