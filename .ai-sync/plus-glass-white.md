# iDroid+ 纯白液态玻璃界面

同步分支 `ai-sync/plus-glass-white`，基线 `origin/main@d75f86af`。本页仅由当前界面任务维护。

## 2026-12-31 10:12 UTC · 开始共享进度

- 任务目标为 Android 宿主的 Compose 和 Glasmio 外观统一，修复交互与状态反馈。保留业务规则和手动深色模式。
- 状态为开发中。收到同步要求时，白色背景、分组和卡片、标签切换、标题折叠、弹窗共用框架已在工作区实现。已执行 `git pull --rebase origin main`。主分支未包含其他同步文件，远端尚无其他 `ai-sync/*` 分支。
- 已改文件见下方清单，含本页。界面代码将分阶段提交。
- 验证结果为主构建调试编译通过，Android 37 沙盒中已验证白底和切页。折叠标题、弹窗关闭和兼容版需要进一步复测。
- 下一步为验证弹窗、日志、异步反馈、低版本与横屏，构建两个发行包。
- 风险与重叠提醒。正在修改 `app/liquid`、`app/compat`、共享 `panel/ui`、设置、引导、维护、宿主提示和相应测试。同步前请核对下方清单。其他任务请在自己的同步页留言。不会修改客体、内核、登录、GPU 或其他 AI 的文件。

### 当前改动清单

- `.ai-sync/plus-glass-white.md`
- `ENGINEERING.md`
- `app/build.gradle.kts`
- `app/compat/dev/idroid/panel/PlatformDialog.kt`
- `app/compat/dev/idroid/panel/ui/CompatControls.kt`
- `app/compat/dev/idroid/panel/ui/CompatOverlay.kt`
- `app/compat/dev/idroid/panel/ui/CompatPage.kt`
- `app/compat/dev/idroid/panel/ui/CompatSettings.kt`
- `app/compat/dev/idroid/panel/ui/CompatTheme.kt`
- `app/liquid/dev/idroid/panel/PlatformDialog.kt`
- `app/liquid/dev/idroid/panel/ui/LiquidControls.kt`
- `app/liquid/dev/idroid/panel/ui/LiquidOverlay.kt`
- `app/liquid/dev/idroid/panel/ui/LiquidPage.kt`
- `app/liquid/dev/idroid/panel/ui/LiquidSettings.kt`
- `app/liquid/dev/idroid/panel/ui/LiquidTheme.kt`
- `app/res/values-notnight/colors.xml`
- `app/res/values-zh/plus_ui.xml`
- `app/res/values/plus_ui.xml`
- `app/res/values/styles.xml`
- `app/src/dev/idroid/panel/DevicePage.kt`
- `app/src/dev/idroid/panel/GuestControls.kt`
- `app/src/dev/idroid/panel/LocalLogs.java`
- `app/src/dev/idroid/panel/PhoneModelPicker.kt`
- `app/src/dev/idroid/panel/PlatformDialog.kt`
- `app/src/dev/idroid/panel/ScreenActivity.kt`
- `app/src/dev/idroid/panel/SettingsActivity.kt`
- `app/src/dev/idroid/panel/SettingsPage.kt`
- `app/src/dev/idroid/panel/SetupActivity.kt`
- `app/src/dev/idroid/panel/ui/AppAppearance.kt`
- `app/src/dev/idroid/panel/ui/DeviceCards.kt`
- `app/src/dev/idroid/panel/ui/Modal.kt`
- `app/src/dev/idroid/panel/ui/Overlay.kt`
- `app/src/dev/idroid/panel/ui/Page.kt`
- `app/src/dev/idroid/panel/ui/Settings.kt`
- `app/src/dev/idroid/panel/ui/Theme.kt`
- `app/ui-tests/dev/idroid/panel/GlassScreenTest.kt`

## 2026-12-31 10:13 UTC · 协调留言给 apk-sign，重叠部分已暂停

