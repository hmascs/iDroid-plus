# 指纹与 Touch ID

在手机路径上，iDroid 用宿主的指纹验证向 iOS 提供 Touch ID：Android 侧负责系统指纹权限、验证与提示框；内核发布 `/arm-io/mesa` 能力节点、提供 `/dev/annibale-fp` 虚拟驱动并维护软件 SEP 的指纹模板与解锁状态；客体侧由 Mesa 插件 `libBKDM1.dylib` 接入 `biometrickitd`，形成 enroll / match / keybag BioUnlocked 链路。整体移植自 `hackios-redmi-k90-annibale` 的 Mesa 适配（MIT，见 `guest/touchid/LICENSE.hackios-redmi-k90-annibale`）。

## Android 侧

设置 → 硬件 →「Touch ID（指纹）」由 `BiometricLink.java` 和 `HardwarePage.kt` 实现。偏好保存在 `panel` 共享偏好中，键经 `PhoneProfiles.current(c).key("guestTouchId")` 按机型隔离，默认开启：手机启动时无需先在 iDroid 里打开开关，iOS 设置里的「触控 ID 与密码」直接可用。只有用户手动切换开关时才写入 `guestTouchIdExplicit`，以忽略旧版本在未录入指纹时自动写下的 `false`。

`BiometricLink.status(c)` 只在 Android 11（API 30）及以上查询系统生物识别；更早的 Android（仅兼容版可运行在 API 26–29）直接返回 `UNAVAILABLE`。返回值如下：

| 状态 | 条件 | 开关 |
| --- | --- | --- |
| `OK` | 已授权，Android 30+ `BiometricManager.canAuthenticate(BIOMETRIC_WEAK)` 为 `BIOMETRIC_SUCCESS` | 可点击 |
| `NO_PERMISSION` | 未授予 `USE_BIOMETRIC` | 可点击，点击先请求权限 |
| `NOT_ENROLLED` | 有传感器但未录入指纹 | 灰色不可点 |
| `NO_HARDWARE` | 无硬件或平台报告无可用生物识别 | 灰色不可点 |
| `UNAVAILABLE` | 查询抛异常或其它错误 | 灰色不可点 |

- 开启时 `HardwarePage` 调用 `BiometricLink.authenticate(a, done)`：先按需向系统请求权限，授权后弹出 Android 系统指纹验证（`BiometricPrompt`，API 30+），回调成功后写入偏好并刷新页面；取消或失败保持关闭。
- `BiometricLink.supported(c)` 要求 `Device.current(c) == Device.PHONE` 且 Android API 30+；`enabled(c)` 为 `supported(c) && optedIn(c)`，不再依赖 Android 当前是否已录入指纹。是否录入/授权只在真正弹出 `BiometricPrompt` 时检查，`HardwarePage.shown()` 也不再自动清除选择。
- `Kernel.java` 仅在 `BiometricLink.enabled(c)` 时给 ikernel 追加 `--touch-id`。
- 同一个 Touch ID 主开关同时控制客体侧插件：`GuestFiles` 仅在 `BiometricLink.enabled(c)` 时把 `assets/touchid/` 装进 guest `/usr/lib` 并写 `touch-id.enabled` 标记，`fwprep` 据此切换到 `biometrickitd -module 1` 的 Mesa 作业；不再有单独的 Mesa 插件/实验开关，开启 Touch ID 即走完整的 Android 指纹服务 → `biometric.sock` → `/dev/annibale-fp` → `libBKDM1.dylib` 链路。
- `BiometricHost.java`：开启状态下随 `MainActivity` 的 `onStart`/`onStop` 启停，在 `<device.home>/biometric.sock`（与 `haptic.sock` 同目录，guest 侧即 `<root>/../biometric.sock`）监听。每一行请求为 `AUTH <enroll|match> <timeout-ms>\n`；收到后在 UI 线程调用 `BiometricLink.authenticateCancellable(activity, done)` 弹出系统指纹框（复用现有标题/副标题字符串，不请求权限、不改文案），回 `1\n` 或 `0\n`；验收连接 peer uid 必须等于应用自身 uid。连接断开（guest 的 `kIocCancel`）或超过 timeout（上限 30s）会 `CancellationSignal.cancel()` 并回 `0\n`。一次只服务一个 BiometricPrompt（`askLock` 串行化），回调只完成一次。

