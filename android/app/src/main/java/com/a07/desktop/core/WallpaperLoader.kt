package com.a07.desktop.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File

/**
 * 壁纸加载 + 裁切。
 *
 * 两个约束决定实现：
 *
 * 1. **不能主线程解码全尺寸图**。2560×1600 的 ARGB_8888 是 16MB，
 *    解码时瞬时还要再占一倍，车机上很容易把桌面卡住几百毫秒。
 *    所以用 inSampleSize 先解到接近屏幕大小，再在后台线程做 crop。
 *
 * 2. **必须按整屏比例 center-crop**，不能拉伸。
 *    原图 16:10、车机 8:5 也不是不能对上，但用户自己塞进来的图啥比例都有可能，
 *    拉伸会把脸/地平线拉变形。center-crop 是最稳的。
 *
 * 缓存：按 (path|w×h|dim) 做 key，LruCache 存两张就够（切来切去不重复解码）。
 */
object WallpaperLoader {

    private const val TAG = "A07Wallpaper"

    private val main = Handler(Looper.getMainLooper())

    /** 解码+裁切后的成品，最多留 2 张（一张当前、一张上一张，便于来回切） */
    private val cache = object : LruCache<String, Bitmap>(2) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    /** 防止旧任务覆盖新结果：每次加载递增，回调里比对 */
    @Volatile
    private var token = 0

    /**
     * 异步取壁纸。
     *
     * @param onReady 回到主线程给结果；null 表示没有壁纸（调用方应退回渐变）
     */
    fun load(
        ctx: Context,
        id: String,
        customPath: String?,
        w: Int,
        h: Int,
        dimPct: Int,
        onReady: (Drawable?) -> Unit
    ) {
        val my = ++token
        val key = "${customPath ?: id}|${w}x$h|$dimPct"
        cache.get(key)?.let {
            onReady(wrap(it))
            return
        }

        val app = ctx.applicationContext
        Thread {
            val bmp = runCatching { decode(app, id, customPath, w, h, dimPct) }
                .onFailure { LogDump.add(TAG, "壁纸解码失败: $it") }
                .getOrNull()
            main.post {
                // 主线程回调前再判一次 token：拖动/连点时只有最后一次生效
                if (my != token) return@post
                if (bmp == null) {
                    onReady(null)
                    return@post
                }
                cache.put(key, bmp)
                onReady(wrap(bmp))
            }
        }.apply {
            name = "wp-load"
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun wrap(bmp: Bitmap): Drawable = BitmapDrawable(null, bmp)

    /**
     * 解一张图并裁到目标比例。
     * @return null 表示这张壁纸没有图片资源（预设里的 default，或文件不存在）
     */
    private fun decode(
        ctx: Context,
        id: String,
        customPath: String?,
        w: Int,
        h: Int,
        dimPct: Int
    ): Bitmap? {
        if (w <= 0 || h <= 0) return null

        // 1) 拿到原始输入：优先用户文件，其次 assets
        val raw: Bitmap? = if (customPath != null) {
            val f = File(customPath)
            if (!f.isFile) return null
            decodeFile(f, w, h)
        } else {
            val preset = Wallpapers.presets.firstOrNull { it.id == id } ?: return null
            val asset = preset.asset ?: return null
            ctx.assets.open("wallpapers/$asset").use { input -> decodeStream(input, w, h) }
        }
        val src: Bitmap = raw ?: return null

        // 2) center-crop 到目标比例
        val out = centerCrop(src, w, h)
        if (out !== src) src.recycle()

        // 3) 压暗：壁纸当底图时卡片上文字会飘，压一层黑最稳
        return if (dimPct > 0) dim(out, dimPct) else out
    }

    private fun decodeFile(f: File, w: Int, h: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, w, h)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(f.absolutePath, opts)
    }

    private fun decodeStream(input: java.io.InputStream, w: Int, h: Int): Bitmap? {
        // assets 是压缩过的 webp，inJustDecodeBounds 需要重开流
        val bytes = input.readBytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, w, h)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    /**
     * 采样率：解到"至少覆盖目标尺寸"的最小 2 的幂。
     * 例如原图 2560 宽、目标 2400 → sample=1；原图 5120、目标 2400 → sample=2。
     */
    private fun sampleFor(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Int {
        if (srcW <= 0 || srcH <= 0) return 1
        var s = 1
        while (srcW / (s * 2) >= dstW && srcH / (s * 2) >= dstH) s *= 2
        return s
    }

    /** center-crop 到目标尺寸（scale + 裁边），返回新 Bitmap */
    private fun centerCrop(src: Bitmap, w: Int, h: Int): Bitmap {
        val sw = src.width
        val sh = src.height
        if (sw == w && sh == h) return src

        val scale = maxOf(w.toFloat() / sw, h.toFloat() / sh)
        val nw = (sw * scale).toInt()
        val nh = (sh * scale).toInt()
        val left = ((nw - w) / 2f).toInt().coerceAtLeast(0)
        val top = ((nh - h) / 2f).toInt().coerceAtLeast(0)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val dst = Rect(0, 0, w, h)
        val srcRect = Rect(
            (left / scale).toInt().coerceIn(0, sw),
            (top / scale).toInt().coerceIn(0, sh),
            ((left + w) / scale).toInt().coerceIn(0, sw),
            ((top + h) / scale).toInt().coerceIn(0, sh)
        )
        c.drawBitmap(src, srcRect, dst, paint)
        return out
    }

    /** 压暗：在图上叠一层黑色，alpha = pct% */
    private fun dim(src: Bitmap, pct: Int): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val a = (pct.coerceIn(0, 100) * 255 / 100)
        c.drawColor(Color.argb(a, 0, 0, 0))
        return out
    }

    /** 构造"渐变兜底 + 壁纸"的复合背景：解码完成前先显渐变，不闪白 */
    fun composite(fallbackColors: IntArray, bmp: Drawable?): Drawable {
        val g = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            fallbackColors
        )
        if (bmp == null) return g
        val layers = LayerDrawable(arrayOf<Drawable>(g, bmp))
        return layers
    }

    /** 清缓存（设置里换了壁纸后强制重解） */
    fun invalidate() {
        token++
        cache.evictAll()
    }

    /** 预览用的小图：不裁切、不压暗，直接等比缩到 box 内 */
    fun thumbnail(ctx: Context, asset: String, box: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.assets.open("wallpapers/$asset").use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight, box, box)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        ctx.assets.open("wallpapers/$asset").use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }.getOrNull()
}
