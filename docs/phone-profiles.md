# iPhone 机型与固件

机型目录参考 [OpenDroid 的 Device.java](https://github.com/Awdndczs/OpenDroid/blob/d39603c575583075abd9b85eb4536cf1aef20270/app/src/dev/idroid/panel/Device.java) 及其 [机型测试记录](https://github.com/Awdndczs/OpenDroid/blob/d39603c575583075abd9b85eb4536cf1aef20270/app/src/main/kotlin/dev/idroid/panel/HomeActivity.kt)，许可为 GPL-3.0-or-later。这里使用固定的机型和固件清单。每个组合均须在 fwprep 中登记。显示参数是机型原始屏幕尺寸，实际渲染仍按宿主显示设置调整。

| 机型 | 标识 | 18.6.2 / 22G100 | 27.2.1 / 24B156 | 27.3.1 / 24C101 |
| --- | --- | --- | --- | --- |
| iPhone 14 | iPhone14,7 | 实验支持，Apple CDN | 保留原配置 | 保留原配置 |
| iPhone 14 Plus | iPhone14,8 | 实验支持，Apple CDN | 已核对组件及布局 | 已核对组件及布局 |
| iPhone 13 Pro Max | iPhone14,3 | 待适配 | 待适配 | 待适配 |
| iPhone SE 第三代 | iPhone14,6 | 待适配 | 待适配 | 待适配 |
| iPhone 14 Pro | iPhone15,2 | 待适配 | 待适配 | 待适配 |
| iPhone 14 Pro Max | iPhone15,3 | 待适配 | 待适配 | 待适配 |

## 数据边界

iPhone 14 数据位置仍为 Android 私有目录的 files/root，14 Plus 为 files/p148/root。机型选择只切换路径，保留每台手机自己的下载进度、系统和用户卷。删除或恢复系统时，应核对当前机型。首次安装版本独立选择，升级只面向同机型的 24C101。数据卷备份需机型和构建号同时一致。旧 iPhone 14 安装可能缺少机型文件，14 Plus 必须有正确的机型文件。

Android 文件夹和麦克风需要为新机型单独开启。切换应由 Kernel 的后台任务完成，先停机，再在启动锁与手表进程锁内发布选择。下载、安装、清理和维护期间拒绝切换。PhoneProfiles 单独读取选择，所有目录名固定，机型字符串不参与路径拼接。

## 验证记录

2026-12-31 按需读取 Apple CDN 官方恢复镜像的 ZIP 目录和 BuildManifest。14 Plus 的两个版本均核对 Customer Erase 组件、D28AP 设备树大小及 CRC、设备树机型、系统版本与 launchd 目录项。2027-01-01 核对 18.6.2 / 22G100：iPhone 14 与 14 Plus 的 IPSW 中央目录、DeviceTree、OS/System/App cryptex 压缩大小与 CRC 均与 `fwprep` 和 App 固件表一致；14 Plus 的共享缓存 UUID 与 iPhone 14 相同（`e8c275c2b8ac307592b611fa15d0b5c3`），现有两个 QuartzCore 补丁在真实提取的 D28AP 缓存上校验并应用成功。

使用共享缓存主目录对比同构建的 14 和 14 Plus。24B156 的 4766 个库起始地址与 81 个子缓存映射一致，24C101 的 4822 个地址与 86 个映射一致。两版各有三个子缓存 UUID 不同。fwprep 静态和相机适配位置分别共 75 和 72 处，另有每版 22 处音频时钟常量，均位于两机型 UUID 相同的子缓存内。程序仍校验实际主缓存 UUID 和每个适配位置，并将真实 UUID 写入 CPU 覆盖文件及相机状态。其余四款机型存在大量地址差异，禁止直接套用 14 的布局。

以上检查未覆盖整机启动、显示、触控、相机和应用服务。新增机型开放前，先核对组件和布局，再用独立测试目录验证首次安装、失败重试、冷启动、数据保留、备份恢复和回滚。不要提交镜像、提取文件或用户数据。

在项目根目录运行以下回归测试。涉及符号链接和目录交换的用例应在支持这些操作的 Linux 文件系统上执行。

```sh
python3 -m unittest discover -s tests/host -p test_phone_profiles.py
python3 -m unittest discover -s tests/host -p test_android_folder.py
tools/fwprep/with-apfs.sh test -count=1 ./...
tools/fwprep/with-apfs.sh vet ./...
```
