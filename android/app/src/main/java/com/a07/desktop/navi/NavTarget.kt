package com.a07.desktop.navi

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.a07.desktop.core.LogDump
import com.a07.desktop.core.Prefs

/**
 * 导航应用绑定。
 *
 * 为什么需要这一层：原来 FloatWin / NaviBridge 都把包名写死成
 * `com.autonavi.amapautp`（开天版）。但开天版会升级、也可能换成官方
 * `com.autonavi.amapauto`，写死就等于"换个版本就废"。
 * 这里改成运行时发现 + 用户绑定，逻辑按能力分两级：
 *
 *   1. **导航信息**（转向/路名/距离）—— 靠 AUTONAVI_STANDARD_BROADCAST_SEND。
 *      大部分高德车机版都发这套广播，只要装了就基本能用。
 *   2. **悬浮地图** —— 只有带 floatapp 插件的那版才有（开天版）。
 *
 * 第 2 级的探测办法（2026-12-07 找到的）：floatapp 插件在 manifest 里
 * 注册了 `floatapp.floatset.FloatSetActivity`（浮窗设置页）。所以只要
 * getActivityInfo 能解析到这个组件，就说明这个包里有完整的 floatapp，
 * 也就一定能响应 com.autonavi.plus.showmap。不依赖版本号、不依赖包名。
 */
object NavTarget {

    private const val TAG = "A07NavTarget"

    /** floatapp 插件自带的设置页，用来判定"支持悬浮地图" */
    private const val FLOAT_PROBE_ACTIVITY = "floatapp.floatset.FloatSetActivity"

    /** 已知的高德车机版包名，探测时优先列出来（不限于此，扫到的都会列） */
    private val KNOWN = arrayOf(
        "com.autonavi.amapautp",   // 开天版（带 floatapp，支持悬浮地图）
        "com.autonavi.amapauto",   // 官方车机版
    )

    data class Target(
        val pkg: String,
        val label: String,
        /** 有 floatapp 插件 → 能控制悬浮地图 */
        val hasFloat: Boolean,
        /** 会发标准导航广播 → 转向信息可用 */
        val hasNaviBroadcast: Boolean
    ) {
        val summary: String
            get() = when {
                hasFloat && hasNaviBroadcast -> "导航信息 + 悬浮地图"
                hasNaviBroadcast -> "仅导航信息（无悬浮地图）"
                hasFloat -> "仅悬浮地图"
                else -> "不可用"
            }
    }

