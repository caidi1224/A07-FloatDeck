package com.a07.desktop.navi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log

/**
 * 高德车机版（com.autonavi.amapauto）标准广播协议。
 * 依据《高德车机版 AmapAuto 标准广播协议》。
 * 所有协议靠 extra 的 KEY_TYPE 区分：SEND = 高德发出，RECV = 我们发给高德。
 */
object NaviBridge {

    private const val TAG = "A07Navi"
    // 这台车上系统用的是「无包名」Action；同时兼容车机版/手机版前缀
    private const val ACTION_SEND = "AUTONAVI_STANDARD_BROADCAST_SEND"
    private val SEND_ACTIONS = arrayOf(
        "AUTONAVI_STANDARD_BROADCAST_SEND",
        "com.autonavi.amapauto.AUTONAVI_STANDARD_BROADCAST_SEND",
        "com.autonavi.amapautp.AUTONAVI_STANDARD_BROADCAST_SEND",
        "com.autonavi.minimap.AUTONAVI_STANDARD_BROADCAST_SEND"
    )
    private const val ACTION_RECV = "com.autonavi.amapauto.AUTONAVI_STANDARD_BROADCAST_RECV"

    private const val KT_GUIDE = 10001        // 引导信息
    private const val KT_STATE = 10019        // 地图状态
    private const val KT_LANE = 13012         // 车道线
    private const val KT_LIGHT_EXT = 60073    // 红绿灯倒计时扩展

    private const val CMD_REQUEST_LANE = 10062
    private const val CMD_BACKGROUND = 10031
    private const val CMD_DAY_NIGHT = 10048
    private const val CMD_MAP_RECT = 10075

    var state: NaviState = NaviState()
        private set

    var onUpdate: ((NaviState) -> Unit)? = null

    private var lastPush = 0L

    /**
     * 最后一次「真的在导航」（active=true）的时刻。
     *
     * 为什么不能用 lastPush 判断超时：高德在**导航结束后仍会周期性地**把
     * 10019（地图状态）打过来（车机实测每 10 秒一条，active 一直是 false）。
     * 旧代码每条广播都刷新 lastPush，watchdog 的「15 秒没新数据」永远不成立，
     * 于是退出导航后这段 HUD / 卡片上的旧转向、旧距离就永远挂着。
     */
    private var lastActiveAt = 0L

    /**
     * 最后一次收到「有实质引导内容」的 10001 的时刻。
     *
     * 为什么需要这个（2026-12-08 实车，用户反馈"中午开车 HUD 上还是显示 0 米/约 0 分钟"）：
     * 巡航状态下高德**每秒**仍发一条 KEY_TYPE=10001，但内容是空壳——
     * `icon=0 CUR_ROAD_NAME=null NEXT_ROAD_NAME=null SEG_REMAIN_DIS=0`。
     * 旧代码一收到 10001 就 `active=true` 并把这些 0 值原样存进 state，
     * 于是 HUD 和左卡都渲染出「0 m / 剩 0 m 约 0 分钟」并一直挂着。
     *
     * 判据改成「有没有实质转向/距离」，而不是「有没有收到包」：
     * 真导航的直行段 icon 可以是 0，但 road 名和 segDis 一定在变；
     * 巡航的空壳包这三样全空，用这个区分是可靠的。
     */
    private var lastRealGuideAt = 0L

    /** 收到明确结束码（9/25/2/39）后置位，收到开始码（8/10）或实质引导后复位。 */
    private var navEnded = false

    /** 空壳 10001 允许的延续时间：真导航直行段 segDis 每秒都在变，不会 12 秒不变。 */
    private const val GUIDE_TIMEOUT_MS = 12_000L

    private var watchdog: android.os.Handler? = null

    private var receiver: BroadcastReceiver? = null
    private var appContext: Context? = null

