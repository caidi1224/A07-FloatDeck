# 迁移到 Windows 说明

把 `A07-FloatDeck` 整个文件夹拷到 Windows 电脑上，按下面步骤就能继续开发。

---

## 〇、本机已完成（2026-12-05）

这台 Windows（i5 办公机）环境和首次编译都已经跑通，下面的手工步骤当作重装时的参考。

| 项目 | 实际位置 | 状态 |
|---|---|---|
| 工程位置 | `C:\Users\81596\Desktop\A07Desktop\a07-desktop-src` | 已从 `A07桌面` 改成纯英文 |
| JDK 17.0.2 | `C:\Java\jdk17` | 已装，`JAVA_HOME` 已设 |
| Gradle 8.5 | `C:\Gradle\gradle-8.5` | 已装，`bin` 已进 PATH |
| Android SDK | `C:\Android\sdk` | 已装，`ANDROID_HOME` 已设 |
| platforms / build-tools | `android-34` / `34.0.0` | 已装 |
| platform-tools | `C:\Android\sdk\platform-tools\adb.exe` | 已装（adb 1.0.41 / 37.0.3） |
| gradle wrapper | 工程内已补齐 | `gradlew.bat` 可用 |

首次编译成功，产物 `app-debug.apk`（5.2 MB，`com.a07.desktop` v0.3.2）。

**迁移时的两个坑，已经处理好：**

1. **中文路径**：原来工程放在 `Desktop\A07桌面\` 下，AGP 直接拒绝构建（`Your project path contains non-ASCII characters`）。
   临时办法是在 `android/gradle.properties` 加 `android.overridePathCheck=true`；
   **最终已把整个目录改名为 `A07Desktop`**，不再需要那行配置（已删掉），`clean assembleDebug` 验证通过。
   以后不管加 NDK、CMake 还是别的新目录，**一律用纯英文路径**，别在中文目录下建工程。
2. **wrapper 缺 jar**：原工程只有 `gradle-wrapper.properties`，`gradlew` 跑不起来。已用 Gradle 8.5 重新生成并补齐 `gradle-wrapper.jar`、`gradlew`、`gradlew.bat`。

新增的环境变量第一次生效需要**重开一个终端 / 重启 Android Studio**，当前已打开的窗口读不到。

新增的这两个环境变量第一次生效需要**重开一个终端 / 重启 Android Studio**，当前已打开的窗口读不到。

---

## 一、装环境（一次性）

### 1. JDK 17

任选一种：

- **国内镜像（快）**：https://mirrors.huaweicloud.com/openjdk/17.0.2/openjdk-17.0.2_windows-x64_bin.zip
  解压到 `C:\Java\jdk17`，然后把 `C:\Java\jdk17\bin` 加进系统环境变量 PATH
- **或者**装 Android Studio 自带的 JDK（装完 AS 就有）

验证：

```cmd
java -version
```

出现 `openjdk 17` 就行。

### 2. Android SDK

**推荐直接装 Android Studio**（省事，自带 SDK 管理器和模拟器）：

- 下载：https://developer.android.google.cn/studio
- 装完打开，首次启动会引导下载 SDK（选 Android 14 / API 34）

**或者只装命令行工具**（体积小，但要手动配）：

- 下载：https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip
- 解压到 `C:\Android\sdk\cmdline-tools\latest`
- 设环境变量 `ANDROID_HOME=C:\Android\sdk`
- 装组件：

```cmd
sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"
```

### 3. Gradle

工程里的 wrapper 已经是完整的（`.jar` + `gradlew` + `gradlew.bat`），正常情况下 `gradlew.bat` 直接能用，第一次会从腾讯镜像拉 8.5 发行版。

若哪天 wrapper 又丢了，两种办法补：

- **用 Android Studio 打开工程**，它会自动补齐
- **或者**手动下 Gradle 8.5：https://mirrors.cloud.tencent.com/gradle/gradle-8.5-bin.zip
  解压后把 `bin` 加进 PATH，用 `gradle` 命令代替 `gradlew`
- **或者**建个空目录放个 `settings.gradle.kts`，跑 `gradle wrapper --gradle-version 8.5`，再把三件套拷回来

---

## 二、打开工程

```
Android Studio → Open → 选择 A07-FloatDeck\android 目录
```

首次打开会自动：

- 下载 Gradle 8.5（已配腾讯镜像）
- 下载依赖（已配阿里云镜像）
- 生成 `local.properties`（指向 SDK 路径）

如果它没自动生成 `local.properties`（本机已经写好了，不用再动）：

```properties
sdk.dir=C\:\\Android\\sdk
```

（冒号后和反斜杠前都要加反斜杠转义，写成 `C:/Android/sdk` 也能用）

---

## 三、编译

```cmd
cd /d "%USERPROFILE%\Desktop\A07Desktop\a07-desktop-src\android"
gradlew.bat assembleDebug
```

也可以在 Android Studio 里点 Run，或直接 `Build → Build APK(s)`。

产物：

```
app\build\outputs\apk\debug\app-debug.apk
```

---

## 四、连车机

### 方式 A：网络 ADB（推荐，不用线）

1. 车机连 WiFi，记下 IP
2. 车机进工程模式 → 运行模式 → 打开「USB模式」
3. 电脑上：

```cmd
adb connect <车机IP>:32257
adb devices
```

端口 32257 是之前破解时记录的值，可能每次重启会变。连不上试：

```cmd
adb connect <车机IP>:5555
adb mdns services
```

### 方式 B：USB 线

数据线连电脑，车机上弹「允许 USB 调试」时勾选始终允许。

---

## 五、上车调试常用命令

```cmd
:: 截屏到本地
adb exec-out screencap -p > screen.png