## 内核与客体侧

- `kernel/main.cpp` 解析 `--touch-id` 到 `iokit::g_touch_id`，并传入 `identity::sync_mobilegestalt_mode()`；`kernel/iokit.cpp` 对 phone 且 `g_touch_id` 在 `/arm-io` 下补 `mesa` 节点（`IOPlatformDevice`，`name`/`compatible` 均为 `mesa`），同时移除固件树里的 `pearl*` 节点，让 13 Pro Max / 14 Pro / 14 Pro Max 等 Face ID 机型也答 `PearlIDCapability=no`、`HasMesa=yes`，系统默认进入「触控 ID 与密码」而不是「面容 ID 与密码」；不写 `mesaType=2`。`display-mode` 标记升为 `touch-id2`，旧 root 的 MobileGestalt cache 会自动删除重建。
- **软件 SEP 的指纹模板与策略**（`kernel/sep.h`、`kernel/acm.h`）：
  - sbio 端点：`kSbioEnroll`（16 字节模板，最多 5 枚，全零/重复拒绝）、`kSbioVerify`（命中可带 `now`/`ttl` 标记凭据库「生物识别已验证」，30s 窗口）、`kSbioDelete`、`kSbioGetState`；模板随 `sep-state.bin` v5 持久化，v4 及更早兼容恢复为空。
  - scrd 端点：`kScrdMarkBiometry`、`kScrdIsBiometryVerified`、`kScrdClearBiometry`；锁屏/改密/删密/重启/恢复统一由 `kScrdClearVerified` 清除。
  - ACM 设备所有者策略 `DeviceOwnerAuthentication` / `...WithBiometrics` 可由 SEP 指纹验证态满足；`...WithWatch` 不由指纹满足。
  - keybag `BioUnlocked`（`sls=7`、`ss |= 0x10`、`lock_state` bit4）：`aks_arm_bio_unlock(ttl=30s)` 要求已设密码、本次启动后解锁过、当前锁定、无退避且失败次数未满；空密码 `unlock` 在有效期内消费一次并清除；锁屏、改密、删密、记录失败、恢复都会清除。
  - `iokit.cpp` 在锁屏/解锁/改密成功时向注册了 `IOGeneralInterest` 的 `AppleKeyStore` 节点发送 `kMiniAKSLockStateEvent`（`0xe3ffd00d`）通知。
  - `AppleKeyStore` selector 31（`aks_get_configuration`）返回 libDER 配置字典，字段与 27.2/27.3 `_aks_get_configuration` 请求的 15 个短键完全一致：整数 `gp=0, bd=60, mua=10, epp=0, etp=0, cf=0, ri=0, rf=0, rti=0, cmpg=0, cpg=0`，布尔 `ms=false, mbe=false`（DER BOOLEAN），两个 16 字节 OCTET STRING `uuuid/guuid`；不再夹带未请求的 `cap`。修复 `MKBGetDeviceConfigurations` 为 nil/字段缺失时设置里点「打开密码」没有反应的问题。
- **`/dev/annibale-fp` 虚拟驱动**（`kernel/bsd.cpp` + `kernel/biometric.h`）：
  - 仅当 `--touch-id`、phone、且打开者 `g_exe_path` 为 `/usr/libexec/biometrickitd` 或 `/System/Library/CoreServices/biometrickitd` 时存在（其余 ENODEV/EACCES），实现 K90 的全部 12 个 ioctl：`GET_STATUS/PROBE/TOKEN_TEST/LIST/ENROLL_BEGIN/ENROLL_STEP/MATCH/CANCEL/DELETE/DISPLAY_STATE/DROP_UNLOCK/WAIT_FINGER`。
  - 身份目录持久化到 `<root>/private/var/db/idroid/bio-identities.bin`（`IDBIO001` v1 + CRC32，tmp+rename）；启动时与 SEP 的模板枚数对账，不一致清空重录。
  - ENROLL（3 步）与 MATCH 通过上述 `biometric.sock` 请求 Android 指纹框；真实 MATCH **先无条件转发**到 Android 系统 `BiometricPrompt`，之后才查本地模板目录决定对应哪个 Touch ID 身份，不存在本地/SEP 跳过 Android 验证的捷径。match 成功时 `bio_sep_verify(uuid)`、`acm_granted`（for_credential_set）、`aks_arm_bio_unlock(30)`（for_unlock），`wait_finger==2` 的资格查询只检查是否有模板。
  - 取消/超时/失败进入 15 秒抑制窗口；关屏取消 pending、清除 unlock 与 scrd 验证。