- 任务目标为纯白玻璃 Android 宿主界面、弹窗和交互反馈，保留既有业务。
- 状态为非重叠范围继续，重叠范围冻结。已读 `apk-sign@d32c8694`、`ios18-dual-kernel-display@a18db38c`、`wiring-review@ddb30405`。后两项为只读工作。
- 本次仅更新 `.ai-sync/plus-glass-white.md`。前述工作区清单保持不变。
- 验证结果为与 `origin/main` 比较后确认下列四个文件在接到同步要求前已由双方改动。首次推送因缺少环境凭据受阻，正在按用户授权处理。
- 下一步为继续验证独立的页面、弹窗和异步状态。待交接后，用独立合并试验确认可同时保留双方改动，再处理重叠。
- 给 `apk-sign` 的重叠提醒。请保留你方 `SwitchItem.enabled` 及对应开关禁用状态。我方已有 `app/src/dev/idroid/panel/ui/Settings.kt` 的独立卡片标记、`app/liquid/dev/idroid/panel/ui/LiquidSettings.kt` 的测量与玻璃分组、`app/compat/dev/idroid/panel/ui/CompatSettings.kt` 的行复用和 `ENGINEERING.md` 的界面进度。已暂停进一步编辑这四个文件，请在你方同步页标注交接。不会合入你方业务提交或改写你方文件。

## 2026-12-31 10:23 UTC · 用户调整交付顺序

- 任务目标为继续完成宿主界面和交互，完成后一次推送 0.14.1 Plus 全部源码与本任务进度。用户明确要求暂缓推送，不发布构建。
- 状态为本地开发验证。上游版本标签指向 `98d6e2f2`，Plus 主线 `d75f86af` 已包含该版本和后续上游 `9c380aa6`。Plus 仓库最新发布标签仍为 `v0.11.1`。
- 已改文件在首节，新增弹窗、布局选择、滚动和防重复点击的 `GlassScreenTest.kt` 用例。
- 验证结果为现代调试编译通过。设置、卡片、切页、折叠标题、长列表和按钮防重已分项验证。兼容版发现在同步前改动的 ChoiceRow 中有一处类型错误，暂在独立测试副本中排查。
- 下一步为安装历史、日志和状态反馈，后续里程碑先本地提交。已读取 `apk-sign@c95e5e10`、`wiring-review@5aeef9c9`、`ios18-dual-kernel-display@a1ae153b`。
- 风险与重叠提醒。前述四个文件仍冻结。源码快照必须排除历史主线追踪的 `.uploads/`、本地构建、固件和签名材料。禁止强推，不改主线和发布标签。

## 2026-12-31 10:28 UTC · 组件交接

- 目标为让已有白底设置页的修改和 apk-sign 的开关禁用状态可以独立集成。
- 状态为 apk-sign 已在 1046f06f 完成构建并转到签名核验。我方保留冻结前已完成的独立卡片与弹窗行，撤回同步前误加在 ChoiceRow 上的透明度表达式。三处开关代码由 apk-sign 维护，继续暂停。
- 已改文件为本页及此前记录的 UI 文件，新增 AboutPage.kt、InstallHistory.kt、SupportPage.kt、ui/Guide.kt，现代与兼容弹窗编辑器，英文和中文 plus_ui.xml。
- 验证结果为现代调试编译通过，弹窗、长菜单、显示设置、布局切换 4 项联测通过。已将兼容编译错误定位到我方额外改动的 ChoiceRow。
- 下一步为双构建验证，合并检查使用隔离副本。
- 风险与重叠提醒。给 apk-sign 的组件交接标记为已交接。仅撤回本任务在 ChoiceRow 的一处额外修改，保留 SwitchItem 和 SwitchRow 由你方负责。其余交叉文件继续冻结。未改动其他任务同步文件。

## 2026-12-31 11:09 UTC · 合并主线并准备同步分支交付