    fun start(ctx: Context) {
        if (receiver != null) return
        appContext = ctx.applicationContext
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val b = intent.extras ?: return
                when (b.getInt("KEY_TYPE", 0)) {
                    KT_GUIDE -> applyGuide(b)
                    KT_STATE -> applyState(b)
                    KT_LANE -> {
                        val json = b.getString("EXTRA_DRIVE_WAY")
                        if (!json.isNullOrBlank()) {
                            state = state.copy(laneJson = json)
                            push("13012")
                        }
                    }
                    KT_LIGHT_EXT -> applyTrafficLight(b)
                    else -> if (b.containsKey("redLightCountDownSeconds") ||
                        b.containsKey("trafficLightStatus")
                    ) applyTrafficLight(b)
                }
            }
        }
        receiver = r
        val filter = IntentFilter()
        SEND_ACTIONS.forEach { filter.addAction(it) }
        ctx.registerReceiver(r, filter)
        // 15 秒没收到新数据就认为导航结束，收起面板
        watchdog = android.os.Handler(android.os.Looper.getMainLooper()).also { h ->
            h.postDelayed(object : Runnable {
                override fun run() {
                    val now = System.currentTimeMillis()
                    val sinceReal = if (lastRealGuideAt > 0L) now - lastRealGuideAt else Long.MAX_VALUE
                    if (state.active && sinceReal > GUIDE_TIMEOUT_MS) {
                        Log.i(TAG, "已 ${sinceReal}ms 没有实质引导数据（只剩空壳包）→ 收起导航面板")
                        clearGuidance()
                        navEnded = true
                        state = state.copy(active = false)
                        onUpdate?.invoke(state)
                    }
                    h.postDelayed(this, 5000)
                }
            }, 5000)
        }
        Log.i(TAG, "已监听高德广播（KEY_TYPE 协议）")
    }

    fun stop() {
        receiver?.let { r -> appContext?.let { ctx -> runCatching { ctx.unregisterReceiver(r) } } }
        receiver = null
    }

    /**
     * 清空缓存的导航状态并通知界面收起面板。
     *
     * 为什么要这个：state 是 object 单例里的常驻字段，高德广播断了、导航结束了，
     * 它仍保留最后一次的转向/距离/红绿灯。下次打开桌面第一帧就会把这份旧数据
     * 画出来（看着像"闪一下上导航下红绿灯的信息"），必须主动清掉。
     */
    fun reset() {
        state = NaviState()
        lastPush = 0L
        lastActiveAt = 0L
        lastRealGuideAt = 0L
        navEnded = false
        onUpdate?.invoke(state)
        Log.i(TAG, "状态已重置（清空残留导航数据）")
    }

    /**
     * 把 10001 里所有跟转向有关的原始字段一次性 dump 出来。
     *
     * 为什么需要：实车掉头路段 logcat 里连续 150 条全是 icon=0，说明
     * "掉头"这个语义要么走 NEW_ICON（另一套编码域），要么走别的 key。
     * 只打印合成后的 icon 看不到原始值，必须把 Bundle 里的原值照出来。
     * 触发条件收紧：只有 icon 非 0，或 NEW_ICON/ICON 两值不一致时才打。
     */
    private fun rawIconProbe(b: android.os.Bundle) {
        val legacy = firstInt(b, "ICON")
        val modern = firstInt(b, "NEW_ICON")
        val chosen = modern ?: legacy ?: 0
        val mismatch = legacy != null && modern != null && legacy != modern
        if (chosen == 0 && !mismatch) return
        Log.i(TAG, "ICON探针 ICON=" + legacy + " NEW_ICON=" + modern +
            " chos=" + chosen + "(" + AmapIcon.text(chosen) + ")" +
            " keys=" + b.keySet().joinToString(","))
    }

    // ---------- 10001 引导信息 ----------
    private fun applyGuide(b: android.os.Bundle) {
        // 原始双值探针：NEW_ICON 与 ICON 可能不是同一套编码域，优先取 NEW_ICON
        // 之前把两者合并成一个 icon 打印，掉头时到底发的是哪个值完全看不见。
        // 只在两值都存在且不同、或 icon 非 0 时打，避免刷屏。
        rawIconProbe(b)
        val newIcon = firstInt(b, "NEW_ICON", "ICON")
        val newRoad = b.getString("NEXT_ROAD_NAME")
        val newCur = b.getString("CUR_ROAD_NAME")
        val newSeg = firstInt(b, "SEG_REMAIN_DIS")
        val newRouteDis = firstInt(b, "ROUTE_REMAIN_DIS")
        val newRouteTime = firstInt(b, "ROUTE_REMAIN_TIME")

        // 「这一包算不算真的在导航」——见 lastRealGuideAt 的注释。
        // 注意不能要求 icon != 0：直行路段高德长期只发 0，那样会把真导航也判死。
        //
        // 2026-12-08 实车补充：高德在**没有导航任务**时也会发 10001，内容形如
        //   CUR_ROAD_NAME="无名道路" SEG_REMAIN_DIS=0 ROUTE_REMAIN_DIS=0 ROUTE_REMAIN_TIME=0 ICON=0
        // 「无名道路」是高德的占位串，不是真实路名；先前把它当成了实质内容，
        // 结果 active 被点亮、HUD 上画出「无名道路」+「剩 0 m 约 0 分钟」。必须排除。
        //
        // 2026-12-08 第三次修正（实车仍见「0 米 / 约 1 分钟」）：
        // 上一个判据里有一项 `!curIsPlaceholder`（当前路名不是占位串就算实质内容），
        // 这一项是错的——**巡航态的高德会给出真实路名**（实车 `CUR_ROAD_NAME="徐乡路"`），
        // 只是 ICON=0 / SEG_REMAIN_DIS=0 / ROUTE_REMAIN_DIS=0 / NEXT_ROAD_NAME=null。
        // 于是每一包巡航数据都通过了实质判定，active 恒为 true，HUD 上就挂着
        // 箭头 + 「徐乡路」+ 一个空的距离位（用户看到的就是「0 米 1 分钟」）。
        //
        // 路名（当前路名尤其）不能作为「在导航」的证据，因为它和导航任务无关：
        // 只要定位在走，高德就知道你当前在哪条路上。真正的导航证据只有两类——
        //   ① 有转向动作：icon != 0 或 NEXT_ROAD_NAME 非空（说明有下一步动作）
        //   ② 有剩余里程：segDis > 0 或 routeDis > 0（说明有目的地）
        // 巡航两者皆无。
        val hasRealContent = (newIcon != null && newIcon != 0) ||
            !newRoad.isNullOrBlank() ||
            (newSeg != null && newSeg > 0) ||
            (newRouteDis != null && newRouteDis > 0)

        if (!hasRealContent) {
            Log.i(TAG, "空壳10001 TYPE=" + firstInt(b, "TYPE") +
                " cur=" + newCur + " next=" + newRoad +
                " seg=" + newSeg + " routeDis=" + newRouteDis + " icon=" + newIcon + " → 跳过")
            // 空壳包一律整体跳过，不做任何字段 merge。
            // 原因：巡航 / 到达瞬间高德发的正是这种包，字段值是 icon=0、segDis=0、
            // routeDis=0，「merge 时用 ?: 保留旧值」救不了——它给的是 0 而不是 null，
            // 会把上一帧真实的 350 m 直接覆盖成 0 m。这就是 HUD 上「0 米」的直接来源。
            lastActiveAt = System.currentTimeMillis()
            return
        }

        navEnded = false
        lastRealGuideAt = System.currentTimeMillis()

        state = state.copy(
            active = true,
            naviType = firstInt(b, "TYPE") ?: state.naviType,
            // 路名：巡航空壳包里 NEXT_ROAD_NAME 是 null，绝不能拿它覆盖已有的真值；
            // 这里用 ?: 保留旧值只在「之前有值」时有意义，空壳包应当整体跳过（上面已 return）。
            curRoad = newCur ?: state.curRoad,
            nextRoad = newRoad ?: state.nextRoad,
            icon = newIcon ?: state.icon,
            segDis = newSeg ?: state.segDis,
            segTime = firstInt(b, "SEG_REMAIN_TIME") ?: state.segTime,
            routeDis = newRouteDis ?: state.routeDis,
            routeTime = newRouteTime ?: state.routeTime,
            limitSpeed = firstInt(b, "LIMITED_SPEED") ?: state.limitSpeed,
            curSpeed = firstInt(b, "CUR_SPEED") ?: state.curSpeed,
            lightNum = firstInt(b, "TRAFFIC_LIGHT_NUM") ?: state.lightNum,
            carLat = firstDouble(b, "CAR_LATITUDE") ?: state.carLat,
            carLon = firstDouble(b, "CAR_LONGITUDE") ?: state.carLon,
            bearing = firstInt(b, "CAR_DIRECTION") ?: state.bearing
        )
        push("10001", real = hasRealContent)
    }

    // ---------- 10019 地图状态 ----------
    private fun applyState(b: android.os.Bundle) {
        val st = firstInt(b, "EXTRA_STATE") ?: return
        // 2026-12-08 修正：EXTRA_STATE=24 是「进入巡航」，**不是导航**。
        // 旧代码把 24 和 8/10 并列置 active=true，于是只要车在地图上巡航，
        // active 就恒为 true，HUD 上永远挂着一条空导航条。
        // 实车实测巡航态高德每秒发 10001（真路名 + 全 0 距离），确实会被点亮。
        // 现在 24 明确判 false；退出巡航 25 也判 false。
        val active = when (st) {
            8, 10 -> true           // 开始导航 / 模拟导航
            9, 25, 2, 39, 24 -> false   // 结束导航 / 退出巡航 / 运行结束 / 到达 / 进入巡航
            else -> state.active
        }
        val isEnd = st == 9 || st == 25 || st == 2 || st == 39 || st == 24
        if (active) navEnded = false else if (isEnd) navEnded = true
        if (!active && state.active) {
            // 导航结束：必须把上一轮的引导字段（转向图标 / 分段距离 / 路名 / 剩余）
            // 一并清掉。旧代码只改 active，字段原样留着，HUD 收窗口之前、
            // 卡片重绘的第一帧都会把这份旧数据再画一遍。
            Log.i(TAG, "收到结束导航($st) → 清空引导数据")
            clearGuidance()
        }
        state = state.copy(state = st, active = active)
        push("10019/st=$st", real = false)
        if (st == 8 || st == 24) requestLane()
    }

    /** 清掉所有"上一段路"的引导数据，保留 active / state 由调用方决定 */
    private fun clearGuidance() {
        state = state.copy(
            icon = 0,
            segDis = null,
            segTime = null,
            routeDis = null,
            routeTime = null,
            nextRoad = null,
            curRoad = null,
            lightCountdown = null,
            lightStatus = null,
            lightNum = null,
            laneJson = null
        )
    }

    // ---------- 60073 红绿灯倒计时 ----------
    private fun applyTrafficLight(b: android.os.Bundle) {
        val cd = firstInt(b, "redLightCountDownSeconds", "countdown")
        val status = firstInt(b, "trafficLightStatus", "LIGHT_STATUS")
        val num = firstInt(b, "TRAFFIC_LIGHT_NUM")
        if (cd == null && status == null && num == null) return
        state = state.copy(
            lightCountdown = cd ?: state.lightCountdown,
            lightStatus = status ?: state.lightStatus,
            lightNum = num ?: state.lightNum
        )
        push("60073")
    }

    private fun push(why: String = "?", real: Boolean = true) {
        lastPush = System.currentTimeMillis()
        // 哪些信道算"导航还活着"的心跳。
        //
        // 踩过的坑（2026-12-08 实车）：高德退出导航后仍每 10 秒发一条
        // 10019 EXTRA_STATE=40，40 不在结束码表里 → active 一直是 true，
        // 旧代码在 push() 里无条件 lastActiveAt = now，watchdog 的
        // 「15 秒没有新数据」永远不成立，HUD 上的旧转向就永远挂着。
        // 修法：10019 绝不能当心跳，其余一切引导类数据（10001/13012/60073）都算。
        // 之所以不用白名单而用黑名单：高德在真导航中靠 SEG_REMAIN_DIS 递减
        // 高频发 10001，但万一有个别版本只发车道/红绿灯，白名单会误杀。
        // 唯一确定"不反映导航进度"的信道就是 10019——它退出导航后还在发。
        // 2026-12-08 再补：10001 里也有空壳包（巡航态每秒一条，icon/road/seg 全空），
        // 那种包同样不能当心跳，否则 active 永远是 true。real 参数由 applyGuide 判定。
        val isHeartbeat = !why.startsWith("10019") && real
        if (state.active && isHeartbeat) lastActiveAt = lastPush
        Log.i(TAG, "push[$why] active=" + state.active + " icon=" + state.icon + "→" + AmapIcon.text(state.icon) +
            " road=" + state.nextRoad + " seg=" + state.segDis +
            " 有监听=" + (onUpdate != null))
        onUpdate?.invoke(state)
    }

    // ---------- 发给高德 ----------
    private fun send(keyType: Int, vararg pairs: Pair<String, Any>) {
        val ctx = appContext ?: return
        val i = Intent(ACTION_RECV).putExtra("KEY_TYPE", keyType)
        for ((k, v) in pairs) {
            when (v) {
                is Int -> i.putExtra(k, v)
                is String -> i.putExtra(k, v)
                is Double -> i.putExtra(k, v)
            }
        }
        runCatching { ctx.sendBroadcast(i) }
            .onFailure { Log.w(TAG, "发送失败 $keyType: " + it.message) }
    }

    fun requestLane() = send(CMD_REQUEST_LANE)
    fun toBackground() = send(CMD_BACKGROUND)
    fun setDayNight(mode: Int) = send(CMD_DAY_NIGHT, "EXTRA_DAY_NIGHT_MODE" to mode)

    /** 让高德把地图缩到指定矩形（部分渠道版本才生效） */
    fun setMapRect(left: Int, top: Int, right: Int, bottom: Int) = send(
        CMD_MAP_RECT,
        "EXTRA_CHANGE_APP_RECT_LEFT" to left,
        "EXTRA_CHANGE_APP_RECT_TOP" to top,
        "EXTRA_CHANGE_APP_RECT_RIGHT" to right,
        "EXTRA_CHANGE_APP_RECT_BOTTOM" to bottom
    )

    /** 临时提示：用语音播报，避免在卡上弹 Toast */
    fun speakHint(ctx: Context, text: String) {
        runCatching { android.widget.Toast.makeText(ctx, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

    fun openAmap(ctx: Context) {
        // 先试用户绑定的/自动解析到的那个；不行再按老的固定顺序兜一遍。
        // 2026-12-07：原来写死 amapautp→amapauto 两包，换版本就废；
        // 现在换成运行时解析（见 NavTarget），支持任意装了的高德车机版。
        val order = LinkedHashSet<String>()
        NavTarget.resolve(ctx)?.let { order.add(it.pkg) }
        order.add("com.autonavi.amapautp")
        order.add("com.autonavi.amapauto")
        for (pkg in order) {
            val launch = runCatching { ctx.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { ctx.startActivity(launch) }
                return
            }
            val ok = runCatching {
                ctx.startActivity(
                    Intent().apply {
                        setClassName(pkg, "com.autonavi.auto.MainMapActivity")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
                true
            }.getOrDefault(false)
            if (ok) return
        }
    }

    private fun firstInt(b: android.os.Bundle, vararg keys: String): Int? {
        for (k in keys) if (b.containsKey(k)) return runCatching { b.getInt(k) }.getOrNull()
        return null
    }

    private fun firstDouble(b: android.os.Bundle, vararg keys: String): Double? {
        for (k in keys) if (b.containsKey(k)) return runCatching { b.getDouble(k) }.getOrNull()
        return null
    }
}

data class NaviState(
    val active: Boolean = false,
    /** 0 GPS 导航，1 模拟导航，2 巡航 */
    val naviType: Int = -1,
    val curRoad: String? = null,
    val nextRoad: String? = null,
    val icon: Int = 0,
    val segDis: Int? = null,
    val segTime: Int? = null,
    val routeDis: Int? = null,
    val routeTime: Int? = null,
    val limitSpeed: Int? = null,
    val curSpeed: Int? = null,
    val lightNum: Int? = null,
    val carLat: Double? = null,
    val carLon: Double? = null,
    val bearing: Int? = null,
    val state: Int = 0,
    val laneJson: String? = null,
    val lightCountdown: Int? = null,
    val lightStatus: Int? = null
)
