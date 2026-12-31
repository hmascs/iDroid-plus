# apk-sign — 用提供的调试签名构建并交付 APK

- 任务目标：把 `f7599429`（iOS 27.3.1 首启 `main-screen-class` 修复 + Android 指纹开关）编成 Android APK，用用户上传的 `iDroid-plus-debug.keystore` 签名后交给用户。
- 状态：进行中（准备构建环境与预置组件）。
- 签名材料：`iDroid-plus-debug.keystore` 为 PKCS12，别名 `androiddebugkey`，库/键密码 `android`，与仓库 CI 使用的 `build/debug.keystore` 同一个（sha256 `4b9afd82…b77e858`）；仅用于本机构建签名，不写入仓库。
- 已改文件（提交 `f7599429`，本地 main，未推送）：见 `git show --stat f7599429`；另本轮只新增 `.ai-sync/apk-sign.md`。
- 验证结果：Go `tools/fwprep` 全量测试、`identitytest`、翻译检查通过；Android/Kotlin 编译尚未运行（缺 Android SDK/NDK）。
- 下一步：安装 Android SDK 与 NDK 29；复用 CI 下载的 `ios.tar`（guest 组件与 Metal bundle）；本地编译 ikernel 与 fwprep；用 Gradle 构建并签名；核验 APK 内容与签名。
- 风险/重叠提醒：本轮只能在 Linux 进 Android/Kotlin、ikernel、fwprep 的构建；客体 Swift 守护进程改动（`GuestMobileGestaltCache.swift` 轮询写 `main-screen-class`）需要 Xcode，本环境无法重编，将沿用 CI ios 构建的旧版 `idroid-daemon`，需在同步记录中明确。不修改其他 AI 的文件，不推 main，只推 `ai-sync/apk-sign` 同步分支。
