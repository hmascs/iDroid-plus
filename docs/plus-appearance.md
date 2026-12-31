<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# iDroid+ 界面和构建

首次设置可选择「分组列表」或「设备卡片」。设置 → 显示与图形 → 界面布局也能切换。

- 「分组列表」使用折叠大标题、分组设置和设置、设备、支持三个底部标签。
- 「设备卡片」以设备为首页，在设备和设置之间切换。窄屏和大字体下，设备卡片自动变为单列。
- 设置 → 显示与图形 → 液态玻璃可关闭效果或调整 0% 至 100% 强度。0% 使用纯色，强度越高，玻璃越通透。两种布局共用外观设置。

默认构建含 Compose 与 Glasmio 0.1.8，使用 `glasmio-ui`、`glasmio-scaffold`、`glasmio-glass` 和 `glasmio-icons`。Android 13 及以上支持玻璃折射，Android 12 自动使用无折射的模糊。Android 的省电、低内存和禁用模糊设置也会触发纯色降级。兼容构建使用同一套布局和业务逻辑，支持 API 26 起的设备。

## 源码

| 内容 | 文件 |
| --- | --- |
| 完整构建配置和依赖 | [app/build.gradle.kts](../app/build.gradle.kts) |
| 全局主题与两级背景采样 | [LiquidTheme.kt](../app/liquid/dev/idroid/panel/ui/LiquidTheme.kt)、[LiquidPage.kt](../app/liquid/dev/idroid/panel/ui/LiquidPage.kt) |
| 外观参数和卡片网格 | [AppAppearance.kt](../app/src/dev/idroid/panel/ui/AppAppearance.kt)、[DeviceCards.kt](../app/src/dev/idroid/panel/ui/DeviceCards.kt) |
| 首次设置、设备、显示与图形 | [SetupActivity.kt](../app/src/dev/idroid/panel/SetupActivity.kt)、[DevicePage.kt](../app/src/dev/idroid/panel/DevicePage.kt)、[DisplayPage.kt](../app/src/dev/idroid/panel/DisplayPage.kt) |
| 下载、升级和用户数据操作状态 | [DownloadService.java](../app/src/dev/idroid/panel/DownloadService.java)、[MaintenanceActivity.kt](../app/src/dev/idroid/panel/MaintenanceActivity.kt) |
| 启动视频的尺寸与生命周期 | [BootMovie.java](../app/src/dev/idroid/panel/BootMovie.java) |

Glasmio 0.1.8 的采样容器使用 `sampledContent` 和 `overlayContent` 两个内容参数。外层让控件采样页面壁纸，内层让导航与浮层采样下方内容。关闭效果后，通过 `GlassAppearance` 使用纯色表面。

## 构建

先按照 [构建文档](building.md) 准备工具链和原生组件。构建脚本会为两个构建准备同一套内核、固件工具、GPU 和客体组件。

```sh
./gradlew :app:assembleRelease
./gradlew :app:assembleRelease -PlegacyUi=true
```

两条命令写入相同的输出目录。保留第一件产物后再运行第二条。覆盖安装需要使用已有发行版的签名及不低于原应用的版本码。

「设备卡片」的卡片网格和双标签取自对 [OpenDroid](https://github.com/Awdndczs/OpenDroid/tree/d39603c575583075abd9b85eb4536cf1aef20270) 的界面考察。两种布局均使用此项目的 Compose 页面、固件服务和设备数据结构。