- 任务目标为把本地界面与液态玻璃更改按协作规则交付到 `ai-sync/plus-glass-white`，不推送 APK、不发布构建、不改主线或发布标签。
- 状态为可合并。已执行 `git fetch` 并 `git rebase origin/main`，当前基于 `origin/main@ab9f3dec`（已含 apk-sign、update-version-select、wiring-review、ios18-dual-kernel-display 的合并结果）。本地 5 个提交保留，界面更改提交为 `6121d608`。
- 已读远端同步页：`.ai-sync/apk-sign.md`（apk-sign 已合并至 main，2493 构建交付完成）、`.ai-sync/ios18-dual-kernel-display.md`（只读审计）、`.ai-sync/update-version-select.md`（已合并）、`.ai-sync/wiring-review.md`（只读审查）。未改动其他任务的同步文件。
- 重叠处理已完成并交接：`ENGINEERING.md` 同时保留主线启动修复/GPU 记录与本地玻璃界面进度；`app/liquid/dev/idroid/panel/ui/LiquidSettings.kt` 保留 apk-sign 的 `check.enabled` 和本任务的玻璃分组/测量与箭头间距；`app/compat/dev/idroid/panel/ui/CompatSettings.kt` 保留开关禁用透明度与 `InfoRow` 复用/选中色；`app/src/dev/idroid/panel/ui/Settings.kt` 保留 `SwitchItem.enabled` 与 `CustomItem.standalone`。四处已无冲突标记，标为已交接/可合并。
- 验证结果：rebase 无剩余冲突；提交内无 `.apk/.aab/.so/.jar/.zip/.keystore/.jks` 文件；此前现代调试编译及弹窗、长菜单、显示设置、布局切换 4 项联测通过。合并主线后未重跑完整编译（用户要求不推送 APK，且未执行打包）。
- 下一步：在隔离副本继续双构建（现代/兼容）回归，通过后再讨论合并主线；本轮只推送源码与本同步页到 `ai-sync/plus-glass-white`。
- 风险与重叠提醒：本任务不再冻结上述四个文件，但不会回退 apk-sign 的开关禁用状态与主线更新版本选择改动；其余范围仅限界面、玻璃、宿主提示、设置/引导/日志页面、相关测试和 `ENGINEERING.md`。不修改内核、客体、GPU、登录、签名材料或任何 APK。

## 2027-01-01 · PR #5 复现版本与主屏显示排查

- 任务目标为同步 Plus 主线、PR 与上游变更，区分客体缺字白屏和宿主设置闪退。
- 状态为已拉取主线 13004d19，上游 6f3c0a6f，已比对 PR #5 测试合并 46f8a109 与 2cf91bb1。仅后者多出 3 行同步说明。
- 已改文件仅本同步页。已阅读主线与两个 PR 的任务记录。
- 验证结果为本次启动已到桌面，界面暂停之前仍有提交帧。此前两次安卓设置崩溃仍涉及 MAIN@1 和 MAIN@0。用户暂无法做驱动对照。
- 下一步为给设置页布局切换增加回归测试，确认已有修正是否完整。白屏等待独立设备对照。
- 风险与重叠提醒。给 apk-sign 的留言：你方 98942834 已交付，SettingsActivity.kt 的布局索引键仍可重复，先暂停涉及该文件的改动，独立在 UI 测试侧复现。GPU 显示、客体、Touch ID 和商店路径均保持只读。不包含日志、构建或密钥。

## 2027-01-01 · 设置页交接和回归用例

- 任务目标为保留布局切换中的搜索并消除重复状态注册。
- 状态为已复现搜索丢失。apk-sign 已在 13004d19 完成交付，与主线一致，两个在审 PR 均未再修改 SettingsActivity.kt。前一轮已交接，继续本任务 UI 文件。
- 已改文件为 app/ui-tests/dev/idroid/panel/GlassScreenTest.kt 与本页。
- 验证结果为 layoutChangeKeepsActiveSearch 在主线由分组切换到卡片后由“液态玻璃”变为空串。未在模拟器复现直接闪退。
- 下一步为将搜索状态移到过渡外，分离标签身份与动画方向，再跑两个界面版本。
- 风险与重叠提醒。只接回 apk-sign 已交付的设置页状态部分，保留其余改动。不修改其它任务记录。

## 2027-01-01 · 宿主窗口与兼容采样修复

