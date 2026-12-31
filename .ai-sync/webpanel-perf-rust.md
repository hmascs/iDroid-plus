# webpanel-perf-rust — 后端（web 面板服务）性能优化

- 任务目标：优化 `docker/web-panel.py`（HTTP/MJPEG 面板后端服务）的速度，必要时用 Rust 重构。按用户 2026-12-31 18:43 指示执行。
- 状态：进行中（基准测试 → Rust 重构 → 端到端协议对等验证）。
- 范围/边界（声明后再动代码）：
  - `docker/web-panel.py`、`docker/web-panel/`（新增 Rust crate）、`docker/entrypoint.sh`、`Dockerfile`
  - 不改 `kernel/`（ios18-dual 正在审计其中 display 相关，且我无需动 kernel）、不改 `app/`、不改 `guest/`、不改 `tools/fwprep`
  - 与 apk-sign（app/、guest/daemon、kernel/identity.*、build-apk.sh）文件级零重叠
- 协议对等承诺：MJPEG/控制协议对外行为不变 —— 端点、路径、方法、包格式（TOUCH/KEY 字节序）、
  状态字段 {connected,power,width,height,frames}、同源校验、Content-Length/JSON 校验、
  错误码（400/403/404/413/503）、204 控制响应、multipart boundary "frame"、HTTP/1.1 keep-alive。
  用模拟面板服务端的端到端断言脚本验证（移植 wiring-review 的验证方法）。
- 验证结果：见下。
- 风险/重叠提醒：`Dockerfile`/`entrypoint.sh` 此前无其他任务触碰；构建模式复用既有
  ikernel-builder/fwprep-builder 的多阶段模式，新增 rust builder 阶段，运行时镜像去掉 python3-pil 依赖。

## 基准测试（重构前证据）

（待填）

## 里程碑

（待填）
