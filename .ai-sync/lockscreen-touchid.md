> 2027-01-02：用户要求指纹/密码照上游，本分支功能已由 t78a6x 全部回退（kernel AKS/SEP、guest/touchid、fwprep mesa 作业、构建/文档引用）。本文仅作历史记录。

# lockscreen-touchid — 软件 SEP 指纹模型 + ACM 生物识别策略 + 密钥签名构建（上游 0.15.1）

- 分支：`ai-sync/lockscreen-touchid`，基线 `origin/main` = `13004d19`（已含上游 `tiann/iDroid` `v0.15.1` = `666fa2a1`，`git merge-base --is-ancestor 666fa2a1 origin/main` 为真，上游 main 至今仍指向 `666fa2a1`，无需再次合并；`git describe` 得到 `upstream-v0.15.1-191-g13004d19`，APK 版本名带 `0.15.1` 前缀）。
- 签名密钥：用户上传的 `iDroid-plus-debug.keystore`（PKCS12、别名 `androiddebugkey`、库/键口令 `android`、证书 SHA-256 `72:D7:27:D4:A1:7F:7D:B6:D9:32:95:AE:7E:98:79:B1:59:5B:1E:CF:66:CA:19:21:BE:F8:34:36:49:B3:30:A7`）与仓库 CI secret `ANDROID_KEYSTORE` 是同一个（详见 `.ai-sync/apk-sign.md`）。密钥只从环境变量/CI secret 读取，不入仓库、不入日志。

## 改动

1. `kernel/sep.h`（软件 Enclave）：
   - sbio 端点由「恒无传感器」桩升级为可持久化的指纹模板模型：`kSbioEnroll`（16 字节模板 id，最多 5 枚，重复/全零/错长被拒，满额 `kNoResources`）、`kSbioVerify`（匹配 `kOk` 并可在带 `now`/`ttl` 时标记生物识别验证态，不匹配/过短保持 `kAuthFailed`）、`kSbioGetState`（`{已录入枚数, 0}`）、`kSbioDelete`（16 字节删单枚；空输入清空全部，无模板 `kNotFound`）。
   - scrd 端点新增 `kScrdMarkBiometry`(14) / `kScrdIsBiometryVerified`(15) / `kScrdClearBiometry`(16)；`CredentialVault` 增加生物识别验证态（复用窗口同密码 300 秒），`clear_verified()`（锁屏/改密/删密）一并清除。
   - 状态记录 `sep-state.bin` 升到 v5（`IDENST05`/ver 5，末尾 `bio_count + 5×16` 模板槽）；恢复兼容 v5→v1，v4 及更早视为无模板；v5 校验枚数上限、未用槽全零、已用槽非零且不重复，损坏整条拒绝。
2. `kernel/acm.h`：新增 `device_owner_policy_name` / `biometry_policy`（`DeviceOwnerAuthentication` 与 `DeviceOwnerAuthenticationWithBiometrics` 可由 SEP 指纹验证态满足，`...WithWatch` 不行）。
3. `kernel/iokit.cpp`：
   - ACM 命令 0x03（phone）：上下文密码未验证时，若策略允许生物识别且 `kScrdIsBiometryVerified` 为真则返回 `kSatisfiedPolicy`，否则维持 `kUnsatisfiedPasscode`。
   - AppleKeyStore selector 15：已设密码时删除密码（新密码为空）在退役 akpu 保护类密钥之外，追加 `kSbioDelete` 空输入清空全部指纹模板。
   - `sep-state.bin` 恢复尺寸判断接受 v4 记录（`kV4StateRecordSize`）。
4. `scripts/build-apk.sh` + `app/build.gradle.kts`：`IDROID_KEYSTORE`（并用 `IDROID_KEYSTORE_PASS`、`IDROID_KEY_ALIAS` 覆盖默认 `android`/`androiddebugkey`）可指向维护者密钥，脚本复制到 `build/debug.keystore`（chmod 600），每次构建用 `keytool -list` 打印签名证书 SHA-256；Gradle 从环境变量读取库/键口令与别名候选，默认行为不变。
5. 测试：`tests/host/septest.cpp` 新增 sbio 录入/校验/删除/上限、生物识别验证态与过期、v5 持久化往返与 v4 兼容、未用槽夹带数据被拒；`tests/host/acmtest.cpp` 新增 `biometry_policy` 断言；`tests/host/iokittest.cpp` 新增 `test_sep_biometry_policy`（ACM 0x03 三种策略、锁屏清除、删密清空模板）。
6. 文档：`docs/touch-id.md`（软件 SEP 指纹模型、边界、验证状态）、`docs/building.md`（签名环境变量）。

## 本地验证（Linux x86_64，g++ 11.4）

- `c++ -std=gnu++20 -O2 -fno-exceptions -fno-rtti tests/host/septest.cpp -o /tmp/septest && /tmp/septest` → `SEP_TESTS_DONE failures=0`（272 项 ok）。
- `akstest` → `akstest: all ok`；`acmtest` → `acmtest: all ok`。
- 用上传密钥库跑 `keytool -list -keystore … -storepass android` 确认别名 `androiddebugkey` 与证书 SHA-256 `72:D7:27:…:30:A7`。
- 本机无 Android SDK/NDK/clang/docker：`kernel/iokit.cpp` 与 `iokittest` 不能本地编译，由 CI 验证。

## 附带修复：解锁 host 构建（与 PR #4 同内容）

- 现象：`test.yml` 的 `build-host` 在 main 上失败：`ld.lld: error: undefined symbol: idroid::proc::swap_policy_active(long)`（`locktest.cpp` 引用），导致 `local` 作业被跳过、`iokittest` 无法在 CI 编译运行（PR 基线 `13004d19` 已如此）。
- 原因：`swap_policy_active` 定义位于 `kernel/proc.cpp` 的匿名命名空间内，外部链接不可见。修复：把该函数（连同注释）上移到 `namespace {` 之前，并把 `tests/host/procsignaltest.cpp` 的时间线按 180 秒 boot grace 前移、为 >6.5 GiB 场景补足进程数——两处都与 `ai-sync/store272-inline-hooks`（`8fc7d93b`）中的同名修复逐字节一致，合入时不会产生语义分歧（至多文本冲突，保留任一份即可）。
- 结果：run `53022541144` 中 `build-host` 已由红转绿，`local` 作业得以实际运行（其首个失败 `procsignaltest` 即上述第二处，已修复后重跑）。

## 签名密钥落地：ANDROID_KEYSTORE secret（2026-12-31 19:20 UTC）