:: 看当前窗口坐标（最关键）
adb shell dumpsys window windows > win.txt

:: 看屏幕分区
adb shell dumpsys window displays > disp.txt

:: 读控件坐标
adb shell uiautomator dump /sdcard/ui.xml
adb pull /sdcard/ui.xml

:: 看应用日志
adb logcat -s A07Desktop A07

:: 装包
adb install -r app-debug.apk

:: 读系统设置（布局模式 / Dock 显隐）
adb shell settings get global key_screen_show
adb shell settings get global key_dock_show

:: 试不同的布局模式
adb shell settings put global key_screen_show 1
adb shell settings put global key_screen_show 2
```

---

## 六、当前进度

| 模块 | 状态 |
|---|---|
| 原厂参数提取 | 完成（docs/02） |
| 系统接口逆向 | 完成（docs/03） |
| 交互原型 | 完成（prototype/） |
| Android 工程 | v0.3.3 可编译，布局基准已对齐真机 |
| 侧栏联动 | 接口已定位，未接通 |
| 媒体卡 | 接口已定位，未实现 |
| HUD 投送 | 接口已定位，未实现 |
| 采集卡 | 未开始 |

## 七、已知问题

1. ~~**布局间距**：底部留白反复调不准~~ → **已解决**（2026-12-05 真机实测）。
   根因是 `displayMetrics.heightPixels` 报 **1544** 而不是 1600，按比例算底部必然偏 56px。
   已改为用 `LayoutSpec.contentMargins()` 从容器实际屏幕位置反推边距，v0.3.3 实测落点
   `[40,160]-[2536,1440]` 与目标完全一致。完整实测数据见 `docs/04-实测坐标.md`。
   顺带确认：巡航栏 `BottomNavigationBar [24,1440][2536,1600]` 在第三方界面前台时是 GONE，
   不会自动露出；`LeftCardView` 的 40px 竖条和 launcher 悬浮窗 `[20,1146][124,1274]` 会一直浮着。
2. **巡航栏感知**：`ILauncherSharedOperatorListener.onSlideWidgetShow(int)` 是正确接口，但之前探测代码把 code 1-6 全试了一遍，导致参数错位，需要只调 code 1
3. **空调栏控制**：`setDockBarShow` 只写 `Settings.Global`，是否生效取决于 Launcher 是否响应；实测 `key_dock_show` 当前值 `0`
4. **左栏隐藏**：`MainPanelService` 里没有对应方法，可能要靠 `key_screen_show` 的布局模式；实测 `key_screen_show` 当前值 `0`

## 八、关键接口速查

```java
// 服务：com.omosoft.launcher/.service.MainPanelService
// action 同名，exported=true，无权限
// descriptor：com.omosoft.launcher.ILauncherSharedOperatorAidl

1  addOperatorListener(ILauncherSharedOperatorListener)
2  removeOperatorListener(ILauncherSharedOperatorListener)
3  getScreenShowType() → int
4  setScreenShowType(int)
5  isShowDockBar() → boolean
6  setDockBarShow(boolean)
7  setScreenPanelEnabled(String, boolean)   // "dock_widget_edit"

// 回调 onSlideWidgetShow(int)  ← 巡航栏滑出状态
// 回调 onDockBarShow(boolean)

// HUD：com.omosoft.dpcservice/.DpcService
//   setHUDDisplayTBT(int) / sendNavTurnInfo(int, int)

// 媒体：com.tinnove.mediacenter，action com.tinnove.mediacenter.service
//   IPlayControlServiceV1 / IRemoteMediaCallbackV1
```
