# iPhone 机型与固件

机型目录参考 [OpenDroid 的 Device.java](https://github.com/Awdndczs/OpenDroid/blob/d39603c575583075abd9b85eb4536cf1aef20270/app/src/dev/idroid/panel/Device.java) 及其 [机型测试记录](https://github.com/Awdndczs/OpenDroid/blob/d39603c575583075abd9b85eb4536cf1aef20270/app/src/main/kotlin/dev/idroid/panel/HomeActivity.kt)，许可为 GPL-3.0-or-later。这里使用固定的机型和固件清单。每个组合均须在 fwprep 中登记。显示参数是机型原始屏幕尺寸，实际渲染仍按宿主显示设置调整。

| 机型 | 标识 | 18.6.2 / 22G100（实验） | 27.2.1 / 24B156 | 27.3.1 / 24C101 |
| --- | --- | --- | --- | --- |
| iPhone 14 | iPhone14,7 | 沿用分支数据 | 保留原配置 | 保留原配置 |
| iPhone 14 Plus | iPhone14,8 | 已适配 | 已核对组件及布局 | 已核对组件及布局 |
| iPhone 13 Pro Max | iPhone14,3 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |
| iPhone SE 第三代 | iPhone14,6 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |
| iPhone 14 Pro | iPhone15,2 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |
| iPhone 14 Pro Max | iPhone15,3 | 已适配并核对缓存 | 已适配并审计 | 已适配并审计 |

## 数据边界

iPhone 14 数据位置仍为 Android 私有目录的 files/root，14 Plus 为 files/p148/root，iPhone 13 Pro Max 为 files/p143/root，iPhone SE 第三代为 files/p146/root，iPhone 14 Pro 为 files/p152/root，iPhone 14 Pro Max 为 files/p153/root。机型选择只切换路径，保留每台手机自己的下载进度、系统和用户卷。删除或恢复系统时，应核对当前机型。首次安装版本独立选择，升级只面向同机型的 24C101；iOS 18.6.2（22G100）为实验性旧系统，只允许首次安装或额外系统槽安装，禁止以升级方式覆盖 27.x 根目录。数据卷备份需机型和构建号同时一致。旧 iPhone 14 安装可能缺少机型文件，其余已支持机型必须有正确的机型文件。

Android 文件夹和麦克风需要为新机型单独开启。切换应由 Kernel 的后台任务完成，先停机，再在启动锁与手表进程锁内发布选择。下载、安装、清理和维护期间拒绝切换。PhoneProfiles 单独读取选择，所有目录名固定，机型字符串不参与路径拼接。

## 验证记录

2026-12-31 按需读取 Apple CDN 官方恢复镜像的 ZIP 目录和 BuildManifest。14 Plus 的两个版本均核对 Customer Erase 组件、D28AP 设备树大小及 CRC、设备树机型、系统版本与 launchd 目录项。

使用共享缓存主目录对比同构建的 14 和 14 Plus。24B156 的 4766 个库起始地址与 81 个子缓存映射一致，24C101 的 4822 个地址与 86 个映射一致。两版各有三个子缓存 UUID 不同。fwprep 静态和相机适配位置分别共 75 和 72 处，另有每版 22 处音频时钟常量，均位于两机型 UUID 相同的子缓存内。程序仍校验实际主缓存 UUID 和每个适配位置，并将真实 UUID 写入 CPU 覆盖文件及相机状态。其余四款机型存在大量地址差异，禁止直接套用 14 的布局。


2026-12-31 为 iPhone 13 Pro Max（iPhone14,3）、iPhone SE 第三代（iPhone14,6）、iPhone 14 Pro（iPhone15,2）、iPhone 14 Pro Max（iPhone15,3）登记 27.2.1 / 24B156 与 27.3.1 / 24C101 两个版本的恢复镜像、App/OS/System 组件及设备树；四款机型各有两个不同的主共享缓存 UUID（共 8 个），均由 fwprep 校验后才允许安装或打补丁。

逐缓存审计四款机型 8 个真实主共享缓存及子缓存：静态补丁表沿用对应 27.2/27.3 布局，并按缓存重定位图标与海报快照中的字符串引用、按机型生成 SpringBoard 快照键槽地址、覆盖各站点源码哈希；iPhone SE 第三代两版的 H264SW 站点分别迁移到其自身缓存的有效代码位置。四款机型的 27.2/27.3 静态补丁、相机补丁清单在各自真实缓存上逐项匹配，未发现冲突或遗漏。touch-id 沿用 Android 系统指纹服务经接口转接的方案，指纹开关对全部 iPhone 机型生效。

以上检查未覆盖整机启动、显示、触控、相机和应用服务。新增机型开放前，先核对组件和布局，再用独立测试目录验证首次安装、失败重试、冷启动、数据保留、备份恢复和回滚。不要提交镜像、提取文件或用户数据。

2027-01-01 依照 `feature/ios18-multisystem` 方案为六款机型补齐 iOS 18.6.2（22G100）：Android 与 fwprep 均登记 Apple 官方恢复镜像、组件名、ZIP 尺寸与 CRC；`fwprep install -version 18.6.2` 与 `-build 22G100` 等价。六款机型的实际共享缓存 UUID 已分别核对：iPhone 14 / 14 Plus 共用 `e8c275c2b8ac307592b611fa15d0b5c3`，iPhone 13 Pro Max 为 `e62e079c8c2535b096f805ddbfee7e0e`，iPhone SE 第三代为 `938f9be94b9c3e9888f4e852c788361c`，iPhone 14 Pro / 14 Pro Max 共用 `f4396c5037793662affa0d6fa3e22fd5`。前四款与 14 / 14 Plus 的 QuartzCore 版布局相同，补丁位于 `0x18476B7C4` 与 `0x18488CFE4`；iPhone 15,2 / 15,3 的两个函数整体后移 `0x4000`，分别位于 `0x18476F7C4` 与 `0x184890FE4`，跳转目标为 `0x1849D31A0`。fwprep 按实际主缓存 UUID 选择对应补丁表，并在 `idroid-restore` 中保留 GPU 可恢复的原指令。

同时移植分支为 iOS 18 所需的 ikernel 兼容项：从 identity 的 `kern_version` 推导 `kern.osrelease`，让 `kern.grade_cputype` 在旧版 iOS 上可用；HID 报告在入队前转换为 iOS 18 的单一队头和 16.16 定点事件布局；补上 `IORegistryEntryPropertyKeys` 属性列表；IOSurface bulk attachments 按系统版本选择 0x30/0x74 布局与 0x90 设置请求；旧版系统不执行 27.x 的 Metal 合成器恢复。设备树补光服务额外提供 `current-for-max-backlight`、`current-for-mid-backlight`、`hardware-max-current-limit`，供 iOS 18 的 CoreBrightness 读取。

在项目根目录运行以下回归测试。涉及符号链接和目录交换的用例应在支持这些操作的 Linux 文件系统上执行。

```sh
python3 -m unittest discover -s tests/host -p test_phone_profiles.py
python3 -m unittest discover -s tests/host -p test_android_folder.py
tools/fwprep/with-apfs.sh test -count=1 ./...
tools/fwprep/with-apfs.sh vet ./...
```