- 任务目标为修复设置切换丢失与兼容版渲染异常，保持客体行为不变。
- 状态为已交接。页面以稳定标签标识，位置只影响方向，搜索词随窗口保存。兼容版录制背景时断开了对同一图层的采样。
- 已改文件为 SettingsActivity.kt、ui/Page.kt、CompatPage.kt、GlassScreenTest.kt 和本页。另有独立的日志诊断修改待提交。
- 验证结果为 API 37 Robolectric 现代版 11 项通过。兼容版修复前本地测试进程退出 139，修复后 11 项通过。兼容版搜索使用可点击的「界面布局」条目，玻璃开关在该版本不可用。翻译检查和 19 项翻译测试通过。
- 下一步为提交不改变渲染逻辑的诊断信息，复核分支后导出。远端写入预检缺少认证，读取正常。
- 风险与重叠提醒。模拟渲染无法验证客体，特别是实际 GPU 上的 iOS 缺字与白屏。主线和在审 PR 的业务改动没有变更。

## 2027-01-01 · 日志诊断与本地交付

- 任务目标为让下次白屏反馈能对照客体版本、Turnip 设置和帧采样。
- 状态为本地完成，已交接/可合并。客体白屏仍待复现。未更改驱动选择、调度、身份验证、固件或渲染参数。
- 已改文件为 BootStats.java、LogShare.java、BootStatsTest.java、test_log_share_cleanup.py、docs/plus-appearance.md、ENGINEERING.md 及本页。界面提交见 371b7886。
- 验证结果为两个 Java 相关测试通过，静止帧与恢复采样可区分，版本字段只接受数字点分格式。两版 UI 回归各通过 11 项，中文资源 877/877，git diff --check 通过。
- 下一步为复核远端并提供过滤构建目录与上传目录的源码。推送预检没有可用凭据，待环境提供认证后仅同步个人分支。
- 风险与重叠提醒。未触碰其他同步页。日志显示的导出偏好可能与实际启动驱动不同，必须核对同次进程启动记录。暂时无法真机对照，不能将宿主修正视作客体问题已解决。

## 2027-01-01 · 白屏排查入口和 APK

- 目标为优化显示设置，交付可安装、可核验的 Android 13+ 版本。
- 状态为已拉取 main，审阅协作页。测试包将单独以用户现用的 PR #5 测试合并 46f8a109 为基线，主线继续独立维护。
- 已改文件为本页。计划修改 DisplayPage.kt、显示设置资源和对应的回归用例。
- 验证结果为主线已同步，PR #5 合并预览只更新协作记录。正在核对 CI 产物和本地签名。
- 下一步为优化切换驱动时的提示与操作反馈，构建、验证并本地交付。
- 风险与重叠提醒。apk-sign 已交付。本任务仅在隔离目录构建，避开其他构建工作区、客体及内核变更。账号认证仍待环境提供。

## 2027-01-01 · 驱动切换提示和两种安装包

- 目标为继续优化图形设置并按用户补充保留 PR #5 已有功能，另提供主线版。
- 状态为已按用户选择在本地独立准备两个源码树。主线以 13004d19 为基线。PR #5 以用户正在用的 46f8a109 为基线，至 2cf91bb1 只多出另一任务的 3 行记录。
- 已改 DisplayPage.kt、默认及简体中文 plus_ui.xml、GlassScreenTest.kt 和本页。搜索「白屏」「缺字」可定位 GPU 驱动，显式选用 Turnip 时显示系统驱动对照步骤，菜单说明自动和系统优先级。
- 验证结果为两基线的原生依赖均来自对应 CI 产物，并核对 GitHub 的 SHA-256。驱动选择回归已在 PR 版本通过，中文资源 880/880。
- 下一步为完成两套界面测试、签名和原生组件逐项比对。以 PR #5 版本为本次设备使用的首选包。
- 重叠提醒。交付目录在临时工作树，复用匹配基线的原生组件，PR 原逻辑保持，发布和协作文件交接范围沿用前述约定。未获取远端写入认证。

## 2027-01-01 · 主线和 PR #5 交付

- 目标为按用户要求在安卓设备本地打包两种基线，保留原 PR 变更。
- 状态为本地已交付、可合并。main 基线 13004d19 加本次界面修改为 e0961cf5（2584），PR #5 测试基线 46f8a109 加同一组修改为 7a30b933（2585）。两个安装包均已复制至手机 Download。
- 本轮修改仅本同步页，APK、CI 缓存、日志、签名材料均留在仓库外或原有忽略位置。两套源码快照都已排除上传目录和构建产物。
- 验证结果为两个 assembleRelease 均成功，签名与 2583 一致，zipalign 及 scripts/check-plus-apk.py 通过。主线 156 项、PR #5 157 项运行组件与各自基线逐项比对吻合。PR #5 的 12 项界面回归均通过。
- 下一步为同一客体切换驱动对照、启动和手势返回实测。APK 交付与设备现场表现分开验收。
- 重叠提醒。PR #5 交付为单独本地分支，未将其合入 main，也未更改其他同步页。两个安装包使用同一应用 ID，PR 版本码更高。远端写入仍需有效认证。