- **客体插件与启动项**：
  - `guest/touchid/` 是 `libBKDM1.dylib` 的源码（`bkdm1_mesa.m` 等），`scripts/build-touchid.sh` 在 macOS CI 下编译到 `build/guest-touchid/libBKDM1.dylib`（arm64e，ad-hoc 签名，用 `guest/touchid/stubs` 的 K90 `.tbd` 桩链接 BiometricSupport/BiometricKit 私有类；本地定义 `__osLog`/`__osLogTrace`；`aks_get_device_state` 缓冲扩到 128 字节）。缺失时 `build-apk.sh` 打印 `iOS Touch ID unavailable` 且不打包。
  - APK 打包到 `assets/touchid/`，`GuestFiles.install` 复制到 guest `/usr/lib/libBKDM1.dylib`；`tools/fwprep` 在 `/usr/lib/libBKDM1.dylib` 存在时，向 launchd cache 写入 `com.apple.biometrickitd.mesa` 作业（`/usr/libexec/biometrickitd -module 1`，独占 `com.apple.biometrickitd` MachServices，notifyd 监听 keybag lock_status 与 passcodechanged），并移除固件的 `com.apple.biometrickitd.pearl` 及任何其它 biometrickitd 作业，避免 MachServices 冲突；插件不在时不改动固件作业。缓存戳升为 `own-v7`（含 `bio=%t`）。

## 已知边界与未验证风险

- **未在真机/模拟器上验证**：本分支的全部改动尚未经过真机启动。锁屏指纹解锁依赖 SpringBoard/coreauthd 消费 keybag `BioUnlocked` 状态与 `AppleKeyStore` 的 `kMiniAKSLockStateEvent`（`AppleKeyStore` 是否确实以 `IOServiceAddInterestNotification(IOGeneralInterest)` 注册、负载布局是否被 SpringBoard 接受，未核实）。
- **私有 ABI 差异**：插件按 K90（约 iOS 23G90）的 BiometricKit 私有表面编写，目标 iOS 27.2 / 27.3 的 `BiometricKit` / `BiometricSupport` 类与方法可能不同（已用 27.2.1 与 27.3.1 的共享缓存对账，见下节）；插件通过 K90 的 `.tbd` 桩在链接期绑定私有类，运行时若 iOS 27.2 无对应类/方法则 `BKDMInitialize` 可能失败或崩溃，需要真机日志确认。
- **biometrickitd 路径与沙盒**：假设 guest 中 `biometrickitd` 位于 `/usr/libexec/biometrickitd`；它能否打开 `/dev/annibale-fp`、能否以读写权限访问 `/private/var/annibale` 等未核实（驱动只放行 `biometrickitd` 可执行路径）。
- **启动项**：iOS 27.2 固件的 `biometrickitd` 作业名/布局可能与 23G90 不同；当前做法是凡存在 `libBKDM1.dylib` 即替换为 `-module 1` 作业（未带 `_LimitLoadToDeviceTree`），Touch ID 关闭时插件返回 ENODEV（按 K90 注释 biometrickitd 将其视为无硬件）。`fwprep` 只在 host 测试验证了 plist 改写逻辑，未在真实 `launchd.plist` 二进制上跑过。
- **Android 侧编译与运行**：`BiometricHost`/`BiometricLink` 尚未在本机编译（无 Android SDK）；`BiometricPrompt` 在 PiP 或快速 onStop/onStart 切换时的行为、系统弹框与 Activity 生命周期竞争仅在代码层做了取消/once 保护，未真机验证。
- **`build-touchid.sh`**：首次 Xcode 27.2 编译因 iOS 拒绝 shared-cache eligible dylib 的 `-undefined dynamic_lookup` 失败，已改用 K90 的 `BiometricSupport/BiometricKit` `.tbd` 桩（`guest/touchid/stubs/`）重新链接，最新结果见 CI。
- 软件 SEP 指纹验证态有 30 秒窗口，match 成功即同时授予 acm 与 arm bio unlock；真机策略若要求更短窗口或额外绑定，需要按日志收紧。
- **未验证**：`/dev/annibale-fp` ioctl 行为只在 host 用 `biometrictest` 测了纯逻辑模型（结构体尺寸/ioctl 号 static_assert、enroll/match/delete/持久化/keybag 状态机），未跑过 `biometrickitd` 真进程。

