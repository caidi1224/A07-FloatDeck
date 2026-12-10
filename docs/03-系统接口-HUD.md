# 梧桐 HUD 投送接口清单

来源：`DpcService.apk`（`com.omosoft.dpcservice`，2.5MB）
提取方式：解析 dex，还原 `IHudInteractiveInterface`（60 个方法）

---

## 一、服务入口

```xml
<service android:name="com.omosoft.dpcservice.DpcService"
         android:enabled="true"
         android:exported="true"/>
```

- **`exported=true`，无 permission 限制** —— 任何第三方 App 可绑定
- 没有 intent-filter，必须用**显式组件名**绑定：

```kotlin
val i = Intent().apply {
    setClassName("com.omosoft.dpcservice", "com.omosoft.dpcservice.DpcService")
}
bindService(i, conn, BIND_AUTO_CREATE)
```

接口：`com.omosoft.dpcmanager.hudinteractive.binder.service.IHudInteractiveInterface`

---

## 二、导航投送（核心）

只要箭头，用这 3 个方法就够：

```java
setHUDDisplayTBT(int)              // 1 = 开，0 = 关
sendNavTurnInfo(int turnType, int distance)
sendNavRoadInfo(RoadInfo)
```

### 相关方法全集

| 方法 | 签名 | 作用 |
|---|---|---|
| `sendNavTurnInfo` | `(int, int)` | **转向箭头** + 距离 |
| `sendNavRoadInfo` | `(RoadInfo)` | 道路信息（路名） |
| `sendNavRoadType` | `(int)` | 道路类型 |
| `sendNavRunningStatus` | `(int)` | 导航运行状态 |
| `sendNavBackgroundStatus` | `(int)` | 导航背景态 |
| `setNavRemainInfo` | `(int, int, int)` | 剩余里程/时间/…
| `getNavRemainInfo` | `(IStateListener)` | 读剩余信息 |
| `setPassingStationRemainInfo` | `(int, int)` | 途经点剩余 |
| `getPassingStationRemainInfo` | `(IStateListener)` | 读途经点 |

### 最小调用序列

```kotlin
val hud = IHudInteractiveInterface.Stub.asInterface(binder)

hud.setHUDDisplayTBT(1)          // 开始导航
hud.sendNavTurnInfo(type, 300)   // 每次转向变化时发
hud.sendNavRoadInfo(roadInfo)    // 可选，发路名

// 导航结束
hud.setHUDDisplayTBT(0)
```

---

## 三、显示开关

全部是 `(int)`，1 开 / 0 关：

```
setHUDDisplayNav          导航总开关
setHUDDisplayTBT          转向提示
setHUDDisplayMiniMap      小地图
setHUDDisplayLyric        歌词
setHUDDisplayADAS         ADAS
setHUDDisplayBTPhone      蓝牙电话
setHUDDisplayBatteryOil   油电信息
setHUDCustomShow          自定义显示
setHUDSwitchStatus        HUD 总开关
```

---

## 四、媒体投送

```java
setCurrentMediaLyrics(int, int, String, String, String)
   // 参数推测：时长/进度 + 歌名 + 歌手 + 歌词

setCurrentMediaInfoWithObject(CurrentMediaInfo)
sendAlbumPicData(...)        // 专辑封面
sendMediaPlayTime(...)       // 播放进度
sendMediaSource(...)         // 媒体源
```

---

## 五、亮度与高度

```
setHUDBrightness(int)       setHUDBrightnessUp/Down/Auto
setHUDHeight(int)           setHUDHeightUp/Down/Auto
setHUDMode(int)             setHUDSnowMode(int)
```

---

## 六、状态订阅

```java
registerStateListener(IStateListener)
unregisterStateListener(IStateListener)

// 每个 get 方法都是回调式：
getHUDDisplayTBTState(IStateListener)
getHUDDisplayNavState(IStateListener)
getHUDBrightnessState(IStateListener)
...
```

`IStateListener` 是 AIDL 回调接口，`onState(int)` 之类，具体签名待查。

---

## 七、必做的标定：turnType 编码

`sendNavTurnInfo(int, int)` 的两个参数没有常量定义，源码里也搜不到枚举。

高德的转向图标有自己的编码（0=直行、1=左转、2=右转、3=左前方…），dpcservice 大概率是另一套，中间要建映射表。

### 标定方法

写个测试 App，绑上服务后循环发：

```kotlin
for (t in 0..20) {
    hud.setHUDDisplayTBT(1)
    hud.sendNavTurnInfo(t, 300)
    Thread.sleep(3000)   // 盯着 HUD 看 3 秒，记下显示什么箭头
}
```

20 个值一轮一分钟，记下左转/右转/掉头/环岛/直行分别对应哪个数，映射表就出来了。

**这是 HUD 功能唯一的不确定点，其他都是确定的可调用接口。**

---

## 八、数据结构（待补）

需要反编译以下 bean 类拿字段：

```
com.omosoft.dpcmanager.hudinteractive.proxy.beans.RoadInfo
com.omosoft.dpcmanager.hudinteractive.proxy.beans.CallingInfo
com.omosoft.dpcmanager.hudinteractive.proxy.beans.CurrentMediaInfo
com.omosoft.dpcmanager.hudinteractive.proxy.beans.CurrentMediaLyric
```

---

## 九、三份文档索引

| 文档 | 内容 |
|---|---|
| `Launcher_参数提取.md` | 原厂布局尺寸（屏幕/卡片/侧栏/温度条） |
| `MediaCenter_接口清单.md` | 媒体状态与控制（332 接口，核心 4 个） |
| `HUD_接口清单.md` | 本文档，HUD 投送（60 方法） |

三个服务全部 `exported=true`、无权限限制，都不需要 root、不需要系统签名。
