# Apple ID 登录与设备身份排查记录（iPhone14,7 / 27.2.1 / 24B156）

本文只记录无凭据的环境与代码研究，不包含任何 Apple ID、密码、验证码、
Anisette/ADI 状态、APNs 证书或账号数据库。当前仓库目标固件是
**iOS 27.2.1 (24B156)**，不是 iOS 26；更早的 iDroid+ 文档中“iOS 26.6.2”
指上游参考项目 `nx789j-hakios-ios26` 的移植目标。

## 1. 结论先行

1. **最硬的上游结论**：上游 iDroid 的 Apple 账户登录停在服务端设备身份/证明
   校验，不是“daemon 没开”这么简单。上游 issue
   [#942](https://github.com/tiann/iDroid/issues/942) 被维护者以重复关闭到
   [#1454](https://github.com/tiann/iDroid/issues/1454)；#1454 在 v0.9 通过
   #1627 恢复了 `akd`/`appleaccountd`/`cdpd`/`apsd` 等按需作业，但维护者明确说
   登录仍会以“Verification Failed”结束，需要 iDroid 没有的设备身份，见
   [#2377](https://github.com/tiann/iDroid/issues/2377)。
2. 本 fork 的路径不是这套原生 iPhone 设备身份，而是参考项目
   [GIT-LINCC/nx789j-hakios-ios26](https://github.com/GIT-LINCC/nx789j-hakios-ios26)
   的**无 SEP 软件 ADI（macOS 身份）**：`akd`/App Store 请求经本地
   `redwood_anisetted` 回环服务取得 `X-Apple-I-MD*`，再用注入库把 GSA/iCloud
   请求头对齐到该软身份。它绕开的是原生 `adid` 需要 SEP 的路径，不能凭空获得
   可被 Apple 信任的硬件证明。
3. **用户目前没有提供具体报错**，因此不能定位于某一层。必须先确认：是设置里
   Apple 账户登录、App Store 登录，还是 iCloud 设置；错误码/页面是什么；
   分享日志中的五个文件、标记和 `dev.idroid.anisetted` 作业是否存在；
   “需要 Mac 计算 NAC 签名”的弹窗是否出现。缺这些信息时，任何
   “改机型/改序列号就能登录”的结论都不可靠。
4. 本 worktree 落了三类**可验证、只影响新身份或注册表显示**的小修正：
   新生成序列号改为 iPhone 13 之后使用的 10 位随机格式，首字符仍是字母，
   但不再套用旧结构化序列号的工厂字母表（X/Y 开头的随机序列号真实存在）；把 iPhone 的
    `region-info` 从与配件号/监管型号矛盾的 `CH/A` 改为与现有
    `MPUX3`、`A2649` 匹配的 `LL/A`；Anisette 新身份的
    `X-Apple-I-MD-LU` 改为按 apple-auth Mac 预设生成
   `Base64(device_id text)`。它们不改变已有安装已持久化的身份，
   也不解除 SEP/服务端风控。

## 2. 当前设备身份在哪里

| 层 | 位置 | 当前值/做法 |
| --- | --- | --- |
| Android 机型/固件元数据 | `app/src/dev/idroid/panel/Device.java` | `PHONE("iPhone14,7", "iPhone 14", "iOS", "27.2.1", "24B156")` |
| 内核 sysctl/MobileGestalt 身份 | `kernel/identity.h` | `hw.machine=iPhone14,7`，board/target `D27AP`/`D27`，`kern.osversion=24B156`、`kern.osproductversion=27.2.1` |
| 设备树占位字段 | `tools/fwprep/registry.go` | 默认 `serial-number=F2LXJ0NN0D27`、`mlb=C07D27000000000AB`、`region-info=LL/A`（本次修正）、`model-number=MPUX3`、`regulatory-model-number=A2649`、`config-number=16×0`、`unique-chip-id` 等 |
| 每安装持久化身份 | `kernel/device_id.cpp`、`tools/fwprep/device_identity.go` | `/private/var/db/idroid/device-identity`：序列号、MLB、UUID v4、64 位 ECID、Wi-Fi/BT/Ethernet MAC；**本次把新生成序列号从 12 位改为 10 位** |
| MobileGestalt 缓存 | `tools/fwprep/island.go`、`app/src/dev/idroid/panel/GuestFiles.java` | 启动前无条件把 `ArtworkDeviceSubType=2556`、`YlEtTtHlNesRBMal1CqRaA=true` 写入缓存，让 iPhone14,7 使用 iPhone 14 Pro 的灵动岛布局/能力 |
| Anisette/ADI | `guest/anisette/redwood_anisetted.mm` | 回环 `127.0.0.1:6969`，以 `MacBookPro13,3` / `Mac OS X 26.6 (25F84)` 为 provisioning Client-Info；随机 `hw`、随机 UUID `X-Mme-Device-Id`；新身份 `X-Apple-I-MD-LU` 改为 `Base64(device_id text)`（apple-auth Mac 预设格式），已有 `state.json` 中的旧 64 位十六进制值保持不动 |
| AuthKit/Store hooks | `guest/storehooks/inject_store26.m`、`kernel/proc.cpp` | 对 GSA/IDMSA/`*.icloud.com` 的请求统一覆盖 `X-MMe-Client-Info`、`X-Mme-Device-Id`、`X-Apple-I-Provisioning-Device-Id`、`Device-UDID`、`X-Apple-I-MD-LU` 为软 ADI 身份；保留 Guest 的 `X-Apple-I-SRL-NO`；`X-MMe-Nas-Qualify`/Absinthe 可走一次性 macOS 中继或 Android 手动弹窗 |
| 启动注入与开关 | `kernel/proc.cpp`、`tools/fwprep/launchd.go`、`GuestFiles.java` | 只有 `/private/var/idroid/sapd/anisette_url.txt` 且五个组件齐全才启用；默认 `store_procs` 包含 `AppStore`/`appstored`/`akd`/`accountsd`/`cloudd`/`apsd` 等 |
| 默认商店区域 | `guest/storehooks/inject_store26.m` | 未写 `/private/var/idroid/sapd/storefront.txt` 时使用 `143465-19,29`（中国区） |

真实 iPhone14,7（A2649/MPUX3 这一组）是美版 `LL/A` 128 GB 紫色；国行
iPhone 14 的监管型号是 A2884，配件号/区域应以对应国行型号为准。公开依据：
[Apple 型号表](https://support.apple.com/zh-cn/108044)、
[MPUX3LL/A 零售条目](https://www.cdw.com/product/apple-iphone-14-purple-128gb-esim/7167155)。
序列号方面，iPhone 13 及之后使用 10 位随机序列号，12 位是更早的结构化格式：
[识别说明](https://idfe.global/en/learn/mfx/660-device-and-subscriber-identifiers-imei-iccid-imsi-serials-ecid-and#main)。

## 3. 与真实 iPhone14,7 相比的异常信号（按对登录的可能影响排序）

### P0：无 SEP / 无 Apple 信任的硬件证明（当前无法在用户态修复）

`kernel/` 省略了 `ane`、`xART` 等节点；SEP 是软件语义模拟
（`kernel/sep.h`、源码中明确声明没有熔丝 UID、物理隔离和 Apple 个人化
签名/证明链），也没有 `fairplayd`。真实 iPhone 的 ADI 由 SEP 绑定，
`adid` 无 SEP 会报 `-45017`；Apple 的 BAA/设备证明无法由普通软件伪造。
这与上游 #2377 的结论一致。**“补全型号/序列号”只能减少普通字段不一致，
不能把软件 SEP 变成 Apple 可信硬件。**

### P0/P1：登录链路是否真的启用了本 fork 的 Anisette 路径

`GuestFiles.appStoreLogin()` 只有 APK 的 `assets/daemons/` 和
guest root 的 `/usr/libexec/` 同时存在以下五个文件时，才会写
`anisette_url.txt` 并注册 Anisette 作业；缺一个就删除标记：
`idroid-anisetted`、`idroid-storehooks.dylib`、`idroid-fphooks.dylib`、
`idroid-fpdec`、`idroid-ldid`。
如果构建没有打包这些组件，设置中的 Apple 账户会退回上游的
  “Verification Failed”，App Store 也无法使用本地 Anisette。先看分享
  日志中的 `guest-store-status.txt` 和 `guest-store-path.txt`，不要先改机型。

### P1：Anisette 的“Mac 身份”与 iPhone 身份混用

- provisioning 身份是 `MacBookPro13,3` / `Mac OS X 26.6` / `25F84`，
  但上层账号请求携带的是 `iPhone14,7` / `iOS 27.2.1` / `24B156`。
- 参考项目文档明确说这是为了避开 SEP 而必须的软 ADI；不是 bug，但会被
  Apple 设备记录视为另一种机器。`docs/fairplay_appstore.md` 也把它列为
  已知风险。
- apple-auth 的公开格式文档写明：Mac/iPhone 预设的 `local_user_hash`
  （`X-Apple-I-MD-LU`）应是 **device_id 文本的 Base64**，其他预设才是
  64 位十六进制：
  [State and protocol formats](https://github.com/apple-auth/apple-auth/blob/main/docs/formats.md)。
  本 fork 原先用 32 随机字节的 64 位十六进制，和它自己声明的
  `ProfilePlatform::mac` 不一致。本次 worktree 已把**新生成身份**改成
  `Base64(device_id text)`；已有 `state.json` 的旧值不改（改它等于
  改变已 provision 好的 ADI 绑定，需要备份 `adi/` 并用可放弃的测试
  账号验证，不能默改既有用户状态）。
- `redwood_anisetted.mm` 的 provisioning 请求没有带 guest 的
  `X-Apple-I-SRL-NO`，而真实 iPhone 在 GsService2/MidService 阶段会带
  序列号；后续账号请求又经 hook 保留 guest 序列号。两边是否要求一致需用
  实际请求日志确认（只看错误码，不外传 body/token）。
- `X-Mme-Device-Id`/`Device-UDID` 被统一覆盖成软 ADI 的随机 UUID。
  真实 iPhone 的 UDID 是 `SHA1(serial || ECID || Wi-Fi MAC || BT MAC)`，
  且会以 `X-Mme-Device-Id`、`Device-UDID` 等名字出现在流量中（公开研究：
  [Leith, Device and User Identifiers in iPhone Network Traffic](https://www.scss.tcd.ie/Doug.Leith/pubs/iphone_identifiers.pdf)）。
  这是“同一台手机有两套身份”的核心矛盾；改成 guest UDID 需要重做 ADI
  身份和所有对齐逻辑，风险高，不能作为小改动直接提交。

### P1：认证辅助材料缺失

- 0.11 默认没有用户自备的 `apns_identity.p12`；`GuestFiles.importApnsIdentity()`
  只在用户把 `apns_identity.p12`/`.pass` 放入 `files/` 外部目录后才导入。
  没有它，`apsd` 仍可能无法完成独立推送注册，影响设备信任/2FA 相关流程。
- 当前 worktree 中，原生设置首次登录若被 `setup.icloud.com` 要求
  NAC/Absinthe，标记文件 `nac_manual.txt` 会自动打开 Android 手动弹窗
  （主代理关闭手动流程后不再默认创建，详见第 8 节）；没有 macOS 签名
  工具或用户取消签名时，登录进程会在等待/失败后结束。需要确认用户是否
  看到该弹窗、是否有 Mac 侧 `macos_nac_sign`/`macos_nac_relay`。
- 默认商店区域是中国区 `143465-19,29`。如果 Apple ID 不是中国区，先写
  `storefront.txt` 为账号实际区域再重试，避免把商店区域问题误判为设备
  环境问题。
- **NAC/Absinthe 是当前最直接的卡点**：设置中的 Apple Account 登录在
  `setup.icloud.com` 要求 NAC 时，只能靠手动 Mac 签名或回环中继；
  关闭手动弹窗后若没有 `nac_signer.conf`，登录会以无签名/错误结束，
  App Store 的账号请求也可能按代码注释变成 unsigned。详见第 8 节。

### P2：MobileGestalt 的灵动岛字段与机型矛盾

`fwprep island` 把 `ArtworkDeviceSubType` 从 iPhone14,7 的 2532 改成
iPhone 14 Pro 的值 `2556`，并置 `DeviceSupportsDynamicIsland` 能力位；
`GuestFiles.install()` 每次 iPhone 启动都无条件调用它，和设置中的
“Dynamic Island = Off”也不一致。模型、主板、CPU、序列号仍是
iPhone14,7，因此 MobileGestalt 同时声称“非灵动岛机型的型号”和
“灵动岛能力”。目前没有证据表明 Apple 登录直接检查该字段，但它是明确的
人为不一致，也影响“环境接近原生”的目标。

建议的 A/B（不要在未验证前默改）：保留现有灵动岛功能，但在
`panel` 设置增加“Apple 账户兼容模式/原生机型字段”，关闭时跳过
`fwprep island` 并清一次 MobileGestalt 缓存，让 SpringBoard 回到
iPhone14,7 的 2532/无灵动岛布局；用它单独测试登录是否变化。

### P2：MAC 地址是本地管理地址（LAA），不是 Apple OUI

`kernel/device_id.cpp` 和 `tools/fwprep/device_identity.go` 明确生成
`(b0 & 0xFC) | 0x02` 的 LAA 地址，并以此保证不与真实厂商 OUI 冲突。
真实 iPhone 的出厂 Wi-Fi/BT MAC 属于 Apple OUI（Wi-Fi 即使使用私有地址，
BT 的公开地址仍是厂商地址）。如果 Apple 流量中会看到 MAC，这是一个
“非原生”信号。把它改成 Apple OUI 前缀属于防御性改进，但目前没有证据
表明 Apple 登录会因此失败；可作为下一次小实验单独提交，并更新
`deviceidtest`/`device_identity_test.go` 的 LAA 断言。

### P3：设备树中仍为空/占位的个人化字段

- `config-number` 是 16 字节全 0；公开 device tree 样本显示真实值约
  29 字节且以 `syscfg/CFG#/0x40` 一类内容开头。但该字段的具体语义和
  服务端校验未知，填错可能比留空更糟，暂不改。
- `serial-number`/`mlb-serial-number` 的旧默认值（`F2LXJ0NN0D27`、
  `C07D27000000000AB`）仍作为无持久化身份时的 fallback；新安装会由
  `device-identity` 覆盖。fallback 只在持久化失败或测试根出现。
- 没有基带、Wi-Fi 驱动、蓝牙控制器、ANE、xART；这些是为了避免崩溃而
  有意移除/裁剪的能力。补一个“假节点”并不能得到真实硬件能力，反而
  可能触发客户端走到不存在的硬件路径。

## 4. 上游与参考项目研究链接

- [#942 Unable to log into Apple Account](https://github.com/tiann/iDroid/issues/942)
  （v0.6；用户输入账号后 Continue 无反应；维护者关闭到 #1454）。
- [#1454 opt-in Apple ID daemons](https://github.com/tiann/iDroid/issues/1454)
  （v0.9 恢复按需作业；评论记录无 ADI/ChipID/ECID、SEP 密钥失败
  `SecKeyCreateRandomKey -26276`；最终登录仍“Verification Failed”）。
- [#2377 Apple Account sign-in Verification Failed](https://github.com/tiann/iDroid/issues/2377)
  （持续中的身份/证明问题；评论有 `-43004`、`-7018`、`-8001/-8004`、
  `adid`、jetsam 等线索）。
- [#3912 Few issues on the latest updates](https://github.com/tiann/iDroid/issues/3912)
  （v0.11 仍报告 Apple ID 登录 “Verification Failed”，被标为 #2377 的重复）。
- [#2410 Apple ID Authentication -- Galaxy A56](https://github.com/tiann/iDroid/issues/2410)
  （维护者标为 not planned；结论仍是缺 ADI/Anisette 与 SEP 硬件身份）。
- [#1627 restore on-demand Apple Account/iCloud/Find My jobs](https://github.com/tiann/iDroid/pull/1627)
  （v0.9 的按需 daemon 改动）。
- [#2902 generate persistent per-installation device identity](https://github.com/tiann/iDroid/pull/2902)
  （本 fork 的每安装序列号/UUID/ECID/MAC 来源；注意它仍生成 12 位
  序列号和 LAA MAC，本次序列号修正即针对这个差异）。
- [#797 expose/configure IOPlatformExpertDevice serial](https://github.com/tiann/iDroid/pull/797)
  （设置 → 序列号与随机生成）。
- [apple-auth 文档](https://github.com/apple-auth/apple-auth/blob/main/docs/formats.md)
  （device_id、local_user_hash、hardware_hash 和后端预设）。
- [Leith 论文：iPhone 标识符与流量](https://www.scss.tcd.ie/Doug.Leith/pubs/iphone_identifiers.pdf)
  （UDID 公式、`X-Mme-Device-Id`/`Device-UDID`、Anisette/ADI 字段）。

## 5. 本次 worktree 的改动

1. `tools/fwprep/registry.go`：iPhone 默认 `region-info` 从 `CH/A`
   改为 `LL/A`，与现有 `MPUX3`、`model-number` 和监管型号 A2649 一致；
   若以后要改国行，必须同时改配件号和 A2884，不能只改地区码。
2. 新生成序列号改为 10 位随机格式：首字符仍是字母（从同一字符表的辅音字母集中取），
   但不再限制为旧结构化格式的工厂码 `CDFGHJKMNP`；其余位使用随机字母/数字表：
   - `tools/fwprep/device_identity.go`（新增 `serialLength = 10`）
   - `tools/fwprep/device_identity_test.go`
   - `kernel/device_id.cpp`（`kSerialLength = 10`）
   - `tests/host/deviceidtest.cpp`
   - `app/src/dev/idroid/panel/Kernel.java`（设置里的“随机生成”按钮）
   已有 `/private/var/db/idroid/device-identity` 中的旧 12 位序列号不会被
   改写；需要变化时仍由用户重置/重新安装身份或手动改序列号触发。
3. 新生成 Anisette 身份的 `X-Apple-I-MD-LU` 改为
   `Base64(device_id text)`：
   - `guest/anisette/redwood_anisetted.mm`（只改 `ensure_identity_locked`
     的新身份分支；已有 `state.json` 保持原值）

**回滚**：撤销这些文件的改动即可；不会影响已有 root 的身份文件、
账号数据或已有 Anisette ADI 状态。**未改** APNs/storefront/灵动岛；
Anisette 只改新身份生成，不改已 provision 的状态文件。

## 6. 需要用户提供的最小诊断（不要给凭据）

- 失败页面：设置 → Apple 账户，还是 App Store → 登录？显示的确切文字
  或错误码；是否在输入邮箱后、密码后、2FA 后失败。
- 安卓面板是否出现“需要 Mac 计算 NAC 签名/设备验证签名”的弹窗；是否
  有 Mac 侧签名工具；`/private/var/idroid/sapd/nac_signer.conf` 是否存在
  （只看是否存在，不看内容）。
- 分享日志里的 `guest-store-status.txt`、`guest-store-path.txt`；
  确认五个文件、`anisette_url.txt`、
  `dev.idroid.anisetted` 作业存在。
- 分享日志（经用户自行检查脱敏）：`guest/private/var/tmp/idroid-anisetted.log`、
  `store_console.log`、`idroid-appstore.log`、`idroid-account.log`、
  `akd_gsa_diag.log`、`idroid-fpdec.log`、`guest/network-probe.txt`。
  其中 `idroid-account.log`、`akd_gsa_body.plist` 目前只是 `LogShare` 的
  旧文件名清单，当前 `inject_store26.m` 不写这两个文件；空的不代表异常。
  `store_console.log` 只 tee 了 `appstored` 的输出，`accountsd`/
  `appleaccountd`/`Preferences` 的 `rw_log` 走 `/dev/console`（看
  `ikernel.log`/串口），不要把 `store_console.log` 文件小当成 AA 日志
  没在跑。最关键的是 `akd_gsa_diag.log` 和登录时的 `--guest-env
  RW_STORE_VERBOSE=1` 控制台输出。
  **不要发** `/private/var/idroid/sapd/adi/`、`apns_identity.p12`、
  `SC_Info`/FairPlay 凭据、账号数据库、完整请求/响应 body、token、
  验证码、NAC 请求/签名 JSON。
- 账号所在商店区域、是否已 trusted device、是否曾给过 `apns_identity.p12`
  文件（不用发文件内容）。

## 7. 建议验证顺序

1. 先用 `guest-store-status.txt` 排除“Anisette 路径根本没启用”。
2. 新安装可使用本 worktree 的 `Base64(device_id)` 新身份；已有安装要
   先在可控测试环境备份 `adi/` 后清空/重建 ADI state，观察
   `akd_gsa_diag.log` 的 `ec`/HTTP 是否变化；不要直接覆盖用户已有
   身份。
3. 再单独 A/B：关闭灵动岛字段、替换 Apple OUI MAC、补 provisioning
   `X-Apple-I-SRL-NO`。每次只改一项，以便归因。
4. 任何“登录成功”的结论都必须用用户自己的可放弃账号在真机上验证；
   本仓库没有账号，也不应加入自动登录或凭据采集。

## 8. 手动 Mac NAC 签名：报错来源、数据变化与关闭后的路径

### 8.1 “签名不是对当前数据的签名”是本地检查，不是 Apple 返回

`app/src/dev/idroid/panel/NacManual.java` 在提交签名前做的是：

1. 把弹窗里的 `data` 当作 Base64 解开得到请求 plist；
2. 把 Mac 工具输出的 Base64 签名解开得到签名字节；
3. 用纯字节搜索 `containsBytes(sigBytes, dataBytes)`；
4. 找不到就弹出“签名不是对当前数据的签名（可能复用了旧签名）”，
   并直接 `return`，不会写 `idroid-nac-signature.json`，iOS 和 Apple
   根本没有收到这个签名。

这个“签名信封内必须完整包含请求 plist”的假设不是 Apple 的公开格式约定，
只是实现者从某个 macOS/iOS 版本的签名样本反推出来的。Apple 的
`AAAbsintheSigner`/`AKAbsintheSigner` 是私有接口，版本升级后完全可能改变
信封格式（例如只签名哈希、压缩/规范化内容或改变头部对齐）。因此这条提示
只能说明**本地二进制的包含关系检查失败**，不能证明签名是旧的，也不能证明
请求被 Apple 拒绝。若将来重新启用手动流程，应该删掉这条硬拒绝或降级为
warning；真正是否有效由 `setup.icloud.com` 的响应决定。

### 8.2 请求数据为什么每次弹窗都变

不是时钟，也不是随机拼写：

- `guest/storehooks/inject_store26.m` 的 `rw_aa_refresh_absinthe_client_id()`
  在每次 signer 调用时解析 plist，把 `<key>client-id</key>` 后面的 UUID
  替换成一个新的 `NSUUID`，再用于签名。注释说明 Apple 把 Absinthe 登录
  blob 当作一次性校验戳，重放同一签名会返回 HTTP 409
  `ICLOUD_UNSUPPORTED_DEVICE`，所以必须每次刷新 client-id。
- 该 plist 的可见字段只有 `delegates`、`protocolVersion`、`userInfo
  {client-id, language, timezone}`，没有日期字段。时钟偏差不会触发
  Android 的 `containsBytes` 报错；它最多可能导致 TLS/2FA 或 Apple 服务端
  对签名新鲜度的判断失败。
- 因此：复制了本次弹窗的数据、在 Mac 上重新签名、只粘贴 Mac stdout 的
  Base64，签名应当包含本次 plist；如果仍报错，优先检查是否用了旧弹窗/
  旧剪贴板的数据，或粘贴了截断/带额外日志的结尾。若确认数据是本次的，
  很可能就是上面的本地格式误判。换第二台 Mac 不能修正这个本地判断。

用户提供的示例签名 Base64 尾部可见与请求 plist 相同的 XML 内容
（`?xml version...` 的错位编码），提示至少该 macOS 版本的
`AAAbsintheSigner` NAC 信封带请求内容；这仍不构成 Apple 的长期格式保证。
不要要求用户把完整 NAC 请求或签名发到公开 issue，其中含 client-id、
locale/timezone 等设备侧信息。

### 8.3 关闭手动 NAC 后，哪些路径还能走

当前分支的手动流程由 `GuestFiles.appStoreLogin()` 创建
`/private/var/idroid/sapd/nac_manual.txt` 启动；`MainActivity` 启动
`NacManual` 轮询弹窗。若不再创建该标记并移除轮询，按现有 hook 逻辑：

1. **设置中的 Apple Account/iCloud 登录**：`setup.icloud.com` 要求 NAC 时，
   `AAAbsintheSigner`/`AKAbsintheSigner` 没有可用签名。hook 对
   `_shouldProcessPushMessage`/BAA 等的旁路仍在，但没有合法
   `X-MMe-Nas-Qualify`/`X-MMe-Nas-E` 时登录会失败（参考项目日志中的
   `AAError -4411` / HTTP 400；上游表现为 “Verification Failed”）。
   不会再有 15 分钟等待弹窗，但也不会因此成功。
2. **App Store 的浏览/免费下载路径**：Anisette/ADI 机制独立于手动 NAC
   弹窗；在 Anisette 五个组件齐全时，App Store 的普通请求仍可能工作。
   **但账号登录要单独看**：`inject_store26.m` 里
   `hook_aa_absinthe_hdrs` 的注释明确指出，如果 `AAURLSessionContext`
   因为既没有 `nac_bridge_active` 也没有 `nac_manual_enabled` 而短路，
   App Store 的 auth 请求会变成 unsigned，服务端返回 HTTP 400。去掉
   `nac_manual.txt` 会让 `manual_active` 为 false；若同时没有
   `nac_signer.conf` 回环桥，就会走到这条短路。因此**关闭手动弹窗不会
   自动把 App Store 登录切换到可用路径**，需要实测确认是仍能登录、
   变成 400，还是被其他 Anisette 路径覆盖。
3. **原生的 `AAAbsintheSigner`/`AKAbsintheSigner`**：没有 SEP 时无法
   生成真实签名；代码只在 `ind` 进程里对本地 Absinthe 做安全跳过，
   其他进程最终会落到原实现并失败。没有公开的纯软件 iPhone ADI/NAC
   签名实现可以替代。

### 8.4 无需逐次手动复制粘贴的替代方案：loopback NAC 中继

代码已有 `nac_signer.conf` 回环桥（`inject_store26.m` 约 2128-2530，
`macro` 见 `scripts/apns/README.md` 4.2）：

- Mac/VM 上运行 `scripts/apns/macos_nac_relay`，它调用 Mac 真机的
  `AAAbsintheSigner`，只返回签名，不导出密钥；
- iDroid 机内写 root 属主、`0644` 的
  `/private/var/idroid/sapd/nac_signer.conf`：
  `endpoint=127.0.0.1:19836`、`nonce=<与 relay 一致>`；
- 用 SSH 反向隧道把 Mac 的 `127.0.0.1:19836` 接到 iDroid 的
  `127.0.0.1:19836`；当前解析器**只接受 `127.0.0.1:<port>`**，不能
  直接填局域网 IP；
- `nac_signer.conf` 独立于 `nac_manual.txt`；手动标记删掉后，只要桥
  启用，`hook_aa_absinthe_hdrs` 的 `nac_bridge_active` 为 true，仍然
  走签名路径，无需 Android 弹窗；
- 仍需一台已登录/可运行 macOS 的 Mac 或 VM，并需一次性网络转发。它
  解决的是“逐次手动复制”，不是“完全不需要 Apple 硬件”。登录完成后
  按指南删除 `nac_signer.conf`，关闭 relay 与隧道。

**iOS 27 的重要限制**：`macos_nac_relay.m` 的协议只有
`op=nac-sign`，内部调用 `AAAbsintheSigner signatureForData:`；它
**没有** `AKAbsintheSigner signatureForURLRequest:` 的 NQ 路径。
离线 CLI `macos_nac_sign.m` 支持 `kind=nq`，但 loopback relay 不支持。
因此仅配置 `nac_signer.conf` 不能覆盖 iOS 27 的
`AKAbsintheSigner` NQ 签名；另外还存在一个
`guest/storehooks/inject_store26.m:10253` 的
`g_ak_manual_relay_enabled` 静态 0 门（见第 9 节），当前连手动
`kind=nq` 也没有真正走通。计划关闭手动弹窗前必须先补这两处，否则
`X-MMe-Nas-Qualify` 会退回原生/无 SEP 路径，登录仍会失败。

不建议把 relay 暴露到 LAN/公网；现有实现专门限制 loopback + nonce，
一旦放宽会变成远程签名服务，非本任务范围。

### 8.5 上游是否有替代修复

截至 2026-12-20，上游 `tiann/iDroid` 没有 Anisette/NAC/Absinthe 实现，
也没有本地软件 NAC 签名；最新 v0.11 的 #3912 仍是 #2377 的重复。上游
#1454 的实测评论（Pixel 10 Pro XL）说明 daemon 全开后可走到
`ADIGetIDMSRouting -45059`、缺 ChipID/ECID、`SecKeyCreateRandomKey
-26276`、`LAContext.externalizedContext` 失败；这与“补型号/序列号即可
登录”的假设相反。可复用的是本 fork 已移植的参考项目软 ADI + loopback
中继，不是上游补丁。设备树/机型字段修正（本节的序列号、区域码等）只能
降低其他信号，替代不了 NAC 和 SEP 身份。

## 9. NAC 通过后的设备认证、409 与 BAA（2026-12-20 证据）

### 9.1 当前结论（按证据强弱）

1. **当前最像“一次性 validation stamp 被重放”，而不是 BAA 字段缺失。**
   历史日志（2026-12-19 16:51，`akd_gsa_diag.log`）显示：设置里已完成
   GSA SRP 和 2FA，随后 `setup.icloud.com/setup/signin/v2/login` 返回
   HTTP 409、`ErrorID=ICLOUD_UNSUPPORTED_DEVICE`、
   `desc=Cannot create another iCloud account with this device`。
   两次尝试的 `AATokenExchWire` 中：
   `nas_h=b686b4`、`nas_e_h=b686b4` 分别在两次都完全相同，且
   `NQFallback state=copy_nas_e`。这说明最终 `X-MMe-Nas-Qualify` 是
   拷贝自旧的 `X-MMe-Nas-E`，本次并没有把新的 manual 签名放进最终请求。
   参考 clean-room 项目对**同一个端点、同一个 ErrorID** 的 live 结论
   是：根因是 validation-stamp replay guard；改成 fresh stamp 后链路
   完成（见 9.8 的 open-madrid 链接）。
2. **同一错误也可能是 Apple 的每设备/每年免费账号数量上限。** Apple
   支持文档明确说该提示不仅会在“创建新账号”时出现，也会在登录一个
   尚未与 iCloud 搭配使用的已有账号（网页/Apple TV/第三方创建）或
   web-only 账号时出现。因此“服务端说 create another”不能单独证明
   用户点了“创建 Apple ID”，也不能单独证明是重放。必须先确认用户的
   操作和账号历史，并做 fresh stamp 的 A/B。
3. **12 位序列号是真实的一致性缺陷，但不像这次 409 的直接原因。**
   旧 `device-identity` 里的 `srl_len=12` 确实与 iPhone14,7 的 10 位
   随机序列号格式不符；但 409 的语义是账号/设备资格或重放，不是
   “序列号长度非法”。先修 fresh stamp；serial 作为低优先级一致性
   项单独 A/B。
4. **BAA/SEP 是修复 409 之后很可能遇到的下一层，不是当前 409 的已证
   根因。** 当前日志的 `AABAA headers=0 names=none`、`baacls=0`，且
   iOS 27.2.1 已没有 `AKStrongDeviceIdentitySigner`；但参考项目在
   iOS 26.6.2 上只用 BAA opt-out + NAC relay 就完成了 iCloud 登录。
   需要等 fresh NQ 把 409 清掉后，再观察 `gsas.apple.com/.../postdata`
   或后续端点是否返回 BAA/`secureDeviceId` 类 401。

### 9.2 为什么判断为 stamp 重放：代码路径

历史日志里的 `AATokenExchWire`：

```
ep=signin_v2_login auth=1 md=1 imd=1 rinfo=1 nas=1 nas_len=1628
nas_h=b686b4 nas_e=1 nas_e_len=1628 nas_e_h=b686b4 had_devid=1
srl_len=12 body=0 absmeth=1 absctx=1 signercls=1 signerhook=1
devprov=1 baacls=0 akpub=1 akgen=1 aksync=1
```

（`nas_h`/`nas_e_h` 是 FNV-24 短哈希，不是签名原文；`akpub/akgen/aksync=1`
只表示 `AKAbsintheSigner` 的 hook **已安装**，不表示它生效。）

代码上的阻断链：

- `guest/storehooks/inject_store26.m:10253` 的
  `static int g_ak_manual_relay_enabled = 0;` **全仓库没有赋值为 1**。
  三个 `AKAbsintheSigner` 入口（`signatureForURLRequest:completionHandler:`、
  `signatureForURLRequest:`、`_generateSignatureForRequest:completionHandler:`）
  第一行都是 `if (... || !g_ak_manual_relay_enabled || ...)`，所以
  iOS 27 的 NQ/URL-request 签名路径永远落到原生实现；日志里也确实
  没有 `AKAbsintheSigner` 的 entry/payload 请求，只有类/方法列表
  （`AAMethod cls=AKAbsintheSigner ...`）。这是“NAC 成功、设备认证仍
  失败”的直接代码缺口。
- 最终 header 的 `NQFallback state=copy_nas_e` 分支在
  `inject_store26.m:10895-10904`：当本次的
  `rw_fresh_nas_sig_take()` 为空时，直接把旧的 `X-MMe-Nas-E` 复制成
  `X-MMe-Nas-Qualify`。`nas_h` 每次相同，正对应“最终请求没有本次新鲜
  stamp”。
- `rw_aa_refresh_absinthe_client_id()`（约 9947 行）只被
  `AAAbsintheSigner` 的 689 字节 plist 路径调用；它每次只替换
  plist 里的 `<key>client-id</key>`。日志中 `AbsintheCID
  state=refreshed` 证明 689 路径确实刷新了，但最终 header 的 NQ 值
  并不是这个刷新后的签名。iOS 27 的 `AKAbsintheSigner` URL-request
  payload（约 10182-10226 行）由 URL/method/headers/body 组成，当前
  代码没有刷新其中的任何字段。
- `rw_nq_manual_wait()`（约 9900-9934 行）与手工 NAC 共用
  `idroid-nac-request.json`/`idroid-nac-signature.json` 文件；Android
  `NacManual.java` 支持 `kind=nq`，`macos_nac_sign.m` 也支持
  `kind=nq`（`AKAbsintheSigner` URL 路径）。也就是说**手动签名的人和
  工具早就准备好了 NQ，但 guest 的 `AKAbsintheSigner` hook 被静态
  0 门关掉了**。历史日志没有 `NQManual`/`AKAbsintheSigner` 请求行
  （entry 诊断也可能是后来才加的，不能仅据此断定未调用），但结合
  用户只看到一次 NAC 弹窗的情况，很可能没有进入 NQ 弹窗。

**“Nas 和 Nas-E 同一个签名”本身不是结论。** 如果这是同一次请求所用的
同一个 fresh validation blob，服务端可能接受；重放的关键是**同一个已
消费 blob 被跨尝试/跨请求再次使用**。因此先修“本次请求是否拿到新的
NQ 签名”，再判断是不是必须给 `Nas-Qualify` 和 `Nas-E` 分别签名。
参考项目说 `X-MMe-Nas-Qualify` 是 base64 validation blob，one mint =
one device record，15 分钟有效；它建议在 sign-in 时 mint，绝不要把
login-start 的 blob 带过 2FA 等待。

还有一个 no-manual 缺口：`scripts/apns/macos_nac_relay.m` 的协议只有
`op=nac-sign`/`AAAbsintheSigner signatureForData:`，**不支持 NQ**
（只有离线 CLI `macos_nac_sign.m` 的 `kind=nq` 支持）。因此即使把
`nac_manual.txt` 关掉并配置了回环 relay，iOS 27 的
`AKAbsintheSigner` 仍无签名可用；关闭手动流程前必须先扩展 relay
协议和 iOS 侧 hook。这个结论也意味着“仅靠 NAC 代签”如果只覆盖 689B
plist，并没有真正覆盖 iOS 27 的设备验证请求。

### 9.3 不能忽略的另一种解释：每设备每年免费账号上限

Apple 支持文档“如果你看到‘已激活了最大数目的免费账户’”
（https://support.apple.com/zh-cn/101661）说明：一年内同一台设备可设置
为与 iCloud 搭配使用的账号数量有限制；它会在以下情况出现：

- 登录一个已在网页、Apple TV 或第三方设备创建、但还没设置为与
  iCloud 搭配使用的 Apple 账户；
- 在今年已经用于创建其他账号的设备上创建 Apple 账户；
- 登录一个只有 iCloud 网页访问权限的账号。

所以“服务端说 create another”并不证明客户端调用了“创建 Apple ID”。
历史日志中用户通过了 GSA SRP、`auth/verify/trusteddevice` 和
`auth/verify/phone`，然后才到 `setup/signin/v2/login`；这个过程更像
**登录已有账号**，而不是从零注册。但“已有账号”仍可能是 web-only/
未与 iCloud 使用过，因而触发该限制。

区分方法（必须先做 fresh NQ）：

- 用一个**已在真实 iPhone/iPad 上正常使用 iCloud** 的自有账号，在新的
  fresh NQ 请求下登录。如果成功，问题在账号/资格；如果仍 409，问题
  在重放或设备资格。
- 如果用户确实在“创建新 Apple ID”：这属于 Apple 的配额，不能靠换
  NAC/序列号解决；应改用另一台真实设备或 Apple 网站，不应反复重置
  identity 绕过限制。
- 不要因为看到 `Cannot create...` 就自动把客户端切成“创建账号”流程；
  该错误本身是通用拒绝。

### 9.4 12 位序列号与重置 identity

- 日志的 `srl_len=12` 来自旧 `/private/var/db/idroid/device-identity`；
  本 worktree 只对新生成的身份使用 10 位（`tools/fwprep` 和
  `kernel/device_id.cpp`），已有身份不改写。因此即使代码已经是 10 位，
  这个用户的现有身份仍可能是 12 位。
- `app/src/dev/idroid/panel/Kernel.java` 的 `randomSerial()` 现在也是
  10 位，且与 `tools/fwprep`、`kernel/device_id.cpp` 一样不再把首字符
  限制为旧工厂码；`Kernel.setSerial()` 仍支持任意长度。设置里的“随机”
  按钮写入的是 `files/serial` 覆盖，不会改写旧的 `device-identity` 文件。
- **最小 A/B 的优先级**：
  1. 先启用 NQ manual 并让最终请求使用本次新鲜签名；这比改序列号更
     直接。
  2. 若仍 409，再确认账号是否已用 iCloud、是否点了“创建”。
  3. 若仍 409 且账号无问题，再重置整个 `device-identity`（10 位
     serial + 新 ECID/UDID/MAC），备份旧文件。只改 serial 不改
     ECID/UDID/MAC 是弱 A/B；服务端配额/资格若按完整设备身份，单改
     serial 不会清除。
  4. 不要反复重置 identity 来规避“免费账号上限”；若 Apple 明确提示
     配额，应停止并换真实设备/网站。
- 只改 serial 不会改变旧的 `device-identity` 文件；调整
  `Kernel.setSerial` 后的 `--serial` 覆盖会改变 guest 看到的
  `X-Apple-I-SRL-NO`，但 MAC/UDID 仍是旧值。重置 identity 前需停止
  guest、备份并删除该文件，再重启让 `fwprep`/kernel 重新生成。

### 9.5 BAA / 设备认证分层：哪些是客户端字段，哪些必须有 SEP

| 层 | 例子 | 能否由本代码填写 |
| --- | --- | --- |
| 客户端软身份/Anisette | `X-MMe-Client-Info`、`X-Mme-Device-Id`、`Device-UDID`、`X-Apple-I-Provisioning-Device-Id`、`X-Apple-Device-Id`、`X-Apple-I-MD`/`MD-M`/`MD-RINFO`/`MD-LU`/`SRL-NO`、`X-MMe-Nas-Qualify`/`Nas-E` 的客户端包装 | 可以改头和本地签名；只能影响“客户端声称什么” |
| AuthKit 对象字段 | `AKAttestationData` 只放 MD 四项；`AKBAAAttestationData` 用 Anisette 快照填充并 `setClientOrHostExcludesBAA:YES`；`AKDevice.isStrongDeviceIdentitySupported -> NO`；`AKStrongDeviceIdentitySigner._shouldExcludeBAA -> YES`；`AKNativeAnisetteService._isProcessExemptedFromVMBAA -> YES` | 可以填对象/旁路；见 9.6，故意不调用 SEP |
| BAA 证书与证明 | `AKBAAAttestationData` 的 `secureDeviceId`、`baaSignature`、`baaDeviceToken`、`hostBAACert`/`hostBAASignature`；`X-Apple-Baa`/`baa-certs`/`x-apple-baa-certs`；BAA leaf/SubCA、OID 1.2.840.113635.100.10.1 中的 CHIP/ECID/UDID/serial/wmac/bmac/imei/meid/seid | **不能**。BAA 证书由 `humb.apple.com/humbug/baa` 在 SEP 证明后签发；私钥不离开 SEP；BAA leaf 的硬件标识与设备绑定 |
| SEP/系统密钥 | `AKStrongDeviceIdentitySigner`、`AKDevice.secureDeviceId`、UIK/SIK、ADP/PCS/Octagon 密钥、APNs `apns_identity.p12`（另一条独立链路） | **不能**用纯净软件替代；代码里已有 hook 只是让客户端**不请求** BAA，不是生成 BAA |

参考与证据：

- Doug Leith 的 iPhone traffic 研究：BAA（`humb.apple.com`，Humbug）给
  SEP 密钥签证书，证书包含 serial/UDID/ECID/IMEI/MEID/SEID/MAC；这些
  证书会发往 Apple ID、iCloud、Key Transparency 和 App Store 服务端
  （https://www.scss.tcd.ie/Doug.Leith/pubs/iphone_identifiers.pdf）。
- `LeekSov/ios-devicecheck-research` 的 BAA 研究：BAA 证书链、SEP
  reference key、UIK/SIK 与 `humb.apple.com/humbug/baa`；证书缓存可数
  月，但密钥仍在 SEP（https://github.com/Leeksov/ios-devicecheck-research）。
- iOS 模拟器在 GSA token `postdata` 上出现过 401，Apple 侧报文为
  `secureDeviceId not available on simulator` / `sending no BAA headers`
  （https://github.com/manaflow-ai/cmux/blob/7200e98d1f0e6cde772873014dced052dc265c5e/cmux-next-ios/AppStoreReview/archive/iap-2026-12-03/repo/sandbox-purchase-mac.md）。
  这说明 Apple 确实有需要 BAA 的路径；它不是本次 iOS 27 409 的已证
  原因，但修复重放后必须观察。
- `AKStrongDeviceIdentitySigner` 在 iOS 27.2.1 的 `AAMethod` 日志中
  为 `missing`；`AKBAAAttestationData`、`AKAbsintheSigner`、`AKDevice`
  仍在。也就是说新系统的设备认证类名/路径发生了变化；不能仅凭
  iOS 26 的类名判断 hook 已覆盖。

**现有 BAA 旁路的清单（有意为之，不是“bug”）**：

- `AKDevice.isStrongDeviceIdentitySupported` 返回 NO（约 6954 行）；
- `_shouldExcludeBAAForProcessName:requestHostName:` 返回 YES（约 6970
  行，但 `AKStrongDeviceIdentitySigner` 本版本 missing，实际不一定
  触发）；
- `AKNativeAnisetteService._isProcessExemptedFromVMBAA` 返回 YES（约
  6991 行）；
- 构造/填充 `AKBAAAttestationData` 时 `setClientOrHostExcludesBAA:YES`
  （约 6881、6947 行）；
- `AKBAAAttestationData.allHeaders` 只补 Anisette 键（约 7064-7129 行）；
- `refreshBAADeviceTokenWithCompletion:` 对 Anisette 路径直接
  `cb(nil)`（约 7536-7550、7923-7937 行），**没有真的刷新 BAA token**。

这些 hook 的合理目标是“没有 SEP 时不要调用强身份、避免不可恢复的
SEP 错误”，不能简单地把 `isStrongDeviceIdentitySupported` 改成 YES：
那样会触发缺失的强身份/SEP 路径，通常更早失败。也不要用软件伪造
`secureDeviceId`/`baaSignature`；服务端会校验。

可做的安全 A/B（先诊断，后改标志）：

1. 保持现有 opt-out，先只加日志：`AKDevice.secureDeviceId` 是否有值/长度、
   `AKBAAAttestationData` 的 `secureDeviceId`/`baaDeviceToken`/
   `baaSignature`/`hostBAACert` 是否存在、`refreshBAADeviceToken` 是否被
   调用。先确认服务端到底有没有要求 BAA。
2. 在 scratch build 里只把**一个**标志改回原值（如
   `_isProcessExemptedFromVMBAA` 或 `_shouldExcludeBAA`），看 AuthKit
   是否开始调用 BAA、错误是否提前；这是为了确认层，不是修复。
3. 不要直接宣称支持 strong identity。`AKStrongDeviceIdentitySigner`
   在 iOS 27.2.1 missing；`AKDevice.secureDeviceId` 的方法列表里还有
   `_generatesecureDeviceIdWhenIsVM:deviceUDID:chipID:ecid:`，可以只
   记录它是否被调用/返回值长度，验证是否存在 Apple 的“VM/软件
   secureDeviceId”路径；在未验证服务端接受前不要把它当解决方案。
4. `hostBAACert`/`hostBAASignature` 是 `AKBAAAttestationData` 上的“宿主
   BAA”字段，理论上可以由配对 Mac 提供；但当前 `macos_nac_relay` 只
   签 Absinthe，不导出/转发 BAA，且 Mac BAA 证书嵌入的是 Mac 的硬件
   标识，与 iPhone 身份是否被接受完全未验证。不要把它当作已可实现
   的“Mac BAA relay”；需要单独研究。

### 9.6 诊断与可执行补丁计划

**A. 最小代码 A/B（当前最该做）**

1. 让 `g_ak_manual_relay_enabled` 真正为 1（或删掉这个静态门，改由
   `rw_nac_manual_enabled()`/`nac_bridge_active` 的运行时判断决定）。
   建议只在 `rw_proc_wants_nac_signer_hooks(g_proc)` 且 manual marker
   存在时启用，并记录日志。预期设置登录时出现
   `kind=nq` 的“需要 Mac 计算设备验证签名”弹窗；用
   `macos_nac_sign` 签 JSON。当前 Android `NacManual` 已跳过 NQ 的
   `containsBytes` 本地检查。
2. 最终 header 只使用**本次** fresh NQ/Absinthe 签名；`copy_nas_e` 只能
   在确认 `Nas-E` 是本次新签时使用。先不要断言“必须给两个头分别签”；
   先让 NQ 真正走 manual，比较两次请求的 `nas_h` 是否变化。
3. 如果 NQ 签名每次不变：检查 `rw_ak_absinthe_request_payload()` 的
   URL/method/headers/body 是否跨尝试完全相同。若完全相同，需要在
   **实际发送的 `NSMutableURLRequest` 和签名副本**里使用同一个每
   尝试随机字段。候选顺序：先利用已有的 `X-Apple-I-Request-UUID` 等
   每次登录变化的字段；不要随意改 `X-Apple-I-Client-Time`/Anisette
   字段（参考项目记录一个登录会话只 mint 一次 Anisette set）。如果
   必须新增头，必须保证网络请求和签名输入都包含它；只改签名 JSON
   会导致验签失败。
4. 不要把 `RW_NQ_MANUAL_REQUEST`/`SIGNATURE` 常量继续闲置：当前
   `rw_nq_manual_wait()` 仍写 `idroid-nac-request.json`，与 NAC 共用；
   在同时有 NAC/NQ 的进程里可能互相覆盖。现有 `flock` 会串行等待，
   但共用文件会让前端只看到一个，建议为 NQ 使用独立的文件名/`kind`
   并在弹窗里区分（`NacManual` 已支持 `kind=nq`）。

**B. no-manual 必需工作（在关闭 nac_manual.txt 之前）**

- 扩展 `macos_nac_relay.m`：增加 `op=...`/`kind=nq`，调用
  `AKAbsintheSigner signatureForURLRequest:completionHandler:`；当前
  relay 只做 `AAAbsintheSigner signatureForData:`。
- 扩展 iOS 侧 `hook_ak_absinthe_*` 使用 `nac_signer.conf` 回环桥而不是
  manual 文件；否则关掉 marker 后 NQ 仍原生/失败。
- 若做不到，暂时保留手动 NQ 弹窗；不要同时关闭 manual 和
  `AKAbsintheSigner` 钩子。

**C. 诊断开关**

- `akd_gsa_diag.log`（`akd`/`Preferences`/`appleaccountd`/`accountsd`
  自动写，当前默认开启）：
  - `NACManual`：`request_written`/`signature_received`（含 `sig_len`，
    新版本应带 `sig_h6`/`data_h6`）；
  - `AbsintheCID`：`state=refreshed old_h6=... new_h6=...`；
  - `AAAbsintheCtx`：`manual=1 bridge=0 signer_installed=1`，
    `fallback=manual_signed`/`manual_failed`；
  - `AKAbsintheSigner`：本次 NQ 请求的 `entry`/`payload`（当前完全没有，
    这是判断 NQ hook 是否生效的关键）；
  - `NQFallback`：`copy_nas_e` 与 `force_fresh_sig` 的对比；
  - `AATokenExchWire`：`nas_h`/`nas_e_h` 是否变化、`body`、`srl_len`、
    `baacls`；
  - `AABAA`：`headers=... names=...`（当前历史日志 `headers=0
    names=none`）；
  - `AAClass`/`AAMethod`：确认 `AKDevice`/`AKBAAAttestationData`/
    `AKAbsintheSigner` 存在、`AKStrongDeviceIdentitySigner` missing；
  - `AAHttp401`/`AAHttp409`、`AALoginAccountResp`/`AATokenExchResp`。
- `--guest-env RW_STORE_VERBOSE=1`（临时加到 `files/ikernel.args` 或
  启动参数）：打开 `rw_log` 的 BAA 旁路确认，如
  `AKDevice.isStrongDeviceIdentitySupported -> NO`、
  `_isProcessExemptedFromVMBAA -> YES`、`AKBAAAttestationData ...`
  （`AKStrongDeviceIdentitySigner _shouldExcludeBAA` 因类 missing
  不会出现）。AA 进程的 `rw_log` 走 `/dev/console`，看 `ikernel.log`/
  串口；`store_console.log` 只含 `appstored`，不要误判。
- `idroid-account.log`、`akd_gsa_body.plist` 当前没有写入代码，缺失是
  正常的；不要把它们作为唯一证据。最新 `/tmp/iDroid-log-2059` 的
  `akd_gsa_diag.log` 只有启动期 7 行，没有登录请求，不能用它判断
  409；必须让用户重新点一次登录后再抓包。

### 9.7 严格排序的下一步 A/B

| 步骤 | 变量 | 目的 | 预期/判定 |
| --- | --- | --- | --- |
| 1 | 启用 `AKAbsintheSigner` NQ manual，确认最终请求使用 fresh NQ | 验证 409 是否为 replay | 若 `nas_h` 每次变化且 409 消失 -> replay；若 `nas_h` 不变 -> 继续修新鲜度 |
| 2 | 用已在真实设备使用 iCloud 的自有账号登录（不是新建） | 排除账号/配额 | 成功 -> 账号资格；仍 409 -> 设备/重放 |
| 3 | 保持 fresh NQ，重置完整 `device-identity` 生成 10 位新身份 | 排除设备配额/旧身份 | 成功 -> 设备身份/资格；仍 409 -> 服务端策略/BAA/账号 |
| 4 | 只改 Settings serial 为 10 位（旧 ECID/UDID/MAC 不变） | 验证 serial-only 假设 | 预计不改变 409；若变，需检查其他字段 |
| 5 | 在 409 消失后再看 `gsas.../postdata` 401/BAA/secureDeviceId | 判断 BAA 层 | 若 401 "sending no BAA headers" -> BAA/SEP 卡点；无纯软件修复 |

不要将步骤 3/4 用于绕过 Apple 的免费账号配额；如果 Apple 明确提示设备
配额，应停止并换真实设备或网站。

### 9.8 上游/参考项目链接与差异

- **GIT-LINCC/nx789j-hakios-ios26**（iOS 26.6.2/23G90）：
  https://github.com/GIT-LINCC/nx789j-hakios-ios26
  - 其 iCloud 指南明确“无 SEP 时 BAA 需豁免”，使用软 ADI（macOS
    身份）+ 可选 `nac_signer.conf`/`macos_nac_relay`；没有 BAA 证书实现。
  - 其 relay 同样只处理 `AAAbsintheSigner signatureForData:`；NQ
    仅在离线 `macos_nac_sign` 的 `kind=nq` 支持。它能在 iOS 26 上登录
    不代表 iOS 27.2.1 的 `AKAbsintheSigner` 路径已经覆盖。
  - 它说首次 sign-in 可临时一次 NAC，之后 `loginDelegates` 日常续签
    独立；这解释了为什么参考项目没有完整的 BAA。
- **fenleon/open-madrid** 的 clean-room iMessage 协议规格：
  https://github.com/fenleon/open-madrid/blob/main/docs/imessage-protocol-spec.md
  - `X-MMe-Nas-Qualify` = base64 validation blob，15 分钟有效；
    “one mint = one device record”，重放同一 blob 在该 sign-in/register
    对返回 409 `ICLOUD_UNSUPPORTED_DEVICE`；fresh blob 后通过。
  - 该结论是“参考客户端 + 同一端点”的 live 观察，仍需在本机用
    fresh NQ 复现来最终确认。
- **LeekSov/ios-devicecheck-research**：
  https://github.com/Leeksov/ios-devicecheck-research
  - BAA 证书、SEP reference key、UIK/SIK、`humb.apple.com/humbug/baa`；
    证明 BAA 不能纯软件签发。
- **Apple 支持 101661**：
  https://support.apple.com/zh-cn/101661
  - 每设备/每年免费账号数量上限；同一提示可在登录已有但未与 iCloud
    搭配使用的账号时出现。
- **Doug Leith, Device And User Identifiers In iPhone Network Traffic**：
  https://www.scss.tcd.ie/Doug.Leith/pubs/iphone_identifiers.pdf
  - BAA 证书嵌入多个硬件标识，发给 Apple ID/iCloud/Key Transparency/
    App Store 服务端。
- **iOS 模拟器 Apple Account 登录 401/BAA**（社区记录）：
  https://github.com/manaflow-ai/cmux/blob/7200e98d1f0e6cde772873014dced052dc265c5e/cmux-next-ios/AppStoreReview/archive/iap-2026-12-03/repo/sandbox-purchase-mac.md
  - `secureDeviceId not available on simulator` / `sending no BAA headers`；
    证明存在需要 BAA 的路径，但不等于本机 409 的根因。

### 9.9 需要用户补充的最小信息（不要凭据）

- 在设置/Apple 账户里，用户点的是“登录”还是“创建 Apple ID”？失败前是否
  输入密码、是否完成 2FA、是否看到“需要 Mac 计算设备验证签名”的
  **第二次**弹窗？
- 失败的准确文案/错误码，以及账号是否已在真实 iPhone/iPad 上正常使用
  iCloud（还是网页-only/从未用于 iCloud）。
- 确认是否出现 `kind=nac` 和/或 `kind=nq` 弹窗；`nac_manual.txt` 与
  `nac_signer.conf` 是否存在（只看存在性）。
- 重新点登录后导出的日志：`akd_gsa_diag.log`（重点 `AKAbsintheSigner`、
  `NQFallback`、`NACManual`、`AATokenExchWire`、`AABAA`、`AAHttp*`）、
  `ikernel.log`（若开了 `RW_STORE_VERBOSE=1`）。
- 不要发送：ADI 目录、APNs P12、账号数据库、token、验证码、完整
  NAC/NQ 请求/签名 JSON、完整请求 body。

### 9.10 1291 A/B 的判读（只设置 `g_ak_manual_relay_enabled` 之后）

分支 `nac/manual-fix` 在安装 `AKAbsintheSigner` hooks 前执行
`if (rw_nac_manual_enabled()) g_ak_manual_relay_enabled = 1;`。这只让
hook **有机会**运行，不等于最终请求已经用上 NQ 签名，原因有三：

1. **标记文件必须在进程安装 hook 前存在**。若 `nac_manual.txt` 是用户
   点登录后才由 App 创建，而 `Preferences`/`appleaccountd` 已经启动，
   静态 flag 仍是 0。该分支的判断应改为在每次 hook 入口动态检查
   `rw_nac_manual_enabled()`（或直接删掉这个额外的 flag 门）。日志若
   出现 `entry=... relay_disabled=1`，就是这种情况。
2. **`AKAbsintheSigner` 不一定会被这条登录请求调用**。历史日志已经
   有 `AAAbsintheSigner` 的 689B manual 路径，但没有
   `AKAbsintheSigner` 的 entry 日志。1291 后如果只出现一个
   `kind=nac` 弹窗，且 `AKAbsintheSigner` 没有 `entry=... manual=1`，
   说明开关没有触及失败路径；这时 409 不能归因于 NQ，需要回到
   `AAAbsintheSigner`/账号配额/完整设备身份。
3. **最终 header 合并会把 NQ 覆盖掉**。即使 `AKAbsintheSigner` 已产出
   fresh NQ，`hook_aa_ctx_appleid_hdrs` 的
   `rw_fresh_nas_sig_take()`（689B 签名）仍会在 10865 起把
   `X-MMe-Nas-E` 和 `X-MMe-Nas-Qualify` 一起覆盖；若 689 签名为空，
   10895 的 `copy_nas_e` 又会用旧 `Nas-E` 覆盖 NQ。也就是说
   **“1291 + 仍看到 `NQFallback force_fresh_sig` 或 `copy_nas_e`”时，
   新 NQ 很可能已被丢弃**。`force_fresh_sig` 不是成功标志，需核对
   `nas_h` 是否等于本次 NQ 签名。

因此 1291 后的判读顺序应为：

1. 看是否出现第二次弹窗（标题“需要 Mac 计算设备验证签名”）；
   `AKAbsintheSigner` 是否有 `entry=url_cb/gen_cb/url_sync ... manual=1`，
   以及 `NQManual state=request_written kind=nq` /
   `state=signature_received ... sig_h6=...`。没有 entry 就说明没走到
   NQ；先修动态 flag 或确认系统实际调用的是哪个 signer。
2. 有 entry 时，比较最终 `AATokenExchWire` 的 `nas_h` 与
   `nas_e_h`、以及上次尝试的 `nas_h`。如果 `nas_h` 仍是旧
   `b686b4`，或 `NQFallback` 是 `force_fresh_sig`/`copy_nas_e`，就是
   最终合并覆盖了 NQ；下一个最小代码 A/B 应是**保留 NQ 签名、只更新
   689 的 Nas-E**（或按服务端形状为两个头分别取 fresh），而不是先改
   serial 或 BAA。
3. 只有确认 `AKAbsintheSigner` 的 fresh NQ 确实进入最终 header、且
   `nas_h` 每次变化，才能把 409 归因转向：账号是否已用 iCloud
   （免费账号上限）→ 完整 `device-identity`（10 位）→ 最后才是 BAA。

**关于 `Nas-Qualify` 与 `Nas-E` 是否要分别签名**：不要把“同一请求里
两个头相等”直接当成重放。先看 1291 日志：若
`AKAbsintheSigner` 返回的 fresh NQ 与 `AAAbsintheSigner` 的 689 签名
长度/哈希不同，并且服务端仍要求 NQ，那么两个头必须分别保留各自的
fresh 来源；若最终两者相等且都是本次 NQ，则可能服务端接受同一
validation blob。不能在未看到 entry/日志前直接删 `copy_nas_e` ——
如果 689 覆盖仍在，删掉它仍可能被 689 覆盖；要一起修最终合并逻辑。

## 10. 登录环境字段复核（2026-12-20 续）

本节只记录无凭据的字段/格式研究。所有结论都不能替代 fresh NQ 之后的
真机 A/B；先修设备认证请求，再考虑环境字段。

### 10.1 新身份序列号：10 位随机格式的首字符（本次修正）

上一轮已把新身份序列号从 12 位改成 10 位，但 `generateAlphaCode()`/
`generate_alpha_code()` 仍把首字符限制为旧结构化序列号的工厂码
`CDFGHJKMNP`，`Kernel.randomSerial()` 也一样。苹果从 iPhone 12（紫色）
开始使用的 10 位随机序列号不再携带工厂信息，公开来源明确记录过 X、Y
等旧工厂码表之外的首字母：

- <https://pc.i4.cn/news_detail_48226.html>
- <https://all.i4.cn/news_detail_50513.html>

本次把“序列号生成”和“MLB 生成”分开：10 位序列号的首字符从同一字符表的
辅音字母集合 `CDFGHJKLMNPQRTVWXYZ` 抽取（仍是字母，只是不再限定为旧的
工厂码）。这是保守选择：公开资料只说随机序列号“以字母开头”，X/Y 等
已见样例都是辅音，第三方 Mac 序列号查询工具还称 2021+ 10 位 Mac 序列号
首位不用元音（<https://policylayer.com/tools/macfax-mcp/lookup-mac-serial.md>）；
没有足够证据使用元音或数字，所以不放宽。其余位从
`0123456789ACDEFGHJKLMNPQRTUVWXYZ` 抽取；17 位 MLB 仍保留旧首字母
规则。改动文件：

- `tools/fwprep/device_identity.go`（新增 `generateRandomSerial()`）
- `tools/fwprep/device_identity_test.go`（128 次生成，检查首位是字母、
  每位字符集，并要求至少一次出现旧工厂码表之外的首字母）
- `kernel/device_id.cpp`（新增 `generate_random_serial()`）
- `tests/host/deviceidtest.cpp`（同样的 128 次检查）
- `app/src/dev/idroid/panel/Kernel.java`（设置里的“随机”按钮；移除
  `SERIAL_FIRST`）

它只影响**以后新生成**的序列号，不改写已有 `device-identity`；不是
409/设备认证的修复，也不改变 Apple 的装机量/账号资格。字符表本身仍
沿用仓库已有的无 `B/I/O/S` 集合（苹果官方只明确说明序列号不含字母
`O`/`I`）；没有足够证据去扩大字符表，因此本次只解除首字符限制。
如果后续要改字符表，应单独 A/B。

### 10.2 Anisette provisioning 的 `X-Apple-I-SRL-NO`（评估：暂不补）

- 证据一（真实 iPhone）：`akd` 在
  `gsa.apple.com/grandslam/MidService/startMachineProvisioning` 会携带
  `X-Apple-I-SRL-NO` 硬件序列号，见
  <https://github.com/GiordanoSconti/iCloudKitExtractor/blob/main/docs/APPLE_MIDSERVICE_PROVISIONING.md>。
- 证据二（本服务使用的 Mac 预设）：apple-auth 文档说明 Mac/iPhone
  预设的 `X-Apple-I-MD-LU` 是 device ID 文本的 Base64；同时 Dadoum/
  Provision 的 `ProvisioningSession` 只发送 `X-Mme-Device-Id`、
  `X-MMe-Client-Info`、`X-Apple-I-MD-LU`，`X-Apple-I-SRL-NO`/`MLB`/
  `ROM` 仍是注释状态，见
  <https://github.com/apple-auth/apple-auth/blob/main/docs/formats.md> 与
  <https://github.com/Dadoum/Provision/blob/main/lib/provision/adi.d>。
- 本机 `redwood_anisetted` 明确以 `ProfilePlatform::mac`、
  `MacBookPro13,3` / `Mac OS X 26.6` 做 ADI provisioning；给这条 Mac
  provisioning 请求补 iPhone 序列号会制造一种两份参考实现都不使用的
  混合身份。上层 GSA/iCloud 请求的 `X-Apple-I-SRL-NO` 已由 guest 原生
  AuthKit 保留，且与 `X-Redwood-GSA-Client-Info`/`Device-Id` 等 ADI 字段
  一起出现在 1292 的诊断里（`srl_len=...`）。
- **不落代码**。若将来需要读 guest 序列号，应读内核已写入设备树的
  `IOPlatformExpertDevice` 的 `kIOPlatformSerialNumberKey`（或
  MobileGestalt 的序列号），而不是从某个请求头猜测；且必须先有日志
  显示 provisioning 被服务因缺 serial 拒绝，再作为开关单独 A/B。

### 10.3 `X-Mme-Device-Id`、`Device-UDID`、`X-Apple-Device-Id`（保持）

`docs/icloud_apns_guide.md` 记录参考项目的实测：`loginDelegates`/
`signin/v2/login` 签发的 token 与签发时的 `X-MMe-Client-Info` /
`Device-Id` 绑定；只对齐签发端点、下游 `*.icloud.com`/`cloudd` 仍发
原生 iPhone UDID 会立刻 401。本 fork 已移植该对齐（含
`X-Apple-Device-Id` 的 `sharedSigningSession` 修正）。把
`Device-UDID`/`X-Apple-Device-Id` 盲目改成 guest 的
`SHA1(serial||ECID||wifi||bt)` 会破坏这套已经验证过的 ADI/GSA 对齐，
因此**不改**。`X-Mme-Device-Id` 与 `X-Redwood-GSA-Device-Id` 保持同一
Anisette `device_id`；新身份的 `X-Apple-I-MD-LU` 已按 apple-auth Mac
预设改为 `Base64(device_id text)`；已有 `adi/state.json` 不改，以免改动
已 provision 的 ADI 绑定。

### 10.4 已有身份迁移与“重置设备身份”入口

- 旧安装的 `device-identity`（可能 12 位 serial、旧 ECID/UDID/MAC）和旧
  `adi/state.json`（旧 64 位 hex MD-LU）不会被本轮代码改写。这是有意
  的：重置这些值会改变设备记录和 Apple 的免费账号配额记录。
- 需要做完整身份 A/B 时，先**停止 guest**，备份
  `/private/var/db/idroid/device-identity` 与
  `/private/var/idroid/sapd/adi/`（含 `state.json`、`profile.bin`、
  `store_profile.bin`、`md_*.bin`），再移除 `device-identity`（以及需要
  重建 ADI 身份时的 `adi/`）并重启；`fwprep`/`kernel` 会重新生成，下一次
  Anisette 请求会重新 provisioning。`POST /reprovision` 只用现有
  `device_id`/`local_user_hash` 重做 profile，不会把旧 MD-LU 迁移成新格式；
  要换格式必须备份后移除 `state.json`/profile 状态。
- **不新增 UI 入口**：目前没有证据表明换 identity 能解决 409；反复重置
  还可能绕过 Apple 的每设备/每年免费账号配额，属于应当避免的行为。

### 10.5 LL/A、灵动岛、Storefront 与语言

- `region-info` 已是与 `MPUX3`/`A2649` 匹配的 `LL/A`；不要再单独改区域
  码而不改配件号/监管型号。
- 灵动岛：`GuestFiles.install()` 仍会为 iPhone 无条件调用
  `fwprep island`（实际把 MobileGestalt 的
  `ArtworkDeviceSubType` 设为 2556、能力位设为 true），而设置里的
  “Dynamic Island = Off”会跳过 `--dynamic-island`/idle pill，并不撤销
  MobileGestalt 的这两个键。这仍是已知的 P2 人为不一致；**本轮不改**，
  因为它不影响 Apple ID 请求字段，且撤销需要清 MobileGestalt 缓存并
  验证 SpringBoard 布局，适合单独开关 A/B。
- Storefront 默认 `143465-19,29` 是与账号计费区域相关的商店回退，不是
  硬件的 `region-info`；非中国区账号应写 `/private/var/idroid/sapd/
  storefront.txt`（已有说明），本轮不改默认值。
- 语言/区域来自 Android 的 `Locales.apply()`；Anisette 的
  `X-Apple-Locale: en_US` 是参考实现的 Mac 预设固定值。没有证据表明把
  它跟随设备语言能改善设备认证；保持不动。

### 10.6 参考项目与最新提交

参考项目 `GIT-LINCC/nx789j-hakios-ios26` 的 `main` 在本次核查时最新为
`2399474`（2026-12-12，仅文档），再往前与本 fork 相关的设备环境修复
（`76cb8bb` 的 `*.icloud.com`/cloudd 对齐、`3c6603ce` 的 GSA 四元组、
`76917dc` 的 GSA/IDMSA 头对齐）在本分支的移植中都有对应实现（见
`docs/icloud_apns_guide.md`）。没有发现
该参考项目在 `2399474` 之后还有新的 Apple ID 设备环境修复。

### 10.7 测试与风险

- 可在 host 运行：`cd tools/fwprep && go test .` 的
  `TestRandomizedSerialUsesSerialAlphabetAtEveryPosition`，以及
  `scripts/test-host.sh` 里的 `deviceidtest` 随机序列号检查。Android
  侧无 Java 单测，只需人工确认“设置 → 随机序列号”生成的 10 位结果。
- 新安装/删除 `device-identity` 后再生成时才会看到首字符变化；服务器
  不会因此立即接受登录。它不是 NAC/NQ 修复，也不能替代 BAA/SEP 判断。
  失败时回滚 `Kernel.java`、`kernel/device_id.cpp`、
  `tools/fwprep/device_identity.go` 及两个测试即可。
