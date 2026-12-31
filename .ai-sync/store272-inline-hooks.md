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

## 2. 本轮改动（f4d9ad4）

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
- CI（PR #3，head f4d9ad41）：APK run 53010600651（macOS 侧 `scripts/build-storehooks.sh`
  实际用 xcrun clang 编译 `idroid-storehooks.dylib`），Test run 53010601064，
  PR hygiene 53010600796。结果见下方「CI 结果」。

## 4. CI 结果

- PR：https://github.com/hmascs/iDroid-plus/pull/4 （head 0e56af90，从 13004d19 切出）。
  - 第一次的 PR #3（head f4d9ad4）被关闭重开：缺 `Signed-off-by` 且
    `arm64_hook_pc.h` 的 SPDX 写成 GPL-3.0-or-later（storehooks 区域要求 MPL-2.0）；
    已用 `commit --amend -s` 修正后重新推成 PR #4（没有强推：先关 PR、删旧分支再推）。
  - 本地跑 `scripts/check-pr-hygiene.py --base 13004d19 --head HEAD`：DCO ok、SPDX ok；
    只剩一条与 main 同样存在的既存失败
    `gpu/patches/panvk/Do-not-use-DRM-syncobj-payload-copies-on-kbase.patch: missing Upstream-Status`
    （在干净 main worktree 上 `--patches-only` 同样报）。
- APK run `53010881095`（`pull_request`，head 0e56af90）：`ios-kept` 命中缓存后 `ios` 需要
  在 Mac runner 上重新编（`guest/` 变了），排队中 → 完成后再回填是否编出
  `idroid-storehooks.dylib`。
- Test run `53010881122`：`build-host` 在 link `locktest` 时失败
  `undefined symbol: idroid::proc::swap_policy_active(long)`（`kernel/proc.cpp:3116`
  有定义，`locktest.cpp:1050` 引用）——这是 **main 上就有的失败**（main 最近一次 Test
  run 52994844805 的 build-host / checks / guest 也都失败），与本分支无关；本机用同一组
  参数（`-std=gnu++20 -O2 -fno-exceptions -fno-rtti -static -Wl,--gc-sections`）编
  `tests/host/storehookarm64test.cpp` 并跑 → `storehookarm64test: 7 groups ok`。
- PR hygiene run（head 0e56af90）：除上面那条既存 `gpu/patches/` 失败外应无本分支的新问题
  （DCO/SPDX 本地已过）。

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
