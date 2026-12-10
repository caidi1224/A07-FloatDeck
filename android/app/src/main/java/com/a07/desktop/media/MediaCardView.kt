package com.a07.desktop.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.MotionEvent
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 媒体卡：一套数据，三种版式。
 *
 *   宽（>=1000）  左列「封面 + 信息 + 控制」，右列整块歌词
 *   中（700~1000）竖排「封面 → 信息 → 控制 → 歌词」
 *   窄（<700）    同样竖排，封面缩小，把高度让给歌词
 */
class MediaCardView(context: Context) : LinearLayout(context) {

    private enum class Mode { WIDE, MID, NARROW }

    private val cover = ImageView(context)
    private val source = TextView(context)
    private val title = TextView(context)
    private val artist = TextView(context)
    private val progress = ProgressLine(context)
    private val timeElapsed = TextView(context)
    private val timeRemaining = TextView(context)
    private val prevBtn = IconButton(context, IconButton.Kind.PREV)
    private val playBtn = IconButton(context, IconButton.Kind.PLAY)
    private val nextBtn = IconButton(context, IconButton.Kind.NEXT)
    private val lyrics = LyricsView(context)

    private val metaBox = LinearLayout(context).apply { orientation = VERTICAL }
    /** 艺人行：艺人吃满整行（HUD 歌词的「词」按钮已于 2026-12-08 移除） */
    private val artistRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val sourceRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val timeBtn = TextView(context)

