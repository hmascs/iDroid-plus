# 指纹与 Touch ID

在手机路径上，iDroid 用宿主的指纹验证向 iOS 提供 Touch ID 能力声明。Android 侧负责系统指纹权限、验证和开关；客体侧由内核发布设备树节点，让 MobileGestalt 回答 `touch-id`（HasMesa）为真。真正的 iOS 指纹匹配（`libBKDM1`、`biometrickitd.mesa`）尚未接入，详见[已知边界](#已知边界)。

## Android 侧

设置 → 硬件 →「Touch ID（指纹）」由 `BiometricLink.java` 和 `HardwarePage.kt` 实现。偏好保存在 `panel` 共享偏好中，键经 `PhoneProfiles.current(c).key("guestTouchId")` 按机型隔离，默认关闭。

`BiometricLink.status(c)` 只在 Android 11（API 30）及以上查询系统生物识别；更早的 Android（仅兼容版可运行在 API 26–29）直接返回 `UNAVAILABLE`。返回值如下：

| 状态 | 条件 | 开关 |
| --- | --- | --- |
| `OK` | 已授权，Android 30+ `BiometricManager.canAuthenticate(BIOMETRIC_WEAK)` 为 `BIOMETRIC_SUCCESS`（旧系统为 `hasEnrolledFingerprints`） | 可点击 |
| `NO_PERMISSION` | 未授予 `USE_BIOMETRIC` | 可点击，点击先请求权限 |
| `NOT_ENROLLED` | 有传感器但未录入指纹 | 灰色不可点 |
| `NO_HARDWARE` | 无硬件或平台报告无可用生物识别 | 灰色不可点 |
| `UNAVAILABLE` | 查询抛异常或其它错误 | 灰色不可点 |

- 开启时 `HardwarePage` 调用 `BiometricLink.authenticate(a, done)`：先按需向系统请求权限，授权后弹出 Android 系统指纹验证（`BiometricPrompt`，API 30+），回调成功后写入偏好并刷新页面；取消或失败保持关闭。权限被拒时用 `denied()` 提示并引导到 Android 设置。Android 17（API 37）的 SDK 已移除 `android.hardware.fingerprint` 包，故不再保留 `FingerprintManager` 旧路径。
- `BiometricLink.available(c)` 要求 `Device.current(c) == Device.PHONE` 且状态为 `OK`；`enabled(c)` 为 `optedIn(c) && available(c)`。进入页面时若已开启但当前不可用（权限被撤销、指纹被删除等），`HardwarePage.shown()` 会清除旧选择，避免带着无效授权启动。
- `Kernel.java` 仅在 `BiometricLink.enabled(c)` 时给 ikernel 追加 `--touch-id`，所以指纹不可用时既不会开启开关，也不会改变客体启动参数。

## 内核与客体侧

- `kernel/main.cpp` 解析 `--touch-id` 到 `iokit::g_touch_id`，并传入 `identity::sync_mobilegestalt_mode()`。
- `kernel/iokit.cpp` 在设备树加载后、`sync_display_timing()` 前，对 phone 且 `g_touch_id` 时在已有 `/arm-io` 节点下补一个 `mesa` 子节点（`IOPlatformDevice`，`name` / `compatible` 均为 `mesa`）。不发布 `pearl-sep`（Face ID 的节点），也不写 `mesaType=2`，后者会让 SpringBoard 等待按压传感器。MobileGestalt 的 `touch-id` 由 HasMesa 查 `/arm-io/mesa` 及其 `name` 属性得出，BiometricKit 与 LocalAuthentication 据此认为设备具备 Touch ID。
- `kernel/identity.cpp` 的 `display-mode` 标记串加入 ` touch-id`（例如 `1206x2622@460 island touch-id`），首次开关该功能时使旧 MobileGestalt cache 失配并被删除，由 fwprep/守护进程重新写入。

## 软件 SEP 的指纹模板与生物识别策略

软件 SEP（`kernel/sep.h`）在既有密码凭据库（`CredentialVault`）与 keybag 之外，为指纹提供了可测试的模型层。它**不是** iOS 的真指纹采集：没有传感器驱动、没有 `libBKDM1` 插件，也不经过 guest 的 `AppleSEPManager`；guest 用户态目前没有任何路径调用这些端点，因此真机锁屏的 Touch ID 解锁仍未接通。这一层让未来的生物识别接入（ACM/AKS 的策略判定、模板持久化、锁屏清除）有确定的语义与回归测试。

- **指纹模板（sbio 端点）**：`kSbioEnroll` 录入 16 字节模板标识，最多 5 枚（第 6 枚返回 `kNoResources`；全零或重复返回 `kBadArgument`），成功回显标识并递增状态代次（触发 `sep-state.bin` 落盘）。`kSbioVerify` 命中返回 `kOk`，未命中或输入过短返回 `kAuthFailed`（调用方据此回退密码）；带 32 字节请求（16 字节模板 + `now`/`ttl`）且命中时，同时把凭据库标记为「生物识别已验证」。`kSbioGetState` 返回 `{已录入枚数, 0}`。`kSbioDelete` 空输入清空全部模板（无模板时 `kNotFound`），16 字节输入删单枚。
- **scrd 端点**：新增 `kScrdMarkBiometry`（14，`now`/`ttl`）、`kScrdIsBiometryVerified`（15，`now` → 1 字节）、`kScrdClearBiometry`（16）。生物识别验证态与密码验证态一样有 300 秒复用窗口，且**统一由 `kScrdClearVerified` 清除**：锁屏（AppleKeyStore selector 8/32）、改密、删除密码都会同时失效。
- **ACM 设备所有者策略（`kernel/acm.h` 的 `biometry_policy` + `iokit.cpp` ACM 命令 0x03）**：上下文密码未验证时，SEP 的指纹验证态可满足 `DeviceOwnerAuthentication`（带密码回退）与 `DeviceOwnerAuthenticationWithBiometrics`；`DeviceOwnerAuthenticationWithWatch` 不由指纹满足。已由上下文密码满足的策略行为不变。
- **删除密码清空模板（AppleKeyStore selector 15）**：已设密码时删除密码（新密码为空）除了退役 akpu 保护类密钥，还会清空 sbio 全部指纹模板——没有密码回退的生物识别不应残留。
- **持久化（状态记录 v5）**：`sep-state.bin` 载荷由 v4 扩展为 `IDENST05`/ver 5，末尾追加 `bio_count(u32) + 5×16 字节模板槽`。恢复时依次接受 v5/v4/v3/v2/v1：v4 及更早记录没有模板段，恢复后模板为空；v5 记录校验枚数上限、未用槽全零、已用槽非零且不重复，损坏时拒绝整条记录。未知或截断记录仍按原逻辑拒绝。

## 已知边界

以下内容没有在本仓库完成，也不应把当前状态描述为可用的 iOS 指纹解锁：

- **iOS 端没有指纹采集与匹配**。软件 SEP 只提供模板/验证态/策略判定的模型与 host 测试（`septest`、`acmtest`、`iokittest` 的 `test_sep_biometry_policy`），guest 的 `sbio` 尚无可达调用路径。`biometrickitd` 需要 `libBKDM1.dylib` 插件宿主、`com.apple.biometrickitd.mesa.plist` 启动项以及 qtee/TA 通道；本仓库不含这些组件的构建链，`--touch-id` 只发布能力节点，不提供 `BKMatchTouchIDOperation` 的实现。锁屏匹配后的事件 3、keybag `BioUnlocked`、`MKBUnlockDevice` 等链路仍走不通真指纹。
- **默认关闭**，不影响现有启动路径；只有用户在 Android 上通过系统指纹验证打开后才生效。
- **未在真机验证**：MobileGestalt 是否把该 `/arm-io/mesa` 识别为 HasMesa、iOS 设置与锁屏是否出现 Touch ID 条目、`biometrickitd` 是否因缺插件而报错。Android 侧 `BiometricPrompt` 与权限流程也只经过静态核对，没有在 Android 设备上运行。

## 验证状态

- 本轮（`ai-sync/lockscreen-touchid`）在 Linux 可编译的 host 测试：`septest`（272 项，含 sbio 录入/校验/删除/上限、生物识别验证态与过期、状态记录 v5 往返与 v4 兼容、未用模板槽夹带数据被拒）、`akstest`、`acmtest`（含 `biometry_policy` 三种策略与截断名）；`iokittest` 的 `test_sep_biometry_policy` 需要 Android NDK 交叉编译，由 CI `test.yml` 的 `local` 作业运行。
- 既有可运行检查：`tools/fwprep/with-apfs.sh test ./...`、`scripts/check-translations.py`、`tests/android/test_translations.py`、宿主 `identitytest`。
- 本轮未运行：Kotlin/Java 编译、Swift 守护进程测试、内核 ARM64 构建、`locktest` 与任何真机启动。原因与可用工具见 [开发与调试](development.md)。
