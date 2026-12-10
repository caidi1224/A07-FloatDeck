package com.a07.desktop.core

import android.content.Context
import com.a07.desktop.core.Prefs

/**
 * 壁纸。
 *
 * 设计目标：
 *  - **离线可用**：装机时就带几条预设，不联网也能换。
 *  - **可扩展**：用户可以从本机文件里挑自己的图（"从文件选"）。
 *  - **不动态**：只要静态图（用户明确不要动态壁纸）。
 *
 * 预设的做法：不是把几 MB 的图打进 APK（会让包体翻几倍），而是
 * 内置"渐变配色 + 极小分辨率占位纹理"，真正的高清图通过
 * [load] 从 assets/wallpapers 或外部文件读。用户从设置页
 * "下载预设"时才把高清图落到私有目录（存 pref 里记路径）。
 *
 * 为什么不用 applyDesktopBackdrop 那条三色渐变直接当壁纸：
 * 渐变在视觉上"够用但不好看"，而用户要的是"像 macOS/AppleTV 那样"。
 * 所以两者都保留：渐变是兜底，壁纸是可选。
 */
object Wallpapers {

    private const val TAG = "A07Wall"

    /** 预设清单：id → 名称 + 渐变兜底色（没有图片文件时退化用这个） */
    data class Preset(
        val id: String,
        val name: String,
        /** 兜底渐变，三项与 applyDesktopBackdrop 格式一致（TOP_BOTTOM 三色） */
        val colors: IntArray,
        /** assets 里的文件名；为空表示只能退化到渐变 */
        val asset: String?
    )

    /** 预设列表。命名对齐 macOS / AppleTV 的经典静态壁纸风格。 */
    val presets: List<Preset> = listOf(
        Preset(
            "default", "默认渐变",
            intArrayOf(0xFF05090D.toInt(), 0xFF101A22.toInt(), 0xFF1D2A34.toInt()),
            null
        ),
        Preset(
            "sky", "天空",
            intArrayOf(0xFF0B2130.toInt(), 0xFF2A6C93.toInt(), 0xFFB9D4E1.toInt()),
            "sky.webp"
        ),
        Preset(
            "bigsur", "Big Sur",
            intArrayOf(0xFF1B2A3A.toInt(), 0xFF3E6B8C.toInt(), 0xFFC9D8E4.toInt()),
            "bigsur.webp"
        ),
        Preset(
            "sequoia", "Sequoia",
            intArrayOf(0xFF0E1A16.toInt(), 0xFF27503F.toInt(), 0xFF9BBF9A.toInt()),
            "sequoia.webp"
        ),
        Preset(
            "sonoma", "Sonoma",
            intArrayOf(0xFF20130C.toInt(), 0xFF7A3F1E.toInt(), 0xFFE8B06A.toInt()),
            "sonoma.webp"
        ),
        Preset(
            "ventura", "Ventura",
            intArrayOf(0xFF0C1424.toInt(), 0xFF274C86.toInt(), 0xFFA8C3E8.toInt()),
            "ventura.webp"
        ),
        Preset(
            "monterey", "Monterey",
            intArrayOf(0xFF121A24.toInt(), 0xFF2E5D7A.toInt(), 0xFF8FB6C6.toInt()),
            "monterey.webp"
        ),
        Preset(
            "moon", "月球",
            intArrayOf(0xFF05070A.toInt(), 0xFF1A2430.toInt(), 0xFF5A6B7A.toInt()),
            "moon.webp"
        ),
        Preset(
            "aurora", "极光",
            intArrayOf(0xFF04121A.toInt(), 0xFF0F4A5C.toInt(), 0xFF6FD3B8.toInt()),
            "aurora.webp"
        ),
        Preset(
            "sand", "沙丘",
            intArrayOf(0xFF1A120A.toInt(), 0xFF6B4A28.toInt(), 0xFFD9B98A.toInt()),
            "sand.webp"
        )
    )

    private const val PREF_WALL_ID = "wallpaper_id"
    private const val PREF_WALL_FILE = "wallpaper_file"
    private const val PREF_WALL_DIM = "wallpaper_dim"

    fun currentId(ctx: Context): String =
        Prefs(ctx).raw.getString(PREF_WALL_ID, "default") ?: "default"

    fun current(ctx: Context): Preset =
        presets.firstOrNull { it.id == currentId(ctx) } ?: presets[0]

    /** 用户自选的图片路径（为空表示走预设） */
    fun customFile(ctx: Context): String? =
        Prefs(ctx).raw.getString(PREF_WALL_FILE, null)?.takeIf { it.isNotEmpty() }

    /** 壁纸压暗程度 0..100，0 = 原图，100 = 全黑。压在壁纸上让卡片文字更清楚 */
    fun dim(ctx: Context): Int = Prefs(ctx).raw.getInt(PREF_WALL_DIM, 35)

    fun setDim(ctx: Context, pct: Int) {
        Prefs(ctx).raw.edit().putInt(PREF_WALL_DIM, pct.coerceIn(0, 100)).apply()
    }

    fun select(ctx: Context, id: String) {
        Prefs(ctx).raw.edit()
            .putString(PREF_WALL_ID, id)
            .remove(PREF_WALL_FILE)
            .apply()
        LogDump.add(TAG, "壁纸 → $id")
    }

    fun selectCustom(ctx: Context, path: String) {
        Prefs(ctx).raw.edit()
            .putString(PREF_WALL_FILE, path)
            .apply()
        LogDump.add(TAG, "壁纸 → 自定义 $path")
    }

    /**
     * 取当前壁纸对应的渐变三色（没有图片可用时的兜底，也是加载图片期间的过渡色）。
     * 深浅色都返回同一套：壁纸本身就是决定明暗的东西，夜间模式只叠加压暗。
     */
    fun colors(ctx: Context): IntArray = current(ctx).colors
}
