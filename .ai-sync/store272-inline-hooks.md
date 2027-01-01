# store272-inline-hooks — 27.2.1 App Store 登录：按目标安全检查的内联钩子

分支 `ai-sync/store272-inline-hooks`（从 `origin/main` 13004d19 切出），PR #3。
只针对 iOS 27.2.1 (24B156) 的 App Store 登录路径；不涉及 27.3/24C101，也不改前端。

## 1. 为什么 App Store 登录在 2499 上不能完成

- 2498 把 storehooks 全量打开后开机崩溃：`akd` / `accountsd` / `amsaccountsd` /
  `amsengagementd` / `appstored` / `itunesstored` 都带 `idroid-storehooks.dylib`
  注入，signal 11，栈在两个地址间交替 —— MSHookFunction 把短 arm64e 入口
  （stub / 直接 `b`）打成了钩子，trampoline 又跳回钩子，栈溢出。
- 2499 的处理是 `rw_inline_hooks_enabled()` 必须看到
  `/private/var/idroid/sapd/inline_hooks.txt` 才返回 true（应用从不创建它），
  于是所有 C 级内联钩子（`MSHookFunction`）都成了 no-op：
  - `install_akd_kc_hooks` → `SecItemAdd` / `SecItemUpdate` 的 akpu→cku 保护类映射
    （akd 本地钥匙串写入需要的）
  - `install_fp_ipc_hooks` → `bootstrap_look_up(2)` / `xpc_connection_create_mach_service`
    的 FairPlay IPC 短路
  - `install_store_compat_mg_hooks` → `MGCopyAnswer` 等（这条另外还要
    `store_compat_all.txt`，应用也不写）
  只剩 ObjC swizzle 在跑，所以「能开机但登录完不成」。
- 对照上游 `tiann/iDroid`（main `666fa2a1`）：完全没有 anisette/storehooks/fpdec
  这些目录，`KNOWN-ISSUES.md` 的 Apple Account sign-in 是未修问题（issue #2377），
  上游也没有 127.0.0.1:6969 的 anisette 服务。所以「App Store 登录」只在 Plus 的
  这条移植路径上，根因就是 2499 默认把内联钩子关了。

## 2. 本轮改动（0e56af90 / b5b5fdb5）

`guest/storehooks/inject_store26.m`：

- 新增 `rw_mshook_safe_ptr(fn, name)`：`ptrauth_strip` 取真实 PC，交给
  `rw_arm64_pick_hook_pc()`（新头文件）判断：
  - 前 4 条指令没有 B/BR/RET → 直接用原符号；
  - `b <target>` 或 `mov x1,#0; b <target>` 形 thunk → 跟一次到真实实现，
    再对它做一次 `rw_arm64_safe_for_mshook`，通过则用 `ptrauth_sign_unauthenticated`
    重新签名返回；
  - 其它（短 stub、BR、RET…）→ 返回 NULL 并 `rw_log` 一行 `skipping inline hook …`。
- 所有 `mshook(...)` 调用点改为先过 `rw_mshook_safe_ptr`：
  `SecItemAdd` / `SecItemUpdate`、`bootstrap_look_up` / `bootstrap_look_up2` /
  `xpc_connection_create_mach_service`（`rw_mg_safe_hook_ptr` 改为它的薄封装）。
  `install_akd_kc_hooks` 的 `rw_record_boot_hooks(RW_GRP_KC, n)` 现在记实际装上的个数
  （0 不记），并在 `hooked < 2` 时也打日志。
- `rw_inline_hooks_enabled()` 默认改为 **开**（有安全门兜底），两个标记文件仍可无新包切换：
  - `/private/var/idroid/sapd/inline_hooks.txt` → 强制开（2499 的诊断标记，保留兼容）
  - `/private/var/idroid/sapd/inline_hooks_off.txt` → 强制关（回到 2499 行为）
  两个文件应用都不创建。
- 把 `rw_arm64_is_branch_or_ret` / `rw_arm64_decode_b` / `rw_arm64_safe_for_mshook` /
  `rw_arm64_pick_hook_pc`（原 `rw_mg_pick_hook_pc`，并新增「单独 `b` thunk」分支）
  抽到 `guest/storehooks/arm64_hook_pc.h`，纯 C 头、无 iOS 类型。

`tests/host/storehookarm64test.cpp`（新）+ `scripts/test-host.sh` 登记
（HOST_TESTS / link_test / local 回退构建三处）：