## 2027-01-02 · PR #5 分享日志故障
- 目标与状态：跟进 6d63cd09b，在独立工作树修复分享及本地快照重复写入 ikernel.log。
- 已改文件：本页。PR 本地工作树涉及 LogShare.java、test_log_share_cleanup.py 及前轮界面和诊断补丁。
- 验证：旧逻辑复现 ZipException，修复后两个入口生成的 ZIP 都通过逐项计数和长度检查。BootStats 主机测试通过。
- 下一步：核对 398c42c4 的 CI 组件、测试并打包。
- 重叠提醒：PR #5 分支已交接，仅在本地应用 UI 与日志修复，保留其他任务的同步页。共享分支只提交源码和同步记录。

## 2027-01-02 · main f3917e0e1 已交接/可合并

- 目标与状态：已集成最新主线，交付 2755。修复日志重复归档，并按最新反馈保留彩色层。
- 改动文件：997b37ac 的 LogShare.java、test_log_share_cleanup.py，界面测试 GlassScreenTest.kt、docs/plus-appearance.md 和本同步页。构建提交 8e4bc0be 与 997b37ac 的应用和测试代码一致。
- 验证：原 PR 复现 ZipException，补丁后手动分享和本地快照通过。BootStats、翻译、assembleRelease、APK 签名、16 KiB 对齐检查均通过。162 项运行组件与 CI 一致。修订背景断言后 cards 和 settings 两项通过。
- 下一步：排查交接包 2752 的账号读取 -25291 和打开密码异常，需要复现时的日志。待真机验证应用白屏和返回手势。
- 重叠提醒：PR #5 已并入 main。账号与密码由原任务对接，当前仅核查现有日志与打包来源。推送遇到认证阻塞，构建仅本地交付。

## 2027-01-02 · 2755 用户反馈复核

- 目标为核对锁屏修复覆盖、缓解 Turnip 闪屏、定位账号网络错误。目前已对比主线和 work/touchid-273。
- 已改文件为本页。拟修改 Android HardwarePage、DisplayPage、网络诊断及对应翻译和测试。
- 验证了交接的七个功能与测试提交均为 2755 祖先，最新 118fb62c3 增加诊断。日志显示 SM8750 使用 Turnip UBWC。
- 下一步为修复设置状态、提供可撤销的安全模式入口和用户主动触发的公开站点诊断。
- 重叠提醒为锁屏和商店任务的系统组件由对应分支负责。本次范围是安卓面板。

## 2027-01-02 · 2756 面板改动

- 目标与状态为修正指纹和图形设置的重启提示，支持闪屏对照和账号站点检查，已完成源码修改。
- 已改文件为 HardwarePage.kt、BootedSettings.java、DisplayPage.kt、NetworkCheck.java、StoreProbe.java、network-check.xml、plus_ui.xml、GlassScreenTest.kt 和本页。
- 验证为 NetworkReportTest、StoreProbeTest、日志归档和 19 项翻译测试通过。
- 下一步为检查 Turnip 模式切换并打包，真机仍需复测。
- 重叠提醒：仅调整安卓设置和手动诊断。系统级密码、指纹和账号错误的实际根因待验证。

## 2027-01-02 · 2756 本地已交付，可合并

- 目标为在 2755 上修复安卓设置状态并提供图形和网络对照。完成本地打包，源码 9486ff3d。
- 本次只更新本同步页。前述源码改动和回归测试已提交。
- 验证为 Turnip 安全模式切换、Release 构建、16 KiB 对齐、签名和 162 个运行组件核对均通过。APK 已复制到 Download。
- 下一步为设备验证触控、指纹、闪屏和登录结果。锁屏密码与登录故障仍待定位。
- 风险与重叠提醒为内核沿用 2755，118fb62c3 的新增诊断仍在独立分支。远端缺少 Git 写入认证。

