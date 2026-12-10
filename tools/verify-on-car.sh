#!/usr/bin/env bash
# =============================================================================
# A07-FloatDeck —— 连上车机后的一键验证脚本
#
# 覆盖三件事，都是离线已经做完、只差实车确认的：
#   1. 高德地图圆角（四角小窗遮罩）在真实 2560x1600 上的几何与配色
#   2. HUD 转向图标：19=左转 / 20=右转 / 23=左掉头 等语义是否正确
#   3. 导航音频：TTS 是否落进车机 navigation 音量组、播报时能否压低媒体
#
# 用法：
#   bash tools/verify-on-car.sh              # 全跑
#   bash tools/verify-on-car.sh corner       # 只验圆角
#   bash tools/verify-on-car.sh hud          # 只验 HUD
#   bash tools/verify-on-car.sh audio        # 只验音频
#   bash tools/verify-on-car.sh hudscan      # HUD 全表扫（耗时约 4 分钟，需人盯着 HUD）
# =============================================================================
set -uo pipefail

export ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ADB="$ANDROID_HOME/platform-tools/adb"
PKG="com.dt.huihan"
ACT="$PKG/com.a07.desktop.DesktopActivity"
RCV="$PKG/com.a07.desktop.DebugReceiver"
ACTION="com.a07.desktop.DEBUG"
OUT="${OUT:-/tmp/carverify}"
mkdir -p "$OUT"

say() { printf '\n\033[1;36m== %s ==\033[0m\n' "$*"; }
ok()  { printf '\033[1;32m  ✓ %s\033[0m\n' "$*"; }
bad() { printf '\033[1;31m  ✗ %s\033[0m\n' "$*"; }
note(){ printf '    %s\n' "$*"; }

need_device() {
  if ! "$ADB" get-state >/dev/null 2>&1; then
    bad "没有设备。先插上 ADB 线，确认 adb devices 里有一台车机"
    exit 1
  fi
  note "设备：$("$ADB" shell getprop ro.product.model | tr -d '\r') / $("$ADB" shell getprop ro.build.version.release | tr -d '\r')"
  note "分辨率：$("$ADB" shell wm size | tr -d '\r')  密度：$("$ADB" shell wm density | tr -d '\r')"
}

broadcast() { "$ADB" shell am broadcast -n "$RCV" -a "$ACTION" "$@" >/dev/null 2>&1; }

ensure_running() {
  "$ADB" shell pm list packages | grep -q "^package:$PKG$" || { bad "$PKG 没装"; exit 1; }
  "$ADB" shell appops get "$PKG" SYSTEM_ALERT_WINDOW 2>/dev/null | grep -q allow \
    || { note "补授悬浮窗权限"; "$ADB" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow; }
  "$ADB" shell am start -n "$ACT" >/dev/null 2>&1
  sleep 3
  ok "已启动 $PKG"
}

grab() { # grab <名字>
  "$ADB" shell screencap -p /sdcard/v.png >/dev/null 2>&1
  "$ADB" pull /sdcard/v.png "$OUT/$1.png" >/dev/null 2>&1
  note "截图 → $OUT/$1.png"
}

# ---------------------------------------------------------------- 圆角 --------
run_corner() {
  say "1/3 高德地图圆角"
  ensure_running

  local n
  n=$("$ADB" shell dumpsys window windows 2>/dev/null | grep -c "34x34")
  if [ "$n" -eq 4 ]; then ok "四个角窗都在（34x34）"; else bad "角窗数 = $n（应为 4）"; fi

  local geom
  geom=$("$ADB" shell dumpsys window windows 2>/dev/null \
         | grep -A5 "A07NavCornerMask" | grep -oE "\([0-9]+,[0-9]+\)\([0-9]+x[0-9]+\)" | sort -u)
  note "角窗几何：$(echo "$geom" | tr '\n' ' ')"
  grab corner-normal

  broadcast --es op fs --ei value 2
  sleep 1.2
  n=$("$ADB" shell dumpsys window windows 2>/dev/null | grep -c "34x34")
  if [ "$n" -eq 0 ]; then ok "全屏时角窗已摘除"; else bad "全屏时角窗残留 = $n"; fi

  broadcast --es op fs --ei value 0
  sleep 1.2
  n=$("$ADB" shell dumpsys window windows 2>/dev/null | grep -c "34x34")
  if [ "$n" -eq 4 ]; then ok "退出全屏角窗恢复"; else bad "退出全屏角窗数 = $n"; fi
  grab corner-restored

  note "肉眼要看的：① 四角是圆角不是直角 ② 角的颜色和卡片外底色一致、不泛蓝"
  note "         （已经踩过的坑：整窗遮罩会被系统硬压 alpha=0.8，车机上会透出 20% 蓝色，"
  note "           所以定版是四个可触摸的 34x34 小窗。若又发蓝，说明走到了旧路径）"
  note "         ③ 左下角那个互换按钮能不能点（角窗边缘压着它）"
}