    /**
     * 扫一遍设备上装了哪些导航应用。
     *
     * 判定"是不是导航应用"用两条任一即可：
     *   - 属于已知高德车机版包名
     *   - 声明了 AUTONAVI_STANDARD_BROADCAST_SEND 的接收器（能被这套协议驱动）
     */
    fun discover(ctx: Context): List<Target> {
        val pm = ctx.packageManager
        val found = LinkedHashMap<String, Target>()

        // 已知包名先探（顺序稳定，界面上好认）
        for (pkg in KNOWN) {
            val t = probe(ctx, pkg) ?: continue
            found[pkg] = t
        }

        // 再扫全系统：把所有带桌面的应用过一遍，谁能当导航就收进来。
        //
        // 为什么用 LAUNCHER 而不是高德那个广播 action：广播接收者查不到别人
        // 发的广播（见 hasNaviReceiver 的注释），而 <queries> 里我们已经声明了
        // MAIN/LAUNCHER，这个查询是稳定可用的。导航应用必然有桌面入口。
        val launchers = runCatching {
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            )
        }.getOrDefault(emptyList())
        for (ri in launchers) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (found.containsKey(pkg)) continue
            if (pkg == ctx.packageName) continue
            // 只关心导航类：有浮窗插件，或 manifest 里带 autonavi 相关权限/接收器
            val t = probe(ctx, pkg) ?: continue
            if (t.hasNaviBroadcast || t.hasFloat) found[pkg] = t
        }

        val list = found.values.toList()
        LogDump.add(TAG, "发现导航应用 ${list.size} 个：" + list.joinToString { "${it.pkg}(${it.summary})" })
        return list
    }

    private fun probe(ctx: Context, pkg: String): Target? {
        val pm = ctx.packageManager
        val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return null
        val label = runCatching { pm.getApplicationLabel(appInfo).toString() }.getOrDefault(pkg)
        return Target(
            pkg = pkg,
            label = label,
            hasFloat = hasFloatPlugin(ctx, pkg),
            hasNaviBroadcast = hasNaviReceiver(ctx, pkg)
        )
    }

    /** getActivityInfo 能解析到 floatapp 的设置页，就说明这个包里带完整浮窗插件 */
    fun hasFloatPlugin(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getActivityInfo(ComponentName(pkg, FLOAT_PROBE_ACTIVITY), 0)
        true
    }.getOrDefault(false)

    /**
     * 这个包会不会发高德的导航广播。
     *
     * 不用 queryBroadcastReceivers——那是 receiver，而高德那边是**用 sendBroadcast
     * 发**出来的，普通应用根本查不到别人发的广播，查出来永远是空（这一步我试过，
     * targetSdk 32 下不管加不加 MATCH_ALL 都是 0 个）。
     *
     * 改成看它自己声明的权限：能发/能收高德导航广播的包，manifest 里一定声明了
     * 对应的自定义权限，且我们会用 <queries> 让它可查。这比扫 receiver 可靠得多。
     */
    private fun hasNaviReceiver(ctx: Context, pkg: String): Boolean = runCatching {
        val pi = ctx.packageManager.getPackageInfo(
            pkg, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS
        )
        val declared = pi.requestedPermissions?.toSet() ?: emptySet()
        val hasPerm = declared.any {
            it.contains("AUTONAVI", true) || it.contains("autonavi", true)
        }
        val hasReceiver = pi.receivers?.any { r ->
            r.name?.contains("AutoamapPlugin", true) == true ||
                r.name?.contains("NaviBroadcast", true) == true ||
                r.name?.contains("Autoamap", true) == true
        } == true
        hasPerm || hasReceiver
    }.getOrDefault(false)

    /** 打开某个包的浮窗设置页（用户想改高德自己的浮窗参数时用） */
    fun openFloatSettings(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.startActivity(
            Intent().apply {
                setClassName(pkg, FLOAT_PROBE_ACTIVITY)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        true
    }.getOrElse { false }

    // ---------- 绑定关系 ----------

    private const val PREF_NAV_PKG = "nav_target_pkg"

    /**
     * 解析结果缓存。
     *
     * 必须缓存：`FloatWin.targetPkg()` 在拖动分隔条时每帧都会调一次
     * （pushFloatFrameNow），而 discover() 要扫全系统的广播接收器，
     * 每帧扫一遍会把拖动拖卡。绑定关系变更时调 [invalidate] 清掉。
     */
    @Volatile
    private var cached: Target? = null

    @Volatile
    private var cachedAt = 0L

    /** 缓存寿命：安装/卸载应用后会失效，用 TTL + 手动 invalidate 双保险 */
    private const val CACHE_MS = 30_000L

    fun invalidate() {
        cached = null
        cachedAt = 0L
    }

    /** 当前绑定的包名。没绑过就返回 null，由调用方回退到"自动挑一个能用的" */
    fun boundPkg(ctx: Context): String? =
        Prefs(ctx).raw.getString(PREF_NAV_PKG, null)?.takeIf { it.isNotEmpty() }

    fun bind(ctx: Context, pkg: String?) {
        Prefs(ctx).raw.edit().putString(PREF_NAV_PKG, pkg ?: "").apply()
        invalidate()
        LogDump.add(TAG, "绑定导航应用 → ${pkg ?: "（自动）"}")
    }

    /**
     * 实际使用的目标。绑定优先；没绑或绑的卸载了，就按
     * "能控制悬浮地图 + 会发导航广播 > 只会发导航广播 > 有浮窗插件" 挑一个。
     */
    fun resolve(ctx: Context): Target? {
        val now = System.currentTimeMillis()
        cached?.let { if (now - cachedAt < CACHE_MS) return it }

        val t = pick(ctx)
        cached = t
        cachedAt = now
        return t
    }

    private fun pick(ctx: Context): Target? {
        val all = discover(ctx)
        if (all.isEmpty()) return null
        boundPkg(ctx)?.let { b ->
            all.firstOrNull { it.pkg == b }?.let { return it }
            LogDump.add(TAG, "绑定的 $b 已不存在，自动重选")
        }
        return all.firstOrNull { it.hasFloat && it.hasNaviBroadcast }
            ?: all.firstOrNull { it.hasNaviBroadcast }
            ?: all.firstOrNull { it.hasFloat }
            ?: all.first()
    }
}