## 验证状态

- 本地已通过：`tests/host/biometrictest.cpp`（`BIOMETRIC_TESTS_DONE failures=0`）、`tests/host/septest.cpp`（`SEP_TESTS_DONE failures=0`）、`tools/fwprep/with-apfs.sh test -run 'TestMesaBiometricJob|TestEnsureOwnJobs|TestDNSJob'`（PASS，含新增 `TestMesaBiometricJob`）。
- CI 已通过（head `4de58e7b`；PR #5）：
  - APK run `53031230453`：`ios` ✅（Xcode 27.2 编译 `guest/touchid/libBKDM1.dylib`、`nm -gU` 检查 `_BKDMInitialize`/`_BKDMTerminate`、打包 `guest-touchid` 进 ios artifact）、`build` ✅（NDK/JDK 编译 `BiometricHost.java`/`BiometricLink.java`/`MainActivity.java`/`GuestFiles.java`，打包 APK；证书指纹 `72:D7:27:…:30:A7`）。
  - Test run `53031230500`：`plan` ✅、`build-host` ✅、`build-ikernel` ✅、`fwprep` ✅（含 `TestMesaBiometricJob`）、`local` ✅；`checks`/`guest` 仍是 main 既有红（`FAILED persona` 等）。
- 首次 APK 在 `41ba54de` 的 ios 作业因 iOS 拒绝 shared-cache eligible dylib 的 `-undefined dynamic_lookup` 失败，改用 `guest/touchid/stubs` 的 K90 `.tbd` 桩后通过。

## iOS 27.2.1 / 27.3.1 对齐

- 系统补丁表、相机补丁表与 fwprep `firmwareSet` 同时含 24B156（27.2.1）与 24C101（27.3.1）；默认仍为 27.2.1，设置页可显式升级到 27.3.1，启动不弹升级提示，维护页不再附加「27.3 尚未对齐」警告。
- 共享缓存审计（`tools/fwprep/cache_audit_test.go`，设 `IDROID_CACHE_DIR` 指向提取的 `com.apple.dyld` 时运行）：
  - 24B156（27.2.1，iPhone14,7，UUID `2031cc2c…`）：静态补丁 54 条 + 生成相机补丁，共 55 项全部匹配原始字节摘要；相机 7 组 inventory 变体（无配置/仅广角/超广+长焦/4K30 等）全部通过且无重复地址。
  - 24C101（27.3.1，iPhone14,7，UUID `00bb6247…`）：静态补丁 51 条 + 生成相机补丁，共 52 项全部通过；相机 7 组变体同样全部通过且无重复地址。
- 27.3 与 27.2 的补丁表逐项对照：27.2 的 54 条静态补丁中，27.3 合并了 PosterBoard 快照（27.2 的 3 条 contentsURL 补丁在 27.3 已由系统自身检查缺失而不再需要，快照绘制仍由 `posterSnapshotAt(poster273)` 覆盖），其余功能一一对应；并补上 27.3 的 FileProviderDaemon `-[FPDDomain shouldDisconnectWithStartupError]` 补丁（`0x1DA759954`，与 24B156 同字节摘要，防止 iCloud 云盘域在无 write generation counts 时反复重启）。缓存补丁版本随之升为 `phone-17-plus1`。
- 指纹相关 ABI 对账（24C101 对比 24B156，`ipsw class-dump --diff`）：`BiometricKit` 仅新增 3 个无关 convenience 类、0 方法变更；`BiometricSupport` 无变化；`libBKDM2.dylib` 仅 3 个新增方法；插件依赖的 `BiometricMatchOperation` / `BiometricOperation` 属性与 `BiometricKitXPCServer` 被覆盖选择器在 27.3 均存在。`MobileKeyBag` 的 `MKBUnlockDevice` 空密码路径与 ACM 相关符号/调用约定同 27.2.1（`_MKBKeyBagUnlockWithACM` 等）。