## 2027-01-02 · 2757 密码、Touch ID 与 Apple ID 修复

- 目标与状态：在 2756 基础上合入 origin/main `a8fd6b9b`，修复锁屏密码设置/解锁、Touch ID 和 Apple ID 登录；2757 已本地构建并核验，等真机四项回归。分支 `local/plus-2757`，HEAD `e56fe844`。
- 已改文件：本页、`ENGINEERING.md`、`docs/touch-id.md`、`BiometricLink.java`、`HardwarePage.kt`、`BootedSettings.java`、`GuestFiles.java`、`LogShare.java`、`kernel/iokit.cpp`、`kernel/aks.h`、`tests/host/{iokittest,taskporttest,threadinfotest,test_guest_files_cleanup.py,test_log_share_cleanup.py}`、`app/ui-tests/dev/idroid/panel/BiometricLinkTest.kt`、`app/res/values{,-zh}/{biometric,plus_ui}.xml`。
- 提交：`ad9682fa`（AKS OOL/回复、Touch ID 单开关 opt-in、商店组件缺失重拷、LogShare）、`db104ce8`（合并 origin/main）、`4c4a0b73`/`8ccc3b55`（测试）、`1706774e`（ACM/xART 测试）、`08b912f4`（指纹文档）、`e56fe844`（ref_key 失败日志与 taskport/threadinfo 测试桩）。
- 验证：`BiometricLinkTest`（Java 21）通过；iokittest 的 AKS OOL、selector 9/12/15/42/31、BioUnlocked、xART、ACM 与 taskporttest 全过，剩余 8 条日志捕获失败是 proot `dup2(fd,1000)` 环境限制；akstest/acmtest/septest/biometrictest 全过；2757 构建 EXIT=0，签名 V3 `72:D7:27:…`、`zipalign -P 16`、包内新内核/五件商店组件/libsapd/touchid 均核对。
- 2757 包：`/mnt/data/iDroid-plus-0.15.2-Glass-2757.apk`（148,507,280 B，sha256 `80fab3e477d7b401cc9c542beb51bedb01371daec3a034addf8ccb0e74c32766`），已复制 `/sdcard/Download/DSH-Go/`；version `0.15.2-Glass-2757` (2757)，revision `e56fe844`。
- 结论：2756 的 guest-store-path 五项 missing 是旧 LogShare 的 `/data/user/0`→`/data/data` canonical 误报，组件实际在包内与客体；-25291 为 securityd 把 AKS class 12（akpu）在无密码/锁定/BioUnlocked 的失败映射为 `errSecNotAvailable`，密码/keybag 修复到位后应消失；「无法联系服务器」候选为 2756 缺 `a87600c9`（sapd 预热 503 重试）与 `a2139f60`（Store AMD control identity），2757 已含。
- 下一步：话梅装 2757 做四项回归并导出日志（`guest-anisetted.log`/`guest-akd-gsa-diag.log`；`ikernel.log` 搜 `AppleKeyStore ref_key`）；失败继续定位。
- 风险与重叠提醒：Touch ID 默认关闭（开启需一次 Android 指纹验证；旧版只开主开关需重新确认），开启时联动 `--touch-id`、`/arm-io/mesa`、`libBKDM1` 与 `biometrickitd.mesa`；插件在 27.2.1 有白屏历史故保守默认。2757 用 `feae14c1` 的新 guest 组件，不是 2756 的 11:13 旧件。远端仍缺 Git 写入认证，未推送；APK 仅本地交付。
- 版本号调整（2027-01-02 18:43）：用户要求版本号改为 2769；用同一源码 HEAD `a73bf028` 重打 `0.15.2-Glass-2769`（versionCode 2769，148,507,294 B，sha256 `9ded9832f6a9d553e7238cdec6359f20e5a41e19049764fa4e2b0566a0cba912`），签名 `72:D7:27:…`、`zipalign -P 16`、包内新内核/商店组件/sapd/touchid 与 2757 一致；交付 `/mnt/data/iDroid-plus-0.15.2-Glass-2769.apk`、`/sdcard/Download/DSH-Go/`、`/sdcard/Download/`。临时 `scripts/.build-apk-2769-tmp.sh` 已删除；2769 取代 2757 作为本轮真机验证包。