- 发现：PR 首次 `APK` run（`53021590222`）的 artifact 用**临时生成**的密钥签名，证书 SHA-256 为 `83:DD:09:…:CE:E5`，不是用户提供的 `72:D7:27:…:30:A7`。查看 main 的 APK 日志（run `52994844825`）同样有 `no ANDROID_KEYSTORE secret: signed with a key made for this run` 警告；`GET /repos/hmascs/iDroid-plus/actions/secrets` 当时 `total_count: 0`——仓库里没有这个 secret，CI 一直在用每轮临时密钥签名。
- 处理：用仓库管理权限把用户上传的 `iDroid-plus-debug.keystore`（base64）经 sealed-box 写入仓库 Actions secret `ANDROID_KEYSTORE`（`PUT …/actions/secrets/ANDROID_KEYSTORE` → 201，随后列表显示该 secret；密钥内容不进入仓库/日志/本记录）。
- 防回归：`.github/workflows/apk.yml` 的 `APK` 步骤新增校验证书——当 `Signing key` 步骤输出 `signed=true` 时，比对 `keytool -list` 读出的 keystore 指纹与 `keytool -printcert -jarfile` 读出的 APK 证书，不一致即失败并打印两者。

## CI 结果（代码 head `a8d33aca`，PR #5 https://github.com/hmascs/iDroid-plus/pull/5）

- **Test**（run `53024507153`，https://github.com/hmascs/iDroid-plus/actions/runs/53024507153）：
  - `plan` ✅、`build-ikernel` ✅、`build-host` ✅（修 `swap_policy_active` 链接后由红转绿）、`local` ✅（aarch64 runner 上实际运行全部 host 测试：`iokittest` 含 `test_sep_biometry_policy`、`septest`、`akstest`、`acmtest` 全部通过）。
  - `checks` ❌ 与 `guest` ❌ 为 main 既有红（与本分支无关）：`checks` 是 `FirmwareDownload.java`/`UpdateCheck.java`/`AndroidFolder.java` 等 Host Python 编译测试缺符号（main run `52994844805` 同样失败）；`guest` 是既有的 `FAILED persona`。`scripts`/`fwprep` 被 plan 跳过。
- **APK**（run `53024507207`，https://github.com/hmascs/iDroid-plus/actions/runs/53024507207）：✅ `build` 成功；日志 `Certificate fingerprint (SHA-256): 72:D7:27:…:30:A7`、`APK signing certificate SHA-256: 72:D7:27:D4:A1:7F:7D:B6:D9:32:95:AE:7E:98:79:B1:59:5B:1E:CF:66:CA:19:21:BE:F8:34:36:49:B3:30:A7`（新加的 apk.yml 校验步骤通过）、`build-apk.sh: version 0.11.0-main-225b97c-1214-gf606effc (2576)`（PR 的浅克隆使 `git describe` 只看到本地能取到的 tag，未显示 0.15.1；版本名来源见 `scripts/build-apk.sh`）。
  - artifact `iDroid-plus-f606effc`（122,710,821 字节）已下载校验：`sha256 = 45f84401ba9c977b79c77818afdb0d907eedaeb806e1cb378356914386e9fe95`（与 `.sha256` 一致）；`keytool -printcert -jarfile` → `SHA256: 72:D7:27:D4:A1:7F:7D:B6:D9:32:95:AE:7E:98:79:B1:59:5B:1E:CF:66:CA:19:21:BE:F8:34:36:49:B3:30:A7`，`Owner: C=US, O=Android, CN=Android Debug`，有效期 2026-11-05 → 2056-10-28（即用户上传的 `iDroid-plus-debug.keystore`）。
- **Docker**（run `53024507222`）✅。
- **PR hygiene** ❌：main 既有的 `gpu/patches/panvk/…` 缺 `Upstream-Status` 一类检查（main run `52994844823` 同样失败）。
- 说明：后续提交只改 `.ai-sync` 记录（文档），代码保持 `a8d33aca`。

## 待办 / 待 CI 结果

- 推送分支、开 PR，等待 `apk.yml`（签名构建，下载 artifact 并用 `keytool -printcert -jarfile` 核对证书指纹）与 `test.yml`（`local` 作业编译运行 iokittest/septest/acmtest）。
- 运行结果与链接补记到本文件。
- 边界：完整 iOS 侧 Touch ID（`biometrickitd` + `libBKDM1` + `mesa` 插件）仍未接入；软件 SEP 的 sbio 尚无 guest 可达调用路径；本轮只完成模型层与策略判定的语义和回归测试。

## K90 Mesa 参考适配：libBKDM1 + /dev/annibale-fp + BioUnlocked（本轮，未验证真机）

参考 `https://github.com/iola1999/hackios-redmi-k90-annibale`（MIT，子模块 `hackios-xnu-userland`/`hackios-xnu-kernel`，HEAD `fe9f47e9`）。