- 7 组断言：B/RET/RETAA/RETAB/BR 判定；前后向 B 解码（含负数 imm26）；
  直线入口原样返回；短 stub（RET 在 4 条内、BR、单独 RET）拒绝；
  单独 `b` thunk 与 `mov x1,#0; b` thunk 跟随；`mov x1,#0` 后面不是 B 不跟；
  空参数 / count<4 拒绝。

## 3. 验证

- 本机：`g++ -std=gnu++20 -O2 -Wall -Wextra -fno-exceptions -fno-rtti
  tests/host/storehookarm64test.cpp -o /tmp/storehookarm64test && /tmp/storehookarm64test`
  → `storehookarm64test: 7 groups ok`（`-Wall -Wextra` 无警告）。
- `sh -n scripts/test-host.sh` 通过。
- CI（PR #4，head 03600e87）：APK run 53015313378 test/APK 均绿（见下方「CI 结果」）。

## 4. CI 结果

- PR：https://github.com/hmascs/iDroid-plus/pull/4 （head 03600e87，从 13004d19 切出，
  共 4 个提交：0e56af90 / b5b5fdb5 / e9c668b3 / 03600e87）。
  - 第一次的 PR #3（head f4d9ad4）被关闭重开：缺 `Signed-off-by` 且
    `arm64_hook_pc.h` 的 SPDX 写成 GPL-3.0-or-later（storehooks 区域要求 MPL-2.0）；
    已用 `commit --amend -s` 修正后重新推成 PR #4（没有强推：先关 PR、删旧分支再推）。
  - 本地跑 `scripts/check-pr-hygiene.py --base 13004d19 --head HEAD`：DCO ok、SPDX ok；
    只剩一条与 main 同样存在的既存失败
    `gpu/patches/panvk/Do-not-use-DRM-syncobj-payload-copies-on-kbase.patch: missing Upstream-Status`
    （在干净 main worktree 上 `--patches-only` 同样报）。PR hygiene run
    `53015313370`（head 03600e87）同样只剩这一条。

### 4.1 两个顺带修掉的 main 既存红（e9c668b3、03600e87）

- **e9c668b3 `kernel: give swap_policy_active external linkage again`**：
  f7599429 把 `swap_policy_active()` 定义在 `proc.cpp` 的匿名命名空间里（3051 行开的
  `namespace {` 到 3456 才关），内部链接 → `proc.o` 不导出该符号 → `tests/host/locktest.cpp:1050`
  链接失败 `undefined symbol: idroid::proc::swap_policy_active(long)` → **main 的 build-host
  一直是红的**（run 52994844805 等）。把该函数（连注释）移到 `namespace {` 之前，
  与 `proc.h` 的声明同层。行为不变。
  - 验证：Test run `53012404231`（head e9c668b3）build-host **success**（之前同 job 失败）。
- **03600e87 `tests: follow the three-minute boot grace and the crowded-guest daemon policy`**：
  build-host 通了之后 local 作业跑完全部 host 测试，在 `procsignaltest` 失败：
  `tight swap at 60-90s: daemon=0 managed extension=0`。原因是 f7599429 改了两条策略而没改该测试：
  1. 启动宽限 60s → `kSwapPolicyBootGraceNs = 180s`（`swap_policy_active`）；
  2. >6.5 GiB 机 `fg_daemon_pressure` 由 `swap>=45 && (pct<22 || …)` 改为
     `swap>=45 && pct<28 && live_procs>140`（「仅 AVAIL 低」不再触发 daemon 清理）。
  locktest 在 f7599429 里已更新（`swap_policy_active(180s)`、`live=235` 等），`procsignaltest`
  被漏了。修法（只改测试，不改策略）：
  - 在 shed 段的 `run(0,60,5)` 前先做一次
    `fake_now = start - (p::kSwapPolicyBootGraceNs / kSec - 60) * kSec; p::shed_under_pressure();`
    让 `first_ns`（boot 时刻）提前两分钟 → 宽限正好在 60s 结束，下面 60/75/90s 窗口全部保持原义；
  - high_swap 段之前把 guest 进程表填 150 个（`procs[100..250)`），使 live=151>140 满足新策略
    （原测试该段 live=1；旧策略靠 `pct<22` 就进 fg 分支）。
  - 依据：先用 Python 逐行复刻 `shed_under_pressure`（`shed_tier`/`swap_pressure_policy`/
    `idle_exit_policy`/`is_reapable_*`/两个 history，`/tmp/sim_shed.py` 不在仓库）
    在旧策略（d75f86af）下跑出全部 19 个断言与测试期望一致，再切到新策略验证上述两处改动后
    19 个断言也全部一致，才动代码；没有盲猜。
  - 验证：Test run `53015313443`（head 03600e87）**local success**（Host tests + locktest
    全部通过，Probe ikernel 也过）、build-host success、build-ikernel success、plan success。
  - 该 run 里仍红的两项均为 **main 上既存、与本分支无关**：
    - `checks`（Host Python tests）：`Ran 268 tests … FAILED (failures=4, errors=3, skipped=18)`，
      失败用例 `test_delete_resume.test_app_start_frees_what_a_deletion_left`、
      `test_firmware_metered.test_wifi_lost_during_the_download`、
      `test_update_check.test_empty_and_legacy_null_etags`、`test_android_folder.test_folder_lifecycle`、
      `test_camera_link.test_listener_lifecycle`、`test_mac_apps_cleanup.test_cleanup_behavior`、
      `test_screen_pin.test_refusal_does_not_end_the_app`（与 storehooks/proc 无关）。
    - `guest`：`FAILED  persona`（其余全 ok）。main 在 f7599429 之前的 Test run `52939379127`
      （head d75f86af）的 guest 作业同样 `FAILED  persona`。

