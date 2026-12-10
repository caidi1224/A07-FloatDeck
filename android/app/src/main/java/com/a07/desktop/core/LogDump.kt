package com.a07.desktop.core

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志落盘 + 内存缓存。
 *
 * 写入策略（依次尝试，第一个成功的就一直用）：
 *   1. MediaStore Downloads（API 29+ 免权限）
 *   2. /sdcard/Download 直接写
 *   3. app 外部目录 Android/data/<pkg>/files
 *   4. app 内部目录 files
 *
 * 同时保留内存副本，App 里可以直接看，不依赖文件。
 */
object LogDump {

    private const val TAG = "A07"
    const val FILE_NAME = "a07_desktop.log"

    private val sb = StringBuilder()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var appCtx: Context? = null

    /** 当前生效的落盘方式，0=未确定 1=MediaStore 2=直接 3=外部 4=内部 */
    private var mode = 0
    private var targetFile: File? = null
    private var mediaUri: Uri? = null

    var lastPath: String = ""
        private set

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    fun add(tag: String, msg: String) {
        Log.i(tag, msg)
        synchronized(sb) {
            sb.append(fmt.format(Date())).append(' ').append(tag).append(": ").append(msg).append('\n')
            if (sb.length > 200_000) sb.delete(0, 50_000)
        }
        flushNow()
    }

    fun add(tag: String, msg: String, t: Throwable) {
        add(tag, "$msg (${t.javaClass.simpleName}: ${t.message})")
    }

    fun content(): String = synchronized(sb) { sb.toString() }

    fun recentLines(n: Int): String {
        val lines = synchronized(sb) { sb.toString().lines() }
        return lines.takeLast(n).joinToString("\n")
    }

    fun clear() {
        synchronized(sb) { sb.setLength(0) }
    }

    fun flushNow() {
        val ctx = appCtx ?: return
        val text = content()
        if (text.isEmpty()) return
        when (mode) {
            1 -> if (!writeMedia(ctx, text)) mode = 0
            2, 3, 4 -> if (!writeFile(text)) mode = 0
            else -> pickAndWrite(ctx, text)
        }
    }

    fun flush() = flushNow()

    private fun pickAndWrite(ctx: Context, text: String) {
        if (writeMedia(ctx, text)) { mode = 1; return }
        if (writeFileTo(File("/storage/emulated/0/Download/$FILE_NAME"), text)) { mode = 2; return }
        if (writeFileTo(File("/sdcard/Download/$FILE_NAME"), text)) { mode = 2; return }

        val ext = ctx.getExternalFilesDir(null)
        if (ext != null && writeFileTo(File(ext, FILE_NAME), text)) { mode = 3; return }

        val inner = File(ctx.filesDir, FILE_NAME)
        if (writeFileTo(inner, text)) { mode = 4; return }
    }

    private fun writeFile(text: String): Boolean {
        val f = targetFile ?: return false
        return writeFileTo(f, text)
    }

    private fun writeFileTo(f: File, text: String): Boolean = runCatching {
        f.parentFile?.mkdirs()
        f.writeText(text)
        targetFile = f
        lastPath = f.absolutePath
        true
    }.getOrDefault(false)

    private fun writeMedia(ctx: Context, text: String): Boolean = runCatching {
        val resolver = ctx.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = mediaUri ?: findExisting(ctx, collection) ?: run {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            resolver.insert(collection, values)
        } ?: return false
        mediaUri = uri
        resolver.openOutputStream(uri, "w")?.use { it.write(text.toByteArray()) } ?: return false
        lastPath = "Download/$FILE_NAME"
        true
    }.getOrDefault(false)

    private fun findExisting(ctx: Context, collection: Uri): Uri? = runCatching {
        val nameCol = MediaStore.Downloads.DISPLAY_NAME
        ctx.contentResolver.query(
            collection, arrayOf(MediaStore.Downloads._ID),
            "$nameCol=?", arrayOf(FILE_NAME), null
        )?.use { c ->
            if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null
        }
    }.getOrNull()

    fun pathHint(): String = if (lastPath.isNotEmpty()) lastPath else "Download/$FILE_NAME"
}
