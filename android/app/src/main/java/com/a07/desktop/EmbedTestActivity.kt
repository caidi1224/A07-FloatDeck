package com.a07.desktop

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 临时验证：能不能把第三方应用嵌进我们自己的窗口。
 *
 * `android.app.ActivityView` 属于系统 API（不在公开 SDK 里），所以全程用反射：
 *   1. 看类在不在（在 = 系统至少暴露了这个能力）
 *   2. 反射构造、塞进布局、调 startActivity
 * 结论都写进 logcat（tag = A07Embed）。
 */
class EmbedTestActivity : Activity() {

    companion object { private const val TAG = "A07Embed" }

    private fun cause(t: Throwable): Throwable = t.cause?.let { cause(it) } ?: t

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val w = intent.getIntExtra("w", 767)
        val h = intent.getIntExtra("h", 1232)
        val pkg = intent.getStringExtra("pkg") ?: "com.netease.cloudmusic.iot"
        val cls = intent.getStringExtra("cls") ?: "com.netease.cloudmusic.iot.app.LoadingActivity"

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF070C11.toInt()) }
        val card = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 36f
                setColor(0xFF1A2028.toInt())
            }
            clipToOutline = true
        }
        root.addView(card, FrameLayout.LayoutParams(w, h, Gravity.CENTER))

        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            text = "嵌入测试 ${w}×${h}"
        }
        root.addView(
            label,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = 16 }
        )
        setContentView(root)

        // mode=adjacent：公开 API，请求"相邻窗口"（分屏），带边界
        if (intent.getStringExtra("mode") == "adjacent") {
            try {
                val opts = android.app.ActivityOptions.makeBasic()
                opts.setLaunchBounds(android.graphics.Rect(0, 0, w, h))
                startActivity(
                    Intent().apply {
                        component = ComponentName(pkg, cls)
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
                        )
                    },
                    opts.toBundle()
                )
                Log.i(TAG, "已用 LAUNCH_ADJACENT 启动，bounds=$w x $h")
                label.text = "相邻窗口启动"
            } catch (t: Throwable) {
                val c = cause(t)
                Log.e(TAG, "相邻窗口失败: ${c?.javaClass?.name} ${c?.message}")
                label.text = "相邻失败：${c?.javaClass?.simpleName}"
            }
            return
        }

        // mode=split：反射调用 setLaunchWindowingMode，把目标拉进分屏副窗
        if (intent.getStringExtra("mode") == "split") {
            try {
                val modeValue = intent.getIntExtra("wm", 4)  // 4 = SPLIT_SCREEN_SECONDARY
                val opts = android.app.ActivityOptions.makeBasic()
                opts.setLaunchBounds(android.graphics.Rect(0, 0, w, h))
                val m = android.app.ActivityOptions::class.java
                    .getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                m.isAccessible = true
                m.invoke(opts, modeValue)
                startActivity(
                    Intent().apply { component = ComponentName(pkg, cls) },
                    opts.toBundle()
                )
                Log.i(TAG, "已用 setLaunchWindowingMode($modeValue) 启动")
                label.text = "分屏启动 wm=$modeValue"
            } catch (t: Throwable) {
                val c = cause(t)
                Log.e(TAG, "分屏启动失败: ${c?.javaClass?.name} ${c?.message}")
                label.text = "分屏失败：${c?.javaClass?.simpleName}\n${c?.message}"
            }
            return
        }

        // mode=bounds：不做 ActivityView，而是用 setLaunchBounds 把目标窗口压到指定矩形
        if (intent.getStringExtra("mode") == "bounds") {
            try {
                val opts = android.app.ActivityOptions.makeBasic()
                opts.setLaunchBounds(android.graphics.Rect(0, 0, w, h))
                startActivity(
                    Intent().apply {
                        component = ComponentName(pkg, cls)
                    },
                    opts.toBundle()
                )
                Log.i(TAG, "已用 setLaunchBounds 启动 $pkg/$cls  $w x $h")
                label.text = "窗口定位启动 ${w}×${h}"
            } catch (t: Throwable) {
                val c = cause(t)
                Log.e(TAG, "setLaunchBounds 失败: ${c?.javaClass?.name} ${c?.message}")
                label.text = "窗口定位失败：${c?.javaClass?.simpleName}\n${c?.message}"
            }
            return
        }

        try {
            val clazz = Class.forName("android.app.ActivityView")
            Log.i(TAG, "ActivityView 存在: ${clazz.name}")

            val ctor = clazz.getConstructor(android.content.Context::class.java)
            val v = ctor.newInstance(this) as View
            card.addView(
                v,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            // StateCallback 是抽象类，做不了动态代理；改为轮询：就绪后再 startActivity
            val startFn = clazz.getMethod("startActivity", Intent::class.java)
            val attempt = object : Runnable {
                var tries = 0
                override fun run() {
                    tries++
                    try {
                        startFn.invoke(
                            v,
                            Intent().apply {
                                component = ComponentName(pkg, cls)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                        Log.i(TAG, "第 $tries 次尝试成功，已启动 $pkg/$cls")
                        label.text = "已启动嵌入 ${w}×${h}"
                    } catch (t: Throwable) {
                        val c = cause(t)
                        Log.i(TAG, "第 $tries 次尝试: ${c.javaClass.simpleName} ${c.message}")
                        if (tries < 15) {
                            v.postDelayed(this, 300)
                        } else {
                            Log.e(TAG, "多次尝试仍失败: ${c.message}")
                            label.text = "启动失败：${c.javaClass.simpleName}"
                        }
                    }
                }
            }
            v.post(attempt)
            label.text = "等待 ActivityView 就绪…"
        } catch (t: Throwable) {
            val c = cause(t)
            Log.e(TAG, "嵌入失败: ${c?.javaClass?.name} ${c?.message}")
            label.text = "嵌入失败：${c?.javaClass?.simpleName}\n${c?.message}"
        }
    }
}
