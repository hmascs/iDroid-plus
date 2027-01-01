# iDroid+（国产手机优化版）

> **说明：本项目是基于上游 [tiann/iDroid](https://github.com/tiann/iDroid) 的优化与轻量修改版本，并非上游官方版本。**
> 本项目更适用于中国境内的国产手机使用环境，针对国产手机修改了应用包名，以激发设备的最大性能。
> 作者时间有限，上游更新同步不及时属于正常情况，敬请理解。

## 项目简介

iDroid+ 在 Android 手机上以普通应用的方式原生运行未修改的 iOS 系统（可进入主屏幕并使用应用），无需刷机、无需 Root、无 CPU 模拟。它基于上游 iDroid v0.14.1 的代码进行同步与精简优化，面向国产手机做了额外适配。

- **无刷机、无 Root**：以普通应用运行，不修改 Android 系统与用户数据。
- **原生速度**：iOS 代码直接运行在手机 arm64 CPU 上，没有指令翻译。
- **硬件加速图形**：支持的 GPU 通过 Vulkan 运行 Metal，最高支持高刷新率；不支持的设备可回退到 CPU 渲染。0.11.0 合入了 Mali-G610/PanVK 的显存同步修复，以及 Photos 全尺寸 4:2:0 照片变绿的修复。
- **完整触控与按键**：支持全面屏触控、手势、音量键、外接键盘/触控板，以及 iOS 音频输出。
- **网络共享**：iOS 应用可共享 Android 设备的网络连接，同时隔离仅监听本机的服务。
- **IPA 安装**：支持分享或打开未加密的 `.ipa` 文件安装到主屏幕（也支持 `.tipa`）。
- **国产手机优化**：针对国内常见手机环境修改包名以激发最大性能，并加入启动、显示、输入、GPU、内核与网络方面的多项优化。
- **纯中文文档**：本文档与 [OPTIMIZATIONS.md](OPTIMIZATIONS.md) 均使用中文编写，便于国内用户阅读与二次修改。

## Apple ID 与苹果配套服务（实验性）

本项目正在尝试恢复 Apple ID 登录与 iCloud 配套服务：

- iOS / iPadOS 的 Apple 账户、iCloud、查找网络、App Store 的账户与商店服务已按需启动，并补充恢复了 iCloud 备份、iCloud 媒体云、iCloud 邮件、DeviceCheck，以及 iMessage/FaceTime 的账户与通信服务，无需开机自启，不影响启动速度。
- “设置 → 设备 → 序列号”已加入登录前提示：登录 Apple ID 或 iCloud 前建议生成随机序列号并重启，避免多台设备共用默认序列号。
- 受硬件条件限制，目前没有基带与短信能力，Apple ID 双重认证请使用已信任的 Apple 设备确认；安全隔区为软件语义模拟，可模拟设备密码的设置/修改/删除、锁定/解锁校验、失败退避与 keybag 状态，但没有硬件密钥与 FairPlay，App Store 下载的加密应用仍不能安装或运行；iMessage/FaceTime 虽已按需启用相关服务，但仍需真机验证。
- 登录及商店加载仍需真机验证。使用“分享日志”时，`guest-store-status.txt`、`guest-store-path.txt` 和 `network-probe.txt` 提供服务活动、路径状态及网络诊断。分享前请检查内容并妥善保护隐私。
- 上游 0.11 更换了 AKS 主密钥架构；本项目继续保留本地软件 SEP 与 SEP 封包 AKS 实现，避免与现有 keybag 数据不兼容。
- 该功能属于实验性尝试，实际可用性取决于账号风控、双重认证方式与机型环境，请在遵守 Apple 服务条款的前提下使用自己的账号。

## iPhone 系统更新与用户数据

本分支的 iPhone 14（`iPhone14,7`）默认使用 **iOS 27.2.1（24B156）**。**iOS 27.3.1（24C101）** 仅作为可选升级，在 **设置 → 设备 → 系统更新与用户数据** 中提供，启动应用时不再提示升级。iOS 27.3.1 的部分功能尚未与 27.2.1 对齐（部分设备可能看到字体缺失、应用内容空白或主屏幕异常），如非必要请继续使用 27.2.1；设置中的升级确认会显示这一提示。若已升级并出现上述问题，可在同一页面选择“切换系统及对应的数据”，切回保留的 iOS 27.2.1 系统及数据。iPad 继续使用 iPadOS 27.2.1，支持数据备份和恢复。

1. **升级前先备份**。选择“导出用户数据”，将 `.iddata` 保存到应用目录之外，再用“仅校验备份”检查文件。备份仅包含客体的 `/private/var` 数据卷，包含应用、照片、账户和钥匙串等敏感数据，不含系统镜像或 Android 端设置。**备份未加密，请妥善保管，只导入可信来源的文件。**
2. **确认更新**。应用会停止客体并检查文件系统和剩余空间。完整下载约 11 GB，首次准备按 50 GB 加上现有数据卷副本估算可用空间，已缓存的部分会扣除。默认使用非计费网络，也可主动允许移动数据。应用从 Apple 服务器分段下载固件组件，在本机准备新系统并复制用户数据，成功后切换。下载可以暂停和续传。
3. **检查新系统**。旧系统及当时的数据会保留。选择“切换系统及对应的数据”可以切回。两边后续的变更不会自动合并。确认应用和重要文件都正常后，再决定是否删除旧副本。保留副本期间不会覆盖它进行下一次升级。
4. **恢复数据**。导入要求机型和系统构建版本完全一致。升级前的备份需先切回对应版本才能导入。导入校验通过后保留原数据，可以再次切换。清理中断时可用“清除中断的准备文件”继续清理。

本轮已用测试数据验证迁移、损坏备份拒绝和回退。完整 27.3.1 固件的首次启动和真实用户数据升级仍需真机验证，请保留独立备份。


| System | Device | Status | Download | Free storage |
| --- | --- | --- | --- | --- |
| **iOS 27.2.1** | iPhone 14 | Default, the most complete | 11 GB | 50 GB |
| **iOS 18.6.2** | iPhone 14 / 14 Plus 等六款已适配机型 | Supported, without some features (below) | 9 GB | 39 GB |
| **iPadOS 27.2.1** | iPad mini (6th generation) | Supported | 10.5 GB | 50 GB |
| **macOS 27.2.1** | MacBook Air (M1) | Experimental | 14 GB | 65 GB |
| **watchOS 27.2** | Apple Watch Series 9 | Experimental | 5 GB | 24 GB |
| **tvOS 27.3** ([guide](docs/tvos.md)) | Apple TV 4K | Experimental | 5 GB | 26 GB |
| **HomeView Software 27.3** ([guide](docs/homeview.md)) | Apple HomeView | Experimental | 7.4 GB | 29 GB |
| **visionOS 27.2.1** ([guide](docs/visionos.md)) | Apple Vision Pro | Experimental, single display | 12.3 GB | 45 GB |

## 系统维护与版本

- “设置 → 设备”提供“重新解析系统”和“重启系统”，手机、iPad、Watch 与 Mac 四种系统均可使用。重新解析会保留应用和数据，重新生成启动项、缓存补丁与 IOKit 注册表，以便旧固件根应用最新补丁。
- iPhone 的灵动岛由客系统原生渲染：启动前 `fwprep island` 会设置 MobileGestalt 的灵动岛能力位与 iPhone 14 Pro 布局值，点击展开、实时活动、计时器、音乐与充电等由 iOS 自己处理；Android 面板不再额外叠加深色胶囊或刘海遮挡。首次安装、修改显示设置或序列号会清空 MobileGestalt 缓存，若第一次启动未立即出现，再重启一次系统即可。
- 相机镜头可在硬件设置中选择。同一逻辑相机连续变焦会复用预览会话。需要重新打开物理摄像头时，切换延迟仍取决于 Android 相机驱动。Siri 语音唤醒依赖 iOS 原生语音资源及 Android 麦克风授权，请在 iOS 中完成语音设置。
- 合入 [Eason206 的 Mali-G610 适配](https://github.com/Eason206/idroid-gpu-fix-for-Mali-G610) 中适用的相机、语音与图形改动，保留上游新版相机视频和变焦功能。

iOS 18.6.2 是安装在首套系统旁的第二套 iPhone 系统；蓝牙、CarPlay、Apple Watch 联动、AirDrop 到 Quick Share、插件包与越狱调整、灵动岛以及 iPhone 14 以外的屏幕尺寸等功能面向 iOS 27.2.1，在 iOS 18.6.2 中不提供。


## 蓝牙与外部设备（实验性）

- 蓝牙设备发现需要 Android 授予“附近的设备”权限。配对和设备能力受 Android 蓝牙栈限制。
- 0.11 已合入上游的外接设备桥接：支持把 Android 已连接的物理/蓝牙键盘、鼠标与游戏控制器转发给 iOS（多键盘、鼠标与最多四个控制器，具体能力取决于 Android 驱动与硬件）。游戏控制器反馈插件在本地构建时需要先运行 `scripts/build-gamepad.sh`。
- 键盘按键按 HID 键盘用法转发给 iOS；iOS 负责输入法、按键重复与文本输入。蓝牙耳机和音箱仍通过 Android 媒体音频路由播放 iDroid 的声音。

## 国产手机与包名说明

为了在国产手机上获得更稳定的性能表现，本项目将安装包名调整为 `com.antutu.ABenchMark`，并保留与原版一致的签名覆盖安装能力：

- 修改包名是为了适配国产手机系统对应用调度、性能释放与兼容性的策略，从而尽量激发设备的最大性能。
- 如需覆盖安装旧版本，请确保使用相同签名密钥；卸载会删除应用内的系统和用户数据。
- 该项目更适用于中国境内手机环境，其他地区的设备也可以运行，但部分优化可能需要按机型调整。

## 与上游的关系

- 代码基线来自上游 [tiann/iDroid](https://github.com/tiann/iDroid)，并已同步上游 v0.14.1 及之后的 `main` 分支更新。
- 本项目是在上游基础上的**优化与轻量修改版本**，保留了上游的核心能力与安全修复，同时叠加了面向国产手机的优化与个性化调整。
- 具体改动清单、优化项目与验证记录见 [OPTIMIZATIONS.md](OPTIMIZATIONS.md)。
- 当前项目仓库：[https://github.com/hmascs/iDroid-plus](https://github.com/hmascs/iDroid-plus)
- 当前项目网站：[https://hmascs.github.io/iDroid-plus/](https://hmascs.github.io/iDroid-plus/)
- 上游项目源代码仓库：[https://github.com/tiann/iDroid](https://github.com/tiann/iDroid)
- 上游项目网站主页：[https://idroid.run/](https://idroid.run/)

## 版本与更新说明

- 上次发布：**iDroid+ 0.11.0**（同步上游 0.11，合入 Mali-G610/PanVK GPU 修复）。
- 最新 APK 下载：[iDroid-plus-0.11.0.apk](https://github.com/hmascs/iDroid-plus/releases/download/v0.11.0/iDroid-plus-0.11.0.apk)（SHA-256 校验文件见同一 Release）。
- 0.11.0 更新亮点：同步上游 v0.11.0 的原生灵动岛、Night Shift/True Tone、外接键盘/鼠标/游戏控制器、App cryptex、显示与内核性能改进；合入 Mali-G610/PanVK 修复（kbase 上不再使用 DRM syncobj payload 拷贝、Photos 全尺寸 4:2:0 照片不再变绿）；继续保留本地软件 SEP/AKS、Apple 账户/iCloud 研究、Siri 唤醒、固定刷新率以及 iDroid+ 品牌与国产手机优化。
- 0.10.4 更新亮点：修复 iOS 27 相机取景器黑屏——为 `cameracaptured` 使用的 `RgfxRenderCommandEncoder` 补齐 `setAlphaTestReferenceValue:` 与单参数 `setPrimitiveRestartEnabled:`，避免 `NSInvalidArgumentException` 崩溃循环；同时更新 Apple 账户/iCloud 登录链路研究代码，加入 macOS Absinthe 手动签名工具、Absinthe 数据刷新与登录签名校验，并提供相关研究文档。
- 0.10.3 更新亮点：持续优化流畅度、降低突然卡顿——内核 IPC 活跃端口位图消除通知溢出全端口表扫描；面板链路改用单调时钟等待；GPU 宿主控制环回复与帧提示缓冲复用；更多后台同步与分析服务降为低优先级按需运行；视频时间戳、电量广播、环回 socket 等高频路径消除临时分配。
- 0.10.2 更新亮点：新增由 iOS 原生渲染与交互的灵动岛，不再叠加 Android 面板仿灵动岛外观；移除“顶部遮挡”设置；优化 Sileo 托管运行时启动刷新；修复重新连接后系统重启事件接收。
- 由于作者投入时间有限，本仓库**同步上游更新不及时属于正常现象**，请不要将其视为上游最新版本的实时镜像。
- 欢迎在时间允许的情况下持续跟进上游更新，并根据需要自行合并上游改动。

## 构建方式

构建依赖、各组件的准备步骤见 [构建文档](docs/building.md)。准备好 SDK、NDK、JDK 和原生组件后，运行 `scripts/build-apk.sh`。脚本会调用 Gradle Wrapper 构建应用，包名为 `com.antutu.ABenchMark`。

## 声明

- 本项目不包含任何 Apple 软件，固件由应用直接从 Apple 服务器下载到设备。
- 本项目基于上游 iDroid 的 GPL-3.0 开源许可进行修改与分发，请遵守相应开源许可与上游项目规范。
- 本项目与 Apple 公司无任何关联；iOS 及相关商标归 Apple 所有。
- 本项目为社区优化与轻量修改版本，作者会尽量修复问题，但不保证与上游保持同步更新频率。
- 内核文件名匹配使用的 Unicode 字符数据库受 [Unicode License V3](kernel/gen/UNICODE-LICENSE.txt) 许可。