- `guest/touchid/`（新增）：K90 的 `bkdm1_mesa.m`、`bkdm1_private.h`、`bkdm1_policy.h`、`bkdm1_alignment.h`、`bkdm1_catacomb.inc`、`bkdm1_trace.inc`、`annibale_fp.h` 与 MIT 许可。差异：本地定义 `__osLog`/`__osLogTrace`（去掉对 BiometricSupport 私有数据符号的依赖）；`ks_get_device_state` 缓冲 50 → 112 字节（总 128）。
- `scripts/build-touchid.sh`（新增）：macOS/Xcode iPhoneOS SDK 下 `clang -arch arm64e -Os -fobjc-arc -dynamiclib -Fguest/touchid/stubs -framework Foundation -framework IOKit -framework BiometricSupport -framework BiometricKit` 编译 `/usr/lib/libBKDM1.dylib`，ad-hoc 签名并 `nm -gU` 检查 `_BKDMInitialize`/`_BKDMTerminate`；`.github/workflows/apk.yml` 的 ios job 调用它并把 `guest-touchid` 打进 ios artifact；`scripts/build-apk.sh` 打包到 `assets/touchid/` 并追加 MIT 许可到 `NOTICES.txt`（缺失时打印 `iOS Touch ID unavailable`）。
- `kernel/biometric.h`（新增）+ `tests/host/biometrictest.cpp`（新增）：纯逻辑 `idroid::biometric::Model`（5 枚上限、slot 1..5 复用、3 步录入、UUID 去重、uid 过滤匹配、4 种删除模式、464 字节 `IDBIO001` v1+CRC32 持久化、restore 校验、SEP 枚数对账、关屏取消、cancel/pending）与 K90 `annibale_fp.h` 结构体/ioctl 号的 static_assert；测试 70 项 `BIOMETRIC_TESTS_DONE failures=0`。接入 `scripts/test-host.sh`。
- `kernel/sep.h`：Keybag 新增 `BioUnlocked` 状态机（`sls=7`、`ss|=0x10`、`lock_state` bit4、`arm_bio_unlock(now,ttl)` 要求已设密码/首次解锁后/锁定/无退避/失败未满，空密码 `unlock` 有效期内消费一次；锁屏/改密/删密/失败/恢复/lock 清除）；`state_ss(now)`/`device_state_sls(now)`；默认 `now=kNoTime` 保持旧调用行为。
- `kernel/iokit.h` / `kernel/iokit.cpp`：导出 `bio_sep_enroll/verify/delete/enrolled`、`aks_arm_bio_unlock`、`aks_drop_bio_unlock`、`aks_notify_lock_state`；`IOServiceAddInterestNotification` 新增 `AppleKeyStore` + `IOGeneralInterest` 注册；锁屏/解锁/改密成功向 `AppleKeyStore` 发 84 字节 packed `kMiniAKSLockStateEvent`（`0xe3ffd00d`）；selector 7/17/35 使用带时间的 lock state（BioUnlocked 期间后续解锁走 bio 验证态）。
- `kernel/bsd.cpp`：新增 `/dev/annibale-fp` 虚拟驱动（仅 `--touch-id` + phone + `g_exe_path` 为 biometrickitd 时允许打开）：12 个 ioctl 全量实现（GET_STATUS/PROBE/TOKEN_TEST/LIST/ENROLL_BEGIN/ENROLL_STEP/MATCH/CANCEL/DELETE/DISPLAY_STATE/DROP_UNLOCK/WAIT_FINGER）；身份目录 `<root>/private/var/db/idroid/bio-identities.bin`；ENROLL/MATCH 经 `<root>/../biometric.sock` 请求 Android 指纹框（`AUTH <enroll|match> <ms>\n` → `1\n`/`0\n`，peer uid 校验）；match 成功 `bio_sep_verify(uuid)`、`for_credential_set` 给 `acm_granted`、`for_unlock` 调 `aks_arm_bio_unlock(30)`；失败/取消 15s 抑制；关屏取消 pending + drop unlock + 清 scrd；取消经 `IOC_CANCEL` 关闭 prompt 连接。
- Android：新增 `BiometricHost.java`（`<home>/biometric.sock` 本地 SOCK_STREAM 服务，peer uid 校验，每次一条 `AUTH`，UI 线程调用 `BiometricLink.authenticateCancellable` 弹 `BiometricPrompt`，断开/超时用 `CancellationSignal` 取消、只回一次，activity onStart/onStop 生命周期）；`BiometricLink.java` 抽出可取消 `authenticateCancellable` + 回调 once 保护（复用现有字符串，不改文案/界面）；`MainActivity.java` 在 `haptics` 旁接线 `biometricHost` 开/关；`GuestFiles.java` 把 `assets/touchid/` 装到 guest `/usr/lib`。
- `tools/fwprep/launchd.go`：`ownJobs` 在 `/usr/lib/libBKDM1.dylib` 存在时写入 `com.apple.biometrickitd.mesa` 作业（`/usr/libexec/biometrickitd -module 1`，独占 `com.apple.biometrickitd` MachServices，notifyd LaunchEvents，去 `_LimitLoadToDeviceTree` 以兼容 Touch ID 关闭时插件返回 ENODEV），移除固件 `com.apple.biometrickitd.pearl` 及其它 biometrickitd 作业；插件不在时不改动固件作业；cache stamp `own-v6` → `own-v7`（加 `bio=%t`）；`launchd_test.go` 新增 `TestMesaBiometricJob`。
- 文档：`docs/touch-id.md` 重写为 Mesa 适配现状 + 已知边界/未验证风险。

本地验证：`biometrictest` failures=0；`septest` failures=0；`tools/fwprep/with-apfs.sh test -run 'TestMesaBiometricJob|TestEnsureOwnJobs|TestDNSJob'` PASS；`sh -n scripts/build-touchid.sh scripts/build-apk.sh` 通过。本机无 Android SDK/NDK/Xcode：`kernel/bsd.cpp`/`iokit.cpp`、`BiometricHost.java`、`bkdm1_mesa.m` 的编译与真机/CI 结果待下节补记。

未验证风险：iOS 27.2 BiometricSupport/BiometricKit 私有 ABI 与 K90 23G90 的差异；biometrickitd 路径/沙盒及能否 open `/dev/annibale-fp`；SpringBoard/coreauthd 是否消费 `kMiniAKSLockStateEvent`/BioUnlocked；`build-touchid.sh` 在 Xcode 27.2 下的实际编译；BiometricPrompt 与 Activity 生命周期竞争；全部链路未真机启动验证。

## K90 Mesa 适配：CI 结果（head `4de58e7b`，PR #5）

- 第一次推送 `b5b7f98b` 的 Test `build-host` 失败：`kernel/iokit.cpp:9765` 使用了未定义的 `kIOServiceMessageNotificationType`（`kernel/battery.cpp` 内部常量），改为字面量 `160`（`41ba54de`）后 `build-host`/`build-ikernel`/`fwprep`/`local` 全绿。
- 第一次 APK ios 作业（`41ba54de`，run `53029863688`）在 `scripts/build-touchid.sh` 链接时失败：`ld: Shared cache eligible dylibs cannot use '-undefined dynamic_lookup'`。修复：引入 K90 的 `guest/touchid/stubs/BiometricSupport.framework/BiometricSupport.tbd` 与 `BiometricKit.framework/BiometricKit.tbd`，链接改为 `-Fguest/touchid/stubs -framework BiometricSupport -framework BiometricKit`（去掉 `-undefined dynamic_lookup`），`4de58e7b`。
- 最新 CI：
  - APK run `53031230453`（https://github.com/hmascs/iDroid-plus/actions/runs/53031230453）：`ios` ✅（日志确认编译 `build/guest-touchid/libBKDM1.dylib` 并出现在 `tar -tf` 的 `guest-touchid/libBKDM1.dylib`）、`build` ✅（构建并签名 `iDroid-plus-0a360669.apk`，artifact id `18357616760`，122,759,672 字节，证书 `72:D7:27:…:30:A7`，`build-apk.sh` 未打印 `no build/guest-touchid`）。`release`/`beta` 在 PR 上按预期 skipped。
    - 已下载 artifact（zip `122,759,672` 字节）核验：`iDroid-plus-0a360669.apk` 127,773,330 字节，`sha256 = 9d5d6d2316fc1688046b74cb2c6864f80757cb5dd027b611e5d9ab807917bc2b`；`unzip -l` 含 `assets/touchid/libBKDM1.dylib`（169,648 字节，`file` = Mach-O 64-bit arm64e PAC00 dylib），`assets/NOTICES.txt` 含 MIT 许可；`lib/arm64-v8a/libfwprep.so` 内 `strings` 命中 `com.apple.biometrickitd.mesa`。已复制到对话目录 `iDroid-plus-0a360669.apk` + `.sha256`。
  - Test run `53031230500`（https://github.com/hmascs/iDroid-plus/actions/runs/53031230500）：`plan` ✅、`build-host` ✅、`build-ikernel` ✅、`fwprep` ✅、`local` ✅；`checks` ❌、`guest` ❌（`FAILED persona`）仍是 main 既有红。
  - 更早一次 run `53029863539`（head `41ba54de`）：`build-host` ✅、`build-ikernel` ✅、`local` ✅、`fwprep` ✅；`checks`/`guest` 同样为既有红。
