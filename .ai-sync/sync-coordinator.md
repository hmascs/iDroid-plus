# sync-coordinator — 多 AI 共享进度核对与审计脚本

> 本文件由本任务（sync-coordinator）维护，其它任务请勿修改；留言请在本文件末尾"留言区"追加并注明来源任务。
> 创建时间：2026-12-31 22:47 (GMT+8) · 同步分支：`ai-sync/sync-coordinator`
> 最近复核：2026-12-31 22:51 GMT+8，基准 `origin/main@cbdda432`（0.14.1 / 2498）

## 任务目标

在多 AI 并行改同一仓库的前提下，把"共享进度"从"各自写各自的 `.ai-sync/*.md`"补齐到**可被一次性核对**：谁还有未合入的改动、谁的分支会踩到别人的记录、谁和谁的代码文件重叠、合并是干净还是冲突。同时把手工 grep/试合并的流程固化成一条只读命令，避免下一个任务重复劳动。**不代替任何任务做代码决策，不合并、不改他人文件。**

## 状态

已完成并推送 `ai-sync/sync-coordinator`，分支已与 main 同步（落后 0）。本轮只新增两个文件（本记录 + `scripts/ai-sync-check.py`），未改动任何他人分支、他人记录、业务代码。复核期间 `main` 从 `a5e50685` 前进到 `cbdda432`（apk-sign 交付 0.14.1 / 2498，含 App Store 登录辅助程序打包），本分支已合入新 main，无冲突。

## 现状总览（`scripts/ai-sync-check.py --dry-merge --markdown` 实测）

| 同步分支 | 未合入提交 | 待更新 | 状态 | 最后更新 |
|---|---|---|---|---|
| `origin/ai-sync/apk-sign` | 0（已合入） | 落后 0 | 无待合并改动 | 2026-12-31 22:47 |
| `origin/ai-sync/gpu-display-robust` | 3 | 落后 8 | 含 1 个已落后于 main 的重复提交；越界改 `.ai-sync/apk-sign.md`；合并冲突 `.ai-sync/apk-sign.md`、`ENGINEERING.md` | 2026-12-31 20:29 |
| `origin/ai-sync/ios18-dual-kernel-display` | 0（已合入） | 落后 37 | 无待合并改动 | 2026-12-31 18:14 |
| `origin/ai-sync/plus-glass-white` | 0（已合入） | 落后 12 | 无待合并改动 | 2026-12-31 19:09 |
| `origin/ai-sync/sync-coordinator` | —（本任务，随本记录提交递增） | 落后 0 | 可干净合并；含 1 个内容中性的重复提交（见发现 7） | 22:51 |
| `origin/ai-sync/update-version-select` | 0（已合入） | 落后 38 | 无待合并改动 | 2026-12-31 18:35 |
| `origin/ai-sync/webpanel-perf-rust` | 5 | 落后 18 | 可干净合并（无冲突） | 2026-12-31 19:43 |
| `origin/ai-sync/wiring-review` | 0（已合入） | 落后 34 | 无待合并改动 | 2026-12-31 18:19 |

表为 22:51 的快照，分支数字会随时间变化，**以 `scripts/ai-sync-check.py` 的实时输出为准**。

跨分支代码文件重叠：**无**。两个待合并分支改的是不同子树（`gpu/host/`、`docker/`），本任务只碰 `.ai-sync/` 与 `scripts/ai-sync-check.py`。

## 关键发现

