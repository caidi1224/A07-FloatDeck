# A07-FloatDeck

长安启源 A07 自定义车机桌面。在梧桐 TINNOVE 系统之上，做一套场景化的双槽布局。

## 目标

用两个可自由配置的窗口替代原厂固定三栏，支持：

- 导航 / 媒体双槽，比例 35 : 50 : 65 吸附 + 全屏
- 媒体卡多源：音乐、视频、USB 采集卡
- 场景自适应：长途导航优先 / 短途音乐优先 / 静止隐藏侧栏
- HUD 投送导航转向
- 常驻内存 150–200MB

## 目录

```
A07-FloatDeck/
├── docs/
│   ├── 02-原厂参数.md        从 Launcher.apk 提取的尺寸基准
│   ├── 03-系统接口-HUD.md    dpcservice 的 HUD 投送接口
│   ├── 03-系统接口-媒体.md   mediacenter 的媒体接口
│   └── 01-设计规范.md        布局与交互规则（待补）
├── prototype/
│   └── desktop_proto.html    交互原型（单文件，浏览器直开）
├── tools/
│   ├── ext4read.py           ext4 镜像读取（从 OTA 包提取文件）
│   └── arsc_dump.py          ARSC 资源解析（提取尺寸/布局名）
└── android/                  Android 工程
```

## 关键前提

| 项 | 状态 |
|---|---|
| 车机系统 | Android 12（SDK 32），高通 8155，arm64 |
| 屏幕 | 2560 × 1600 px，全 px 单位非 dp |
| 原厂 Launcher | `com.omosoft.launcher`，system uid |
| 是否 root | **否** |
| 能否装第三方 APK | 能 |
| 能否接管 Home | **待验证** |

## 已验证的可用接口

三个系统服务全部 `exported=true`、无权限限制，不需要 root：

| 服务 | 包名 | 用途 |
|---|---|---|
| DPC | `com.omosoft.dpcservice` | HUD 投送（转向/歌词/电话） |
| 媒体中心 | `com.tinnove.mediacenter` | 媒体状态与控制 |
| 设置 | `com.omosoft.settingservice` | WiFi 热点（本项目不用） |

详见 `docs/03-*`。

## 技术选型

- **纯 View 体系**，不用 Compose（Compose 空载 150–200MB，超预算）
- 窗口嵌入用 `android.car.app.CarActivityView`
- 采集卡用 AndroidUSBCamera（AUSBC），原厂 GameZone 已验证
- 场景引擎读 `CarPropertyManager`（车速、档位、巡航）

## 风险

| 风险 | 影响 | 应对 |
|---|---|---|
| 不 root 接管不了 Home | 项目前提不成立 | 先验证 `cmd package set-home-activity` |
| 车辆信号权限被拒 | 场景无法自动切换 | 降级为手动切换 |
| 采集卡音画不同步 | 体验差 | 可调延迟补偿 |
| turnType 编码未知 | HUD 箭头不对 | 写测试 App 标定 |

## 当前进度

- [x] 原厂参数提取
- [x] 系统接口逆向（HUD / 媒体）
- [x] 交互原型定稿
- [ ] Home 键接管验证
- [x] Android 工程搭建
- [ ] MVP：双槽 + 嵌入 + 比例
- [ ] 媒体卡
- [ ] 场景引擎
- [ ] 采集卡