- 真机端到端（未执行，移交步骤）：安装 APK → 设置开启 Touch ID（走 Android BiometricPrompt）→ 启动 → 锁屏后验证锁屏界面出现指纹并解锁；采集 `log stream --predicate 'process == "biometrickitd"'`、`/dev/annibale-fp` 打开日志、SpringBoard 锁屏状态，确认 enroll/match/keybag BioUnlocked 链路。若插件在 iOS 27.2 加载失败，回退为不安装 `libBKDM1.dylib` 时 fwprep 不替换 pearl job（当前行为：插件存在即替换，慎用旧版 APK 残留文件）。

## 2027-01-01：27.3.1 改为设置内可选升级，默认停留 27.2.1（真机字体/白屏反馈跟进）

- 用户反馈安装 `0a360669` 后真机出现“字体全部消失、应用打开后一片空白”并附主屏截图（1080×2376；图标无文字标签、中央 2×2 白色虚线占位、只渲染出方形区域）。仓库记录显示 27.3.1 仅完成首启 screen-class 修复，完整固件与真实数据升级仍未真机验收，且 27.2.1→27.3.1 升级线曾出现 dyld_shared_cache 补丁失败记录；本轮按用户要求把 27.3.1 收敛为“默认不提示、设置内可选且明确警告”，不触碰 27.3.1 的字体/主屏实现。
- `SystemMaintenance.redirect`：启动时不再因已安装版本较旧而跳转维护页或自动弹升级框，只有已有维护任务运行中才恢复维护页；删除 `offered` 集合。
- `MaintenanceActivity`：启动流程不再自动 `update()`；手机进入“系统更新与用户数据”页时始终显示 27.3.1 未对齐警告（含已升级后回退指引）；升级确认框与版本选择框也显示同一警告。设置内升级 27.3.1 入口保留。
- `Device.downloadFirmware`：新装默认固定为 iOS 27.2.1，即使存在遗留 27.3 下载目录也不再默认选 27.3.1；设置中仍可显式选择/升级。
- 文案：`values`/`values-zh` 的 `maintenance.xml` 新增 `maintenance_ios273_warning`，`plus_ui.xml` 更新 `welcome_phone_firmware_detail`；README、ENGINEERING 更新。`python3 tests/android/test_translations.py` 与 `scripts/check-translations.py` 通过；`tests/host/test_phone_profiles.py` 因本机无 `javac` 无法运行。
- 未验证/风险：截图无法单独证明真机是 27.2.1 还是 27.3.1；若真机仍在 27.2.1 并复现空白，需要 logcat 与客体日志再定位。若已升级到 27.3.1，按提示在“系统更新与用户数据 → 切换系统及对应的数据”切回保留的 27.2.1 系统及数据（升级后的新增数据保留在新副本中）。

## 版本号说明：0.11.0-main 来自远端缺少标签，并非代码回退

- 代码已于此前合并上游 `tiann/iDroid` `v0.15.1`（`666fa2a1`，见 `git merge-base --is-ancestor v0.15.1 HEAD`），源码包含 0.15.1。
- APK 的 `versionName` 由 `scripts/build-apk.sh` 的 `git describe --tags --match 'v[0-9]*' --match 'upstream-v[0-9]*'` 生成。`origin` 远端此前只有到 `v0.11.1` 的旧标签（上游 `v0.12.0`–`v0.15.1` 标签未推送到 `hmascs/iDroid-plus`），CI 的 `fetch-depth: 0` 只能看到 `v0.11.0-main-225b97c`，于是把基于 0.15.1 的提交显示成 `0.11.0-main-225b97c-…`。这不是代码退回 0.11。
- 已补推 `v0.12.0`、`v0.13.0`、`v0.14.0`、`v0.14.1`、`v0.15.0`、`v0.15.1` 标签到 `origin`；后续 APK 构建版本名将显示为 `0.15.1-<提交数>-g<sha>`，versionCode 继续按提交数递增。

- CI 结果（head `dc11e213`，APK run `53088745951`，https://github.com/hmascs/iDroid-plus/actions/runs/53088745951）：`ios-kept` ✅、`build` ✅；日志 `build-apk.sh: version 0.15.1-204-g46f8a109 (2583)`，签名证书 `72:D7:27:…:30:A7`；artifact `iDroid-plus-46f8a109`（122,759,448 字节）已下载，APK 127,773,958 字节，sha256 `a256c5f9494715398193ecae925f4e063a22f5110c76be6433cb5cb32ad6de16`（与 `.sha256` 一致），`keytool -printcert -jarfile` 证书指纹一致；`assets/touchid/libBKDM1.dylib`（169,648 字节）存在。APK 已复制到对话目录 `iDroid-plus-46f8a109.apk` + `.sha256`。
- 本轮应用改动（启动不提示 27.3 升级、设置内可选并警告、默认 27.2.1、新装默认 27.2.1）已包含在该 APK 中；Test run `53088745941` 的 `checks` 仍为 main 既有红（`R.string.*`/`Notices` 桩类缺失），`plan`/`build-ikernel`/`fwprep` 通过，`build-host`/`guest` 结果以该 run 页面为准。

## 2027-01-01 续：真机字体消失/应用空白（GPU/RenderBox 方向）+ 下游 GPU 修复遍历

