# iPhone 机型与固件

机型目录参考 [OpenDroid 的 Device.java](https://github.com/Awdndczs/OpenDroid/blob/d39603c575583075abd9b85eb4536cf1aef20270/app/src/dev/idroid/panel/Device.java) 及其 [机型测试记录](https://github.com/Awdndczs/OpenDroid/blob/d39603c575583075abd9b85eb4536cf1aef20270/app/src/main/kotlin/dev/idroid/panel/HomeActivity.kt)，许可为 GPL-3.0-or-later。这里使用固定的机型和固件清单。每个组合均须在 fwprep 中登记。显示参数是机型原始屏幕尺寸，实际渲染仍按宿主显示设置调整。

| 机型 | 标识 | 18.6.2 / 22G100（额外系统槽） | 27.2.1 / 24B156 | 27.3.1 / 24C101 |
| --- | --- | --- | --- | --- |
| iPhone 14 | iPhone14,7 | 实验支持，Apple CDN | 保留原配置 | 保留原配置 |
| iPhone 14 Plus | iPhone14,8 | 已适配 | 已核对组件及布局 | 已核对组件及布局 |
| iPhone 13 Pro Max | iPhone14,3 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |
| iPhone SE 第三代 | iPhone14,6 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |
| iPhone 14 Pro | iPhone15,2 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |
| iPhone 14 Pro Max | iPhone15,3 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |

## 数据边界

iPhone 14 数据位置仍为 Android 私有目录的 files/root，14 Plus 为 files/p148/root，iPhone 13 Pro Max 为 files/p143/root，iPhone SE 第三代为 files/p146/root，iPhone 14 Pro 为 files/p152/root，iPhone 14 Pro Max 为 files/p153/root。机型选择只切换路径，保留每台手机自己的下载进度、系统和用户卷。删除或恢复系统时，应核对当前机型。首次安装版本独立选择，升级只面向同机型的 24C101；iOS 18.6.2（22G100）为实验性旧系统，只允许首次安装或额外系统槽安装，禁止以升级方式覆盖 27.x 根目录。数据卷备份需机型和构建号同时一致。旧 iPhone 14 安装可能缺少机型文件，其余已支持机型必须有正确的机型文件。

Android 文件夹和麦克风需要为新机型单独开启。切换应由 Kernel 的后台任务完成，先停机，再在启动锁与手表进程锁内发布选择。下载、安装、清理和维护期间拒绝切换。PhoneProfiles 单独读取选择，所有目录名固定，机型字符串不参与路径拼接。

## 验证记录

2026-12-31 按需读取 Apple CDN 官方恢复镜像的 ZIP 目录和 BuildManifest。14 Plus 的两个版本均核对 Customer Erase 组件、D28AP 设备树大小及 CRC、设备树机型、系统版本与 launchd 目录项。2027-01-01 核对 18.6.2 / 22G100：iPhone 14 与 14 Plus 的 IPSW 中央目录、DeviceTree、OS/System/App cryptex 压缩大小与 CRC 均与 `fwprep` 和 App 固件表一致；14 Plus 的共享缓存 UUID 与 iPhone 14 相同（`e8c275c2b8ac307592b611fa15d0b5c3`），现有两个 QuartzCore 补丁在真实提取的 D28AP 缓存上校验并应用成功。

使用共享缓存主目录对比同构建的 14 和 14 Plus。24B156 的 4766 个库起始地址与 81 个子缓存映射一致，24C101 的 4822 个地址与 86 个映射一致。两版各有三个子缓存 UUID 不同。fwprep 静态和相机适配位置分别共 75 和 72 处，另有每版 22 处音频时钟常量，均位于两机型 UUID 相同的子缓存内。程序仍校验实际主缓存 UUID 和每个适配位置，并将真实 UUID 写入 CPU 覆盖文件及相机状态。其余四款机型存在大量地址差异，禁止直接套用 14 的布局。


2026-12-31 为 iPhone 13 Pro Max（iPhone14,3）、iPhone SE 第三代（iPhone14,6）、iPhone 14 Pro（iPhone15,2）、iPhone 14 Pro Max（iPhone15,3）登记 27.2.1 / 24B156 与 27.3.1 / 24C101 两个版本的恢复镜像、App/OS/System 组件及设备树；四款机型各有两个不同的主共享缓存 UUID（共 8 个），均由 fwprep 校验后才允许安装或打补丁。

逐缓存审计四款机型 8 个真实主共享缓存及子缓存：静态补丁表沿用对应 27.2/27.3 布局，并按缓存重定位图标与海报快照中的字符串引用、按机型生成 SpringBoard 快照键槽地址、覆盖各站点源码哈希；iPhone SE 第三代两版的 H264SW 站点分别迁移到其自身缓存的有效代码位置。四款机型的 27.2/27.3 静态补丁、相机补丁清单在各自真实缓存上逐项匹配，未发现冲突或遗漏。touch-id 沿用 Android 系统指纹服务经接口转接的方案，指纹开关对全部 iPhone 机型生效。

以上检查未覆盖整机启动、显示、触控、相机和应用服务。新增机型开放前，先核对组件和布局，再用独立测试目录验证首次安装、失败重试、冷启动、数据保留、备份恢复和回滚。不要提交镜像、提取文件或用户数据。

2027-01-01 依照 `feature/ios18-multisystem` 方案为六款机型补齐 iOS 18.6.2（22G100）：Android 与 fwprep 均登记 Apple 官方恢复镜像、组件名、ZIP 尺寸与 CRC；`fwprep install -version 18.6.2` 与 `-build 22G100` 等价。六款机型的实际共享缓存 UUID 已分别核对：iPhone 14 / 14 Plus 共用 `e8c275c2b8ac307592b611fa15d0b5c3`，iPhone 13 Pro Max 为 `e62e079c8c2535b096f805ddbfee7e0e`，iPhone SE 第三代为 `938f9be94b9c3e9888f4e852c788361c`，iPhone 14 Pro / 14 Pro Max 共用 `f4396c5037793662affa0d6fa3e22fd5`。前四款与 14 / 14 Plus 的 QuartzCore 版布局相同，补丁位于 `0x18476B7C4` 与 `0x18488CFE4`；iPhone 15,2 / 15,3 的两个函数整体后移 `0x4000`，分别位于 `0x18476F7C4` 与 `0x184890FE4`，跳转目标为 `0x1849D31A0`。fwprep 按实际主缓存 UUID 选择对应补丁表，并在 `idroid-restore` 中保留 GPU 可恢复的原指令。

应用侧也按分支方案加入多系统槽：原系统继续使用 `<手机目录>/root`，额外系统放在 `<手机目录>/systems/<build>/root`（例如 `p143/systems/22G100/root`），由 `phone-systems` 偏好记录当前槽与待安装槽。设置首页的“系统”一栏可列出已安装槽、从 Apple 下载或选择本地 IPSW 添加 iOS 18.6.2、查看进度/取消安装、在槽之间切换以及按槽删除；切换经 `Kernel.switchPhoneSystem` 先停止当前系统再重启进入目标槽，升级额外槽成功后目录会改名为新 build。主界面首次安装版本选择也提供 iOS 18.6.2 实验选项。系统更新只提供 27.3.1 作为升级目标，避免对 18.6.2 / 27.2.1 槽发起不受支持的升级。

同时移植分支为 iOS 18 所需的 ikernel 兼容项：从 identity 的 `kern_version` 推导 `kern.osrelease`，让 `kern.grade_cputype` 在旧版 iOS 上可用；HID 报告在入队前转换为 iOS 18 的单一队头和 16.16 定点事件布局；补上 `IORegistryEntryPropertyKeys` 属性列表；IOSurface bulk attachments 按系统版本选择 0x30/0x74 布局与 0x90 设置请求；旧版系统不执行 27.x 的 Metal 合成器恢复。设备树补光服务额外提供 `current-for-max-backlight`、`current-for-mid-backlight`、`hardware-max-current-limit`，供 iOS 18 的 CoreBrightness 读取。

2027-01-02 对照上游 `tiann/iDroid` main（`2b2bfecc`，修补 iOS 18.6.2 相机与 backboardd 崩溃）：为 iPhone 14 / 14 Plus 共用的 18.6.2 共享缓存（`e8c275c2b8ac307592b611fa15d0b5c3`）加入两个带 `withGPU` 标记的补丁——CoreBrightness 报告无背面光传感器（避免 backboardd 经相机守护进程的 XPC 崩溃，地址 `0x1BA699294`），CameraUI 将不可用的 GPU 二进制归档当空数组（避免相机启动崩溃，地址 `0x1E512DA30`）。两个补丁不写入 `idroid-restore`，在 GPU 启动时保留；该缓存使用独立补丁版本戳 `ios18-1`，已安装的 18.6.2 在下一次启动前补打，且不触发 iOS 27 根目录重新打补丁。iPhone 13 Pro Max、iPhone SE 第三代与 iPhone 15,2 / 15,3 的 18.6.2 缓存地址未核对，仍只保留已审计的 QuartzCore 一对补丁。验证：fwprep 的 iOS 18 缓存选择、`withGPU` 不入恢复文件和旧戳补打端到端测试通过；本机完整 fwprep 套件中 4 个依赖文件权限/符号链接的既有用例失败（改动前同样失败），`go vet` 通过。

在项目根目录运行以下回归测试。涉及符号链接和目录交换的用例应在支持这些操作的 Linux 文件系统上执行。

```sh
python3 -m unittest discover -s tests/host -p test_phone_profiles.py
python3 -m unittest discover -s tests/host -p test_android_folder.py
tools/fwprep/with-apfs.sh test -count=1 ./...
tools/fwprep/with-apfs.sh vet ./...
```

## 与上游官方 iOS 18 实现的对比（2027-01-01）

对照官方 `tiann/iDroid` 的 `main`（`416b5ad43`，v0.15.2），官方对 iOS 18.6.2 的支持由三个提交组成：`ca32bf599`（fwprep/kernel/gpu，先支持 iPhone14,7）、`505964b90`（应用把 iOS 18 作为独立 `Device.PHONE_18`，使用 `files/phone18`，并关闭 iOS 27 专属功能）、`141220f4f`（旧版 iOS 不预置 usermanagerd 的 personal persona）。差异如下：

- **设备与目录模型**：官方把 iOS 18 建成独立设备 `Device.PHONE_18`，只登记 iPhone14,7，固定 `files/phone18`；我们沿用 `feature/ios18-multisystem` 的“同一机型多系统槽”，六款机型的原系统留在 `<机型目录>/root`，iOS 18 等额外系统放在 `<机型目录>/systems/<build>/root`，由 `phone-systems` 偏好切换。两种方案不能直接合并设备枚举，但运行层补丁可以共用。
- **固件与缓存**：官方 fwprep 只加入 iPhone14,7 的 18.6.2 组件、共享缓存 UUID `e8c275…` 与一套 QuartzCore 地址；我们登记了六款机型的 Apple 官方恢复镜像、组件尺寸/CRC/共享缓存 UUID，并覆盖 A15 与 A16（`15,2`/`15,3` 整体 `+0x4000`）两套 QuartzCore 补丁布局。
- **已按官方补齐的运行兼容项**：GPU bundle 新增 `_MTLTensorDomain` 字符串补丁并移出 watch 兼容头（否则 iOS 18 dyld 拒绝整个 Metal bundle，表现为无 Metal）；`kernel/loader.cpp` 在 `--gpu-not backboardd` 下 iOS 18 改用 `idroid-restore`（否则应用拿不回 `CAMetalContextCreate`）；`kernel/iokit.cpp` 的 16.16 转换加入有限值与范围保护；`kernel/bsd_misc.cpp` 对旧版 iOS 不预置 personal persona（否则 containermanagerd 不认应用用户，应用拿不到 group containers）；`kernel/proc.cpp` 旧版 iOS 不注入仅适配 iOS 27 的 AirDrop 适配器；daemon 弱链接 `libswiftCompatibilitySpan` 并在构建脚本中拦截强引用；应用在 iOS 18 槽关闭蓝牙 transport、CarPlay、packages/tweaks 与仅 iOS 27 的显示尺寸/灵动岛选项，显示点强制回落到 iPhone 14 的 390×844；麦克风 FIFO 已按当前槽目录解析。
- **iOS 27 专属功能在旧槽的隔离**：应用在 iOS 18 槽不启用蓝牙 transport、CarPlay、packages/tweaks、灵动岛、手表伴侣、AirDrop 适配器与相机缓存补丁；`scripts/install-ipa.sh` 会读取 `phone-systems` 的当前槽并把 IPA 投递到对应 `systems/<build>/root/.../iDroidInbox`。
- **仍需按槽验证的差异**：官方在 iPhone14,7 上验证；我们的六机型 A15/A16 缓存布局、GPU 补丁和 iOS 18 系统槽尚未在真机逐台回归。
