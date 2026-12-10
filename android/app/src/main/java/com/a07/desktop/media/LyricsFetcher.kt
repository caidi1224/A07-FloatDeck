package com.a07.desktop.media

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 歌词抓取：先按「歌名 + 艺人」搜索出歌曲 id，再取 LRC。
 *
 * 说明：媒体会话里只给了 MediaID 哈希（不是数字 id），所以只能走搜索。
 * 结果按 歌名|艺人 缓存，避免同一首歌反复请求。
 */
object LyricsFetcher {

    data class Line(val timeMs: Long, val text: String)

    private val cache = HashMap<String, List<Line>>()
    private val coverCache = HashMap<String, android.graphics.Bitmap?>()

    /** 调试：强制跳过网易云，用来验证 iTunes 兜底 */
    var skipNetease = false
    private val main = Handler(Looper.getMainLooper())

    fun fetch(title: String, artist: String, onDone: (List<Line>) -> Unit) =
        fetch(title, artist, 0L, onDone)

    fun fetch(title: String, artist: String, durationMs: Long, onDone: (List<Line>) -> Unit) {
        val key = "$title|$artist|$durationMs"
        cache[key]?.let { onDone(it); return }

        Thread {
            val lines = runCatching { doFetch(title, artist, durationMs) }.getOrDefault(emptyList())
            cache[key] = lines
            main.post { onDone(lines) }
        }.start()
    }

    /** 蓝牙不传封面时，用同一套搜索把专辑图取回来 */
    fun fetchCover(title: String, artist: String, durationMs: Long, onDone: (android.graphics.Bitmap?) -> Unit) {
        val key = "cover|$title|$artist|$durationMs"
        android.util.Log.i("A07Cover", "开始取封面: $title / $artist / $durationMs")
        coverCache[key]?.let { onDone(it); return }

        Thread {
            var src = "网易云"
            var bmp: android.graphics.Bitmap? = if (skipNetease) null else runCatching {
                val id = searchSongId(title, artist, durationMs) ?: return@runCatching null
                val encoded = URLEncoder.encode("[{\"id\":$id}]", "UTF-8")
                val detail = httpGet("https://music.163.com/api/v3/song/detail?c=$encoded")
                val song = JSONObject(detail).optJSONArray("songs")?.optJSONObject(0)
                val url = song?.optJSONObject("al")?.optString("picUrl")
                    ?: song?.optJSONObject("album")?.optString("picUrl")
                if (url.isNullOrEmpty()) null else downloadBitmap(url)
            }.getOrNull()

            // 网易云取不到时，用 Apple 的公开搜索接口补一张（600×600）
            if (bmp == null) {
                src = "iTunes"
                bmp = runCatching { fetchCoverFromITunes(title, artist) }.getOrNull()
            }
            android.util.Log.i("A07Cover", "封面来源=" + src + " 结果=" + (bmp?.width ?: 0) + "x" + (bmp?.height ?: 0))
            coverCache[key] = bmp
            android.util.Log.i("A07Cover", "封面结果: ${if (bmp == null) "null" else "${bmp.width}x${bmp.height}"}")
            main.post { onDone(bmp) }
        }.start()
    }

