package com.a07.desktop.navi

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/**
 * 导航语音播报，模仿 Apple 地图的节奏：
 * 只在关键距离节点播报（800m / 300m / 60m），不在每次数据刷新时重复。
 * 高速场景优先播"从几号出口驶出"，比念路名更好用。
 *
 * ## 音频通道（2026-12-07 溯源确认）
 *
 * 车机的音量组是按 CarAudioContext 分的，而 context 由 AudioAttributes.usage 推导
 * （`/vendor/etc/car_audio_configuration.xml`）：
 * ```
 * group0: bus0_media_out       ← music / announcement
 * group1: bus1_navigation_out  ← navigation   (USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
 *         bus2_voice_command_out ← voice_command
 * group2: bus4_call_out / bus3_call_ring_out
 * group3: bus5_alarm_out / bus7_system_sound_out
 * ```
 * 结论：**必须显式把 TTS 的 usage 设成 USAGE_ASSISTANCE_NAVIGATION_GUIDANCE**，
 * 否则 TextToSpeech 默认走 USAGE_MEDIA → 落进 music 音量组，方向盘上的导航音量
 * 旋钮完全管不到我们（这就是之前实车"导航音量调不了"的原因）。
 *
 * 同时要主动抢 audio focus（GAIN_TRANSIENT_MAY_DUCK），否则播报时音乐不会自动压低。
 * 原厂 `com.tinnove.wecarnavi` 的做法是私有流 `STREAM_NAVI = 10` + AudioFocus，
 * 我们是普通应用拿不到私有流，但用标准 usage 一样能被 CarAudioService 路由到
 * `bus1_navigation_out`，效果等价。
 */
object NaviVoice {

    private const val TAG = "A07Voice"
    private var tts: TextToSpeech? = null
    private var ready = false

    /** 导航播报专用 AudioAttributes：usage 决定它落进哪一个车机音量组 */
    private val navAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasFocus = false

    /** 抢焦点时告诉系统"我是导航播报，允许把音乐压低" */
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> hasFocus = false
            else -> {}
        }
    }

    /** 上一次播报的内容与时间，用来去重 */
    private var lastKey: String = ""
    private var lastAt: Long = 0L

    fun init(context: Context) {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (ready) {
                runCatching {
                    tts?.language = Locale.SIMPLIFIED_CHINESE
                    tts?.setSpeechRate(0.98f)
                    // 关键：必须在 speak 之前设置，否则已经排进队列的播报仍走默认 MUSIC
                    tts?.setAudioAttributes(navAttrs)
                }
                Log.i(TAG, "语音引擎就绪 usage=NAVIGATION_GUIDANCE")
            } else {
                Log.w(TAG, "语音引擎初始化失败 status=$status")
            }
        }
        audioManager = context.applicationContext
            .getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    fun release() {
        abandonFocus()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
        audioManager = null
    }

    /** 抢导航播报焦点：GAIN_TRANSIENT_MAY_DUCK 让音乐自动降低而不是暂停 */
    private fun requestFocus() {
        val am = audioManager ?: return
        if (hasFocus) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = focusRequest ?: AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                    .setAudioAttributes(navAttrs)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build().also { focusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    focusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
            hasFocus = true
        }.onFailure { Log.w(TAG, "抢音频焦点失败: $it") }
    }

    private fun abandonFocus() {
        if (!hasFocus) return
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusListener)
            }
        }
        hasFocus = false
    }

    /** 当前播报是否还在进行（用来决定什么时候放掉焦点） */
    private fun isSpeaking(): Boolean = runCatching {
        tts?.isSpeaking == true
    }.getOrDefault(false)

    /** 根据导航状态决定要不要播报 */
    fun onGuide(s: NaviState) {
        if (!s.active) {
            lastKey = ""
            return
        }
        val dis = s.segDis ?: return
        // Apple 的节奏：800 / 300 / 60 三个节点
        val bucket = when {
            dis <= 60 -> 60
            dis <= 300 -> 300
            dis <= 800 -> 800
            else -> 0
        }
        if (bucket == 0) return

        val road = s.nextRoad ?: s.curRoad ?: ""
        val action = actionText(s.icon)
        // 出口优先：路名里带"出口"就直接说出口
        val body = if (road.contains("出口")) {
            "前方 ${bucket} 米，${road}驶出"
        } else if (road.isNotEmpty()) {
            "前方 ${bucket} 米，$action，进入$road"
        } else {
            "前方 ${bucket} 米，$action"
        }

        val key = "$bucket|$action|$road"
        val now = System.currentTimeMillis()
        // 同一节点同一方向，10 秒内不重复
        if (key == lastKey && now - lastAt < 10_000) return
        lastKey = key
        lastAt = now
        speak(body)
    }

    fun speak(text: String) {
        if (!ready) return
        requestFocus()
        runCatching {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "navi")
            Log.i(TAG, "播报：$text")
            // 播完放焦点：用轮询而不是 UtteranceProgressListener，
            // 因为 QUEUE_FLUSH 中途被打断时 listener 的 onDone 不一定回调。
            scheduleReleaseFocus()
        }.onFailure { Log.w(TAG, "播报失败: $it") }
    }

    private val focusChecker = object : Runnable {
        private var waited = 0
        override fun run() {
            waited += 300
            if (isSpeaking() && waited < 15_000) {
                handler.postDelayed(this, 300)
            } else {
                abandonFocus()
                Log.i(TAG, "播报结束，释放音频焦点")
            }
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun scheduleReleaseFocus() {
        handler.removeCallbacks(focusChecker)
        handler.postDelayed(focusChecker, 300)
    }

    /** 高德转向图标 → 播报用语（编码真值见 AmapIcon） */
    private fun actionText(icon: Int): String = AmapIcon.text(icon)
}