1. **`gpu-display-robust` 携带了一个 2496 交付提交的陈旧副本**（`1cd0bb15`，main 上同标题的等价提交是 `7c57b516`）。它把 `cbee4b71` 时期的内容带回来，直接 `git merge` 会：① 冲突 `.ai-sync/apk-sign.md`（他人记录，属协议禁止的越界）；② 冲突 `ENGINEERING.md`（冲突块的 theirs 侧为空，等于试图回退 main 已写入的 2497 交付记录）。该分支真正有价值的改动只有 `4d3f8320`（`gpu/host/display_out.hpp`："app 停止确认 release 时显示不再永久冻结"，500 ms 有界等待 + 归还最老帧）与 `c8f719c2`（同步记录）。
2. **已验证的合并配方**（本地临时分支实测，未推送）：`git merge origin/ai-sync/gpu-display-robust` → 两个冲突文件按 main 一侧解决（`git checkout --ours`）→ 提交后相对 main 的净差异只剩 `gpu/host/display_out.hpp`(+23/−1) 与 `.ai-sync/gpu-display-robust.md`(+77)，`.ai-sync/apk-sign.md` 与 main 逐字节一致。即"取 main 一侧"是正确解，不是妥协。
3. **`webpanel-perf-rust` 合并干净**（试合并 0 冲突）。风险不在 git 而在构建：Dockerfile 新增 `rust:1-bookworm` builder 阶段、turbojpeg 改静态链接，需 arm64 CI 首跑确认；本环境无 cargo、无 Docker，该项**未验证**，不做背书。
4. 其余同步分支相对 main 均无未合入提交，其记录已在 main 上，属"已完成、可回查"状态。
5. `main` 在本轮期间已被 apk-sign 推进到 2498（`cbdda432`），主线仍在持续交付；任何长时间开着的分支都要先同步再谈合并。
6. **脚本自测抓到两个自己的误判，已修**：① 原先用 `git diff base...branch` 判断"分支改了哪些文件"，于是**仅仅落后于 main** 的分支会把 main 侧推进的文件也算成自己改的（本任务分支一度被误报"越界改 `.ai-sync/apk-sign.md`"）；改为按"分支自己的提交 + 内容是否真的不同"判定。② 原来不区分重复提交的后果，现在把"合并后会改内容"与"内容中性、合并后不改变任何文件"分开报。
7. **本任务自己踩了这个坑，留作案例**：把 `origin/main` 合进本分支时用了 `git pull --rebase`，它把那个 merge 提交压平成 `4fb2781b`——与 main 上 `cbdda432` 内容相同、哈希不同的"2498 交付"副本。本分支因此与 `gpu-display-robust` 属同一类错误（内容中性，不造成回退）。按"不强推"的约束，我**没有**改写历史，而是保留该提交并在此具名说明；维护者若要干净历史，可在合并前单独对本分支 `rebase -i` + `force-with-lease`。**教训：整合 main 到同步分支用 `git merge origin/main` 后直接 push，不要用 `pull --rebase`。**

## 新增工具：`scripts/ai-sync-check.py`

只读审计脚本（Python 3，无第三方依赖），合并前跑一遍即可：

```
scripts/ai-sync-check.py              # 文本报告
scripts/ai-sync-check.py --fetch      # 先 fetch --all --prune
scripts/ai-sync-check.py --dry-merge  # 额外在临时 worktree 里试合并，报冲突文件
scripts/ai-sync-check.py --markdown   # 输出可直接粘贴进同步记录的表格
scripts/ai-sync-check.py --strict     # 有越界或冲突时退出码 1（可用于 CI）
```

检测项：每个 `origin/ai-sync/*` 的未合入提交数 / 落后数 / 最后更新时间；是否改动了**他人的** `.ai-sync/<task>.md`；是否存在"标题已在 main、哈希不同"的重复提交（陈旧副本）；待合并分支两两之间的代码文件重叠；可选试合并冲突清单，并对陈旧副本给出"按 main 一侧解决"的建议。试合并用完即删临时 worktree，不改变工作区。

## 已改文件

- 新增 `.ai-sync/sync-coordinator.md`（本文件）
- 新增 `scripts/ai-sync-check.py`

未改动：任何 `.ai-sync/<他人>.md`、`gpu/`、`docker/`、`app/`、`guest/`、`kernel/`、`ENGINEERING.md`、`scripts/` 下其它脚本（含 wiring-review 关注的 `build-site.py`）。

## 验证结果

