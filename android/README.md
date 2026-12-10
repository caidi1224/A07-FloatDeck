# A07-FloatDeck — Android 工程

悬浮层架构的车机桌面。不接管 Home，浮在原厂 Launcher 之上。

## 当前状态

可编译的最小骨架：

- 悬浮窗服务（`SYSTEM_ALERT_WINDOW`）
- 双槽布局 + 拖拽分隔条调比例（吸附到 35 / 50 / 65）
- 比例持久化
- 权限引导页

**未实现**（有 TODO 标记）：CarActivityView 嵌入、侧栏监听、媒体卡、场景引擎、HUD、采集卡。

## 打开方式

1. Android Studio → Open → 选 `A07-FloatDeck/android` 目录
2. 首次打开会自动下载 Gradle 8.5 和 SDK 依赖
3. 如果提示缺少 SDK，装 **Android 14 (API 34)** 的 Platform

国内网络已配阿里云镜像（`settings.gradle.kts`），Gradle 用腾讯镜像。

## 编译

```bash
# 命令行（需先配好 JDK 17 + ANDROID_HOME）
./gradlew assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk
```

没有 wrapper jar 的话，在 Android Studio 里依次点：Gradle 面板 → Tasks → build → assembleDebug。

## 装机测试

```bash
adb install -r app-debug.apk

# 授予悬浮窗权限（如果设置里找不到开关）
adb shell appops set com.a07.desktop SYSTEM_ALERT_WINDOW allow

# 启动
adb shell am start -n com.a07.desktop/.MainActivity
```

在 App 里点「启动桌面层」，中间区域会出现两块卡片。

## 坐标策略

浮层位置写死在 `LayoutSpec` 里，按原厂比例算：

```
x = 屏宽 × 0.292        （让开左侧 748px 巡航窗口）
y = 屏高 × 0.094        （让开顶部状态栏）
宽 = 屏宽 − x
高 = 屏高 × (1 − 0.094 − 0.0875)   （让开底部 Dock）
```

`PanelMonitor` 接通后改成动态跟随。

## 目录

```
app/src/main/java/com/a07/desktop/
├── MainActivity.kt              权限引导 + 启停
├── core/
│   ├── LayoutSpec.kt            原厂比例常量
│   ├── Prefs.kt                 比例持久化
│   └── PanelMonitor.kt          侧栏监听（TODO）
├── ui/
│   ├── DesktopRootView.kt       双槽 + 拖拽
│   └── SlotView.kt              单个卡片
└── overlay/
    └── DesktopOverlayService.kt 悬浮窗 + 前台服务
```

## 下一步

1. 装到车机，确认浮层能盖住原厂卡片（层级是否有定制）
2. 确认悬浮窗权限能否授予
3. 接通 `PanelMonitor`，侧栏开合时浮层跟随
4. 接 `CarActivityView`，把真实应用嵌进槽位
5. 媒体卡（`mediacenter` 接口）
6. 场景引擎（车辆信号）

## 已知风险

- 车机可能对 `TYPE_APPLICATION_OVERLAY` 有层级定制，需要实测
- 前台服务可能被系统杀，需要观察保活时长
- `android.car` 依赖未接入，`CarActivityView` 需要从车机提取 `android.car.jar` 放进 `libs/`