### 4.2 APK（macOS clang 真编）

- APK run `53012404196`（`pull_request`，head e9c668b3）：`ios` 作业 **completed success**
  （2026-12-31T18:06:06Z → 18:14:40Z），step 7「Guest hooks, unified daemon, …」success，
  日志里有：
  - `scripts/build-storehooks.sh` 执行，`guest/storehooks/inject_store26.m` 编译（只有
    deprecated/unused-function 警告：`HTTPShouldUsePipelining`、`rw_dd_parse_guid6_hex`、
    `rw_dd_build_serial_bytes`、`rw_dd_compute_disk_usage`、`rw_store_log_should_tee`、
    `rw_dd_is_safe_req_body_key`、`rw_fp_select_volume_role`），
  - `build/guest-storehooks/idroid-storehooks.dylib` 373008 字节、
    `idroid-fphooks.dylib` 88208 字节生成，Pack + upload-artifact success。
  - 该 run 在 18:14:42 起的 `build`（Linux 打包）作业被 18:15 的后续推送按 PR
    `cancel-in-progress` 取消，所以 run 级结论是 `cancelled`；`ios` 作业级是 success。
- APK run `53015313378`（head 03600e87）：**run 级 completed success**（`ios-kept` 命中缓存，
  `ios` skipped，`build` 18:16:37→18:22:19 success，`release`/`beta` skipped）。

### 4.3 构建命令与结果（本机可复现部分）

- `g++ -std=gnu++20 -O2 -Wall -Wextra -fno-exceptions -fno-rtti tests/host/storehookarm64test.cpp`
  → `storehookarm64test: 7 groups ok`（带 `-static -Wl,--gc-sections` 也过）。
- `gcc -std=gnu11 -Werror -I. /tmp/hdrc.c`（含 `arm64_hook_pc.h`）→ 过。
- `g++ -fsyntax-only tests/host/procsignaltest.cpp` → 无指向该文件的错误
  （只有本机 x86 头 `trap.h`/`signals.h` 的 aarch64 断言错误，host 侧本来就编不了该文件）。
- `sh -n scripts/test-host.sh`；`python3 -m unittest discover -s scripts -p 'test_*.py'`
  → 192 OK（本地）；`python3 scripts/check-pr-hygiene.py --base 13004d19 --head HEAD`
  → DCO/SPDX ok，只剩 `gpu/patches/…kbase.patch` 既存失败。

## 5. 未验证风险 / 回滚

- **没有真机**：27.2.1 上 `SecItemAdd` / `SecItemUpdate` 等的入口具体是哪一种
  （直线 / `b` thunk / 短 stub）只能到设备上看日志
  `redwood_store[<proc>]: skipping inline hook <name>: …` 确认。
  - 若三个安装函数里两个被跳过 → 对应日志会出现 `installed SecItemAdd/SecItemUpdate
    protection-class mapping (0/2)` 或 `(1/2)`。
- 如果默认开启后 27.2.1 仍出现 2498 式的 store 进程崩溃：内核 `kStorehookCrashes = 4`
  熔断仍在（`kernel/proc.cpp:2229`），第 4 次后本 boot 停止注入；再在客体里建
  `/private/var/idroid/sapd/inline_hooks_off.txt` 即可完全回到 2499 行为。
- 崩溃计数 `storehook_crashes` 是 per-boot 的，回滚标记文件也是 per-boot 读一次
  （`static int cached`），改标记要重启客系统。
- 仅 27.2.1 路径验证；27.3.1 (24C101) 未动、未验证。