- 上游同步：合并 `tiann/iDroid` 最新 `6f3c0a6f`（`gpu/mesa: order rasterization-order reads in GMEM on a6xx (#6308)`，v0.15.1 之后唯一新提交）。
- 下游遍历：拉取 `tiann/iDroid` 全部可见 fork 元数据 2,620 个（GitHub forks API 27 页），对 2026-12-25 之后仍活跃的约 985 个 fork 做 `compare/main` 逐页对比；另检查全部 177 个 open PR 的标题/文件。旧分叉（如 tqmane、qmingo、fatxlist、FollowVocal/F18droid、Maitreya25 等）的多数 Adreno/XR10、堆纹理、RenderBox 改动已被 0.15.1 上游吸收，剩余高价值改动集中在仍在更新、直接基于当前上游的 open PR。
- 移植的 GPU/显示修复（均为上游未合并 PR，保留原作者与 Signed-off-by）：
  - #6343 `GPU: order private IOSurface reads after write-back`（私有 IOSurface 回写后的读取顺序/租约，避免并发下应用贴图空白）；
  - #6340 `GPU: preserve bounded rendering when scissor arrays are unused`（未使用 scissor 数组时保留 bounded rendering）；
  - #6284 `gpu: recover the display on the first present after Vulkan device loss`（首次 present 遇设备丢失时退出 host 由 Kernel.watchDisplay 恢复；已适配 fork 的 `presents_` 向量结构，并补 RGFX_STATUS_LOST 分支）；
  - #6023 `gpu: end a deadlock between a signalled event and its last reference` 与其 follow-up（event 端口监听者生命周期）；
  - #6296 `gpu: do not write back attachments a pass need not keep on tile-based GPUs`（tile GPU 不写回无需保留的附件，Adreno 830 上 Maps 实测周期下降，省带宽/降低发热）；
  - #5878 `gpu: retry a refused Shared slab...` + `recover from vkCreateBuffer memory pressure in the host pool`（Shared slab/缓冲池内存压力重试，减少贴图/应用空白）；
  - #6253 `gpu: fix washed-out colours with True Tone and Night Shift`（硬件 sRGB 视图探测，修正 True Tone/夜览发灰）；
  - #6285 `gpu: retain the busy app in a full guest ADPF session`（guest ADPF 满载时保留正在绘制的应用）。
  - 补丁序列已用 `scripts/test-gpu-patches.sh series` 验证：`reims-vgpu: matches` 与 `metal2vulkan: matches`（79 + 131 个补丁，可干净应用到 `gpu/sources.lock` 固定源码）。
- 针对本机 vivo V2463A（SM8750 / Adreno 830）字体全消失 + 应用空白的应用侧修复：
  - 上游 0.15.1 在全量系统驱动上默认开启 SwiftUI RenderBox GPU 渲染（`RB_DISABLE_GPU=0`）；高通 Adreno 8xx 在部分 Android 16/17 驱动上出现 `iconservicesagent` abort / RenderBox 索引缓冲失败 / SwiftUI 内容空白（上游 #4620、#4503 未关闭）。`Gpu.defaultsRenderBoxGpuOff()` 对 SM8xx / `sun` 硬件默认关闭 RenderBox GPU，保留设置内“显示 → SwiftUI GPU 渲染（RenderBox）”开关可手动重新启用；修改后需重启系统。
  - `Gpu` 增加 `renderbox_gpu` 偏好与带 Context 的 `addRenderingEnvironment` 重载；`DisplayPage.kt` 增加中文/英文开关与说明。
  - Mali 驱动选项缺失：`Gpu.hasDriver` 原先只检查 `nativeLibraryDir`；部分 Android 16/17 安装方式不把 `libvulkan_panfrost.so` / `libidroid_vulkan.so` 暴露在该目录，导致 PanVK 选项被静默隐藏。现增加 APK zip 内 `lib/<abi>/` 回退检测，选项标签改为“Mali GPU（PanVK）”；APK 内仍包含 Turnip/PanVK 两个驱动库。
  - 仍需真机确认：若设备仍在 iOS 27.3.1，请先在“系统更新与用户数据 → 切换系统及对应的数据”切回 27.2.1；当前无真机 logcat / `gpu-host.log` / `ikernel.log`，本轮未做真机验证。

## 2027-01-01 续二：字体消失/应用空白回归定位到指纹接入的 keybag 跨进程通知缺失

用户补充关键线索：“字体问题不是原来就有的，而是引入指纹等修改后才出现”。按构建时间与截图时间（12:05）核对：`f606effc`（03:41，尚未接入 `b5b7f98b` 的 Mesa/biometrickitd/AppleKeyStore 兴趣通知）与 `0a360669`（04:33，完整指纹接入）之间只差指纹相关提交，问题出现在 `0a360669` 之后。

- 根因（代码级）：`kernel/iokit.cpp` 的 `g_interest` / `g_nodes` 是每个 guest 进程 fork 后的进程私有状态；指纹匹配运行在 `biometrickitd` 进程，`aks_arm_bio_unlock()` 调用的 `aks_notify_lock_state()` 只遍历本进程的 `g_interest`，而监听 `AppleKeyStore` 锁状态的 `SBFMobileKeyBag` 在 SpringBoard 进程里，收不到 `0xe3ffd00d`（`kMiniAKSLockStateEvent`）。指纹解锁因此没有触发 SpringBoard 的 `BioUnlocked` 事件 4 与空口令消费流程，keybag 留在 `sls=7 / locked_=true`：系统 UI 看起来已解锁（`sls=7` 不是 effectively locked），但保护类密钥不可用，导致 `Data` 卷上的应用名称/资源读取失败，正好对应截图“图标可见但所有应用名称消失、应用打开全白”，而 `/System` 上的状态栏时间/日历文字仍能显示。
- 修复（提交 `d75b7dbb9`、`8e002eedd`、`c4dafc3c9`）：
  - `SepShared` 增加跨进程 `std::atomic<uint32_t> lock_generation`；每次 keybag 状态变化（锁屏、解锁、布置/撤销 BioUnlocked、改密）在释放 `keybag_lock` 后 `fetch_add + shm::futex_wake_all`。
  - 每个注册了 `AppleKeyStore` `IOGeneralInterest` 的 guest 进程在 `ensure_keybag_watcher()` 中启动一个本进程 watcher 线程，以注册时共享代次为基线等待 `shm::wait`；代次变化后在**本进程**调用 `aks_notify_lock_state()` 通知本进程的 `SBFMobileKeyBag`（含 `refs` 回填、`conforms` 匹配、进程 fork 后 `reset_after_fork` 重置 watcher 标志/锁）。这样 `biometrickitd` 的指纹匹配能把 `sls=7` 事件送到 SpringBoard，SpringBoard 消费空口令令牌后再广播 `sls=0`。
  - `kernel/sep.h`：`unlock()` 对“已经解锁且 `unlocked_since_boot_`”的重复空口令解锁返回 `kOk` 幂等成功，避免 SpringBoard 收到重复事件/重复空口令调用时把它当成密码错误重新锁定（`tests/host/biometrictest.cpp` 增加对应断言）。
  - Touch ID 资产/作业门控：`app/.../GuestFiles.java` 只在 `BiometricLink.enabled(c)` 为真时拷贝 `assets/touchid/` 并写入 `private/var/db/idroid/touch-id.enabled` 标记，否则删除标记与 `usr/lib/libBKDM1.dylib`；`tools/fwprep/launchd.go` 的 `ownJobs` 仅在标记+库都在时才替换 `com.apple.biometrickitd.pearl` 为 `com.apple.biometrickitd.mesa`，关闭时删除 Mesa 作业并从 `launchd.plist.orig` 恢复原生 pearl 作业；`launchdPruneStamp` 纳入 `touch0/touch1` 并按 `own-v8` 触发旧 root 重新从 `.orig` 生成缓存，`launchd_test.go` 覆盖开启/关闭/恢复与 stamp 期望。