    /**
     * Apple 公开搜索接口取封面。
     * 注意：中国区(cn)搜索基本返回空，必须用 country=us 才能命中中文歌。
     */
    private fun fetchCoverFromITunes(title: String, artist: String): android.graphics.Bitmap? {
        val term = URLEncoder.encode("$title $artist", "UTF-8")
        val url = "https://itunes.apple.com/search?term=$term&entity=song&limit=8&country=us"
        val json = httpGet(url)
        val arr = JSONObject(json).optJSONArray("results") ?: return null
        for (i in 0 until arr.length()) {
            val art = arr.getJSONObject(i).optString("artworkUrl100")
            if (art.isEmpty()) continue
            val big = art.replace("100x100bb", "600x600bb").replace("100x100", "600x600")
            downloadBitmap(big)?.let { return it }
        }
        return null
    }

private fun downloadBitmap(url: String): android.graphics.Bitmap? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("Referer", "https://music.163.com")
        conn.setRequestProperty("Cookie", "appver=8.0.0")
        val bytes = conn.inputStream.use { it.readBytes() }
        // 先探尺寸，再按 800px 目标降采样，避免 3000×3000 占满内存
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        while (opts.outWidth / (sample * 2) >= 800) sample *= 2
        val opts2 = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts2)
    }

    private fun doFetch(title: String, artist: String, durationMs: Long): List<Line> {
        val id = searchSongId(title, artist, durationMs) ?: return emptyList()
        val lrc = fetchLyric(id)
        return parseLrc(lrc)
    }

    /**
     * 搜索并挑出最可能是同一首的版本：
     * 有当前曲目时长时，按时长差排序；没时长就取第一条。
     */
    private fun searchSongId(title: String, artist: String, durationMs: Long): Long? {
        val q = URLEncoder.encode("$title $artist", "UTF-8")
        val url = "https://music.163.com/api/search/get/web?type=1&offset=0&limit=8&s=$q"
        val json = httpGet(url)
        val songs = JSONObject(json).optJSONObject("result")?.optJSONArray("songs") ?: return null
        if (songs.length() == 0) return null

        var bestId = 0L
        var bestScore = Long.MAX_VALUE
        for (i in 0 until songs.length()) {
            val song = songs.getJSONObject(i)
            val id = song.optLong("id")
            if (id <= 0) continue
            val dur = song.optLong("duration")
            // 时长差（秒）为主要权重；标题不一致再罚一点
            var score = if (durationMs > 0 && dur > 0) {
                kotlin.math.abs(dur - durationMs) / 1000
            } else 0L
            val name = song.optString("name")
            if (!name.contains(title.take(4), ignoreCase = true)) score += 30
            if (score < bestScore) {
                bestScore = score
                bestId = id
            }
        }
        return bestId.takeIf { it > 0 }
    }

    private fun fetchLyric(id: Long): String {
        val json = httpGet("https://music.163.com/api/song/lyric?id=$id&lv=-1&tv=-1")
        return JSONObject(json).optJSONObject("lrc")?.optString("lyric") ?: ""
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("Referer", "https://music.163.com")
        conn.setRequestProperty("Cookie", "appver=8.0.0")
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11) A07Desktop")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    /** 制作信息行（作词/作曲/编曲……）——全屏单行显示时这些会顶替歌词，直接剔掉 */
    /**
     * 制作信息行。写法五花八门："作词：X"、"出品人：X"、"混音/母带：X"、"OP/SP：X"，
     * 所以匹配规则是：以关键词开头，冒号前最多再跟 6 个字符。
     */
    private val CREDIT = Regex(
        "^\\s*(作词|作曲|编曲|制作|录音|混音|母带|和声|吉他|电吉他|木吉他|贝斯|鼓|弦乐|键盘|" +
            "人声|演唱|监制|出品|统筹|策划|词|曲|OP|SP|ISRC|发行|企划|封面|设计)[^：:]{0,8}[:：]",
        RegexOption.IGNORE_CASE
    )
    private val CREDIT2 = Regex(
        "未经著作权人许可|未经许可|不得翻唱|不得使用|版权|本歌曲|^ISRC\\b|ISRC\\s*[:：]?\\s*[A-Z]{2}-",
        RegexOption.IGNORE_CASE
    )

    /** 解析 LRC：支持 [mm:ss.xx] 时间标签，一行可带多个时间 */
    fun parseLrc(lrc: String): List<Line> {
        val out = ArrayList<Line>()
        val regex = Regex("\\[(\\d{1,2}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
        lrc.lineSequence().forEach { raw ->
            val matches = regex.findAll(raw).toList()
            if (matches.isEmpty()) return@forEach
            val text = raw.substring(matches.last().range.last + 1).trim()
            if (text.isEmpty()) return@forEach
            val looksLikeCredit = text.length <= 16 && (text.contains("：") || text.contains(":"))
            if (CREDIT.containsMatchIn(text) || CREDIT2.containsMatchIn(text) || looksLikeCredit) return@forEach
            matches.forEach { m ->
                val min = m.groupValues[1].toLong()
                val sec = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val ms = when (frac.length) {
                    0 -> 0L
                    1 -> frac.toLong() * 100
                    2 -> frac.toLong() * 10
                    else -> frac.toLong()
                }
                out.add(Line(min * 60000 + sec * 1000 + ms, text))
            }
        }
        return out.sortedBy { it.timeMs }
    }
}
