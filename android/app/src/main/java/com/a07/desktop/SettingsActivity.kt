package com.a07.desktop

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.a07.desktop.core.LogDump
import com.a07.desktop.core.WallpaperLoader
import com.a07.desktop.core.Wallpapers
import com.a07.desktop.navi.NavTarget
import com.a07.desktop.navi.NaviVoice
import com.a07.desktop.settings.Ui

/**
 * 设置页。
 *
 * 分区：
 *   1. 导航应用 —— 绑哪个高德、能力状态、打开浮窗设置
 *   2. HUD     —— 导航指示与语音播报（歌词功能已于 2026-12-08 移除）
 *   3. 壁纸    —— 预设 9 张 + 自定义文件 + 压暗程度
 *   4. 桌面    —— 直接进桌面、日志
 *
 * 为什么全用原生控件手写：见 [Ui] 的类注释（不带 support 库）。
 */
class SettingsActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var col: LinearLayout

    /** 选自定义壁纸用 */
    private val PICK_IMAGE = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LogDump.init(this)
        // 设置页要用"播报一句"按钮，TTS 引擎得先起。
        // 之前漏了这一句，按钮点了没任何反应（tts 还是 null，speak 直接空转）。
        NaviVoice.init(this)
        build()
    }

    override fun onResume() {
        super.onResume()
        // 切回设置页时重建，保证显示的是最新状态（比如刚在系统里装了新导航）
        build()
    }

    private fun build() {
        val (r, c) = Ui.page(this)
        root = r
        col = c

        val ver = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.px(this@SettingsActivity, 6f), 0, 0, Ui.px(this@SettingsActivity, 6f))
        }
        head.addView(
            Ui.title(this, "设置"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        head.addView(Ui.badge(this, "v$ver", Ui.DIM))
        col.addView(head, matchWrap())

        // ---------- 1. 导航应用 ----------
        col.addView(Ui.section(this, "导航应用"))
        col.addView(navCard(), matchWrap())

        // ---------- 2. HUD ----------
        col.addView(Ui.section(this, "HUD 抬头显示"))
        col.addView(hudCard(), matchWrap())

        // ---------- 3. 壁纸 ----------
        col.addView(Ui.section(this, "壁纸"))
        col.addView(wallpaperCard(), matchWrap())

        // ---------- 4. 桌面 ----------
        col.addView(Ui.section(this, "桌面"))
        col.addView(desktopCard(), matchWrap())

        setContentView(root)
    }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = Ui.px(this@SettingsActivity, 4f) }

    // ---------------------------------------------------------------- 导航

    private fun navCard(): View {
        val card = Ui.card(this)
        val targets = NavTarget.discover(this)
        val bound = NavTarget.boundPkg(this)
        val active = NavTarget.resolve(this)

        if (targets.isEmpty()) {
            card.addView(
                Ui.note(this, "没有探测到可用的导航应用。\n" +
                    "只要装了高德车机版（开天版或官方版），这里会自动出现。")
            )
            return card
        }

        for (t in targets) {
            val (row, title, right) = Ui.row(
                this,
                t.label,
                "${t.pkg}\n${t.summary}"
            ) {
                NavTarget.bind(this, t.pkg)
                rebuild()
            }
            // 当前生效的标一个绿点
            if (active?.pkg == t.pkg) {
                title.setTextColor(Ui.TEXT)
                right.addView(Ui.badge(this, if (bound == t.pkg) "已绑定" else "自动选中", Ui.OK))
            } else if (bound == t.pkg) {
                right.addView(Ui.badge(this, "已绑定", Ui.DIM))
            }
            // 有 floatapp 插件的，给一个直通它自己设置页的入口
            if (t.hasFloat) {
                val btn = Ui.button(this, "浮窗设置", false, Ui.ACCENT, 13f) {
                    val ok = NavTarget.openFloatSettings(this, t.pkg)
                    if (!ok) toast("打不开：${t.pkg} 没有浮窗设置页")
                }
                right.addView(btn, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = Ui.px(this@SettingsActivity, 10f) })
            }
            card.addView(row, matchWrap())
            card.addView(Ui.divider(this))
        }

        // 自动选择按钮
        val (row, _, right) = Ui.row(
            this, "自动选择", "按「支持悬浮地图 > 只有导航广播」挑一个最合适的"
        )
        right.addView(Ui.button(this, "清除绑定", false, Ui.DIM, 14f) {
            NavTarget.bind(this, null)
            rebuild()
        })
        card.addView(row, matchWrap())

        card.addView(
            Ui.note(
                this,
                "说明：悬浮地图（导航卡里那块地图）依赖高德自带的 floatapp 插件，\n" +
                    "只有带这个插件的版本才有。判断方法就是能不能打开它的「浮窗设置」——\n" +
                    "能打开就一定能用。官方版通常只有导航广播、没有悬浮地图。"
            )
        )
        return card
    }

    // ---------------------------------------------------------------- HUD

    private fun hudCard(): View {
        val card = Ui.card(this)

        // 语音播报测试
        val (row3, _, right3) = Ui.row(
            this, "语音播报测试", "走导航音频通道（USAGE_ASSISTANCE_NAVIGATION_GUIDANCE）"
        )
        right3.addView(Ui.button(this, "播报一句", false, Ui.ACCENT, 13f) {
            NaviVoice.speak("前方三百米，右转")
        })
        card.addView(row3, matchWrap())

        card.addView(
            Ui.note(
                this,
                "HUD 上只画导航：转向箭头、距离、下一段路名、剩余里程与时间。\n" +
                    "歌词功能已按你的要求整体移除——HUD 不会再有歌词区，也不会再向车机的\n" +
                    "歌词通道写任何东西。没有导航任务时 HUD 保持空白（8 秒后自动收窗口）。"
            )
        )
        return card
    }

    // ---------------------------------------------------------------- 壁纸

    private fun wallpaperCard(): View {
        val card = Ui.card(this)
        val curId = Wallpapers.currentId(this)
        val curFile = Wallpapers.customFile(this)

        // 预设：一行四个缩略图，横滑
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(Ui.px(this@SettingsActivity, 6f), Ui.px(this@SettingsActivity, 10f),
                Ui.px(this@SettingsActivity, 6f), Ui.px(this@SettingsActivity, 6f))
        }
        val scroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(strip)
        }

        val box = Ui.px(this, 92f)
        for (p in Wallpapers.presets) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(Ui.px(this@SettingsActivity, 6f), 0,
                    Ui.px(this@SettingsActivity, 6f), 0)
            }
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(box, (box * 0.62f).toInt())
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM, p.colors
                ).apply { cornerRadius = Ui.px(this@SettingsActivity, 14f).toFloat() }
            }
            // 有图片资源的，异步挂个缩略图上去覆盖渐变底
            if (p.asset != null) {
                loadThumb(p.asset, box) { bmp -> iv.setImageBitmap(bmp) }
            }
            // 选中态描边
            val selected = (p.id == curId && curFile == null)
            iv.background = if (selected) {
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM, p.colors
                ).apply {
                    cornerRadius = Ui.px(this@SettingsActivity, 14f).toFloat()
                    setStroke(Ui.px(this@SettingsActivity, 3f), Ui.ACCENT)
                }
            } else {
                iv.background
            }
            iv.isClickable = true
            iv.setOnClickListener {
                Wallpapers.select(this, p.id)
                WallpaperLoader.invalidate()
                notifyDesktopWallpaper()
                rebuild()
            }

            val name = TextView(this).apply {
                text = p.name
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(if (selected) Ui.ACCENT else Ui.DIM)
                gravity = Gravity.CENTER
                setPadding(0, Ui.px(this@SettingsActivity, 6f), 0, 0)
                maxLines = 1
            }
            cell.addView(iv)
            cell.addView(name)
            strip.addView(cell, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        card.addView(scroll, matchWrap())
        card.addView(Ui.divider(this))

        // 自定义文件
        val (rowFile, _, rightFile) = Ui.row(
            this, "自己的图片",
            curFile?.let { "当前：${it.substringAfterLast('/')}" }
                ?: "从本机文件里挑一张（会按 8:5 居中裁切）"
        )
        rightFile.addView(Ui.button(this, "选择…", false, Ui.ACCENT, 13f) {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            startActivityForResult(i, PICK_IMAGE)
        })
        if (curFile != null) {
            rightFile.addView(Ui.button(this, "清除", false, Ui.DIM, 13f) {
                Wallpapers.select(this, Wallpapers.currentId(this))
                WallpaperLoader.invalidate()
                notifyDesktopWallpaper()
                rebuild()
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = Ui.px(this@SettingsActivity, 8f) })
        }
        card.addView(rowFile, matchWrap())
        card.addView(Ui.divider(this))

        // 压暗程度
        val (rowDim, dimTitle, rightDim) = Ui.row(
            this, "压暗程度", "壁纸太亮会让卡片文字发飘，压暗一点更清楚"
        )
        val valueLabel = TextView(this).apply {
            text = "${Wallpapers.dim(this@SettingsActivity)}%"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            setPadding(Ui.px(this@SettingsActivity, 14f), 0,
                Ui.px(this@SettingsActivity, 14f), 0)
        }
        val seek = android.widget.SeekBar(this).apply {
            max = 100
            progress = Wallpapers.dim(this@SettingsActivity)
            layoutParams = LinearLayout.LayoutParams(Ui.px(this@SettingsActivity, 260f),
                ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    valueLabel.text = "${p}%"
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    Wallpapers.setDim(this@SettingsActivity, sb?.progress ?: 0)
                    WallpaperLoader.invalidate()
                    notifyDesktopWallpaper()
                }
            })
        }
        rightDim.addView(seek)
        rightDim.addView(valueLabel)
        card.addView(rowDim, matchWrap())

        card.addView(
            Ui.note(
                this,
                "预设都是静态图（自定义生成的抽象渐变，不含版权素材），一共不到 200KB。\n" +
                    "导航卡四角的圆角遮罩会自动从同一张壁纸上取像素，所以换壁纸后四角不会出现色块。"
            )
        )
        return card
    }

    /** 异步把 assets 里的壁纸缩略图挂到 ImageView 上 */
    private fun loadThumb(asset: String, box: Int, onReady: (Bitmap) -> Unit) {
        Thread {
            val bmp = WallpaperLoader.thumbnail(this, asset, box)
            if (bmp != null) runOnUiThread { onReady(bmp) }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_IMAGE || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        val path = copyToPrivate(uri)
        if (path == null) {
            toast("读取图片失败")
            return
        }
        Wallpapers.selectCustom(this, path)
        WallpaperLoader.invalidate()
        notifyDesktopWallpaper()
        rebuild()
    }

    /**
     * 把用户选的图复制到私有目录。
     *
     * 为什么不直接存 content:// URI：那个 URI 的读权限只在本次进程有效，
     * 桌面下次冷启动就解不出来了（除非 takePersistableUriPermission，
     * 但那样一旦用户删了原图就变成永久坏引用）。复制到私有目录最稳，
     * 顺便也能统一按文件名管理。
     */
    private fun copyToPrivate(uri: Uri): String? = runCatching {
        val dir = java.io.File(filesDir, "wallpaper").apply { mkdirs() }
        // 只留一张，换图时把旧的删掉
        dir.listFiles()?.forEach { it.delete() }
        val dst = java.io.File(dir, "custom.img")
        contentResolver.openInputStream(uri)?.use { input ->
            dst.outputStream().use { out -> input.copyTo(out) }
        } ?: return null
        dst.absolutePath
    }.getOrNull()

    /** 通知已经在跑的桌面立即换壁纸（桌面不在前台时下次 onResume 自己会读） */
    private fun notifyDesktopWallpaper() {
        val i = Intent("com.a07.desktop.WALLPAPER_CHANGED").apply {
            setPackage(packageName)
        }
        sendBroadcast(i)
        LogDump.add("A07Settings", "壁纸已变更，已发广播通知桌面")
    }

    // ---------------------------------------------------------------- 桌面

    private fun desktopCard(): View {
        val card = Ui.card(this)

        val (row, _, right) = Ui.row(this, "打开桌面", "进入 A07-FloatDeck")
        right.addView(Ui.button(this, "打开", true, Ui.ACCENT, 14f) {
            startActivity(Intent(this, DesktopActivity::class.java))
        })
        card.addView(row, matchWrap())
        card.addView(Ui.divider(this))

        val (row2, _, right2) = Ui.row(
            this, "日志", "Download/" + LogDump.FILE_NAME + "（也可以在这里直接看）"
        )
        right2.addView(Ui.button(this, "查看", false, Ui.DIM, 13f) { showLog() })
        card.addView(row2, matchWrap())
        return card
    }

    private fun showLog() {
        val tv = TextView(this).apply {
            textSize = 10f
            setTextColor(0xFFB9C0CA.toInt())
            text = LogDump.content().ifEmpty { LogDump.recentLines(300) }
        }
        val sc = ScrollView(this).apply { addView(tv) }
        val pad = Ui.px(this, 16f)
        sc.setPadding(pad, pad, pad, pad)
        sc.setBackgroundColor(0xFF0A0C10.toInt())
        AlertDialog.Builder(this)
            .setTitle("运行日志")
            .setView(sc)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun rebuild() {
        build()
    }

    private fun toast(s: String) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()
    }
}
