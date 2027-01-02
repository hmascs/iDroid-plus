<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# iDroid+ 界面和构建

首次设置可选择「分组列表」或「设备卡片」。设置 → 显示与图形 → 界面布局也能切换。

- 「分组列表」使用折叠大标题、分组设置和设置、设备、支持三个底部标签。
- 「设备卡片」以设备为首页，在设备和设置之间切换。窄屏和大字体下，设备卡片自动变为单列。
- 设置 → 显示与图形 → 液态玻璃可关闭效果或调整 0% 至 100% 强度。0% 使用纯色，强度越高，玻璃越通透。两种布局共用外观设置。

默认构建要求 API 33 及以上，使用 Compose 与 Glasmio 0.1.8，使用 `glasmio-ui`、`glasmio-scaffold`、`glasmio-glass` 和 `glasmio-icons`。默认构建支持玻璃折射。兼容构建使用同一套布局和业务逻辑，API 31 及以上只做模糊，API 26–30 使用纯色。省电模式、低内存设备和系统禁用模糊都会触发纯色降级。

## 源码

| 内容 | 文件 |
| --- | --- |
| 完整构建配置和依赖 | [app/build.gradle.kts](../app/build.gradle.kts) |
| 全局主题与两级背景采样 | [LiquidTheme.kt](../app/liquid/dev/idroid/panel/ui/LiquidTheme.kt)、[LiquidPage.kt](../app/liquid/dev/idroid/panel/ui/LiquidPage.kt) |
| 标签、搜索与页面转场 | [SettingsActivity.kt](../app/src/dev/idroid/panel/SettingsActivity.kt)、[Page.kt](../app/src/dev/idroid/panel/ui/Page.kt) |
| 操作菜单与弹窗 | [Modal.kt](../app/src/dev/idroid/panel/ui/Modal.kt)、[PlatformDialog.kt](../app/src/dev/idroid/panel/PlatformDialog.kt) |
| 布局与交互回归 | [GlassScreenTest.kt](../app/ui-tests/dev/idroid/panel/GlassScreenTest.kt) |
| 外观参数和卡片网格 | [AppAppearance.kt](../app/src/dev/idroid/panel/ui/AppAppearance.kt)、[DeviceCards.kt](../app/src/dev/idroid/panel/ui/DeviceCards.kt) |
| 首次设置、设备、显示与图形 | [SetupActivity.kt](../app/src/dev/idroid/panel/SetupActivity.kt)、[DevicePage.kt](../app/src/dev/idroid/panel/DevicePage.kt)、[DisplayPage.kt](../app/src/dev/idroid/panel/DisplayPage.kt) |
| 下载、升级和用户数据操作状态 | [DownloadService.java](../app/src/dev/idroid/panel/DownloadService.java)、[MaintenanceActivity.kt](../app/src/dev/idroid/panel/MaintenanceActivity.kt) |
| 启动视频的尺寸与生命周期 | [BootMovie.java](../app/src/dev/idroid/panel/BootMovie.java) |

浅色主题在白底上叠加柔和彩色渐变，深色主题使用低亮度色光。关闭系统动画后，彩色层保持静止。外层 `GlasmioBackdropHost` 用 `sampledColor` 采样底色。内层用 `sampledContent` 绘制页面，`overlayContent` 绘制导航与浮层。独立窗口的弹窗按窗口坐标采样。

搜索词随设置窗口保存。切换分组和卡片时，页面身份跟随标签，动画方向跟随标签位置。切换布局、切到其他标签后返回、窗口重建都应保留搜索词。

## iOS 主屏缺字或应用白屏

先记录版本、驱动和发生时间。若正在使用 Turnip，可在安卓侧的「显示与图形」中只将「GPU 驱动」切换至「系统驱动」，重启客体。待桌面稳定后，打开系统设置并上滑返回，分别记录图标名称、时钟指针和应用内容是否正常。若驱动不兼容，恢复原选项。若仅自适应屏幕出现排版异常，可单独比较「界面大小」中的 iPhone 14 固定尺寸。对照期间保留原数据和固件。

导出诊断后，`device.txt` 记录磁盘上的客体版本、导出时的 Turnip 偏好与本次启动的帧采样。时间从本次启动开始计算。`last_frame_sample_ms` 表示最近一次采样发现帧计数增长的时间，`fps_sample_ms` 表示最近一次计算帧率的时间。静态桌面的帧率可能为零，画面持续提交也无法证明内容正确。实际驱动应结合当次启动的 `logcat.txt` 和 `gpu-host.log` 核对。

## 构建

先按照 [构建文档](building.md) 准备工具链和原生组件。构建脚本会为两个构建准备同一套内核、固件工具、GPU 和客体组件。

```sh
./gradlew :app:assembleRelease
./gradlew :app:assembleRelease -PlegacyUi=true
```

两条命令写入相同的输出目录。保留第一件产物后再运行第二条。覆盖安装需要使用已有发行版的签名及不低于原应用的版本码。

「设备卡片」的卡片网格和双标签取自对 [OpenDroid](https://github.com/Awdndczs/OpenDroid/tree/d39603c575583075abd9b85eb4536cf1aef20270) 的界面考察。两种布局均使用此项目的 Compose 页面、固件服务和设备数据结构。
