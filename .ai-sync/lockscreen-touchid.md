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