## 2027-01-01 锁屏密码/指纹仍不可用：补上 AKS selector 12（unlock_bag）与 selector 13（lock_bag）

- 用 24B156 的 `AppleKeyStore`/`MobileKeyBag` 反汇编核对真实调用链后发现：keybagd 解锁系统钥匙袋走 `MKBKeyBagUnlockWithACM → _aks_unlock_bag_with_acm → AppleKeyStore selector 12`（不是 SpringBoard 的 `unlock_device` selector 9），锁屏/卸载走 `_aks_lock_bag → selector 13`。此前内核只实现了 selector 8/32（lock_device）和 9（unlock_device），selector 12/13 落到未匹配分支的“成功、全零输出”兜底：keybagd 以为解锁/锁定成功，软件 keybag 的 `locked_`、`unlocked_since_boot_`、失败计数和锁状态通知都没有变化，导致设置密码后的锁定态永远解不开、密码解锁与指纹 `BioUnlocked` 空口令消费都无效。
- 现按真实 ABI 实现：selector 12 接受 5 个标量 `handle, secret, len, isACM, opts`（`is_acm = scalar3 != 0 || scalar4 & 1`），与 selector 9 共用 `aks_read_unlock_secret`/`aks_unlock_keybag_with_secret`：16 字节 ACM 句柄从软件凭证库解析密码（查不到在有密码设备上 fail-closed 返回 `kIOReturnNotPermitted`），校验 keybag verifier、清失败计数、落盘并广播 `kMiniAKSLockStateEvent`；selector 13 与 selector 8/32 共用 `aks_lock_keybag`，落盘锁定态、广播并清除 ACM/生物验证态。
- 主机测试：`tests/host/iokittest.cpp` 在无密码 keybag 增加 selector 13→12 往返断言，并在 ACM 跨进程设置密码用例中增加 `selector 13 锁定后 lock_state=5`、`selector 12 用原始密码解锁后 lock_state=4` 的断言。`ANDROID_NDK=/home/user/ndk/android-ndk-r29 scripts/test-host.sh build` 全部 host 测试目标编译通过（当前 x86 环境无 arm64 运行器，尚未真机跑 iokittest/真机验证）。

## 2027-01-02 锁屏密码设置/修改/删除：补齐 AKS bag 生命周期 selector 2/3/4/5/6

- 对照 24B156 `MobileKeyBag`/`AppleKeyStore` 反汇编，`_KBChangeSystemNonSeSecret` 的真实调用链是：
  selector 15（change_secret_opts，已实现）→ `_KBSaveSystemBagHandle` 的 selector 3（save_bag）→
  selector 5（set_system_with_opts）→ selector 105（epilogue，已实现）→ selector 4（unload_bag）；
  `_KBLoadSystemKeyBag`/`MKBKeyBagCreateWithData` 走 selector 6（load_bag），`_MKBKeyBagCreateSystem`
  走 selector 2（create_bag/create_bag_with_acm）。此前内核只实现了 selector 15/105，其余落到未匹配
  分支的“成功、全零输出”兜底：
  - selector 3 未实现导致 `_KBSaveSystemBagHandle` 拿到 `ptr=NULL,len=0`，把
    `/private/var/keybags/systembag` 写成空数据，后续 `_KBLoadSystemKeyBag`/`MKBKeyBagCreateWithData`
    读回失败，表现为设置/修改密码不可用或重启后 bag 丢失。
  - selector 5 完全未实现，`_KBChangeSystemNonSeSecret` 的密码确认步骤没有执行。
  - selector 2/4/6 未实现，create_bag 拿不到句柄、load_bag 只靠栈预清零碰巧得到 handle 0。