# ------------------------------------------------------------------ HUD -------
run_hud() {
  say "2/3 HUD 转向图标语义"
  ensure_running

  local conn
  conn=$("$ADB" logcat -d 2>/dev/null | grep -c "HUD 接口已连接")
  if [ "$conn" -gt 0 ]; then ok "HUD 接口已连上"; else
    bad "日志里没看到 HUD 接口已连接"
    note "查看：adb logcat -s A07Hud"
  fi

  # 需要有导航在跑，HUD 的 TBT 区才会亮
  note "确保车机已经起了一段导航（高德在导航中），否则 HUD 的转向区不显示"

  for t in 16 19 20 23 24 42 53 68; do
    broadcast --es op hud --ei turn "$t" --ei dist 300
    note "已发 turnId=$t，看 HUD 3 秒"
    sleep 3
  done

  note "对照表（这是我们从原厂 WT_Navigation 的 p7.a.a(I)I 跳表解出来的）："
  note "  16=直行  19=左转  20=右转  23=左掉头  24=右掉头"
  note "  42=环岛第1出口  53=进入环岛  68=未定义占位"
  note "如果 19 显示成直行、或 20 显示成环岛，说明 turnId 语义与跳表不同源，"
  note "跑 hudscan 全表扫一遍后把对应关系记下来，我改映射表。"

  "$ADB" logcat -d 2>/dev/null | grep -E "A07Hud: (debug|HUD|开启)" | tail -12
}

# ------------------------------------------------------------- HUD 全表扫 -----
run_hudscan() {
  say "HUD 全表扫（0..83，每个 3 秒，约 4 分钟）"
  ensure_running
  note "开始前把手机/相机架好对着 HUD，或人盯着。每个 turnId 我都会打印一行。"
  for t in $(seq 0 83); do
    broadcast --es op hud --ei turn "$t" --ei dist 300
    printf '  turnId=%-3s → 请记录 HUD 上的箭头\n' "$t"
    sleep 3
  done
  ok "扫完了。把每个 turnId 对应的箭头截图/记录发我，我据此修正 mapTurnIcon。"
}

# ----------------------------------------------------------------- 音频 -------
run_audio() {
  say "3/3 导航音频渠道"
  ensure_running

  "$ADB" logcat -c
  # 播报只有 1~2 秒，dumpsys 必须在播报窗口内抓，所以一边发一边抓
  broadcast --es op speak --es text "前方三百米，左转"
  sleep 0.6
  say "3.1 播放流的 AudioAttributes（关键：必须是 NAVIGATION_GUIDANCE）"
  "$ADB" shell dumpsys audio 2>/dev/null \
    | grep -E "attr:.*usage=USAGE_ASSISTANCE_NAVIGATION_GUIDANCE" | tail -1 \
    || note "（没抓到播放窗口，属正常——播报太短。看 3.3 的 new player 日志即可）"
  sleep 3

  say "3.2 音频焦点（关键：GAIN_TRANSIENT_MAY_DUCK = 会压低音乐）"
  "$ADB" logcat -d 2>/dev/null \
    | grep -E "CarAudioFocus.*(GAIN_TRANSIENT_MAY_DUCK|NAVIGATION_GUIDANCE)" | tail -4
  note "焦点已经用过就走了，所以查 logcat 比查 dumpsys 可靠"

  say "3.3 日志"
  "$ADB" logcat -d 2>/dev/null | grep -E "A07Voice|VoicePlayer|CarAudioFocus" | tail -10

  note "要在车上亲手确认的三件事（用户 m09772 提的）："
  note "  ① 打方向盘上的导航音量旋钮 → 我们的播报音量应该跟着变（说明落进 navigation 组）"
  note "  ② 媒体在放歌时触发播报 → 歌应该自动变小（ducking），播完恢复"
  note "  ③ 对比原厂导航的播报音量档位，确认不是各调各的"
}

# ------------------------------------------------------------------ main ------
case "${1:-all}" in
  corner)  need_device; run_corner ;;
  hud)     need_device; run_hud ;;
  hudscan) need_device; run_hudscan ;;
  audio)   need_device; run_audio ;;
  all)     need_device; run_corner; run_hud; run_audio
           say "汇总"; note "截图都在 $OUT/"
           note "把 $OUT/*.png 和上面 HUD/音频那几段日志发我，我接着改" ;;
  *) echo "未知参数：$1（可选 corner / hud / hudscan / audio / all）"; exit 1 ;;
esac