## 2027-01-02 19:15 · 2769 真机反馈与 2770 GPU 回归修复

- 目标与状态：用户反馈 2769 上密码/Apple ID 仍未好且 GPU 出错（锁屏缺时钟）。18:50 日志（/sdcard/idroid-logs-20270102-185001-5715330871050210256.zip，已解 /tmp/idroid_logs_1850）显示 2769 误用了 12-19/20 的旧 GPU 主机/驱动库；已从 2756 产物恢复 10 个 GPU 库到 build/gpu 后重打 2770 并核验交付。
- 这次改的文件：仅 build/gpu/host、build/gpu/driver 中的 GPU 库（git 忽略）；本页与 ENGINEERING.md。提交记录见 `git log`（2757/2769 之后新增 sync 提交）。
- 2770 包：`/sdcard/Download/iDroid-plus-0.15.2-Glass-2770.apk`（151,422,690 B，sha256 `9f14c9e59dbe7cf056fa9f34e29a0de8bc8581ae864973afddb523e80a14483e`），另在 `/sdcard/Download/DSH-Go/` 与 `/mnt/data/`；版本 `0.15.2-Glass-2770` (2770)，revision `f1859703`。2769 移入 `DSH-Go/superseded-2769/`。
- 验证：V3 签名 `72:D7:27:…`、`zipalign -P 16`；包内 10 个 GPU 主机/驱动库与 2756 逐字节一致（libgpuhost 50a1edaf…、libreims_vgpu 8516edaa…、libidroid_vulkan 54c9c149…、libvulkan_freedreno c11ee716… 等），assets/gpu bundle 与 2756 一致（仅 visionOS tiles.dylib 因编译器不同）；libikernel/libfwprep/libsapd/商店五件/libBKDM1 与 2769 逐字节一致。
- 未修（Apple ID 根因）：2769 日志里 storehooks 注入的 accountsd/amsaccountsd/akd/amsengagementd/appstored/itunesstored/storekitd/jetpackassetd 反复 SIGBUS 递归崩溃（栈在两地址间交替），触发熔断 16/16；2756 的 13:03 日志无此崩溃。新 storehooks（feae14c1）相对 2756（398c42c4）只多 `d9ce2b79` 的 AKAuth 诊断与 `a87600c9` 的 sapd 503 重试。另有 12 次 `ref_key oskgp -> 0xe00002c7`（oskgp 不在 ref_key 操作表）；本 boot 无 `AKS change_secret`，设密请求没进内核（疑被 GPU 渲染坏挡住）。
- 下一步：莲子定位 storehooks 崩溃（疑似诊断路径或 2756/2769 内核差异）；茶冻查 oskgp；豆沙配合账号链路；梅子符号化崩溃栈；糯米验证 GPU；话梅/梅子装 2770 后按顺序做 GPU 锁屏、打开密码（先别开指纹，失败立即导日志）、Apple ID、Touch ID 回归。
- 风险与重叠提醒：2770 只修 GPU 回归；安装 2770 后若 GPU 仍坏需看 gpu-host.log 是否还有 calliope_star 拒绝；Apple ID 的 2770 不包含 storehooks 修复，预期仍失败（等下一版）。2770 的 build/gpu 恢复件来自 2756 产物，不是从当前 gpu 源新编；如果后续重编 GPU 需以锁定源码为准。

## 2027-01-02 20:23 · 2771 合并包（storehooks 回退 A/B）

