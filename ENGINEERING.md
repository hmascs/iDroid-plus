# iDroid+ 工程笔记

最后更新于 2027-01-02。每次接手先读本页，完成一次合并、构建、验证或发现阻塞时同步修改。用提交号和检查结果记录进度，避免把计划写成已完成。

## 交付目标

从用户的 GitHub 仓库 [hmascs/iDroid-plus](https://github.com/hmascs/iDroid-plus) 最新 main 出发，合入 [tiann/iDroid](https://github.com/tiann/iDroid) 更新，保留 Plus 的包名、原签名、国产机适配和用户数据。交付能在 Android 上覆盖更新、启动 iOS 并正常使用的 APK，放到手机 Download。构建成功和真机可用分开记录。

## 版本与工作记录

- [x] GitHub API 和 git fetch 均确认 Plus 主线为 `9d19ab58`，最新发布版为 0.11.1。本地包含该主线，合并前备份在 `backup/plus-pre-sync-20261231`。
- [x] `ce20466f`、`3aa40494` 合并上游至 `94656520`，移植 Eason206 的 Mali-G610 相关改动。相机已做超时恢复、会话复用和连续变焦，保留原生 Siri 唤醒路径、账户和商店诊断。
- [x] `21bc19d6`、`33b545f5` 增加 iPhone 14 的 iOS 27.3.1（24C101）启动更新提示、Apple 下载、迁移、恢复副本和数据卷导入导出。设置 → 设备 → 系统更新与用户数据。备份未加密，只能导入同机型同构建版本。升级前应独立导出并校验。
- [x] `913c4bc1` 加入用户提供的开机视频和音轨。冷启动播放，可点按跳过。
- [x] `491aac48` 恢复原签名，包名为 `com.antutu.ABenchMark`。旧版证书 SHA-256 为 `72d727d4a17f7db6d93295ae7e9879b1595b1ecf66ca1921bef8343649b330a7`。Download 中标为 incomplete 的两个调试包缺少客体和 GPU 组件，不推荐安装。

## 当前任务与验收

- [x] 合并本轮上游 `ea43e0d5`（33 个提交）。唯一冲突在俄语翻译，保留双方条目。
- [x] 在 ARM64 Linux 上重新构建内核、Android 显示模块、GPU 主机、相机和变焦插件。相机使用 Clang 20、iPhoneOS 16.5 SDK 与 ld64，检查 arm64e 和签名。固件工具沿用本轮已编译版本，本次 33 个提交未改其源码。
- [x] 补上游常规组件。上游 GitHub beta（`6d057d1e`，资产 975919124）的 SHA-256 为 `38e1aa6fb6d1d62766c044aac1e19681788f71957e5b1e7f7035f3f45df83ff4`。验证摘要、签名、内嵌版本后复用客体服务、音频、Metal、Vulkan 驱动、GPU 运行库和许可文件。已比对主服务源码与 GPU 版本锁。未复用上游 Android 应用、内核或固件工具。
- [x] 重新构建 Plus 专用 GPU 补丁（PanVK 同步、Metal 双平面采样），替换上轮预编译的三份 GPU 库，详见 [构建核验](docs/gpu/plus-android-build.md)。Mac 输入仍使用上游 beta 版本。未打包额外的商店认证或解密组件。
- [x] 生成并核验原签名 Release 候选包，已放入手机 Download，未安装。
- [ ] 真机验证覆盖安装、冷启动、桌面、GPU、声音、相机连续切换、Siri 语音唤醒、App Store 加载和正常登录。记录结果，区分模拟测试和实测。
- [ ] 在有独立备份的测试环境验证完整升级、应用和照片保留、导入及撤销、切换系统。禁止卸载用户旧版或清空数据。

## 已有验证及边界

ARM64 内核、固件工具和 Android 前端已编译。32 次逻辑镜头切换测试通过。独立 Linux 虚拟机已验证合成数据的迁移、备份损坏拒绝、导入撤销和升级回退。已读取 Apple 固件清单，尚未完成整套固件实机升级。未确认物理镜头切换延迟、Siri 或 Apple 服务的实机效果。未向 GitHub 推送或发布。笔记不记录私钥、口令、账户或备份内容。

### 本轮构建记录

- 上游合并提交为 `f8fcc2ae`。合并后补齐导航默认资源，翻译检查、Java 测试和 28 项相机、网络、蓝牙及相关回归测试通过。
- 新增 `scripts/check-plus-apk.py`。用上次 2400 调试包做反向测试，检测到缺少 GPU 主机和客体组件。
- 离线构建补齐 Kotlin compose-group-mapping 2.5.0 与 kotlin-stdlib 2.4.20。Release Lint 在 DisplayPage.kt 对负整数字面量递归溢出，改为对 Dp 值取负，保留 6 dp 偏移，继续执行原有 Lint 检查。

### 2026-12-31 交付候选包

- 手机路径为 `/storage/emulated/0/Download/iDroid-plus-0.14.1-2437-33be9538-release.apk`。源码为 `33be9538`，版本码 2437。此后只调整交付检查脚本和笔记。
- SHA-256 为 `600b33c9bd51fddd461ccfde7d7d4f184d4e82ff73b27c4a68b304944fb82a74`。复制后逐字节比对一致。原项目证书和包名匹配，版本码高于 0.11.1 及此前的两个调试包。临时密钥签过的调试包与原项目证书不同，不能直接互相覆盖。
- Release 构建、Lint、R8、APK 签名、ZIP、16 KB 对齐校验通过。比对 69 个预备文件和上游组件清单，确认 Plus 相机包含长焦路径。开机动画由 AAPT2 缩短为 `res/1x.mp4`，已按资源名定位，确认无压缩且内容匹配。
- 下一步优先验证有备份的测试设备上从原签名旧版覆盖安装、原系统能否启动、相机及音频，再验证 27.3.1。未在用户手机上执行安装、卸载或升级。发现异常时记录机型、系统版本、复现步骤、诊断摘要，勿记录账户或凭据。
- 本地复核命令为 `python3 scripts/check-plus-apk.py 新包.apk --previous 可信旧包.apk --tools "$ANDROID_HOME/build-tools/37.0.0"`。这一步只检查包，不代表真机已通过验收。

### 2026-12-31 界面重构和系统更新故障

- [x] 保持业务模型，接入 Glasmio 0.1.8 及 Compose，API 33 及以上启用液态玻璃。为旧系统保留兼容构建，低内存与省电模式降级。处理搜索、弹窗、重复操作和日志反馈。
- [x] 开机动画改为独立准备超时和按剩余片长计算的播放超时，失焦、画中画及 Surface 重建暂停续播，退出释放，保留点按跳过。FFmpeg 的 22 个采样均识别 394×854 中有效画面为 394×658，去除上下各 98 像素黑边，手机竖屏铺满、宽窗口两侧补黑。实际播放仍需在真机复核。
- [ ] 真机反馈 27.2.1（24B156）升级 27.3.1 时在 dyld_shared_cache_arm64e.01 失败，旧版 QuartzCore 地址 0x184301bb4 处指令不匹配。不得跳过校验或覆盖用户卷，先核对目标机型与构建适配情况。
- [x] 复查 Eason206 的 e0f5317a 与 v0.12.0-zircon-tile。Tile、蓝牙、麦克风、Siri 服务和相机缓存更新已有对应实现。保留 Plus 较新的 GPU RPC 和分块缓存，未默认开启会影响触摸的核心绑定。参考 zircon 实测镜头参数，复现并修正主摄误判长焦、微距抢占 1×，限制辅助镜头探测等待总预算并隔离受限传感器。重新执行 test_camera_link.py 两项通过。对方固件工具也只适配 24B156。
- [x] Apple 官方 24C101 SystemOS 组件的分段下载、ZIP CRC 和目录可读性校验通过，仅在临时工作区用于适配检查。整机兼容性仍待验证。
- [x] 第一阶段 UI 已改用 Glasmio 0.1.8 四模块和 glasmio-core。共用 SettingsPage、Guide 和 Overlay 模型，app/liquid 为默认 API 33 版，app/compat 由 -PlegacyUi=true 启用，最低 API 26。已接入主题、两级独立采样、分组列表、玻璃按钮、开关、滑块、折叠标题、三个标签、搜索、Toast、选择面板与确认窗口。原来的 Java Dialog 回调和嵌入 View 接口保留，长窗口可整体滚动。两个构建的 Kotlin 和 Java 均已通过，默认构建的重复类检查通过，待 Release 和真机验证。
- [x] 设置首页读取已安装版本，标签切换保存滚动状态，搜索索引和查询转到后台并支持重试。已分别核对 24B156 和 24C101 官方 SystemOS 组件的校验与主缓存 UUID，两者不同。下一步核对图形适配、日志状态和升级提示，不改动设备内的现有系统。

### 2026-12-31 双版本首装和启动修复

- [ ] 首次设置提供 iOS 27.2.1（24B156）和 27.3.1（24C101）两项。下载、断点、本地 IPSW 及安装按构建号隔离。已有系统从已安装版本启动，首装选择不更改系统，不降级或覆盖用户数据。
- [x] 后台读取日志预览和崩溃报告。ViewModel 保存本次读取进度，防止重复操作，失败提供重试，不把诊断内容持久化到界面状态。现代版已通过编译。
- [x] 从锁定源码重建 reims-vgpu、metal2vulkan、PanVK，按顺序重放 70、123、6 个补丁。GPU 主机测试 36 项、Java 驱动测试、18 个 SPIR-V 验证以及 ABI、16 KB 对齐和许可证检查通过。实机显色和流畅度待测。
- [x] 复测固件适配候选。在临时工作区对 Apple 两版 SystemOS 的独立副本运行 cache 和 cache -patch-only。24C101 处理 87 个文件，24B156 处理 82 个文件，三摄、单摄、恢复三摄、无配置切换通过。旧表 75 个适配点输出逐项一致。上一版 2437 在 24C101 有已知安装故障，勿用于升级验证。
- [ ] 验证完整安装、重试、升级后启动与恢复原系统。保留用户手机原系统，测试仅用独立目录。
- [x] 固件工具支持 -build 24B156 或 24C101，按机型、版本、缓存 UUID 核对后准备系统。新版 QuartzCore 的两个软件合成入口只写入 CPU 覆盖文件，启动端按缓存识别，音频和触觉的 22 个时钟位置已逐库核对。覆盖文件分别含 45、7、7 个字，低于内核单文件 64 字的限制。加入目标隔离、缺失映射、降级拒绝和覆盖文件检查。
- [x] ARM64 Android 内核和显示模块重新编译通过，Go 测试和 vet 通过。容器内跳过依赖 Linux 符号链接的两项测试，留待独立 Linux 环境复测。
- [x] GitHub 复查 Plus 主线仍为 9d19ab58。合入 tiann/main 至 9c380aa6（39 个提交）。保留 Plus Android DNS，合入上游可选 IPv4 DNS 桥、主屏触摸加速开关（默认关闭）、控制台不可用时的启动兼容、显示重发和文件名匹配。合并相机握手单线程发送与 Plus 会话复用，保留阿拉伯语、土耳其语翻译和 Plus 说明。Unicode 许可写入 APK 声明。
- [x] 独立 Linux 虚拟机已通过新旧固件隔离、数据卷以及两项依赖符号链接的补测。接下来重建本轮合并涉及的组件。
- [x] Android 已接入两个 iPhone 版本的首次设置、独立下载目录、版本校验、进度和安装重试。已有系统启动、App Cryptex 补齐和安装清理均按实际安装版本选择。独立的升级目标仍为 24C101。
- [x] 新增「分组列表」「设备卡片」两种布局。首次设置和设置 → 显示与图形可切换。在 Android 13 及以上可开关液态玻璃、调节强度。默认包最低为 Android 12，自动关闭折射，API 26 兼容包继续使用同一套布局。完整依赖、主题和页面位置见 [界面构建记录](docs/plus-appearance.md)。
- [x] 上游相机扩展与变焦插件重新编译，确认 arm64e 和长焦路径。现代界面和双版本正常编译。Java 固件发布和 GuestFiles 进程清理回归通过。
- [ ] 在隔离虚拟机完成 24C101 全量安装、启动与真实数据卷验证。此轮只在独立目录使用 Apple 官方镜像，用户的安装目录不参与测试。
- [x] 移植 [OpenDroid](https://github.com/Awdndczs/OpenDroid/tree/d39603c575583075abd9b85eb4536cf1aef20270) 的六款 iPhone 机型目录。iPhone 14 保留 files/ 和旧偏好，14 Plus 在 files/p148/，按机型分隔麦克风授权、共享文件夹、下载和数据卷。固件工具按机型、构建号、设备树及实际缓存 UUID 校验。详细证据和可用范围见 [iPhone 机型](docs/phone-profiles.md)。
- [x] 14 Plus 的 24B156、24C101 官方镜像已分别读取设备树、系统版本、launchd 目录项、共享缓存目录并核对布局。主机测试验证机型切换、持久化和错误拒绝，Go 测试和 vet 通过。依赖原生符号链接的两项测试在独立 ARM64 Linux 补测通过，同一环境复测合成数据卷的同机型迁移、升级、回滚和跨机型拒绝。
- [ ] 接入初始化及设置界面后，在独立测试环境完成 14 Plus 两版本的整机安装、启动与触控验证。13 Pro Max、SE 3、14 Pro 和 14 Pro Max 的系统库布局不同，保留兼容说明，未开放安装。
- [x] 已合入 OpenDroid 参考配置 4a86ae96。首次设置和设备页可在 iPhone 14、iPhone 14 Plus、iPhone 13 Pro Max、iPhone SE 第三代、iPhone 14 Pro、iPhone 14 Pro Max 之间切换，各型号分别保存下载、系统、数据、共享目录授权和麦克风设置。六款均支持 iOS 27.2.1（24B156）与 27.3.1（24C101），设备切换后日志预览、归档和维护结果按实际型号匹配。
- [x] 完整的 iPhone 14 官方 24C101 固件在 ARM64 隔离目录安装成功，SystemOS、AppOS、设备树、注册表与数据卷准备完成。系统启动后输出 780×1688 的初始设置界面帧。独立虚拟机完成镜像挂载和解包交叉检查，完整安装结论来自 ARM64 工作区。显卡路径、触摸和相机尚待真机。
- [x] 机型隔离、媒体镜头、前端状态、固件发布、后台清理和用户数据回归测试已运行。将通过原项目签名打包 Android 12 及以上版本与 API 26 兼容版本。24B156 实际安装与迁移正在复测。

### 2027-01-01 默认保留 27.2.1，27.3.1 改为设置内可选升级

- 启动不再因已安装版本较旧而跳转维护页或弹出升级确认（`SystemMaintenance.redirect` 仅在已有维护任务运行时恢复页面；`MaintenanceActivity` 不再自动 `update()`）。
- 首次安装即使残留 27.3 下载目录，默认仍选择 27.2.1（`Device.downloadFirmware`）；设置中仍可选择并升级 27.3.1。
- 维护页与升级/版本选择对话框新增提示：27.3.1 部分功能尚未与 27.2.1 对齐，可能出现字体缺失、应用空白或主屏异常，非必要继续使用 27.2.1；已升级可在下方“切换系统及对应的数据”回退。首次设置页版本说明同步提示。

### 2026-12-31 27.3.1 首启卡死与指纹开关

- [x] 日志根因：iOS 27.3.1（24C101）首启时 `com.apple.datamigrator`（pid 71）崩溃，`reason "unsupported screen class"`、`exception 0xbadedbad`。ProgressUI 按 MobileGestalt `main-screen-class` 选不到启动图形，迁移结果写为失败，SpringBoard 停在迁移阶段，`home_ready_ms` 为空。用户手机 `--phone-display` 生成的像素面板不在 iPhone 屏幕表中，且 MobileGestalt 选屏幕类依赖准确的面板尺寸与 ppi。
- [x] `tools/fwprep/island.go`：`island` 子命令新增 `-island` 与 `-screen-class`，写入 MobileGestalt `CacheExtra["fdh+s6j3VijuyrK7xLjd7g"]`（动态岛 36、刘海 18），并在数据卷 `/private/var/root/Library/Caches/com.idroid.screen-class` 留标记；仅动态岛模式写 island artwork 与 capability。`island_test.go` 覆盖两种模式、无缓存和损坏缓存。
- [x] 客体守护进程：`GuestMobileGestaltCache` 启动后后台读取标记，等 MobileGestalt cache 生成后原子写入 `main-screen-class` 并 `markRestartPending()`；`GuestMobileGestaltAnswers` 负责读写该键，`LogicTests` 增加序列化与保留其它键的断言。
- [x] `GuestFiles` 每次安装按机型与动态岛模式调用 `libfwprep.so island -island=... -screen-class=...`；`Kernel` 的启动与恢复分支都传入动态岛开关，手机以外保持关闭。
- [x] `kernel/identity.cpp`：`panel_ppi_for` 为真实 iPhone 面板（1080×2340@476、1125×2436@458、1170×2532@460 等）保留正确密度，其它尺寸仍按宽度线性缩放；`display-mode` 标记含 `touch-id` 状态，切换时使旧 MobileGestalt cache 失效。`identitytest` 增加 1080×2340 的 476 ppi 断言。
- [x] `kernel/proc.cpp`：首启空闲进程回收的启动宽限由 60 秒延长到 180 秒（`swap_policy_active`），非低内存设备的 `fg_daemon_pressure` 收紧为 `swap_used_pct >= 45` 且可用内存低于 28% 且存活进程超过 140，减少首启阶段大量守护进程被回收。`locktest` 增加策略断言，需 ARM64 Linux 运行。
- [x] 指纹：Android 侧新增 `BiometricLink.java`、`HardwarePage.kt` 开关与提示、`SwitchItem.enabled` 及两套界面实现的灰色不可点样式，`AndroidManifest.xml` 声明 `USE_BIOMETRIC` 与旧版 `USE_FINGERPRINT`。开关仅在手机、指纹可用时显示可点击；无传感器、未录入或平台不支持为灰色，开启需通过 Android 系统权限与指纹验证，状态按机型隔离保存。可用时 `Kernel` 才会向 ikernel 传 `--touch-id`。
- [x] 内核与客体：`--touch-id` 时 `kernel/iokit.cpp` 在 `/arm-io` 下发布带 `name` 的 `mesa` 节点（不发布 `pearl-sep`、不设 `mesaType=2`），使 MobileGestalt 的 `touch-id`（HasMesa）为真。该定制已于 2027-01-02 随 t78a6x 全部回退（见下方）。
- [x] 已验证：`tools/fwprep/with-apfs.sh test ./...` 全部通过；`tests/host/identitytest.cpp` 本地编译运行通过；`scripts/check-translations.py` 与 `tests/android/test_translations.py` 通过。
- [ ] 未验证：Kotlin/Java 编译、Swift 守护进程测试、ARM64 内核编译与 `locktest`、真机启动和指纹验证。本环境没有 Android SDK、Xcode 与 ARM64 交叉工具链。
- [ ] 遗留：首启时若守护进程在 MobileGestalt cache 生成前就超时退出，DataMigrator 仍可能写入失败迁移记录；`com.apple.migration.plist` 中已有的 `success=false` 不会因重新启动自动清除，需真机日志确认后决定在 fwprep 或守护进程清理该记录。iOS 端完整 Touch ID 解锁还需要 `libBKDM1` 与 `com.apple.biometrickitd.mesa.plist` 插件及真机验证，当前仅提供能力声明与 Android 系统指纹验证。

### 2026-12-31 GPU 驱动版本不匹配导致桌面图标斜切

- [x] 问题：0.14.1-2491 在 SM8750（Adreno 8xx）真机桌面上图标被斜切、标签错位，状态栏、小组件与 Dock 正常。
- [x] 根因：该包把按新 `gpu/sources.lock` 编译的 `libreims_vgpu.so`/`gpu-host`（reims-vgpu `54088c08`、metal2vulkan `9d1c797c`，12-29 同步）与从 12-18 旧包提取的 Turnip `libvulkan_freedreno.so`、`libidroid_vulkan.so` 混用。12-29/12-30 的 `tu-fix-rasterization-order-attachment-access-on-a7xx` 与 `tu-order-rasterization-order-reads-in-GMEM-on-a7xx` 修复的正是 a7xx/a8xx 在 `VK_EXT_rasterization_order_attachment_access` 下读取陈旧 attachment 数据造成的斜切图标与棋盘格损坏。
- [x] 修复：`scripts/gpu-sources.sh mesa libadrenotools` 拉取锁定源码与补丁；`PANVK=none scripts/build-gpu.sh driver` 重编 Turnip 与 shim/hooks（环境需 meson、flex、bison、glslang-tools、mako、pyyaml、packaging）；重新打包 0.14.1 (2492)。
- [x] 验证：APK 内 `libvulkan_freedreno.so`（8,536,384 字节，sha256 `a854dddf…`）与 `libidroid_vulkan.so`（sha256 `099b5efe…`）与新建产物一致；`apksigner` V3 证书指纹 `72d727d4…` 不变；`zipalign -P 16` 通过。
- [ ] 未验证：真机安装后的渲染与启动时长需用户确认。

### 2026-12-31 Plus 玻璃界面第二轮

- 基于本地 `d75f86af` 继续调整 Android 宿主界面。现有 Glasmio 0.1.8 的前景参数名为 `overlayContent`。现代版最低 API 33，兼容版最低 API 26，Android 12 仅模糊，更早系统纯色。保留用户的布局与深色模式偏好。按后续要求，浅色模式的 Android 窗口与两种布局统一为纯白。
- 已在隔离目录配置真实 Android 资源、Robolectric 4.18.1 和原生绘制。首轮设置页测试与现代版调试编译通过。软件 Canvas 无法正确复现图层采样，改用窗口 PixelCopy 核对。下一步复核纯白背景、页面转场、手势、对话框、状态恢复以及两个 Release。未对用户手机执行安装或系统操作。

### 2026-12-31 玻璃界面合并与主屏图标间距修复

- [x] 合并 `ai-sync/plus-glass-white`（`6121d608`，白玻璃主题、统一弹窗与设置分组、Glass 屏幕测试），`main` 快进到 `a7d38110`；合并后 `scripts/build-apk.sh` 通过（默认与兼容 flavour 均可编译），产物 `0.14.1 (2494)`。玻璃分支保留原有指纹开关与更新版本选择逻辑，未改动客体、内核与 GPU。
- [x] 真机截图（vivo V2463A，1080×2376@3，逻辑 360×792 pt）测量：桌面图标 56 pt、列间距 18.7 pt、行距 81.3 pt，标签紧贴下一行图标——这是 SpringBoard 给未知屏幕套用的 320×693 放大显示布局原样铺在 360×792 上的结果，`guest/panel/HomeLayout.m` 的按宽度插值没有生效。
- [x] 原因：`HomeLayout.m` 在加载时要求所有可选布局类/选择器与固定 type encoding 全部匹配（任一重命名即整体放弃挂钩）；依赖 `dlsym` 导出符号 `SBIconLocationRoot` 与 `SBHIconGridSizeClass*`；`layoutHere` 还要求 provider 的 `screenType` 等于改写后的类型。iOS 27.3.1 上这些条件任一不满足都会退回 stock 320×693 布局。
- [x] 修复：`installHomeLayout` 只要求两个 provider 方法存在且参数个数正确；每个待混合属性在运行时检查 getter/setter、返回值 type encoding 与对象是否存在，缺失的字段跳过而不影响其它字段；`SBIconLocationRoot` 与网格尺寸类常量在符号缺失时退回字符串常量；`layoutHere` 不再检查 `screenType`；相邻屏幕类型的两个配置取不到时扫描类型枚举寻找列表宽度跨过当前屏幕宽度的一对类型。用 clang 桩头文件做 `-fsyntax-only -Wall` 检查通过。
- [x] CI 用 `scripts/build-installer.sh` 重编 `idroid-status-bar.dylib`（`main` push run `52956446346`，`ios` job 工作区时间 19:37–19:44）：新 dylib sha256 `071621bc5eb39b34d48c10a4b457409b887458ea669c5b4df14b9eaedceacc35`（旧 `9930d606…`），arm64e，含 `layoutOptions` 等新代码。下载 `ios` 产物解压 `build/` 后重打 `0.14.1 (2495)`：122,572,075 字节，sha256 `14361df1d5fc691d20b8ed9e606d07ecfa2d1a9b6bf7398428f868a2cd6d79ae`；`apksigner` V3 证书 `72d727d4…`、`zipalign -P 16` 通过，APK 内 `assets/daemons/idroid-status-bar.dylib` 与 CI 产物哈希一致。
- [ ] 真机（vivo V2463A，360×792 pt）安装 2495 后确认主屏行距/图标间距；若仍为 56 pt 图标与 81.3 pt 行距，需要设备日志进一步确认 SpringBoardHome 在 iOS 27.3.1 的布局 provider 路径。

### 2026-12-31 引导环境安装失败（下载超时）与本地 Irisin 包安装

- 真机反馈：设置 → 引导环境 → 安装引导环境失败，弹窗 `Error Domain=NSURLErrorDomain Code=-1001 "The request timed out."`，URL 为 GitHub release 资源 `release-assets.githubusercontent.com/.../wiki.qaq.irisin_5.3.2_iphoneos-arm64e.deb`。说明 `api.github.com` 的 release 元数据已取到，但客体内 `GuestIrisinInstaller.fetch` 以 `timeoutIntervalForRequest=30`、`timeoutIntervalForResource=180`、总期限 190 s 下载 5.1 MB 的 deb 时超时；慢速或被干扰的国际网络下 30 s 拿不到首字节即失败。
- 客体（Swift）：`GuestIrisinInstaller+Release.swift` 把 `fetch` 拆成单次 `fetchOnce` 与 3 次尝试的重试循环（间隔 3 s、8 s；`GuestAPIError` 的 HTTP 拒绝不重试，网络/超时类错误重试；重试时通过 progress 的 `detail` 显示 "Download attempt 2 of 3…"）；单次超时放宽为请求 90 s、资源 300 s、总期限 310 s，超时抛 `URLError(.timedOut)`。`releaseAsset()` 的元数据请求同样走这套重试。需 Xcode（CI `ios` 任务）重编 `idroid-daemon`。
- Android：`DaemonClient.INSTALL_TIMEOUT_MS` 300 s → 1200 s（覆盖客体重试），`PackagesPage` 安装区新增“从文件安装…”：系统文件选择器选中本地 Irisin `.deb`（≤64 MiB）后复制到客体内 `/var/root/Library/Caches/vphoned-irisin-<大写 UUID>.deb`（`home/root/var/root/Library/Caches`），以 `bootstrap.install` 的 `package_path` 本地路径安装（客体 `copyLocalPackage` 校验前缀/大小/后缀后消费并删除）；失败时清理残留。新增字符串 `settings_bootstrap_local_install`/`_unavailable`/`_invalid`/`_too_large`（默认 + 中文），`SettingsActivity.onActivityResult` 转发 `PackagesPage.picked`。
- 验证：`check-translations.py` 通过（values-zh 882/882）；Android 侧 `0.14.1 (2496)` 预构建 `BUILD SUCCESSFUL`；Swift 改动待 CI `ios` 重编（缓存 key 随 `guest/` 变化）。
- [x] 0.14.1 (2496) 已交付：CI `ios`（run `52960254544`）重编 `idroid-daemon`（sha256 `0fe31a5a…`，含 `Download attempt `），重打 2496（122,566,078 字节，sha256 `e0a4bf06…`）；`apksigner` V3 `72d727d4…`、`zipalign -P 16` 通过，APK 内 daemon 与 status-bar 插件哈希均与 CI 产物一致。
- [ ] 待真机验证：引导环境安装（重试提示与“从文件安装…”）与主屏间距。

### 2026-12-31 引导环境安装失败于 launchd 147（iOS 27.3 system-job-bootstrap 权限）

- 真机（RootHide 布局，本地 arm64e 包）安装弹窗：`launchd rejected 1 path(s): ["/var/containers/Bundle/Application/.jbroot-000114514191980C/Library/LaunchDaemons/wiki.qaq.irisind.plist"] { code = 147; message = "The specified service did not ship in the requestor's bundle"; }`。这是 `performInstall` 中 `loadServices([installedPlist.path], load: true, override: false)` 抛出的错误：`IcliKit` 以 `DomainCaller` 向 launchd 发送 legacy-load（RoutineLoad 800）。原因是 iOS 27.3 的 launchd 要求发起 system 域 bootstrap 的 root 调用者持有 `com.apple.private.xpc.launchd.system-job-bootstrap`，否则返回 147（见 vphone-cli PR #1338 的记录，其 `VPhoneDaemon.entitlements` 也加了同一键）。
- 修复：`guest/daemon/Configuration/VPhoneDaemon.entitlements` 增加 `com.apple.private.xpc.launchd.system-job-bootstrap = true`。`scripts/build-daemon.sh` 用该文件给 iOS/tvOS 的 `idroid-daemon` 重签，随 APK 内置；改动 `guest/` 会使 CI 的 `ios` 缓存失效重编。
- 注意：Irisin 安装完成后，其包脚本调用的 bootstrap `launchctl` 自身没有该 entitlement；若后续安装包时 `launchctl` 仍报 147，需要另行给 bootstrap 的 `launchctl` 加签（属 Irisin/引导环境包内文件，不在本仓库构建范围）。本次先修复引导环境安装本身。
- [x] 0.14.1 (2497) 已交付：CI `ios`（run `52967052328`）按新 entitlement 重签 `idroid-daemon`（sha256 `e89177…`，含 `com.apple.private.xpc.launchd.system-job-bootstrap`），APK sha256 `a5c03b9b…`；`apksigner` V3 `72d727d4…`、`zipalign -P 16` 通过。待真机用 2497 + 本地 arm64e deb 重试引导环境安装。

### 2026-12-31 App Store 登录无反应：商店登录组件未随 APK 打包

- 真机日志（`guest-store-path.txt`）显示 `usr/libexec/idroid-anisetted`、`idroid-storehooks.dylib`、`idroid-fphooks.dylib`、`idroid-fpdec`、`idroid-ldid` 与 `/private/var/idroid/sapd/anisette_url.txt` 全部 `missing`；`guest-store-status.txt` 中 `dev.idroid.anisetted` 不存在。`GuestFiles.appStoreLogin()` 只在 APK 自带这五个 `assets/daemons/` 文件并已装入客体时才写标记，否则删除旧标记并关闭路径；`.github/workflows/apk.yml` 的 `ios` 任务从未调用 `scripts/build-anisette.sh` / `build-storehooks.sh` / `build-fpdec.sh`，所以 2491–2497 的 APK 都没有它们，App Store 登录（`Apple 账户登录…`）也就没有任何反应。
- 修复：CI `ios` 任务安装 `cmake`/`ninja`（缺时用 Homebrew），缓存 `build/anisette-deps/{arm64e,src}`，并编译 `guest-anisette`、`guest-storehooks`、`guest-fpdec` 三个目录，一并打进 `build/ios/ios.tar`；`ios-kept` 缓存键加入四个构建脚本与 `patches/apple-auth-store-v1-md.patch`（缓存失效重编）。顺带修复两处构建问题：MbedTLS 3.6.2 在 Xcode 27 clang 下的 `-Wunterminated-string-initialization`（`build-anisette-deps.sh` 加 `-Wno-error=unterminated-string-initialization`）；`build-anisette.sh` 在 CI 的 `build/anisette-deps/src/...` 布局下找不到 apple-auth/MbedTLS 头文件（恢复 `AA_SRC`/`MB_SRC` 回退）。
- 验证与交付：CI `main` push run `52983103379`（head `a5e50685`）`ios` 成功（约 8 分钟，含首次 MbedTLS/apple-auth 编译）；新产物 `idroid-anisetted`（sha256 `aaeae8f2…`）、`idroid-storehooks.dylib`（`35493da9…`）、`idroid-fphooks.dylib`（`c11c2eea…`）、`idroid-fpdec`（`1105fd46…`）、`idroid-ldid`（`b883261c…`）均为 arm64e Mach-O，APK 内哈希与 CI 产物一致。重打 `0.14.1 (2498)`：123,170,372 字节，sha256 `7d8bf277…`；`apksigner` V3 证书 `72d727d4…`、`zipalign -P 16` PASS。交付 `/workspace/iDroid-plus-0.14.1-2498-signed.apk`。待真机安装启动后确认 `guest-store-path.txt` 五项存在、`dev.idroid.anisetted` 作业出现，再试 App Store 登录与 iAuth 的“登录以下载…”。

### 2026-12-31 0.14.1 (2498) 真机无法开机与切换卡片布局闪退

- 真机日志（`idroid-logs-20261231-225150`）：`ikernel.log` 出现 76 次 `guest fault`（signal 11，栈在两个地址间交替，典型栈溢出/递归），集中在 `amsaccountsd`(31)、`amsengagementd`(15)、`accountsd`(14)、`appstored`(7)、`itunesstored`(6)、`akd`(3)，均带 `DYLD_INSERT_LIBRARIES=…:/usr/libexec/idroid-storehooks.dylib`；`fwprep` 耗时 3m45s（registry 3m15s），`home_ready_ms` 为空，系统起不来。2498 是第一个随 APK 打包商店注入库的版本，内核按 `/private/var/idroid/sapd/anisette_url.txt` 向这些常驻服务注入。
- 根因判断：`guest/storehooks/inject_store26.m` 的 `rw_resolve_mshook()` 通过 RootHide basebin 的 CydiaSubstrate 替身（ElleKit）取 `MSHookFunction`，用于 `install_fp_ipc_hooks`（`bootstrap_look_up*`/`xpc_connection_create_mach_service`）、`install_akd_kc_hooks`（`SecItemAdd/Update`）、`install_store_compat_mg_hooks`（`MGCopyAnswer` 等）。在 arm64e 短函数上做内联跳转时，原函数的 trampoline 可能跳回已被改写的入口，形成无限循环直至栈溢出；ObjC `method_setImplementation` 的 swizzle（`rw_hook_method`）不走这套机制。
- 修复（`98942834`）：
  - `inject_store26.m` 新增 `rw_inline_hooks_enabled()`，只有 `/private/var/idroid/sapd/inline_hooks.txt` 是普通文件时才启用内联 `MSHookFunction`（应用不会创建该文件），否则 `rw_resolve_mshook()` 直接返回 NULL；ObjC swizzle 与其余逻辑保持不变。需要诊断时可手工创建该文件作为开关。
  - `kernel/proc.cpp` 为商店注入加崩溃熔断：`kStorehookCrashes = 4`，`Proc::storehooks_injected` 标记进程加过 `idroid-storehooks.dylib`/`idroid-fphooks.dylib`，`on_exit` 遇 signal 4/5/6/10/11 时累计，`Table::storehook_crashes` 达 4 次后本次开机不再向任何进程注入商店钩子（`dev.idroid.anisetted` 注册与标记文件不受影响），避免常驻服务无限重启拖死开机。
  - 卡片布局闪退：安卓 logcat 20:12/22:26 均为 `IllegalArgumentException: Key MAIN was used multiple times`（`SaveableStateHolderImpl` ← `LiquidControlsKt` ← `DisposableEffectImpl.onRemembered`）。`SettingsActivity` 用 `states.SaveableStateProvider(selected.name)` 作键，而切换 `GROUPED`/`CARDS` 时 `Pages.MAIN` 的 pane index 改变，`AnimatedContent` 过渡期间新旧两个 pane 同时组合且共用键 `"MAIN"`；改为 `"${selected.name}@$index"`。
- 合并上游 `tiann/iDroid` `main`（基点 `666fa2a1` 一侧共 13 个提交，合并提交 `2d74c6e4`）：NDK r30（30.0.16248370）、内核 LSE atomics 重写（新增 `tools/fwprep/lse.go` 等，`phoneCachePatchVersion = "phone-16-plus1\n"` 同时保留本地的 FileProvider 补丁与摄像头/视频格式补丁）、GPU metal2vulkan 6 个新运行时补丁（与本地 Mali/G610 双平面采样补丁共存，已追加在 `series` 后）、FileProvider domain、浮动按钮、移除 accessibility service 等；冲突三处：`SetupActivity.kt`（保留 `oldProfile` 与上游 `startNext`）、`gpu/patches/metal2vulkan/series`、`tools/fwprep/cache.go`。`.github/workflows/apk.yml` 仅 NDK 版本随上游升级，我们的 anisette/storehooks/fpdec 构建步骤保留。
- 验证：本地安装 NDK `30.0.16248370` 后 `scripts/build.sh`（ikernel）与 `scripts/build-fwprep.sh host` 均编译通过；合并后需 CI `ios` 按新 `inject_store26.m` 重编 `idroid-storehooks.dylib`，再重编 GPU 与 APK 验证。
- 未合并：`origin/ai-sync/webpanel-perf-rust`（Rust 重写 `docker/web-panel.py`）仍在主线之外，与 APK 交付无关。

### 2026-12-31 0.14.1 (2499) 验证与交付

- CI `main` push run `52986594476`（head `1cdac941`）的 `ios` 因 hosted macOS runner 连续两次超时未分配被取消，Mac retry 自动重试至 attempt 3（15:41–15:54 UTC）成功，artifact `18341674112`；新 `idroid-storehooks.dylib` sha256 `d7236a01…`（含 `inline_hooks.txt` 标记路径）、`idroid-daemon` `f21da2b9…`（含上游 SwiftNIO 更新，保留 `Download attempt` 与 `system-job-bootstrap`）、`idroid-status-bar.dylib` 仍 `071621bc…`、其余商店组件哈希不变。
- 本地：NDK `30.0.16248370` 下 `scripts/build.sh`、`build-fwprep.sh android/host`、`scripts/gpu-sources.sh` + `build-gpu.sh lib host`（上游 6 个 metal2vulkan 补丁与本地 Mali 补丁叠加编译成功）、`tools/fwprep` Go 测试、`build-apk.sh` 全部通过；解压 CI `ios` 产物覆盖 `build/` 后打 `0.14.1 (2499)`：123,238,131 字节，sha256 `279573ca2d8a9a961e4e78cdb8563fea430e2284803dc60f9b26fb57ada5b641`；`apksigner` V3 `72d727d4…`、`zipalign -P 16` PASS；APK 内 7 个 `assets/daemons/` 组件与 CI 产物哈希一致，`libikernel.so` 含商店钩子熔断日志字符串，`libgpuhost.so`/`libreims_vgpu.so` 与 Metal bundle 为合并上游后的新构建。交付 `/workspace/iDroid-plus-0.14.1-2499-signed.apk` 与 `.sha256`。
- 待真机验证：开机成功率、布局切换不闪退、App Store 登录；若商店注入仍导致异常，内核最多 4 次崩溃后本 boot 停止注入；如需诊断内联钩子可创建 `/private/var/idroid/sapd/inline_hooks.txt`（不推荐日常使用）。
- 同步合并：并入最新综合同步分支 `ai-sync/rust-backend-perf`（`44626256`，无冲突）：含 `gpu/host/display_out.hpp` 的 `image_available()` 有界等待/归还最老帧修复（原为 ANR 时永久阻塞冻结画面）、`scripts/ai-sync-check.py`、站点 CI 构建修复与 Rust web panel 后端；重编 `gpu-host` 后最终 2499 为 123,238,131 字节，sha256 `279573ca2d8a9a961e4e78cdb8563fea430e2284803dc60f9b26fb57ada5b641`；`apksigner` V3 `72d727d4…`、`zipalign -P 16` PASS，APK 内 `libgpuhost.so` 与本地新构建一致。

### 2027-01-01 Touch ID 桥接开关统一与 iOS 27.3.1 补丁全面对齐

- 指纹：去掉 Mesa 插件默认关闭的第二个开关，Touch ID 主开关直接决定 `--touch-id`、`libBKDM1.dylib` 部署和 `biometrickitd -module 1` 作业，链路为 Android `BiometricPrompt` → `biometric.sock` → `/dev/annibale-fp` → `libBKDM1.dylib` → keybag `BioUnlocked`。
- 27.3.1 对齐：移除维护页/欢迎页/版本对话框的未对齐警告与降级提示；对照 27.2.1 补齐 27.3.1 的 FileProviderDaemon `shouldDisconnectWithStartupError` 补丁（`0x1DA759954`，sum 同 24B156），其余补丁逐项对应，PosterBoard 缺失 contentsURL 的 3 条在 27.3 系统已修复不再需要；缓存补丁版本升 `phone-17-plus1`。
- 验证：新增 env-gated 真缓存审计测试 `tools/fwprep/cache_audit_test.go`；24B156 iPhone14,7 缓存 55/55 通过、24C101 iPhone14,7 缓存 52/52 通过，相机 7 组 inventory 变体双向全过；`tools/fwprep` 全量 `go test` 通过。尚无真机验证与 APK 构建。

### 2027-01-02 0.15.2-Glass-2757：锁屏密码、Touch ID 与 Apple ID 登录

- [x] 从 origin/main `a8fd6b9b` 合入最新锁屏与账号修复后，在 `local/plus-2757` 上产出 `0.15.2-Glass-2757`（versionCode 2757，148,507,280 B，sha256 `80fab3e477d7b401cc9c542beb51bedb01371daec3a034addf8ccb0e74c32766`）；已复制到 `/mnt/data` 与 `/sdcard/Download/DSH-Go/` 并附 `.sha256`。
- [x] 内核 AKS（`ad9682fa` 合入）：selector 3/31/43 等 32 KiB 输出缓冲按 OOL 回复实际长度写回（`aks_reply`）；selector 2/4/5/6/105 不再提前返回而使 libaks 收不到句柄；selector 9/12/15/42 的 ACM/BioUnlocked 校验与解锁在同一锁内消费；ref_key 失败以普通级别记录 op/status/长度（不含密钥，`e56fe844`）。
- [x] Android Touch ID（`ad9682fa`/`08b912f4`）：改回单一开关、默认关闭；开启需一次 Android 指纹验证，同时写入 `guestTouchId`/`guestTouchIdExplicit`/`guestTouchIdMesa` 并联动 `--touch-id`、`/arm-io/mesa`、`libBKDM1.dylib` 与 `biometrickitd.mesa` 作业；旧版只开主开关的设备需重新确认一次。`BiometricLinkTest` 在 Java 21 下通过；`docs/touch-id.md` 已同步（该文档随 t78a6x 删除）。
- [x] 商店登录链：`GuestFiles.appStoreLogin` 在缓存安装缺件时强制重拷一次；`LogShare` 用 canonical root/`guestRegular` 判断客体文件，修正 2756 的 `/data/user/0`→`/data/data` 导致五件商店组件“missing”的误报，并导出 `guest-anisetted.log`/`guest-akd-gsa-diag.log`。2757 的 guest 组件来自 CI `feae14c1`（anisetted `a59e286f…`、storehooks `9189ba0c…`、touchid `341912d1…`），已覆盖 2756 缺少的 `a87600c9`（sapd 预热 503 重试）与 `a2139f60`（Store AMD control identity）。
- [x] 验证：iokittest 的 AKS OOL、selector 9/12/15/42/31、BioUnlocked、xART、ACM 与 taskporttest 全过；仅余 8 条日志捕获失败，是本机 proot 禁止 `dup2(fd,1000)` 的环境限制；akstest/acmtest/septest/biometrictest 全过；2757 构建 EXIT=0，签名 V3 `72:D7:27:…:30:A7`、`zipalign -P 16`，包内 `libikernel.so` 新 AKS 标记、`libsapd.so`+`assets/sapd`、五件商店组件、`assets/touchid/libBKDM1.dylib`、`assets/gpu-vision/tiles.dylib` 均已核对。
- [ ] 真机四项回归待做：设密→锁屏→密码解锁→读账号；开 Touch ID→重启→锁屏→指纹解锁→读账号；重启后未解锁前读账号（预期 -25291）→解锁后恢复；失败立刻导出日志并在 `ikernel.log` 搜 `AppleKeyStore ref_key`。-25291 已定位为 securityd 把 AKS class 12（akpu）在无密码/锁定/BioUnlocked 时的失败映射为 `errSecNotAvailable`，不是类密钥 selector 缺失；密码与 keybag 修复到位后应消失。
- 远端写入仍缺认证，未推送；APK 仅本地交付。Touch ID 默认关闭是为避开 27.2.1 上 K90/23G90 插件曾引发字体消失/白屏的风险，已保留一键关闭路径。
- 版本号调整：用户要求改为 2769，已用同一源码 HEAD `a73bf028` 重打 `0.15.2-Glass-2769`（versionCode 2769，148,507,294 B，sha256 `9ded9832f6a9d553e7238cdec6359f20e5a41e19049764fa4e2b0566a0cba912`），签名 V3 `72:D7:27:…`、`zipalign -P 16`、包内组件均与 2757 一致；已交付 `/mnt/data/iDroid-plus-0.15.2-Glass-2769.apk`、`/sdcard/Download/DSH-Go/` 与 `/sdcard/Download/`。本机 NDK r27 的 clang 不能编译 arm64e Mach-O，用临时 `MACHO_BIN=/tmp/macho-bin-2769`（clang-20/ld64.lld-20）打包，临时脚本用后已删除。
- 2769 真机反馈与 2770 回归修复（2027-01-02 19:15）：用户反馈密码/Apple ID 仍未好且 GPU 出错，锁屏缺时钟。18:50 日志显示 2769 的 Android GPU 主机/驱动库误用了主工作树 12-19/20 的旧件（libreims_vgpu 22,643,472 / libgpuhost 703,328 / libidroid_vulkan 331,680 等），而 2756 是合并上游后的新件（28,408,200 / 636,200 / 192,416 等）；gpu-host.log 因之出现 `calliope_star_vsh/fsh` 被拒（Format/NotImplemented）与 DualSourceBlending 被拒。已从 2756 产物恢复 10 个 GPU 主机/驱动库到 build/gpu 并重打 `0.15.2-Glass-2770`（151,422,690 B，sha256 `9f14c9e59dbe7cf056fa9f34e29a0de8bc8581ae864973afddb523e80a14483e`，revision `f1859703`），包内 GPU 件与 2756 逐字节一致，其余关键组件与 2769 一致，签名与 `zipalign -P 16` 通过；已交付 `/mnt/data`、`/sdcard/Download/DSH-Go/`、`/sdcard/Download/`，2769 移入 `DSH-Go/superseded-2769/`。
- [ ] 2769 日志显示 Apple ID 仍失败的直接嫌疑：storehooks 注入的 accountsd/amsaccountsd/akd/amsengagementd/appstored/itunesstored/storekitd/jetpackassetd 反复 SIGBUS 递归崩溃（栈在两地址间交替），触发熔断 16/16；2756 的 13:03 日志无此崩溃。新 storehooks（feae14c1）相对 2756（398c42c4）仅多 `d9ce2b79` 的 AKAuth 诊断写入与 `a87600c9` 的 sapd 503 重试（8×750ms→20×1000ms）。另有 12 次 `ref_key oskgp -> 0xe00002c7`（oskgp 不在 ref_key 操作表），且本 boot 无 `AKS change_secret`，设密请求未进内核（疑被 GPU 渲染坏挡住）。分工：莲子查 storehooks 崩溃、茶冻查 oskgp、豆沙配合账号链路、梅子符号化崩溃栈、糯米验证 GPU、话梅设备复现；2770 只修 GPU，Apple ID/密码待续。
- 2771 A/B 合并包（2027-01-02 20:23）：在 2770 基础上仅把 `assets/daemons/idroid-storehooks.dylib` 换回 2756 旧件（612,928 B，sha256 `3cc405f9441239cab501edf1e055d571881fa4a4f44ec949fe7b536c1d6016a4`，uuid 34F0C4CA），用于验证 2769/2770 的 storehooks 崩溃是否来自 feae14c1 新件（`d9ce2b79` AKAuth 诊断 + `a87600c9` sapd 20s 重试）。其余关键项与 2770 逐字节相同（GPU 10 件、libikernel、libsapd、新 anisetted a59e286f…、商店五件、libBKDM1）；151,422,315 B，sha256 `ba5505abbcfa04e7204d5cdf413e3dcafacc1ca30b49a036330d3b710f72321a`，versionCode 2771，revision `f743c6fd`；V3 签名 `72:D7:27:…`、`zipalign -P 16`、`scripts/check-plus-apk.py` 通过。已交付 `/mnt/data`、`/sdcard/Download/DSH-Go/`、`/sdcard/Download/`；2770 移入 `DSH-Go/superseded-2770/`。待真机：装 2771 看 Apple ID 崩溃是否消失、GPU 锁屏是否恢复、设密是否走到 AKS；若 Apple ID 仍报「无法联系服务器」，可能是失去 `a87600c9` 的 sapd 20s 重试或 `ref_key oskgp` 仍未实现（次级阻塞，尚未改内核）。

### 2027-01-02 0.15.2-Glass-2772：先删除 Apple ID 路径、保留液态玻璃的稳定版

- [x] 按用户"先删除后移植"完成 Apple ID 路径删除：app（`8203077c`）、guest（`cd252a19`）、构建/CI/文档（`e409c03e`）、内核 storehooks/fphooks 注入与 `dev.idroid.anisetted` 作业（`9fb1800e`）；随后 vendor 上游 tiann/iauth v0.9.0 源与 NAC 守护进程到 `guest/appleauth/`（`aa55341c`、`aa178c44`），供逐步移植。
- [x] Siri AI（`hotd0g` 参考、App 端、不逃逸）：`taw5g8` app 侧开关/软件页独立分区/销售地区预设/说明限制与 fwprep `disableSiriAI` 完成（`84ad32a5`），`-siri-ai yes|no` 门控补齐（`a78aa053`）。
- [x] 安卓指纹 UI 回退上游（`4d4cc636`）：删除 `BiometricLink/BiometricHost/biometric.xml/BiometricLinkTest`，移除 `GuestFiles` 的 touch-id 标记拷贝、`BootedSettings` 的 `touch_id`、`Kernel` 的 `--touch-id`、`HardwarePage` 的 Touch ID 分区/权限流、`MainActivity` 接线与字符串；默认/兼容 UI 均编译通过，`test_guest_files_cleanup.py` 与翻译检查通过。
- [x] 构建：用户明确取消瘦身、保留液态玻璃 UI，使用默认 `app/liquid` 构建；从 HEAD `aa178c44` 重建 ikernel 与 Android fwprep；临时脚本仅覆盖 `MACHO_BIN=/tmp/macho-bin-2769`。产物 `0.15.2-Glass-2772`（versionCode 2772，127,575,573 B，sha256 `bc212dd06c3ca2e795975f97ee1fc802e907cfeecdafb8df3223b2a78910870f`），V3 签名 `72:D7:27:…`、`zipalign -P 16`、`check-plus-apk.py --previous 2771` 通过；`assets/glasmio` 75 件保留，无 SAP/Apple ID 组件；已交付 `/mnt/data`、`/sdcard/Download/`、`DSH-Go/`，2771 移入 `superseded-2771/`。体积较 2771 少约 24MB 来自 Apple ID 组件/资源删除，不是瘦身计划。
- [ ] 未决：指纹密码的内核/客体/fwprep 回退（t78a6x）进行中；iAuth 源已 vendor 但尚未打进 APK（t09phr/td4g72 进行中）；6 机型 3 系统（t7mmtu）进行中；t1gk5v 的 app 侧已完成、任务板归属待改派。未真机验证 2772。

### 2027-01-02 指纹密码照上游（t78a6x）

- [x] 按用户要求把指纹/密码逻辑直接照搬上游 tiann/iDroid（上游无软件 SEP、无密码/生物识别策略）：删除 `kernel/sep.h`、`kernel/aks_ec.h`、`kernel/biometric.h`、`guest/touchid/`、`scripts/build-touchid.sh`、`docs/touch-id.md`、`tests/host/septest.cpp`、`tests/host/biometrictest.cpp`。
- [x] `kernel/aks.h`、`kernel/acm.h`、`tests/host/akstest.cpp`、`tests/host/acmtest.cpp`、`tests/host/iokittest.cpp` 恢复为上游版本；`kernel/iokit.cpp` 的 AKS/ACM 分支恢复上游实现，删除软件 SEP/keybag/BioUnlocked/mesa 节点与 keybag watcher；`kernel/iokit.h`、`kernel/bsd.cpp`（`/dev/annibale-fp` 驱动）、`kernel/identity.*`、`kernel/main.cpp`（`--touch-id`）移除指纹参数与钩子。
- [x] `tools/fwprep/launchd.go`/`launchd_test.go` 删除 Touch ID 标记、`com.apple.biometrickitd.mesa` 作业与 mesa 测试；`ownJobsStampVersion` 升为 `own-v9`；`scripts/test-host.sh`、`scripts/build-apk.sh`、`.github/workflows/apk.yml`、`docs/README.md` 移除 septest/biometrictest/touchid 资源引用。保留 Siri AI、iOS 18 六机型与 iAuth 等非指纹改动。
- [ ] 本机无 NDK：host 测试用 g++ 单独编译验证；真机未验证。上游与 fork 的差异清单见提交信息与本条目。