- 同时仍保留上一节的 GPU 修复：上游 0.15.1 起默认开启的 SwiftUI RenderBox GPU 在 SM8xx（`sun`/SM8750/SM8850）默认关闭（设置内开关可手动开启），Mali GPU（PanVK）驱动选项用 APK 内 `lib/<abi>/` 回退检测恢复显示；8 个下游/上游 open PR 的 GPU/显示补丁（#6343/#6340/#6284/#6023/#6296/#5878/#6253/#6285）保留在 `gpu/patches/` 序列与 `gpu-host.cpp` 中。
- CI（head `c4dafc3c9`，https://github.com/hmascs/iDroid-plus/actions/runs/53106874621 与 53106874610）：
  - APK run `53106874621`：`ios-kept` ✅、`build` ✅（`GPU library` / `GPU host` / `Turnip, PanVK and libadrenotools` / `APK` / Android HID tests 都成功）；产物（PR merge commit `0cfe540a`）`iDroid-plus-0cfe540a.apk`，artifact zip 122,779,334 字节，APK 127,797,798 字节，`sha256 = 92bf9053fffc1ec7a71734e1c4522a645e6cb5a9dbbc4231e9555a1f08fa47f1`（与随附 `.sha256` 一致）；`unzip -l` 确认含 `assets/touchid/libBKDM1.dylib`（169,648 字节）、`lib/arm64-v8a/libvulkan_panfrost.so`、`libvulkan_freedreno.so`、`libidroid_vulkan.so`；`libfwprep.so` 字符串确认包含 `private/var/db/idroid/touch-id.enabled`、`touch0`/`touch1`、`own-v8`、`com.apple.biometrickitd.mesa`；`keytool` 签名证书 `72:D7:27:...:30:A7`（Android Debug）。
  - Test run `53106874610`：`plan` ✅、`build-host` ✅（含修复后的 `test_only_a_lost_present_ends_the_display_host`夹具与 `biometrictest`）、`build-ikernel` ✅、`fwprep` ✅、`local` ✅；`checks` ❌ 与 `guest` ❌（`FAILED persona`）仍为 main 既有红，与本轮改动无关。
- 真机待验证：安装新 APK 后若 Touch ID 保持开启，直接用指纹解锁锁屏应让应用名称和 App 内容恢复（事件 4 已能跨进程到达 SpringBoard）；若仍空白，请把新 APK 中 `logcat`（`iDroid`/`ikernel`）与客体 `gpu-host.log` 提供给下一轮排查。若设备当前在 27.3.1，请先在“系统更新与用户数据”切回/重装 27.2.1（本轮所有修复仍仅面向 27.2.1）。

## 2027-01-01 续三：真机关闭 Touch ID 后恢复，定位为 SpringBoard 兴趣通知注册在 AppleKeyStore 用户客户端端口被丢弃

- 用户真机验证：安装 `0cfe540a` 后在 iOS 27.2.1 仍白屏；**关闭 Touch ID（`BiometricLink` 关闭）后字体/应用恢复正常**，确认白屏/字体消失确实由 Touch ID 接入路径触发，不是 GPU 或 27.2.1 数据本身。
- 上一轮 `d75b7dbb9` 的跨进程 watcher 未生效的第二个原因：`SBFMobileKeyBag`（libaks `AKSEventsRegister`）把 `IOGeneralInterest` 注册在 **AppleKeyStore 用户客户端连接（IOConnect 端口）** 上，而 `kernel/iokit.cpp::serve()` 只在 `Kobj::kIoObject` 时设置 `node`；对 `Kobj::kIoConnect`，`node == -1`，旧 `case 2850/2869` 的 `node >= 0 && g_nodes[node].cls == "AppleKeyStore"` 条件不成立，直接落到 `out.ports.push_back(iterator_port({}))` 返回一个空迭代器端口——没有 `g_interest` 登记，也没有 `ensure_keybag_watcher()`，SpringBoard 永远收不到 `sls=7` 的 `kMiniAKSLockStateEvent`（`0xe3ffd00d`）事件 4，从而不执行 `_evaluateBiometricAttempt` → `_performNilPasscodeCheck` → `MKBUnlockDevice(NULL, opts)` 空口令消费，keybag 卡在 `BioUnlocked (sls=7, locked_=true)`，系统 UI 虽退出锁屏但保护类密钥不可用，表现为应用名称/图标文字缺失和 App 打开白屏。关闭 Touch ID 后 `--touch-id`/`/arm-io/mesa` 与 `biometrickitd.mesa` 均移除，用户用密码走 `sls=0`，因此恢复正常。
- 修复（本轮）：
  - `kernel/iokit.cpp` `case 2850/2869`：`interest_node` 在 `kIoObject` 时取 `node`，在 `kIoConnect` 时取 `conn->node`；当它为 `AppleKeyStore` 且 `type == "IOGeneralInterest"` 时，不管调用来自服务对象还是用户客户端连接，都创建 `g_interest` 记录（`c.node = interest_node`）并调用 `ensure_keybag_watcher(keybag_seen)`。
  - `kernel/ipc.h` / `kernel/ipc.cpp`：新增 `io_interest_create_connect(wake_port, connect)`，为 IOConnect 注册分配 `kobj = kIoConnect` 的服务引用端口，使 `aks_notify_lock_state()` 的 `io_interest_notify` 回调 `service` 参数仍是同一个用户客户端连接对象；`tests/host/iokittest.cpp` 补充对应桩函数。
  - 本地 `ANDROID_NDK=/home/user/ndk/android-ndk-r29 scripts/test-host.sh build` 已通过；待 CI 构建新 APK 后再交付真机验证。