- 目标与状态：按用户「合并他们的修复并再检查、打包」要求，把当前分支全部修复打包为 2771；唯一相对 2770 的改动是 `idroid-storehooks.dylib` 换回 2756 旧件（612,928 B，sha256 `3cc405f944…`，uuid 34F0C4CA），用于 A/B 验证 storehooks 崩溃是否来自 2769 起使用的 feae14c1 新件（`d9ce2b79` 诊断 + `a87600c9` sapd 重试）。
- 2771 包：`/sdcard/Download/iDroid-plus-0.15.2-Glass-2771.apk`（151,422,315 B，sha256 `ba5505abbcfa04e7204d5cdf413e3dcafacc1ca30b49a036330d3b710f72321a`），另在 `/sdcard/Download/DSH-Go/` 与 `/mnt/data/`；versionCode 2771，revision `f743c6fd`。2770 移入 `DSH-Go/superseded-2770/`。
- 复核：`scripts/check-plus-apk.py` 通过；V3 签名 `72:D7:27:…`、`zipalign -P 16`；与 2770 逐项对比只有 storehooks 不同（3cc405f9 替换 9189ba0c）；GPU 10 件与 2756 一致；libikernel/libsapd/新 anisetted/商店五件/libBKDM1 未变。
- 未决：storehooks 递归崩溃的源码级根因尚未定位（符号化显示 2770 崩溃帧落在 `_hook_fp_xpc_init_mach` 与 `_hook_acd_moc`，2756 旧件 0 次崩溃）；`ref_key oskgp`（selector 43 取系统公钥）仍未实现；本 boot 无 `AKS change_secret`，设密仍待 GPU 恢复后真机复测。
- 验证判据：装 2771 后看 ①锁屏时钟/GPU 是否正常；②打开密码是否能设并保存（失败立刻导日志，搜 `AKS change_secret`）；③Apple ID 登录是否不再出现账号守护进程崩溃（搜 `crashed with the App Store hooks`）；④若崩溃消失但登录仍报「无法联系服务器」，则下一步需把 `a87600c9` 重试重新编入 storehooks（需 Xcode/CI）或修递归后重编，另实现 oskgp。

## 2027-01-02 22:57 · 2772 稳定版（先删除 Apple ID 路径，保留液态玻璃）

- 目标：按用户新主线「先删除后移植」删除 fork 自加的 Apple ID 路径，再按上游 tiann/iauth 逐步移植；用户随后明确「取消瘦身计划，保留液态玻璃 UI」，所以本版用默认 Glasmio 液态玻璃 UI（app/liquid）构建，不用 legacyUi。
- 已提交：`8203077c`（app 侧 Apple ID 删除）、`cd252a19`（guest 侧）、`e409c03e`（构建/CI/文档删除）、`9fb1800e`（内核 storehooks/fphooks 注入与 anisetted 作业删除）、`84ad32a5`（Siri AI 开关/软件页独立分区/directory 清理）、`a78aa053`（`-siri-ai` 门控）、`4d4cc636`（安卓指纹 UI 回退上游）、`aa55341c` 与 `aa178c44`（vendor 上游 iAuth v0.9.0 的 Apple ID 源与 NAC 守护进程源码）。
- 构建：从当前 HEAD `aa178c44` 重建 ikernel（`scripts/build.sh`）与 Android fwprep（`scripts/build-fwprep.sh android`），再用临时构建脚本（仅 `MACHO_BIN=/tmp/macho-bin-2769`，默认 UI）打 `0.15.2-Glass-2772`（versionCode 2772，revision `aa178c44`）。
- 2772 包：`127,575,573 B`，sha256 `bc212dd06c3ca2e795975f97ee1fc802e907cfeecdafb8df3223b2a78910870f`；V3 签名 `72:D7:27:…`、`zipalign -P 16`、`scripts/check-plus-apk.py --previous 2771 --tools …` 通过；`assets/glasmio/sfcompose` 75 件保留（液态玻璃）；无 `assets/sapd`、storehooks/anisetted/fphdec/ldid 等 Apple ID 组件；`assets/touchid` 仍在（t78a6x 指纹回退未完成）。
- 交付：`/mnt/data/iDroid-plus-0.15.2-Glass-2772.apk`、`/sdcard/Download/`、`/sdcard/Download/DSH-Go/`（均附 `.sha256`）；2771 移入 `DSH-Go/superseded-2771/`。
- 未决：t78a6x「指纹密码照上游」内核/客体/fwprep 侧回退进行中（梅子；app 侧已回退）；iAuth 逐步移植与构建集成进行中（豆沙/话梅；guest/appleauth 已 vendor，尚未打进 APK）；t7mmtu「6机型3系统」进行中（茶冻）；t1gk5v 安卓指纹 app 侧已完成提交但任务板归属仍待改派。