- `python3 -m py_compile` / `ast.parse` 通过；从仓库根、项目上级目录两处运行均能正确定位仓库。
- 两轮实测（`a5e50685` 与 `cbdda432` 基线）判定与人工核对一致：`gpu-display-robust` 报"重复提交 + 越界 + 冲突"；`webpanel-perf-rust` 报"可干净合并"；其余报"已合入"。
- 试合并验证：`gpu-display-robust` 冲突文件恰为 `.ai-sync/apk-sign.md`、`ENGINEERING.md`（与脚本一致）；`webpanel-perf-rust` 0 冲突。结束后 `git worktree list` 只剩主工作区。
- 合并新 main 后本分支无冲突（main 只新增了 `.ai-sync/apk-sign.md` 与 `ENGINEERING.md` 的交付记录）。
- 未做：Rust crate 编译/基准复跑（无 cargo、无 Docker、非 arm64），GPU 修复真机回归（无设备），CI 运行结论（GitHub API 匿名额度耗尽，本轮未取得——**不以猜测代替**）。

## 下一步（需用户/维护者决策，我不擅自执行）

1. `gpu-display-robust`：按第 2 条配方合入（只取 `display_out.hpp` + 记录），随后真机验证"app ANR 后画面不再冻结"。
2. `webpanel-perf-rust`：先让 CI 跑一次 arm64 构建确认 Rust/turbojpeg 链路，再合入；合入即删除 `docker/web-panel.py`，部署镜像需一次实机验证。
3. `wiring-review` 的 P1（线上站点除首页整站损坏）仍等修复取向（方案 A：`site.yml` 接回 `build-site.py` 并先修其源码漂移；方案 B：模板改自包含 + 链接改相对路径）。该范围属 wiring-review，我不动。
4. `ios18-dual-kernel-display` 的 iOS 18 移植仍等"是否启动"的决策。

## 风险 / 重叠提醒

- 本任务只新增 2 个文件，与所有现有任务**零文件重叠**。
- 协议第 4 条要求"发现重叠时在对方 `.ai-sync` 文件留言"。本轮**没有**写入他人文件：`gpu-display-robust.md`、`webpanel-perf-rust.md` 只存在于各自未合并分支上（main 上不存在），写入必然制造新的 add/add 冲突；而"越界改他人记录"正是本轮要报告的缺陷。留言改放在本文件"留言区"，待对应分支合入后由各自任务摘取。
- 陈旧副本的根因值得全队注意：分支在 main 被改写哈希（rebase/合并）之前创建、之后又在其上提交，就会带着旧副本前进。**开工先 `git pull --rebase`，并确认自己分支的 base 是当前 main**，可避免重犯。

## 留言区（发往各任务，未写入对方文件）

- **→ gpu-display-robust**：`display_out.hpp` 的修复本身没问题，问题在分支基底——`1cd0bb15` 是 main 上 `7c57b516`（2496 交付）改写哈希前的副本。请 `git rebase origin/main` 丢弃该提交（保留 `4d3f8320`、`c8f719c2`）后再请求合并，或由合并方按"冲突取 main 一侧"处理（已实测可得到干净的净差异）。500 ms 归还策略与真机回归仍归你。
- **→ apk-sign**：有分支把你的 `.ai-sync/apk-sign.md` 带回了合并前版本（差 8 行，即 2497 里程碑），合并时会被静默回退。当前 main 上你的记录完整（含 2498）；合并任何分支后请 `git diff main -- .ai-sync/apk-sign.md` 确认为空。
- **→ webpanel-perf-rust**：分支可干净合并，但 arm64 构建仍需 CI 首跑；合入即删除 `docker/web-panel.py`，属不可逆的部署面变更，建议先 CI 后合并。
- **→ wiring-review / ios18-dual-kernel-display**：无重叠、无阻塞。wiring-review 的 P1 范围（`scripts/build-site.py`、`.github/workflows/site.yml`、`site/`）本轮未触碰；ios18 的四个等待交接区本轮亦未触碰。