## 2027-01-01 passcode IOKit ABI 修复（27.2.1）
- 用户反馈：关闭 Touch ID 时锁屏密码仍不可用。核对真实 libaks/AppleKeyStore 调用约定后发现三处阻断：
  - selector 15（change secret）真实调用要求至少 1 个标量输出并返回 tempHandle；旧实现要求 `scalar_out == 0`，直接 BadArgument，导致设置/修改/删除密码失败。现接受 7..12 个标量，成功时回显句柄，并支持收尾 selector 105（0x69）成功返回。
  - selector 9（unlock device）第 4 个标量 `isACM` 非 0 时密码指针是 16 字节 ACM 凭据句柄；旧实现把它当成 16 字节原始密码校验，导致密码解锁永远失败并累计退避。现按句柄从软件凭证库取密码；无密码设备且句柄未命中时按空密码处理。
  - selector 42（verify password）真实调用通过 5 个标量 `handle,isMemento,packedPtr,packedLen,isACM` 传 packed 指针；旧实现只读 inband 而拒绝真实调用。现支持标量指针与旧 inband 两种来源，按 isACM 解析 slot0 句柄 / 原始密码，并在非 ACM 且 slot1 为 16B 时验证成功后暂存密码，兼容可变 slot1 长度与最多 8 个 slot。
- 影响：设置密码、锁屏密码解锁、关闭/开启指纹时的密码回退都经过以上路径；这是“没开指纹密码也不可用”的直接原因，与 Touch ID 白屏问题相互独立。

## 2027-01-01 密码仍不可用：type=7 ACM 密码凭据 + options 位/返回码修正（27.2.1）

- 用户实测 `19bcc2c2c` 后密码仍不可用。对照真实 24B156 libaks/MobileKeyBag 与 23G90 hackios 实现，发现上一版虽接通了 selector 9/15/42 的调用形态，但三处语义仍与真机不一致：
  1. **密码写入 ACM 的类型是 7，不是 5**：`profiled`/ManagedConfiguration 通过 `ACMContextSetData(type=7)`（MCExtractablePasscodeContextWrapper）保存新密码，随后 `MKBKeyBagChangeSecretWithACM` 以 selector 15 `options=4` 把该 16B ACM 句柄交给 AKS。我们的 `sep_scrd_get_passcode` 只查 5/13，且软件凭据库单槽只保存一种类型，导致句柄查不到、`newSecret` 解析失败，设置密码被拒。现把类型 5/7/13 统一视为密码载体别名：`CredentialVault::get` 跨类型别名命中，`get_passcode` 依次查询 5/7/13，空长度 type=5/7 安全缓冲区不再抹掉已有密码；`sep_scrd_get_passcode` 也补上 type 7。
  2. **selector 15 的 options 位含义**：bit0（0x1）表示 oldSecret 是 16B ACM/memento 句柄，bit2（0x4）表示 newSecret 是 16B ACM 句柄（keybagd 改密/关闭密码时可能两段都是句柄且只有 bit2）。旧代码只要 bit2 就把 old/new 都当句柄，且句柄查不到时直接 `CredentialNotFound`。现按位分别解析；old 仅 bit2 且长度为 16 时先探测 ACM 句柄，查不到再回退原始字节；new 为 ACM 句柄时查不到 fail-closed 返回 `NotPermitted`，不再把句柄字节当密码；无密码设备的无效旧句柄按空旧密码处理。
  3. **返回码不符合 MobileKeyBag 映射**：错误密码应返回 `kIOReturnNotReadable (0xe00002ce)`（MKB 映射为密码错误），退避中返回 `kReturnPolicyError (0xe007c008)`（MKB 映射为 DeviceIsBlocked），未解析 ACM 句柄返回 `kIOReturnNotPermitted (0xe00002e2)`。旧版返回 `0xe007c006` 会被 MKB 当成 Unexpected error（-1），UI 既不能正确提示错误密码也不走标准退避；现 selector 9/15/42 统一按 `blocked_before` 和 `kAuthFailed` 映射。`MobileKeyBag.__MKBVerifyPasswordWithContext` 对 `0xe007c015` 的 ACM 重试分支仅作为“需要 ACM 上下文”的特殊返回，软件模型不返回该码。
- 兼容性处理：selector 42 仍保留旧 inband-only（标量数 < 5）的 slot0 空+slot1 句柄兼容，但真实 5 标量 ABI 只把 slot1 当验证后挂载密码的 ACM 上下文；selector 42 非 ACM 验证成功后仍按 slot1 写回 type 5 并 `MarkVerified`。
- 补齐 27.2.1 ACM 客户端可能用到的命令：`0x0d ContainsPassphraseCredentialWithPurpose`、`0x10 RemovePassphraseCredentialsByPurposeAndScope`、`0x35 LibCall_ACMContextCopyData`（keybagd 改密时复制凭据），并让 `0x28 ContextSetData` 的 dataType 与 GetData 一致地取低 16 位。
- 本地验证：`akstest`、`septest`、`acmtest`、`biometrictest` 均通过（`SEP_TESTS_DONE failures=0` 等）；`kernel/iokit.cpp` 通过 g++ 语法检查；`tests/host/iokittest.cpp` 中旧错误码断言更新为 `0xe00002ce`。

### 27.3.1（24C101）兼容性核对（同一轮）

- 从 27.3.1 iPhone14,7 IPSW 的 `141-81792-113.dmg.aea` 内提取 `com.apple.dyld` 共享缓存，再抽出 27.3.1 的 `AppleKeyStore`（902,344 B）与 `MobileKeyBag`（272,136 B），与 27.2.1（24B156）逐函数归一化反汇编对比：
  - `AppleKeyStore`: `_aks_change_secret_with_kek`（selector 15、12 标量）、`_aks_unlock_device_with_acm`（selector 9、4 标量）、`__aks_change_secret_epilogue`（selector 105、4 标量）**逐指令一致**；`__aks_verify_password` 仅有一条字符串地址引用不同（selector 42、5 标量，其余一致）。
  - `MobileKeyBag`: `_convertAKSErrorToMKB`、`__MKBVerifyPasswordWithContext`、`_MKBKeyBagChangeSecretWithACM`、`_MKBVerifyACMPasswordWithContext` **逐指令一致**，错误码映射（`0xe00002ce`→密码错误、`0xe007c008`→DeviceIsBlocked、`0xe007c015` 特判）在 27.3.1 保持相同。