- 实现（`kernel/iokit.cpp`）：
  - selector 2：接受 7 个标量，响应标量输出第 1 个字返回 `sep::kDeviceHandle`（0）。
  - selector 3：接受 1 个标量，检查 inband 输出容量后返回 40 字节非空 blob：
    `IDROOTBG`(8) + version u32(4)=1 + flags u32(4，bit0=已设密码) + bag uuid(16) + lock_state u64(8)。
    `_KBSaveSystemBagHandle` 只需把它作为不透明 NSData 包进 systembag 字典。
  - selector 4：接受 1 个标量 handle，无输出成功。
  - selector 5：接受 5 个标量 `[tempHandle, origHandle, newSecretPtr, newSecretLen, isACM]`，无输出。
    selector 15 已提交新校验器，这里只做确认：新密码（isACM 时从 16B ACM 句柄经软件凭证库取回）
    匹配当前 verifier 时成功并保持解锁态；不匹配返回 `kReturnNotPermitted`（fail-closed），且使用
    `kernel/sep.h` 新增的只读 `Keybag::passes_passcode`，不增加失败计数/退避；无密码设备可直接按
    该密码首次设置并落盘/广播。
  - selector 6：无标量输入，inband 为 systembag blob，响应标量输出第 1 个字返回 handle 0；接受
    新格式 blob、`_KBSaveSystemBagHandle` 在 enhanced-APFS 路径查询系统 bag 用的 4 字节固定魔数
    `"0dnh"` 以及旧/空数据，避免启动或重载失败。
- 27.3.1 对齐核对：27.3.1（24C101）与 27.2.1（24B156）的 `_aks_create_bag`、
  `_aks_create_bag_with_acm`、`__create_bag`、`_aks_save_bag`、`_aks_unload_bag`、`_aks_load_bag`、
  `_aks_set_system_with_opts`、`__aks_set_system_with_passcode`、`_aks_set_system*`、
  `_aks_get_system` 归一化指令序列一致；`MobileKeyBag` 的 `_KBChangeSystemNonSeSecret`（110 条）、
  `_KBSaveSystemBagHandle`（135 条）、`_MKBKeyBagCreateWithData`（23 条）、`_KBLoadSystemKeyBag`
  （37 条）归一化指令序列也一致，因此同一实现对 27.2.1/27.3.1 通用。
- 主机测试（`tests/host/iokittest.cpp`）：无密码 keybag 增加 selector 2 句柄 0、selector 3 非空
  40 字节 blob/magic/version/短缓冲拒绝、selector 6 对新 blob/4B 魔数/空数据均返回 handle 0、
  selector 4 成功无输出断言；跨进程设置密码用例增加 selector 5 正确新密码成功且不改解锁态、
  错误密钥返回 `kIOReturnNotPermitted (0xe00002e2)` 且不改状态、删密后 selector 5 空密钥成功、
  selector 3 的已设密码标志与 selector 6 重载返回 handle 0 断言。
- `ANDROID_NDK=/home/user/ndk/android-ndk-r29 scripts/test-host.sh build` 全部 host 测试目标编译通过；
  本机为 x86_64 无法运行 arm64 host 二进制，仍未真机验证，仅推送源码，不推送 APK。

## 2027-01-02 指纹解锁：BioUnlocked 令牌覆盖 selector 9/12/42 的 ACM 句柄与空密码

- 对照 24B156 `MobileKeyBag` 反汇编，`_MKBUnlockDevice`/`_MKBUnlockDeviceForACMRef` 在非空密码或
  带 ACMRef 时走 selector 42（`_aks_verify_password_with_opts`），空密码才走 selector 9；
  `MKBKeyBagUnlockWithACM` 走 selector 12。之前指纹匹配布置 BioUnlocked 令牌后，若系统带着
  空密码调用 selector 42，`Keybag::verify` 会把它当成错误密码，调用 `record_failure` 撤销令牌并
  增加失败次数；若带的是 fingerprint 对应的 16 字节 ACM 句柄，selector 9/12/42 都因软件凭证库
  里没有该 ACM 上下文的明文密码而返回 `kReturnNotPermitted`。两条路径都会让指纹匹配成功但
  锁屏仍解不开。
- 修复：
  - `kernel/sep.h` 新增 `Keybag::verify_or_bio_unlock`：当 keybag 已设密码、处于锁定态、密码长度
    为 0 且 `bio_unlocked_active(now)` 时，消费一次性 BioUnlocked 令牌并把 keybag 置为已解锁
    （清失败计数与退避）；否则保持 selector 42 原本的只读校验语义。
  - `kernel/iokit.cpp`：selector 42 改用 `verify_or_bio_unlock`；selector 9/12 共用的
    `aks_unlock_keybag_with_secret` 与 selector 42 的 ACM 分支在 `acm_unresolved` 时检查
    `bio_unlocked_active`，令牌有效则按空密码交给 `unlock()`/`verify_or_bio_unlock()` 消费，
    令牌无效时仍对已设密码设备 fail-closed 返回 `kReturnNotPermitted`。
