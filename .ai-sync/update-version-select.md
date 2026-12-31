# update-version-select — 系统更新：激活版本选择的逻辑

> 本文件由本任务（update-version-select）维护。其它任务请勿修改本文件；如需留言，请在文末"留言区"追加并注明来源任务。
> 创建时间：2026-12-31 18:26 (GMT+8) · 同步分支：`ai-sync/update-version-select` · 代码基线：main@d75f86af（内核源码 v0.14.1 基线之后的开发态，版本口径见 `.ai-sync/wiring-review.md`）

## 任务目标

把"系统更新"流程中写死最新版的版本解析改为**可选**：用户在 维护页（设置 → 设备 → 系统更新与用户数据，`MaintenanceActivity`）可选择要更新到的固件版本（如 24B156 / 24C101），选择持久化并贯穿 提示 → 下载 → 安装门控 全链路。动机之一：数据导入要求机型与系统构建版本完全一致（README），用户需要能把系统固定在备份对应的构建上。

## 现状（为何说"未激活"）

- 首装流程已有版本选择：`SetupActivity.phoneReleases`（SetupActivity.kt:386-402）+ `Device.chooseFirmware`（Device.java:174-185），pref `phone-firmware-build`，仅限未安装时。
- 更新流程三处写死最新版：
  1. `MaintenanceActivity.kt:33` `target = device.latestFirmware(this)`；
  2. `DownloadService.java:137` 维护任务（job != null）解析 `device.latestFirmware(this)` 构造 `FirmwareDownload`；
  3. `SystemMaintenance.perform` 的 UPDATE 门控 `!newer(info[0])` 以 `Device.PHONE.version`（最新版）为基准，与实际下载的 release 无关。

## 改动方案（最小一致，复用首装 picker 模式）

1. **Device.java**：新增 pref `phone-update-build`；`downloadFirmware` 对已安装手机尊重更新选择（所选版本 == 已装版本时自动回落最新，自愈）；新增 `updateFirmware()` 读取与 `chooseUpdateFirmware()` 写入（守卫与 `chooseFirmware` 相同：PHONE、当前设备、已安装、无下载/清理进行中）。
2. **DownloadService.java:137**：UPDATE 任务改用 `device.downloadFirmware(this)`（其余任务行为不变）。
3. **SystemMaintenance.java**：UPDATE 门控改为 `UpdateVersion.compare(download.release.version, 已装版本) > 0`（目标版本感知；`newer()` 保留给 redirect）。
4. **MaintenanceActivity.kt**：`target` 改为函数 `target() = device.downloadFirmware(this)`；`canUpdate` 目标感知；新增"更新版本"行 + 单选对话框（列出比已装版本新的 release，含版本号/构建号/大小），选中即生效并刷新。
5. **字符串**：`values/maintenance.xml`、`values-zh/`、`values-b+zh+Hant/` 新增 `maintenance_pick_version`（其余 21 个语言回落英文，与仓库现状一致）。

## 状态

**已完成（待编译复核）**。代码提交于本分支 `ai-sync/update-version-select`。

## 已改文件（计划）

- `app/src/dev/idroid/panel/Device.java`
- `app/src/dev/idroid/panel/DownloadService.java`
- `app/src/dev/idroid/panel/SystemMaintenance.java`
- `app/src/dev/idroid/panel/MaintenanceActivity.kt`
- `app/res/values/maintenance.xml`、`app/res/values-zh/maintenance.xml`、`app/res/values-b+zh+Hant/maintenance.xml`
- `.ai-sync/update-version-select.md`（本文件）

## 重叠检查（与其它任务）

- **apk-sign**（f7599429）：改 `Kernel.java`、`GuestFiles.java`、`HardwarePage.kt`、`Settings.kt`、`BiometricLink.java`、Manifest、biometric 资源、guest/daemon——与本任务五个文件**无交集**（基于 main 分支，两分支可干净合并）。
- **ios18-dual-kernel-display**：只读审计，声明不碰 UI/接线；其未来可能动 `PhoneProfile.java`——本任务**只读** PhoneProfile 的现有 API（`release()/latest()/key()`），不改它，无冲突。
- **wiring-review**：只读审查任务，已结束，无代码。

## 验证结果

- **javac 语法解析检查**：三个 Java 文件（Device/DownloadService/SystemMaintenance）无任何解析级错误（仅有缺 android.jar 的符号错误，属预期；本环境无 Android SDK/NDK，与 apk-sign 任务记录的约束相同）。
- **逐 API 静态对照**：`PhoneProfiles.current→PhoneProfile.release/latest/key`、`FirmwareDownload.resetStatus`、`DownloadService.running()/cleaning()`、`FirmwareInstall.status.phase/error`（与既有 `chooseFirmware` 同款用法）；Kotlin `Dialogs.Builder.setChoices(labels, now, listener)`（Dialogs.kt:142-145）+ 选中自动关闭（PlatformDialog.kt:146-151，故无需手动 dismiss）+ SAM lambda（同文件 confirm() 同款）；`UpdateVersion.compare` 包内可见；`RowItem` 参数形态与既有行一致。
- **行为推演**（等价单测断言）：
  1. 已装 24B156、未选择 → target=24C101，`choosable` 仅 1 项 → 选择器隐藏（与旧行为一致）；
  2. 已装更旧版本（如导入的 26.x root）→ 两项可选，pin 24B156 → 更新行显示"更新至 iOS 27.2.1"，下载/安装/门控全走 24B156（README：数据导入要求构建版本完全一致的场景）；
  3. 更新到所选版本成功后 installedBuild 追平 → 选择自动失效回落最新（自愈）；
  4. 下载/维护进行中调用 `chooseUpdateFirmware` → 被 `DownloadService.running()`（含 SystemMaintenance.active）守卫拒绝；
  5. 非手机/未安装 → 选择器与选择逻辑不可达（守卫齐备）。
- **Gradle 编译与真机回归**：待 CI 或 apk-sign 环境复核。

## 风险 / 边界

- 不改 `PhoneProfile.java`、`FirmwareRelease.java`、首装流程、`Kernel.java`、`fwprep`。
- 所选版本 == 已装版本时门控自动隐藏更新行；回滚后选择仍生效（installedBuild 变旧，语义合理）。
- 更新成功后 installedBuild 追平所选版本，选择自动失效回落最新——无需清理逻辑。
