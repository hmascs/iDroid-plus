# webpanel-perf-rust — 后端（web 面板服务）性能优化

- 任务目标：优化 `docker/web-panel.py`（HTTP/MJPEG 面板后端服务）的速度，必要时用 Rust 重构。按用户 2026-12-31 18:43 指示执行（含 18:44 追加："必要的时候用 rust 的重构来提升性能"）。
- 状态：**已完成**（实现 + 端到端协议对等验证 + 基准达标，提交 `fbc8a92d`）。
- 范围/边界：
  - `docker/web-panel.py`（已删除，由 Rust 实现取代）、`docker/web-panel/`（新增 Rust crate）、`docker/entrypoint.sh`、`Dockerfile`
  - 未改 `kernel/`、`app/`、`guest/`、`tools/`（64MiB 帧守卫是服务器内部新增，kernel 不受影响）
  - 与 apk-sign（app/、guest/daemon、kernel/identity.*、build-apk.sh）、ios18-dual（只读审计）文件级零重叠
- 协议对等：端点/状态字段/TOUCH/KEY 字节序与 phase 截断/同源校验/Content-Length 与 JSON 校验/错误码/MJPEG 边界/keep-alive 全部保持，由 36 项断言的模拟面板端到端脚本验证（wiring-review 审查方法的移植）。

## 基准测试（重构前证据）

Python 管线 @1170×2532（iPhone14,7）：**29.6 ms/帧（34 fps 上限）**
- PIL resize 720 BILINEAR：17.5 ms（瓶颈）
- convert RGB：2.3 ms；frombytes：1.6 ms；JPEG q82：3.8 ms（libjpeg-turbo）
- 换序/reducing_gap 等 Python 内优化收益甚微 → 按用户指示用 Rust 重构

## 重构结果（提交 fbc8a92d）

| 阶段 | Python | Rust | 手段 |
|---|---|---|---|
| 缩放（分离式三角滤波，行并行 5 线程） | 17.5 ms | **4.4 ms** | 正确性：vs PIL BILINEAR **50.7 dB PSNR**（BOX 基线 39.7 dB） |
| JPEG 编码 q82/4:2:0 | 3.8 ms | **3.7 ms** | libjpeg-turbo 静态链接（参数与 PIL save 相同） |
| recv+状态 | ~5 ms | 2.2 ms | 复用缓冲 ping-pong、零拷贝段偏移权重 |
| **端到端（含观看者）** | **29.6 ms/帧（34 fps）** | **11.9 ms/帧（84 fps）** | **≈2.6×**，且已高于 kernel `IDROID_REFRESH=60` 的供给上限 |
| 空闲（无观看者 >2s） | 全速编码浪费一个核 | 跳过解码/编码，仅记账 | 惰性补编覆盖"静止画面时接入的观众" |

其它改进：控制响应 TCP_NODELAY（消除 Nagle 与延迟 ACK 叠加的触控延迟）；补上 tools/panel.py 已有而 Python 版缺失的 64 MiB 帧尺寸守卫（wiring-review P3）。

## 验证结果

- 端到端协议对等：**36/36 断言通过**（模拟面板服务端 + 全部控制/错误/MJPEG/重连场景）。
- 单元测试：2 项（微型下采样手算期望、分段计时）。
- 清洁重建（`cargo build --release --locked`）0 警告 0 错误；静态链接后 `ldd` 无 libturbojpeg 依赖。
- 部署链路：Dockerfile 新增 `rust:1-bookworm` builder 阶段（构建时 `libturbojpeg0-dev`、运行时零新增库），运行时镜像移除 `python3-pil`；`entrypoint.sh` 改调 `/usr/local/bin/web-panel`，参数不变。
- 本环境无 Docker/ARM64，容器内构建验证待 CI（见风险）。

## 风险

- `rust:1-bookworm` 的 arm64 构建未实测（本机 x86_64）；turbojpeg 静态链接在 arm64 上由 libjpeg-turbo 官方支持，理论无碍，建议 CI 首跑确认。
- jpeg-encoder→turbojpeg 依赖变更需 `Cargo.lock`（已入库）与 `--locked` 构建保持一致。

## 里程碑

- 36c8ee14：边界声明（基准测试前）。
- fbc8a92d：Rust 重构 + Dockerfile/entrypoint + 删除 web-panel.py。

## 第二轮：编码解耦 + 帧合并（提交 d21fc6ad）

### 改动

- **编码移到独立线程**：读循环此前串行做 recv + encode，60fps 输入时管线落后、观众延迟持续累积。现在编码线程总是取"最新待处理帧"（coalescing），积压时自动丢旧帧保新鲜度。
- **缓冲所有权环**：reader → pending → encoder → rgba 存档 → pool → reader，12 MB/帧的锁内 memcpy 彻底消除；下采样中间缓冲（5.5 MB）也跨帧复用。
- **st.rgba 改 Arc**：懒补编快照零拷贝取用（此前锁内 clone 12 MB 会阻塞读循环 ~1 ms）。

### 度量

| 场景 | 旧（串行） | 新（解耦+合并） |
|---|---|---|
| 接收节拍（纯 recv+记账） | 含于 21.3 ms 串行链 | **2.5 ms/帧** |
| 60fps 输入 → 观众实测 | ~47 fps 上限且延迟无限累积 | **60 fps（100% 跟帧，零积压）** |
| ~380fps 过载输入 → 观众实测 | 持续落后看旧帧 | **71 fps（编码器极限），始终最新帧** |

### 验证

- 36/36 端到端断言仍全过；单元测试 2/2；编译 0 警告。
- 行为实验：模拟面板链路以 60fps / 过载两种节奏发帧，MJPEG 观众实测跟帧率如上表。

### 状态

进行中（代码完成、已本地验证；等待 CI/arm64 构建确认）。外部接口零变化。