- 主机测试（`tests/host/iokittest.cpp`）：跨进程设密用例增加：锁屏→布置 BioUnlocked→selector 42
  空密码校验成功并解锁（bits 0x15→4）；未布置令牌时 selector 42 ACM 句柄返回 `0xe00002e2` 且
  保持锁定；布置令牌后 selector 42/12/9 的 ACM 句柄均成功消费令牌并解锁（bits 0x15→4）。
- `scripts/test-host.sh build` 重新编译通过 `build/host/iokittest` 与 `build/host/biometrictest`
  （x86_64 环境仍无法运行 arm64 二进制，未真机验证；仅推送源码，不推送 APK）。该逻辑只依赖
  keybag/selector 语义，27.2.1 与 27.3.1 上一轮已核对一致的 MobileKeyBag/AppleKeyStore 调用约定
  共用同一实现。


## 2027-01-02 27.2/27.3 MobileKeyBag 的 xART keybag 判定位（selector 7 bit22）与配置字典完整字段

- 反汇编 27.2.1 `MobileKeyBag._KBChangeSystemNonSeSecret` 与 `_KBisxARTBasedKeyBag`：
  `_KBisxARTBasedKeyBag(handle)` 调 `aks_get_lock_state`（AppleKeyStore selector 7，`scalar_out[0]` 为 32 位状态），
  读取其中第 3 字节 bit6（即状态位 **bit22，0x400000**）判断 keybag 是否由 SEP/xART 托管。真机 iPhone 为 1。
- 此前 selector 7 只返回低位状态（1/2/4/16），bit22 恒为 0，于是 27.2 keybagd 把设备当成“非 xART”并进入旧
  `_KBChangeSystemNonSeSecret` 分支：该分支在 selector 15 后检查返回的临时句柄必须 **!= 原 handle 且 != -1**；
  我们的 selector 15 对单 keybag 模型回显原 handle（0），会直接命中错误分支返回失败；而且旧分支还会额外调用
  selector 5。该失败不会进入后续 epilogue，设置里点「打开密码」/提交新密码就表现为无反应或失败。
- 修复：selector 7 在所有版本返回 `lock_state | (1<<22)`（真机 iPhone 同样置位；低位 1/2/4 与 BioUnlocked bit4 不变）。
  置位后 `_KBChangeSystemNonSeSecret` 走 xART 分支：只调用 selector 15 + selector 105（epilogue，4 个标量
  `[handle, newSecretPtr, newSecretLen, isACM]`，无输出），不再要求临时句柄不同于原句柄，也不再强制 selector 5。
- 同时按 27.2/27.3 `_aks_get_configuration` 反汇编补齐 selector 31 配置字典（见上）：它通过
  `_der_dict_iterate` 只匹配 `gp/bd/mua/epp/etp/cf/uuuid/guuid/ri/rf/rti/ms/mbe/cmpg/cpg` 15 个短键；
  UUID 字段必须 DER OCTET STRING（tag 0x04，16 字节），`ms/mbe` 必须 DER BOOLEAN（tag 0x01），其余为 DER INTEGER。
  未请求的键虽可能被忽略，但去掉 `cap` 避免依赖未定义行为。
- 主机测试更新：selector 7 无密码状态断言 `6 | (1<<22)`，跨进程/BioUnlocked 状态辅助掩码保留低位与 0x10；
  selector 31 断言 15 个短键完整、布尔/ OCTET STRING 编码正确且不含 `cap`。

## 2027-01-02 27.2/27.3 ACM 口令凭据的真实序列化布局、0x0f 替换命令与类型 2 判定