    /** 时钟独占右列（音源行最右侧） */
    private val rightCol = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.END
    }
    private val timeBox = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
    }
    private val bigClock = TextView(context)
    private val bigDate = TextView(context)
    private val bigSoc = TextView(context)
    private val timeRow = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val controlRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }
    private val leftCol = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.START
    }

    private var night = true
    private var mode: Mode? = null
    private var compact = false
    private var cardWide = false
    /** 时间模式：把信息卡的时间/日期/电量搬到媒体卡里 */
    private var timeMode = false
    /** 电量来源（由外部注入，避免重复读车机属性） */
    var socProvider: (() -> Int?)? = null
    /** 时间模式切换时回调，用来落盘记忆 */
    var onTimeModeChanged: ((Boolean) -> Unit)? = null
    private var lastArt: Bitmap? = null
    private var lastTitle: String? = null
    private var lastTapAt = 0L
    private var durationMs = 0L
    private var tinyArt: Bitmap? = null
    private val clipPath = Path()
    private val artPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // 和 SlotView 的窗口圆角保持一致（30），让封面、卡片、窗口三处看起来是同一个弧度
    companion object {
        const val PAD_X = 64
        const val PAD_TOP = 64
        const val PAD_BOTTOM = 36

        /** 占满整屏时的内容宽度上限：太窄会显得两侧空、中间挤 */
        const val WIDE_CONTENT_W = 1900
        private const val RADIUS = com.a07.desktop.ui.Metrics.CARD_RADIUS
        /** 卡片宽度小于这个值（px）时歌词靠左，否则居中 */
        private const val NARROW_W = 900f

        // 车机自带阿里巴巴普惠体，形态比默认 Droid/Noto 更接近苹方
        private val FONT_REGULAR: Typeface? by lazy { loadFont("Alibaba-PuHuiTi-Regular.ttf") }
        private val FONT_MEDIUM: Typeface? by lazy { loadFont("Alibaba-PuHuiTi-Medium.ttf") }
        private val FONT_BOLD: Typeface? by lazy { loadFont("Alibaba-PuHuiTi-Bold.ttf") }
        private val FONT_MONGOLIAN: Typeface? by lazy { loadFont("NotoSansMongolian-Regular.ttf") }
        private val FONT_TIBETAN: Typeface? by lazy { loadFont("NotoSansTibetan-Regular.ttf") }

        /** 普惠体只覆盖中英，遇到蒙古文/藏文要换字体，否则会渲染成方块 */
        private fun fontFor(text: String, current: Boolean): Typeface? {
            val hasMongolian = text.any { it.code in 0x1800..0x18AF }
            if (hasMongolian) return FONT_MONGOLIAN ?: Typeface.DEFAULT
            val hasTibetan = text.any { it.code in 0x0F00..0x0FFF }
            if (hasTibetan) return FONT_TIBETAN ?: Typeface.DEFAULT
            return if (current) FONT_BOLD ?: Typeface.DEFAULT_BOLD
            else FONT_MEDIUM ?: FONT_REGULAR ?: Typeface.DEFAULT
        }

        private fun loadFont(name: String): Typeface? = runCatching {
            Typeface.createFromFile("/system/fonts/$name")
        }.getOrNull()
    }

    var onPrev: (() -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null
    var onNext: (() -> Unit)? = null
    var onSeek: ((Long) -> Unit)? = null

    /** 当前音源不支持跳转时，拖动会提示而不是静默失效 */
    var onSeekBlocked: (() -> Unit)? = null

    fun setSeekable(value: Boolean) {
        progress.seekable = value
        progress.onSeekBlocked = { onSeekBlocked?.invoke() }
    }
    /** 卡片内双击（封面区域也算），用于全屏切换 */
    var onDoubleTap: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
        // 左封面、右歌词：四周留出均匀呼吸
        setPadding(PAD_X, PAD_TOP, PAD_X, PAD_BOTTOM)
        night = isNightNow()

        cover.isClickable = true
        var downX = 0f
        cover.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.rawX; v.animate().scaleX(0.985f).scaleY(0.985f).setDuration(90).start() }
                MotionEvent.ACTION_MOVE -> v.alpha = 0.9f
                MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start()
                    val dx = ev.rawX - downX
                    if (dx > 90f) {
                        onPrev?.invoke()
                    } else if (dx < -90f) {
                        onNext?.invoke()
                    } else {
                        // 两次点按间隔够短就当成双击 → 切全屏，而不是播放/暂停
                        val now = System.currentTimeMillis()
                        if (now - lastTapAt < 500L) {
                            lastTapAt = 0L
                            onDoubleTap?.invoke()
                        } else {
                            lastTapAt = now
                            v.performClick()
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start()
            }
            true
        }
        cover.setOnClickListener { onPlayPause?.invoke() }

        cover.scaleType = ImageView.ScaleType.CENTER_CROP
        cover.clipToOutline = true
        cover.background = rounded(RADIUS, 0x26FFFFFF)

        // 纯文字时钟：与音源/艺人同一档次级色，不再有胶囊底色
        timeBtn.setTextColor(0xA6FFFFFF.toInt())
        bigClock.setTextColor(0xFFFFFFFF.toInt())
        bigDate.setTextColor(0xB3FFFFFF.toInt())
        bigSoc.setTextColor(0xFFFFFFFF.toInt())
        (bigSoc.background as? android.graphics.drawable.GradientDrawable)?.apply {
            setColor(0x4D000000)
            setStroke(2, 0x33FFFFFF)
            cornerRadius = RADIUS
        }
        invalidate()

        title.apply {
            FONT_BOLD?.let { typeface = it } ?: setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        artist.apply {
            FONT_MEDIUM?.let { typeface = it }
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, 0)
        }
        // 高度给 36 是为了好点按/好拖，线本身只画中间 5px
        progress.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 36).apply { topMargin = 10 }
        progress.onSeek = { fraction ->
            val ms = (durationMs * fraction).toLong()
            onSeek?.invoke(ms)
        }
        timeRow.addView(timeElapsed, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(timeRemaining, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        controlRow.addView(prevBtn, LayoutParams(0, 0))
        controlRow.addView(playBtn, LayoutParams(0, 0))
        controlRow.addView(nextBtn, LayoutParams(0, 0))

        source.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f)
            letterSpacing = 0.04f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            FONT_MEDIUM?.let { typeface = it }
            isLongClickable = true
            setOnLongClickListener {
                setTimeMode(!timeMode)
                true
            }
        }
        // 时钟保留、胶囊去掉：纯文字贴在音源行最右侧，不再画圆角底块。
        timeBtn.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 26f)
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(0, 0, 0, 0)
            background = null
            isLongClickable = true
            setOnClickListener { setTimeMode(!timeMode) }
        }
        sourceRow.addView(source, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        // 时钟独占右列（音源行最右端）
        rightCol.addView(timeBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        sourceRow.addView(rightCol, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        // 艺人行：艺人吃满整行（「词」按钮已随 HUD 歌词功能移除）
        artistRow.addView(artist, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        // 时间模式入口：点时钟文字或长按音源名都行
        metaBox.addView(sourceRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = 26
        })
        metaBox.addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = 8
        })
        metaBox.addView(artistRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = 6
        })
        metaBox.addView(progress)
        metaBox.addView(timeRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = 8 })
        metaBox.addView(controlRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = 24 })

        prevBtn.setOnClickListener { onPrev?.invoke() }
        playBtn.setOnClickListener { onPlayPause?.invoke() }
        nextBtn.setOnClickListener { onNext?.invoke() }

        applyColors()
    }

    private fun isNightNow(): Boolean =
        (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun rounded(radius: Float, color: Int) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(color)
    }

    fun applyNight(isNight: Boolean) {
        if (night == isNight) return
        night = isNight
        applyColors()
    }

    private fun applyColors() {
        title.setTextColor(0xFFFFFFFF.toInt())
        // 音源名与艺人用同一个次级色，避免一个亮一个灰
        artist.setTextColor(0xA6FFFFFF.toInt())
        source.setTextColor(0xA6FFFFFF.toInt())
        timeElapsed.setTextColor(0x73FFFFFF.toInt())
        timeRemaining.setTextColor(0x73FFFFFF.toInt())
        progress.applyNight(true)
        lyrics.applyNight(true)
        prevBtn.applyNight(true)
        playBtn.applyNight(true)
        nextBtn.applyNight(true)
        cover.background = rounded(RADIUS, 0x26FFFFFF)

        // 纯文字时钟：与音源/艺人同一档次级色，不再有胶囊底色
        timeBtn.setTextColor(0xA6FFFFFF.toInt())
        bigClock.setTextColor(0xFFFFFFFF.toInt())
        bigDate.setTextColor(0xB3FFFFFF.toInt())
        bigSoc.setTextColor(0xFFFFFFFF.toInt())
        (bigSoc.background as? android.graphics.drawable.GradientDrawable)?.apply {
            setColor(0x4D000000)
            setStroke(2, 0x33FFFFFF)
            cornerRadius = RADIUS
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == oldw && h == oldh) return
        val target = when {
            w >= 1000 -> Mode.WIDE
            w >= 700 -> Mode.MID
            else -> Mode.NARROW
        }
        mode = target
        layoutAll()
    }

    private fun layoutAll() {
        val target = mode ?: return
        if (timeMode) {
            removeAllViews()
            leftCol.removeAllViews()
            detach(cover)
            detach(metaBox)
            detach(lyrics)
            setPadding(PAD_X, PAD_TOP, PAD_X, PAD_BOTTOM)
            orientation = VERTICAL
            buildTimeBox()
            refreshClock()
            addView(timeBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            return
        }
        if (compact) {
            removeAllViews()
            leftCol.removeAllViews()
            detach(cover)
            detach(metaBox)
            setPadding(0, 0, 0, 0)
            orientation = VERTICAL
            addView(lyrics, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            // 全屏单行：字号明显放大，短句也能撑住画面
            lyrics.setTextScale(2.45f)
            return
        }
        // 内容宽度上限 1400，超出部分转成左右留白，避免全屏时被横向拉长
        val availW = width - 0
        val contentW = minOf(availW.toFloat(), 1200f)
        val sidePad = ((availW - contentW) / 2f).toInt().coerceAtLeast(44)
        setPadding(sidePad, 40, sidePad, 40)
        reflow(target)
        resize(target, width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val availW = r - l
        // 占满整屏时居中留白；分屏保持 PAD_X，别再用 12 覆盖掉
        val pad = if (cardWide) ((availW - WIDE_CONTENT_W) / 2).coerceAtLeast(PAD_X) else PAD_X
        if (!compact && (pad != paddingLeft || pad != paddingRight)) {
            setPadding(pad, PAD_TOP, pad, PAD_BOTTOM)
        }
        if (timeMode) applyTimeSizes()
        super.onLayout(changed, l, t, r, b)
    }

    private fun reflow(target: Mode) {
        removeAllViews()
        leftCol.removeAllViews()
        detach(cover)
        detach(metaBox)

        if (target == Mode.WIDE) {
            orientation = HORIZONTAL
            leftCol.gravity = Gravity.CENTER_VERTICAL
            val availW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
            val availH = (height - paddingTop - paddingBottom).coerceAtLeast(1)
            // 封面 + 信息 + 进度 + 控制 一条竖列，宽度固定，整列垂直居中
            val side = minOf((availW * 0.42f).toInt(), (availH * 0.62f).toInt()).coerceAtLeast(1)
            leftCol.addView(cover, LayoutParams(side, side))
            leftCol.addView(
                metaBox,
                LayoutParams(side, LayoutParams.WRAP_CONTENT).apply { topMargin = 26 }
            )
            addView(leftCol, LayoutParams(side, LayoutParams.MATCH_PARENT))
            addView(
                lyrics,
                LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = 28 }
            )
        } else {
            orientation = VERTICAL
            addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, 0).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(metaBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(lyrics, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = 24 })
        }
    }

    private fun detach(v: View) {
        (v.parent as? android.view.ViewGroup)?.removeView(v)
    }

    private fun resize(target: Mode, w: Int, h: Int) {
        val availW = w - paddingLeft - paddingRight
        val availH = h - paddingTop - paddingBottom
        if (availW <= 0) return

        // 窗口放大时不要把内容一起拉大：宽度上限 1400，超出部分算留白
        val layoutW = minOf(availW.toFloat(), if (cardWide) WIDE_CONTENT_W.toFloat() else availW.toFloat())
        val scale = when (target) {
            Mode.WIDE -> (layoutW / 1232f).coerceIn(0.85f, 1.05f)
            Mode.MID -> (availW / 767f).coerceIn(0.80f, 1.10f)
            Mode.NARROW -> (availW / 567f).coerceIn(0.72f, 1.00f)
        }

        val side = when (target) {
            Mode.WIDE -> minOf((layoutW * 0.48f).toInt(), (availH * 0.62f).toInt())
            Mode.MID -> minOf(availW, (availH * 0.44f).toInt())
            Mode.NARROW -> (availW * 0.86f).toInt()
        }
        if (target != Mode.WIDE) {
            cover.layoutParams = (cover.layoutParams ?: LayoutParams(0, 0)).apply {
                width = side
                height = side
            }
            cover.requestLayout()
        }

        // 音源名与艺人同字号同字重同色：视觉上属于同一级信息
        source.setTextSize(26f * scale)
        timeBtn.setTextSize(26f * scale)
        title.setTextSize(44f * scale)
        artist.setTextSize(26f * scale)
        timeElapsed.setTextSize(20f * scale)
        timeRemaining.setTextSize(20f * scale)
        lyrics.setTextScale(scale * if (target == Mode.NARROW) 0.86f else 1f)
        if (target == Mode.WIDE) lyrics.setSidePads(12f, 24f) else lyrics.setSidePads(24f, 24f)

        (prevBtn.layoutParams as LayoutParams).apply {
            width = (72 * scale).toInt(); height = (72 * scale).toInt()
        }
        (playBtn.layoutParams as LayoutParams).apply {
            width = (96 * scale).toInt(); height = (96 * scale).toInt()
            marginStart = (28 * scale).toInt(); marginEnd = (28 * scale).toInt()
        }
        (nextBtn.layoutParams as LayoutParams).apply {
            width = (72 * scale).toInt(); height = (72 * scale).toInt()
        }
        prevBtn.requestLayout(); playBtn.requestLayout(); nextBtn.requestLayout()
    }

    /**
     * 封面虚化背景：把封面缩到 16×16 再拉伸铺满，双线性插值天然成为软色块，
     * 再盖一层竖向暗色渐变保证文字可读。这和 Apple Music 全屏歌词的做法一致
     * （它也是拿封面本身虚化，而不是抠主色后铺纯色）。
     */
    private fun applyBackdrop(art: Bitmap?) {
        lastArt = art
        // 只留 6×6：再大就能看出人脸轮廓，6×6 之后就是纯色块
        tinyArt = art?.let { Bitmap.createScaledBitmap(it, 6, 6, true) }
        background = null
        invalidate()
    }

    /**
     * 封面虚化底：把封面缩到 16×16 再铺满，双线性插值天然就是软色块，
     * 再盖一层竖向渐变保证文字可读。圆角在这里裁，避免方角背景把卡片的圆角吃掉。
     */
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w > 0 && h > 0) {
            clipPath.reset()
            clipPath.addRoundRect(0f, 0f, w, h, RADIUS, RADIUS, Path.Direction.CW)
            val save = canvas.save()
            canvas.clipPath(clipPath)

            val tiny = tinyArt
            if (tiny != null) {
                canvas.drawBitmap(tiny, null, RectF(0f, 0f, w, h), artPaint)
                // 保留封面颜色：遮罩只做"够白字可读"的程度，别把底色调没了
                val colors = if (night) {
                    intArrayOf(0x44000000, 0x74000000, 0xAC000000.toInt())
                } else {
                    intArrayOf(0x2E000000, 0x5A000000, 0x8A000000.toInt())
                }
                scrimPaint.shader = android.graphics.LinearGradient(
                    0f, 0f, 0f, h, colors, floatArrayOf(0f, 0.55f, 1f),
                    android.graphics.Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, scrimPaint)
            } else {
                scrimPaint.shader = null
                scrimPaint.color = 0xFF1A2028.toInt()
                canvas.drawRect(0f, 0f, w, h, scrimPaint)
            }
            canvas.restoreToCount(save)
        }
        super.onDraw(canvas)
    }

    /** 占满整屏时限制内容宽度并居中；分屏时不限制 */
    fun setCardWide(wide: Boolean) {
        if (cardWide == wide) return
        cardWide = wide
        lyrics.centerAlign = wide
        lyrics.invalidate()
        requestLayout()
    }

    /**
     * 全屏单窗口：只留歌词，封面与播放控制全部让出。
     * 分屏：恢复「封面 + 信息 + 控制 + 多行歌词」。
     */
    /** 时间模式：媒体卡整块变成大时间 + 日期 + 电量 */
    fun setTimeMode(value: Boolean) {
        if (timeMode == value) return
        timeMode = value
        if (value) refreshClock()
        layoutAll()
        onTimeModeChanged?.invoke(value)
        android.util.Log.i("A07Time", "时间模式=" + value)
    }

    private fun buildTimeBox() {
        if (timeBox.childCount > 0) return
        // 时间模式下整块可点，点一下回到播放模式
        timeBox.isClickable = true
        timeBox.setOnClickListener { setTimeMode(false) }
        // 与信息卡一致：时间用 PuHuiTi Bold，日期/电量用 Medium（车机系统自带字体）
        runCatching {
            bigClock.typeface = android.graphics.Typeface.createFromFile(
                "/system/fonts/Alibaba-PuHuiTi-Bold.ttf"
            )
        }
        runCatching {
            val medium = android.graphics.Typeface.createFromFile(
                "/system/fonts/Alibaba-PuHuiTi-Medium.ttf"
            )
            bigDate.typeface = medium
            bigSoc.typeface = medium
        }
        bigClock.letterSpacing = -0.02f
        bigClock.gravity = Gravity.CENTER
        bigDate.gravity = Gravity.CENTER
        bigSoc.gravity = Gravity.CENTER
        bigSoc.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setColor(0x4D000000)
            setStroke(2, 0x33FFFFFF)
            cornerRadius = RADIUS
        }
        applyTimeSizes()
        applyColors()
        timeBox.addView(bigClock, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        timeBox.addView(bigDate, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = 18 })
        timeBox.addView(bigSoc, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = 40 })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(clockRunnable)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(clockRunnable)
    }

    /** 时间模式字号：跟卡片宽度走，最大和信息卡一致（150），窄卡自动缩小 */
    private fun applyTimeSizes() {
        val avail = (width - PAD_X * 2).coerceAtLeast(120)
        val clock = (avail * 0.24f).coerceIn(52f, 150f)
        val date = (clock * 0.30f).coerceIn(22f, 40f)
        val soc = (clock * 0.26f).coerceIn(20f, 36f)
        bigClock.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, clock)
        bigDate.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, date)
        bigSoc.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, soc)
        bigSoc.setPadding((soc * 0.9f).toInt(), (soc * 0.35f).toInt(),
            (soc * 0.9f).toInt(), (soc * 0.35f).toInt())
        (bigSoc.background as? android.graphics.drawable.GradientDrawable)?.apply {
            cornerRadius = RADIUS
            setStroke(2, 0x33FFFFFF)
        }
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            refreshClock()
            postDelayed(this, 1000L)
        }
    }

    private fun refreshClock() {
        val now = java.util.Calendar.getInstance()
        bigClock.text = String.format(
            java.util.Locale.CHINA, "%02d:%02d",
            now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE)
        )
        val week = arrayOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")
        bigDate.text = String.format(
            java.util.Locale.CHINA, "%d月%d日 %s",
            now.get(java.util.Calendar.MONTH) + 1,
            now.get(java.util.Calendar.DAY_OF_MONTH),
            week[now.get(java.util.Calendar.DAY_OF_WEEK) - 1]
        )
        val soc = socProvider?.invoke()
        bigSoc.text = if (soc != null) "电量 $soc%" else "电量 —"
        timeBtn.text = bigClock.text
    }

    fun setLyricsCompact(value: Boolean) {
        if (compact == value) return
        compact = value
        lyrics.setSingleLine(value)
        lyrics.setVisibleRadius(if (value) 0.4f else 3.7f)
        layoutAll()
    }

    /** 外部（在线抓取）补一张封面 */
    fun setArtwork(bmp: android.graphics.Bitmap?) {
        if (bmp == null) return
        lastArt = bmp
        cover.setImageBitmap(bmp)
        applyBackdrop(bmp)
    }

    fun showSong(titleText: String?, artistText: String?) {
        title.text = titleText ?: "未在播放"
        artist.text = artistText ?: ""
    }

    /** 车机系统（媒体会话）下发的三行歌词：[当前, 下一句, 第三句] */
    /**
     * 车机推过来的"当前 / 下一 / 第三句"三行歌词。
     *
     * 这三行**不带时间轴**，所以只能当兜底用（在线 LRC 抓不到时才用）。
     * baseMs 传当前播放位置，把三行摊在 [now, now+12s) 上，
     * 这样至少能随播放推进滚动，不再是一张死图。
     */
    fun setSystemLyrics(texts: List<String>, baseMs: Long = 0L) {
        val list = texts.filter { it.isNotBlank() }
            .mapIndexed { i, t -> LyricsFetcher.Line(baseMs + i * 4000L, t) }
        lyrics.setLyrics(list, lockAtFirst = false)
    }

    fun setLyrics(lines: List<LyricsFetcher.Line>) {
        lyrics.setLyrics(lines)
    }

    /** 无封面时程序画一张：斜向渐变 + 白音符，避免露出一块空白 */
    private fun placeholderCover(): Bitmap {
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, size.toFloat(), size.toFloat(),
            intArrayOf(0xFF3A4A5C.toInt(), 0xFF1E2A36.toInt()),
            null, android.graphics.Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        paint.shader = null
        paint.color = 0x33FFFFFF
        c.drawOval(150f, 330f, 260f, 400f, paint)
        paint.strokeWidth = 22f
        paint.style = Paint.Style.STROKE
        c.drawLine(255f, 360f, 255f, 120f, paint)
        c.drawLine(255f, 120f, 345f, 150f, paint)
        return bmp
    }

    fun bind(
        titleText: String?,
        artistText: String?,
        art: Bitmap?,
        sourceName: String? = null,
        positionMs: Long,
        durationMs: Long,
        playing: Boolean
    ) {
        showSong(titleText, artistText)
        source.text = sourceName ?: ""
        // 歌曲变了才重置封面；否则保留已有图（在线补的封面不能被空值覆盖）
        if (titleText != lastTitle) {
            lastTitle = titleText
            val shown = art ?: placeholderCover()
            lastArt = art
            cover.setImageBitmap(shown)
            applyBackdrop(art)
        } else if (art != null) {
            lastArt = art
            cover.setImageBitmap(art)
            applyBackdrop(art)
        }

        this.durationMs = durationMs
        progress.setProgress(if (durationMs > 0) positionMs.toFloat() / durationMs else 0f)
        timeElapsed.text = fmt(positionMs)
        timeRemaining.text = "-" + fmt((durationMs - positionMs).coerceAtLeast(0))
        playBtn.setPlaying(playing)
        lyrics.setPosition(positionMs)
    }

    private fun fmt(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }

    private class ProgressLine(context: Context) : View(context) {
        private var p = 0f
        private var dragging = false
        private var dragP = 0f
        var onSeek: ((Float) -> Unit)? = null

        /** 当前音源是否支持跳转（蓝牙 AVRCP 一般不支持 seek） */
        var seekable = true

        /** 不支持跳转时被拖动，用来提示用户 */
        var onSeekBlocked: (() -> Unit)? = null
        private val track = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init {
            isClickable = true
            thumb.color = 0xFFFFFFFF.toInt()
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    dragging = true
                    dragP = (ev.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val f = (ev.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        onSeek?.invoke(f)
                    }
                    dragging = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(ev)
        }

        fun setProgress(value: Float) {
            p = value.coerceIn(0f, 1f)
            invalidate()
        }

        fun applyNight(night: Boolean) {
            track.color = if (night) 0x33FFFFFF else 0x1F000000
            bar.color = if (night) 0xEBFFFFFF.toInt() else 0xFF16202B.toInt()
            invalidate()
        }

        init {
            applyNight((context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES)
        }

        override fun onDraw(canvas: Canvas) {
            val h = if (dragging) 7f else 5f
            val cy = height / 2f
            val shown = if (dragging) dragP else p
            rect.set(0f, cy - h / 2, width.toFloat(), cy + h / 2)
            canvas.drawRoundRect(rect, h / 2, h / 2, track)
            if (shown > 0f) {
                rect.right = width * shown
                canvas.drawRoundRect(rect, h / 2, h / 2, bar)
            }
            // 拖动时给一个圆点，明确"抓到了"
            if (dragging) {
                canvas.drawCircle(width * shown, cy, 11f, thumb)
            }
        }
    }

    private class LyricsView(context: Context) : View(context) {

        /** 折行后的一行视觉行（一句歌词可能被拆成多行） */
        private class Row(val text: String, val lyricIndex: Int, val sizeFactor: Float = 1f)

        private var lines: List<LyricsFetcher.Line> = emptyList()
        private var rows: List<Row> = emptyList()
        private var rowStart = IntArray(0)      // 每句歌词的起始视觉行
        private var position = 0L
        private var offset = 0f                 // 以“视觉行”为单位的滚动位置
        private var targetOffset = 0f
        private var night = true
        private var textScale = 1f
        private var layoutScale = -1f
        private var layoutWidth = -1f
        /** 歌词区左右留白，避免文字贴边被裁 */
        private var padLeft = 40f
        private var padRight = 40f

        /** 全屏时把歌词整段做水平居中，避免右侧留一大块空 */
        var centerAlign = false

        fun setSidePads(left: Float, right: Float) {
            if (padLeft == left && padRight == right) return
            padLeft = left
            padRight = right
            layoutScale = -1f
            invalidate()
        }
        private var animator: android.animation.ValueAnimator? = null

        /** 可视行半径：0.4 = 只显示当前一行；1.25 = 三行；3.7 = 多行 */
        private var visibleRadius = 3.7f

        /** 单行模式：每句压成一行、只显示当前行（全屏用） */
        private var singleLine = false

        fun setSingleLine(value: Boolean) {
            if (singleLine == value) return
            singleLine = value
            layoutScale = -1f
            invalidate()
        }

        fun setVisibleRadius(r: Float) {
            if (visibleRadius == r) return
            visibleRadius = r
            invalidate()
        }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = FONT_REGULAR ?: Typeface.DEFAULT
            textAlign = Paint.Align.LEFT
        }

        init {
            // Apple 的大标题/歌词字距偏紧（-1% 左右），中文看起来更"整"
            paint.letterSpacing = -0.012f
        }

        fun setTextScale(scale: Float) {
            textScale = scale
            layoutScale = -1f
            requestLayout()
            invalidate()
        }

        fun applyNight(isNight: Boolean) {
            night = isNight
            invalidate()
        }

        private var lockFirst = false

        fun setLyrics(list: List<LyricsFetcher.Line>, lockAtFirst: Boolean = false) {
            animator?.cancel()
            lockFirst = lockAtFirst
            lines = list
            offset = 0f
            targetOffset = 0f
            layoutScale = -1f
            updateTarget()
            invalidate()
        }

        fun setPosition(ms: Long) {
            position = ms
            if (lockFirst) return
            updateTarget()
        }

        // 字号：先按 scale 给，再用"一行大约 9.5 个字"约束上限（原来是 12，显得小）
        private fun baseSize(): Float = minOf(64f * textScale, width / 9.5f)

        /** 按当前宽度把每句歌词拆成多行（Apple 的做法是折行，不是缩字或省略） */
        private fun buildRows(w: Float) {
            if (lines.isEmpty()) { rows = emptyList(); rowStart = IntArray(0); return }
            var paintSize = baseSize()
            val maxW = w - padLeft - padRight

            // 全屏单行时，先按"最长一句刚好放下"把字号缩到位，避免右侧被切断
            if (singleLine && maxW > 0) {
                paint.textSize = paintSize
                val widest = lines.maxOfOrNull { l ->
                    paint.typeface = fontFor(l.text.trim(), false)
                    paint.measureText(l.text.trim())
                } ?: 0f
                if (widest > maxW) paintSize *= (maxW * 0.96f / widest)
            }
            val out = ArrayList<Row>()
            val starts = IntArray(lines.size)

            lines.forEachIndexed { li, line ->
                starts[li] = out.size
                val text = line.text.trim()
                if (text.isEmpty()) { out.add(Row("", li, 1f)); return@forEachIndexed }

                paint.typeface = fontFor(text, false)
                // 单行模式：每句必须一行；否则最多两行
                val factors = if (singleLine) {
                    floatArrayOf(1f, 0.92f, 0.84f, 0.76f, 0.68f, 0.60f, 0.52f, 0.46f)
                } else {
                    floatArrayOf(1f, 0.92f, 0.84f, 0.76f, 0.70f)
                }
                var chosen = 1f
                var pieces: List<String> = emptyList()

                if (singleLine) {
                    // 先死磕成一行：字号逐级缩小，直到 splitByWidth 只切出一段
                    var size = paintSize
                    var guard = 0
                    while (guard++ < 14) {
                        paint.textSize = size
                        pieces = splitByWidth(text, maxW)
                        if (pieces.size <= 1) break
                        size *= 0.92f
                    }
                    if (pieces.size <= 1) {
                        pieces.forEach { out.add(Row(it, li, size / baseSize())) }
                        return@forEachIndexed
                    }
                }

                for (f in factors) {
                    paint.textSize = paintSize * f
                    pieces = splitByWidth(text, maxW)
                    chosen = f
                    if (pieces.size <= if (singleLine) 1 else 2) break
                }
                pieces.forEach { out.add(Row(it, li, chosen)) }
            }

            rows = out
            rowStart = starts
            layoutScale = textScale
        }

        /** 把一段文字按当前画笔宽度切成若干行 */
        private fun splitByWidth(text: String, maxW: Float): List<String> {
            val out = ArrayList<String>()
            var startIdx = 0
            while (startIdx < text.length) {
                var lo = startIdx + 1
                var hi = text.length
                while (lo <= hi) {
                    val mid = (lo + hi) / 2
                    if (paint.measureText(text, startIdx, mid) <= maxW) lo = mid + 1 else hi = mid - 1
                }
                var endIdx = hi.coerceAtLeast(startIdx + 1)
                // 不是最后一行时，回溯到最近的标点/空格断句，别把词切断
                if (endIdx < text.length) {
                    val breakChars = "，。、！？；：,.!?;: ）)」》 "
                    var cut = -1
                    var k = endIdx - 1
                    val limit = (endIdx - 8).coerceAtLeast(startIdx + 1)
                    while (k >= limit) {
                        if (breakChars.indexOf(text[k]) >= 0) { cut = k + 1; break }
                        k--
                    }
                    if (cut > startIdx + 1) endIdx = cut
                }
                out.add(text.substring(startIdx, endIdx).trim())
                startIdx = endIdx
            }
            return out
        }

        private fun updateTarget() {
            if (lines.isEmpty()) return
            var idx = 0
            for (i in lines.indices) {
                if (lines[i].timeMs <= position) idx = i else break
            }
            if (rowStart.isEmpty()) return
            val target = rowStart[idx.coerceIn(0, rowStart.size - 1)].toFloat()
            if (kotlin.math.abs(target - targetOffset) < 0.01f) return
            targetOffset = target
            animateTo(target)
        }

        /** 换行时平滑上移，带一点缓出，接近全屏歌词的手感 */
        private fun animateTo(target: Float) {
            animator?.cancel()
            val from = offset
            animator = android.animation.ValueAnimator.ofFloat(from, target).apply {
                duration = 460
                interpolator = android.view.animation.OvershootInterpolator(0.55f)
                addUpdateListener {
                    offset = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            if (w <= 0) return

            if (layoutWidth != w) { layoutWidth = w; layoutScale = -1f }
            if (layoutScale != textScale || rows.isEmpty() && lines.isNotEmpty()) buildRows(w)

            val base = baseSize()
            // 三行模式行距更松；多行模式适度收紧，避免溢出
            val lineH = base * if (visibleRadius <= 1.5f) 2.05f else 1.80f
            val cy = height / 2f

            if (rows.isEmpty()) {
                paint.textSize = 30f * textScale
                paint.typeface = FONT_REGULAR ?: Typeface.DEFAULT
                paint.color = 0x59FFFFFF
                if (w < NARROW_W) {
                    paint.textAlign = Paint.Align.LEFT
                    canvas.drawText("暂无歌词", padLeft, cy + 10f, paint)
                } else {
                    paint.textAlign = Paint.Align.CENTER
                    canvas.drawText("暂无歌词", w / 2f, cy + 10f, paint)
                }
                return
            }

            val first = (kotlin.math.floor(offset - visibleRadius).toInt()).coerceAtLeast(0)
            val last = (kotlin.math.ceil(offset + visibleRadius).toInt()).coerceAtMost(rows.size - 1)

            var currentLyric = 0
            for (i in rowStart.indices) if (position >= lines.getOrNull(i)?.timeMs ?: 0L) currentLyric = i

            // 当前行唱到哪了（0~1）：用本行起点到下一行起点做区间
            val curStart = lines.getOrNull(currentLyric)?.timeMs ?: 0L
            val nextStart = lines.getOrNull(currentLyric + 1)?.timeMs ?: (curStart + 4000L)
            val span = (nextStart - curStart).coerceAtLeast(1L)
            val lineProgress = ((position - curStart).toFloat() / span).coerceIn(0f, 1f)

            for (i in first..last) {
                val row = rows[i]
                val dy = (i - offset) * lineH
                val y = cy + dy + base * 0.36f
                if (y < -lineH || y > height + lineH) continue

                val dist = kotlin.math.abs(i - offset)
                if (dist > visibleRadius) continue
                val isCurrent = row.lyricIndex == currentLyric

                // 距离衰减
                val distAlpha = if (visibleRadius <= 1.5f) {
                    if (dist < 0.5f) 1f else 0.62f
                } else {
                    when {
                        dist < 0.5f -> 1f
                        dist < 1.5f -> 0.80f
                        dist < 2.5f -> 0.52f
                        dist < 3.5f -> 0.28f
                        else -> 0.12f
                    }
                }
                // 上下端渐隐：越靠边越淡
                val edge = (kotlin.math.abs(dy) / (height * 0.5f)).coerceIn(0f, 1f)
                val edgeFade = (1f - edge * edge).coerceIn(0f, 1f)
                val alpha = distAlpha * (0.15f + 0.85f * edgeFade)

                val textSize = base * row.sizeFactor * (if (isCurrent && !singleLine) 1.06f else 1f)
                paint.textSize = textSize
                paint.typeface = fontFor(row.text, isCurrent)
                // 单行：整句居中；多行：全屏时整段居中（0.16.5 已确认的效果），分屏靠左
                val drawX = when {
                    singleLine -> {
                        paint.textAlign = Paint.Align.LEFT
                        (width - paint.measureText(row.text)) / 2f
                    }
                    centerAlign -> {
                        paint.textAlign = Paint.Align.LEFT
                        (width - paint.measureText(row.text)) / 2f
                    }
                    else -> {
                        // 窄卡靠左（贴内容区左边），宽卡居中
                        paint.textAlign = Paint.Align.LEFT
                        if (width < NARROW_W) padLeft else (width - paint.measureText(row.text)) / 2f
                    }
                }

                // 整行高亮：当前行一律纯白粗体，不做逐字填充
                if (isCurrent) {
                    paint.color = 0xFFFFFFFF.toInt()
                    canvas.drawText(row.text, drawX, y, paint)
                } else {
                    paint.color = ((alpha * 255).toInt() shl 24) or 0xFFFFFF
                    canvas.drawText(row.text, drawX, y, paint)
                }
            }
        }
    }

    private class IconButton(context: Context, private val kind: Kind) : View(context) {

        enum class Kind { PREV, PLAY, NEXT }

        private var playing = false
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()

        init {
            isClickable = true
            // 按下时轻微缩小+变淡，给手指一点反馈
            setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> v.animate().scaleX(0.90f).scaleY(0.90f).alpha(0.75f).setDuration(90).start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140).start()
                }
                false
            }
            applyNight((context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES)
        }

        fun setPlaying(value: Boolean) {
            if (playing == value) return
            playing = value
            invalidate()
        }

        fun applyNight(isNight: Boolean) {
            fill.color = if (isNight) 0xF7FFFFFF.toInt() else 0xF716202B.toInt()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val s = minOf(width, height) * 0.30f
            path.reset()

            when (kind) {
                // 暂停键压低高度、加宽竖条，整体更扁更稳
                Kind.PLAY -> if (playing) {
                    val halfH = s * 0.76f
                    val bw = s * 0.42f
                    val gap = s * 0.26f
                    canvas.drawRoundRect(cx - gap - bw, cy - halfH, cx - gap, cy + halfH, 4f, 4f, fill)
                    canvas.drawRoundRect(cx + gap, cy - halfH, cx + gap + bw, cy + halfH, 4f, 4f, fill)
                } else {
                    val halfH = s * 0.78f
                    path.moveTo(cx - s * 0.48f, cy - halfH)
                    path.lineTo(cx - s * 0.48f, cy + halfH)
                    path.lineTo(cx + s * 0.86f, cy)
                    path.close()
                    canvas.drawPath(path, fill)
                }

                Kind.NEXT -> {
                    // 三角加宽、加高，竖条加粗，整体从"瘦高"改"敦实"
                    val halfH = s * 0.92f
                    path.moveTo(cx - s * 0.62f, cy - halfH)
                    path.lineTo(cx - s * 0.62f, cy + halfH)
                    path.lineTo(cx + s * 0.62f, cy)
                    path.close()
                    canvas.drawPath(path, fill)
                    val barX = cx + s * 0.86f
                    canvas.drawRoundRect(barX - 5f, cy - halfH, barX + 5f, cy + halfH, 4f, 4f, fill)
                }

                Kind.PREV -> {
                    val halfH = s * 0.92f
                    path.moveTo(cx + s * 0.62f, cy - halfH)
                    path.lineTo(cx + s * 0.62f, cy + halfH)
                    path.lineTo(cx - s * 0.62f, cy)
                    path.close()
                    canvas.drawPath(path, fill)
                    val barX = cx - s * 0.86f
                    canvas.drawRoundRect(barX - 5f, cy - halfH, barX + 5f, cy + halfH, 4f, 4f, fill)
                }
            }
        }
    }
}