- 结论：本轮所有 AKS/ACM 密码与 Touch ID 修复（type 5/7/13 密码凭据、selector 9/15/42/105、ACM 0x0d/0x10/0x35、错误码契约）均为跨 27.2.1/27.3.1 通用的协议层修复，不依赖 27.2.1 私有布局；无需按版本拆分逻辑。Android 侧仍默认 27.2.1，设置中保留带“功能未完全对齐 27.2.1”警告的 27.3.1 可选升级。
- 同时修复上一提交引入的一处本地测试回归：`CredentialVault::get` 恢复按类型精确匹配，密码别名只在 `get_passcode`（读密码）中按 5→7→13 顺序回退，保证 ACM `Contains(type=7)` 不会在只写入 type=5 时误报存在（`tests/host/iokittest.cpp` 既有断言恢复通过）。

## 2027-01-01 Touch ID 主开关统一 + 27.3 补丁对齐（未真机验证）

- Android 侧：删除默认关闭的二次开关 `guestTouchIdMesa`（`BiometricLink.KEY_MESA`/`mesaPluginEnabled`/`setMesaPluginEnabled`、`HardwarePage` 第二个实验开关、`settings_touch_id_mesa`/`settings_touch_id_detail_plugin` 文案）。`nativePluginEnabled(c)` 等价 `enabled(c)`：只开 Touch ID 主开关即同时传 `--touch-id`、装 `/usr/lib/libBKDM1.dylib` 并写 `touch-id.enabled`，fwprep 随之改为 `com.apple.biometrickitd.mesa` 作业；此前只开主开关会弹“iOS 能识别 Touch ID 但不会弹 Android 指纹验证”，插件从未部署。
- 27.3 对齐：删除维护页/版本选择对话框/欢迎页的“27.3.1 尚未对齐/如非必要请用 27.2.1”警告与文案，`Device.java`/`SystemMaintenance.java`/`README.md` 说明改为与 27.2.1 功能对齐；默认 27.2.1、设置内显式升级、启动不提示的策略不变。
- 27.3 补丁表逐项对照 27.2 后补上 `FileProviderDaemon -[FPDDomain shouldDisconnectWithStartupError]`（`0x1DA759954` → b `0x1DA75992C`，原字 `0xB4FFFEE0`，sum 与 24B156 相同 `374e02ce…`；`.23` 子缓存）；27.2 的 3 条 PosterBoard contentsURL 补丁在 27.3 由系统自身检查覆盖，快照绘制由 `posterSnapshotAt(poster273)` 保留；`phoneCachePatchVersion` 升 `phone-17-plus1`。
- 真缓存审计：新增 `tools/fwprep/cache_audit_test.go`（env `IDROID_CACHE_DIR`，未设跳过），按 fwprep 的 expect/sum 语义核对每条静态补丁及 7 组相机 inventory 变体。24B156 iPhone14,7（UUID `2031cc2c…`，重新完整下载 24B156 OS cryptex + 解密 + 提取 `com.apple.dyld`）：`AUDIT total=55 ok=55 bad=0`、相机 7 组全过；24C101 iPhone14,7（`00bb6247…`）：`AUDIT total=52 ok=52 bad=0`、相机 7 组全过。`./with-apfs.sh test ./...` 全通过（`TestPhoneCacheBuildIsolation` 27.3 静态数 50→51）。
- 文档：`docs/touch-id.md` 补主开关统一说明和 27.2.1/27.3.1 对齐/审计结果。仍未真机验证，未构建 APK（无 Android SDK/Xcode）。

## 2027-01-01 合并其他下游分支（integration/merge-others）

- 合并 `origin/work/touchid-273`（d1d9152a1）与 `origin/feature/ios18-multisystem`（1c637e7c4，55 个提交），解决 `kernel/iokit.cpp`、`tools/fwprep/cache.go` 冲突。
- `kernel/iokit.cpp` 保留本分支的 27.2.1 密码协议修复（type 7/5/13 凭据、selector 15 options 位、selector 9/15/42/105、错误码映射、ACM 0x0d/0x10/0x35 与 exact Contains），同时并入 feature 分支对无密码 guest 的零填充宽容（selector 8/9/42）、selector 42 无密码快速成功、ACM 跨重启句柄语义；有密码时仍严格校验、失败退避与 fail-closed。
- 27.3.1 FileProviderDaemon 补丁采用 `cbz64(0x1DA759954, 0, 0x1DA75992C)`，保留缓存版本 `phone-17-plus1` 与 `cache_audit_test.go`。
- 保留安全边界：`work/touchid-273` 删除的默认关闭 Mesa 指纹二级开关（`guestTouchIdMesa`）与 27.3.1 未对齐警告已恢复，避免重新引入开启 Touch ID 后的字体消失/App 白屏以及误导性 27.3.1 文案。
- 带入 feature 分支的 Apple Account/App Store 登录修复、iPhone Air 身份与 Siri AI 预设、多系统槽位管理、iCloud Drive 补丁、iOS 18.6.2 实验入口等。
- 本地验证：`./with-apfs.sh test ./...`（fwprep）通过；`akstest`、`acmtest`、`septest`、`biometrictest` 通过；`kernel/iokit.cpp` g++ 语法检查通过（x86 桩）。等待 CI `Test`/`APK` 与真机验证。

## 2027-01-01 继续修复指纹/锁屏密码：补 selector 12/13（lock_bag / unlock_bag）

- 根因：对照 24B156 `AppleKeyStore`/`MobileKeyBag` 反汇编，`keybagd` 的 `MKBKeyBagUnlockWithACM` 调 `_aks_unlock_bag_with_acm` → AppleKeyStore selector 12（5 标量 `handle, secret, len, isACM, opts`），锁屏调 `_aks_lock_bag` → selector 13。内核此前只有 selector 8/32 lock_device 与 selector 9 unlock_device，selector 12/13 被通配兜底当成成功、无任何 keybag 状态变化：keybagd 认为已解锁/已锁定，而软件 keybag 仍保持旧状态，导致设置密码后无法解锁、密码解锁失败、指纹 `BioUnlocked` 领空口令也无效。
- 修复（`kernel/iokit.cpp`）：抽 `aks_read_unlock_secret`/`aks_unlock_keybag_with_secret`/`aks_lock_keybag`，selector 9/12 共用密码/ACM 句柄解析与解锁落盘通知，selector 8/32/13 共用锁定落盘通知与清除 ACM 验证态；selector 12 兼容 4/5 标量（`opts` 最低位也可表示 isACM）。
- 测试：`tests/host/iokittest.cpp` 增加 selector 13→12 无密码往返与 ACM 设密后 13 锁（bits=5）→12 原始密码解锁（bits=4）断言；`ANDROID_NDK=/home/user/ndk/android-ndk-r29 scripts/test-host.sh build` 编译全通过（x86 本机无法运行 arm64 二进制，未真机验证；未构建/推送 APK）。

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
  （x86_64 环境仍无法运行 arm64 二进制，未真机验证；仅推送源码，不推送 APK）。