- 反汇编 27.2.1 LocalAuthenticationCore（`_ACMContextAddCredentialWithScope` /
  `_SerializeAddCredential` / `_ACMContextReplacePassphraseCredentialsWithScope` /
  `_Util_AllocCredential` / `_LibCall_ACMCredentialSetProperty`）：
  - ACMCredential 类型：`2 = ACMCredentialDataPassphraseEntered`（data 136 字节：
    `purpose u32 + length u32 + 128 字节口令`），
    `13 = ACMCredentialDataPassphraseExtractable`（data 132 字节：`length u32 + 128 字节口令`）。
    类型 `1/10` 分别是 PasscodeValidated / PasscodeValidated2，类型 `5` 是 data 长度 0 的通用
    ACMCredential，类型 `7` 是 UserOutputDisplayed——5/7 都不是口令凭据本身；仅
    `ContextSetData(0x28)` 的 type 参数与凭据类型无关（profiled 仍可用 5/7 当密码载体）。
  - 命令 0x05 / 0x0f 的 payload 布局是
    `[ctx id 16B][credential header 32B][data dataLen][scope u32]`，credential header 为
    `type(+0) u32, version(+4) u32, ... , dataLen(+28) u32`，data 从 payload +32 开始；
    旧实现按紧邻的 `[ctx][type][len][data]` 解析，会把 header +4 的 version=1 当成长度或把
    整个 136 字节结构当作密码。host 测试也用了这种错误简化布局，已一并改成真实布局。
  - 命令 `0x0f ACMContextReplacePassphraseCredentialsWithScope`（`_SerializeReplacePassphraseCredential`
    直接跳转 `_SerializeAddCredential`）此前未处理，会落到 unsupported，导致 27.2/27.3 用
    replace 命令写新 ACM 凭据的流程在 selector 15 前就失败；现已按同一布局解析并保存。
  - 命令 `0x04 ContainsCredentialTypeEx`：仅类型 1/10 映射到“验证态”，类型 2/13 必须查软件凭据库；
    旧实现把类型 2 当验证态，会误报不存在。新增 host 断言覆盖该路径。
- `0x28` 的 `_LibSer_StorageSetData_Serialize` 布局经核对确为
  `[ctx16][type u32][dataLen u32][data][parameters...]`，原实现正确，保持不变。
- 主机测试 `scripts/test-host.sh build` 已编译通过（EXIT=0）。

## 2027-01-02 27.2/27.3 selector 15 options 位语义纠正（UseMementoBlob/OverrideMemento/ACM）

- 反汇编 27.2.1 `_MKBKeyBagChangeSystemSecretOpts` / `__MKBKeyBagChangeSystemSecretOpts`：
  选项字典只有两个键——`OverrideMemento` 与 `UseMementoBlob`，内层编码为
  `bit0 = UseMementoBlob`、`bit1 = OverrideMemento`；`_MKBKeyBagChangeSystemSecretWithACM`
  与 `WithACM` 包装层固定 `orr #4`，所以 **bit2 才表示 newSecret 是 16 字节 ACM 上下文句柄**。
  bit0 与“旧 secret 是否为 ACM 句柄”无关；旧实现把 bit0 当 old ACM，导致：
  1) 首次设密码时若 keybagd 传 `UseMementoBlob` 且带 16 字节非空占位/memento 旧载荷，
     `read_acm_secret` 在 scrd 查不到就返回 `kReturnNotPermitted`；
  2) 已有密码时同样可能把 memento 载荷误判成 NotPermitted，而不是按旧密码校验。
- 修复（`kernel/iokit.cpp` selector 15）：
  - 选项常量改为 `old_use_memento = options & 1`、`old_override_memento = options & 2`、
    `new_is_acm = options & 4`；
  - `!had_passcode`（首次设置）无条件忽略旧载荷，`old_pwd` 保持空，避免
    `set_passcode(!passcode_set_, old_len>0)` 返回 `kAuthFailed`；
  - 已有密码时旧 secret 仅在长度为 16 且 scrd 命中时按 ACM 解析，未命中则回退原始字节作为
    旧密码交给 `set_passcode` 校验；memento 选项只写诊断日志（不记录密码字节）。
- 主机测试（`tests/host/iokittest.cpp` 跨进程 ACM vault 用例）：在删除密码后新增
  `options=1|4 (UseMementoBlob+ACM)` + 16B 非空旧占位载荷 + 子进程 ACM 句柄的首次设置断言
  （selector 15 返回 0、selector 7 显示已设密码），随后再次用 ACM 句柄删密并确认回到 6。
