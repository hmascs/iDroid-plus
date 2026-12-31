# gpu-display-robust：GPU 显示栈健壮性核对与加固

本文件由本任务维护。其它任务请勿修改本文件；留言请在文末追加。
创建时间：2026-12-31 20:10 (GMT+8) · 分支：`ai-sync/gpu-display-robust`（基于 main@cbee4b71）

## 任务目标

用户要求"优化 GPU、减少界面出错"。经侦察后转为两条线：① 系统性核对 GPU 显示栈的正确性基线；② 修复核对中发现的真实健壮性缺口。

## 范围边界

- 只改 `gpu/host/display_out.hpp`（显示出口）与本任务文件。
- 不动 `kernel/gpu.cpp`、`gpu/patches/`、`gpu/host/` 其它文件；不动 web-panel（perf 任务范围）。
- 与 apk-sign（已合入）、ios18-dual（只读审计，其等待区不含 gpu 文件）、plus-glass-white（app UI）无文件交集。

## 核对结果（第一线）

主机可验证测试**全部通过**（本机 g++ gnu++20 编译运行）：

| 组件 | 测试 | 结果 |
|---|---|---|
| swap_images.hpp（帧归属/歧义帧/世代） | swapimagestest.cpp | **80/80 ok** |
| display_pace.hpp（节流释放/取消/flush） | framepacetest.cpp | **119/119 ok** |
| display_gate.hpp（可见性闸门） | displaygatetest.cpp | 全部 ok |
| 刷新率协商 | displayrefreshtest.cpp | 全部 ok |
| display_events | displayeventstest.cpp | 通过（静默退出 0） |

代码核对（未发现新缺陷）：presenter 锁序与世代检查（link_gen/hide_gen）、SwapImages 的 drawn 规则与 forgotten 计数、DisplayPace 的 unname 竞态、gpu.cpp 的 pool 页保护状态机、RPC 连接池与 thread_local 缓冲、swap_surface 旧主机兼容与丢回复幂等。`pacgatest` 本机不可链接（arm64 专用），未跑。

docs/gpu 已知界面错误（Adreno 花斑/黑点/绿 YCbCr、Photos 缩略图、Safari 瓦片）均已有补丁与根因文档。

## 修复（第二线）

**display_out.hpp `image_available()` 的无限等待 → 有界等待 + 最老帧归还**：

- 缺陷：reader 线程在全部 max_images 个槽位被占（app 未确认 release）时 `image_released_.wait()` **无超时**。app 一旦停止确认（ANR/卡顿/旧版 APK release 路径缺陷），显示线程永久阻塞 → **画面冻结且无自愈路径**。
- 修复：等待上限 500 ms（`kReleaseStallMs`），超时后归还最老 AImage 腾位、记 `dropped_`、限次日志。代价是一帧可能撕裂（下一帧替换）；收益是队列继续流动，冻结不可恢复而撕裂可恢复。
- `held_` 中被归还的 seq 若再收到 release 会被安全忽略（找不到即忽略，与既有语义一致）。

## 验证结果

- 修改区域为纯逻辑新增（wait_for + erase + AImage_deleteAsync(oldest, -1)，均为文件内已有用法的组合）；`held_` 无序化语义（release 路径的 swap-back）不受影响。
- 本机无法编译 gpu-host（需 Android NDK 的 AImageReader/AHardwareBuffer 头与 aarch64 工具链）；**编译与真机回归（scripts/build-gpu.sh + scripts/test-gpu.sh --script gpu/tests/regress.sh）待 CI 或设备环境**。
- 主机显示测试基线（上表）与本修改正交，已先行跑绿。

## 下一步

1. CI 构建确认后合并；真机上可复现"ANR 后画面冻结"场景验证修复。
2. 若要继续 GPU 优化（性能向），候选是 display 链路的 sendmsg 合帧（协议变更，需 app 侧配合，本任务未做）。

## 风险 / 重叠提醒

- 无文件级重叠；`display_out.hpp` 上次修改不在任何活跃任务范围内（核对过各分支 diff）。
- 500 ms 阈值是保守值（120 Hz 一帧 8.3 ms，真机 SurfaceFlinger 扫描 1-2 refresh）；若真机日志显示误归还可调大。

## 留言区

（暂无）
