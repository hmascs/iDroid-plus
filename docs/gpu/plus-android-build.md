<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# iDroid+ Android GPU 构建验证记录

2026-12-31，本轮核查基线为 Plus `3cce96a3`，相机修复进入 `a542e7c8`。本轮构建没有改动项目的 GPU 版本锁或补丁顺序。

## 来源

| 组件 | 版本锁 | 补丁数 | 与项目 gpu-sources.sh 工作树逐文件比对 |
| --- | --- | --- | --- |
| reims-vgpu | 54088c083375e137b27a1cc341d1333e0948c391 | 70 | 2,754 个文件一致 |
| metal2vulkan | 9d1c797cecca18753654ff53e7e088c65bd083f1 | 123 | 11,138 个文件一致 |
| PanVK | f43437501d8cd8c0733327adaf87d818d86ce64b | 6 | 1,747 个文件一致 |

核查参考版本为 [Eason206 Tile](https://github.com/Eason206/idroid-gpu-fix-for-Mali-G610/releases/tag/v0.12.0-zircon-tile)，提交 `e0f5317a12a467edc0809d15e0cdc5a962b1cde9`。该版本发行补丁 SHA-256 为 `694fe8305d54ed80f638cfdedc1c14d6e4125cee971ed1c847b5deba3b2dc438`。本次三份库全部从 Plus 版本锁指定的源码与现有补丁重新编译。

## 构建与复验

- Linux arm64，Rust nightly-2026-11-03，Android 目标 aarch64-linux-android，jemalloc 页大小 16 KiB。用 `scripts/build-gpu.sh lib` 构建运行库和配套着色器编译器。Cargo.lock 与源文件一致。重新执行 `scripts/build-gpu.sh host` 成功编译并链接 GPU 主机。
- PanVK 使用 Meson 1.9.2、Clang 18、同版本 LLVM 及 SPIR-V 翻译器，先构建主机工具，再以 `GRALLOC=1` 编译 Android 驱动。工作区只有 NDK r27c，交叉编译用本机 Clang 18、NDK sysroot 与 compiler-rt。只在生成的 gralloc 构建目录复制本机 r27c 的 libc++ 配置，将内联命名空间改成平台要求的 `__1`。项目默认 NDK r29 环境可按项目原脚本直接构建。平台命名空间的说明见 PanVK 的 `android/gralloc/NOTICE.md`。
- 三份输出均通过 ARM64 ELF、16 KiB LOAD、SONAME、共享依赖、导出接口、可执行段权限和无 TEXTREL 检查。运行库满足旧 GPU 主机全部 12 个 rvg 引用。驱动增加的 `_ZSt9terminatev`、`_ZdlPv`、`__cxa_begin_catch` 全在项目的 Android 12 平台 libc++.so 符号清单内。两份生成的许可证文本均已在本轮 APK 预备目录的 NOTICES.txt 中找到。
- 36 项 test_gpu*.py 在同轮通过。检测器在本机 Android 容器里无法分配阴影地址空间，相关测试通过临时 ARM64 Linux 虚拟机执行，保留 ASan、UBSan 和 Clang 20 TSan，临时延长虚拟机启动超时。GpuDriverTest 通过。
- 使用 metal2vulkan 公开测试夹具 mip_implicit_fragment 和三个离线设备配置，对比第 122 个补丁与第 123 个补丁。18 个 SPIR-V 模块通过 spirv-val。双平面隐式采样中的 OpImageFetch 从 5 次变为 0 次，普通纹理或无关纹理槽输出逐字节相同。该改动可能改变最近邻采样时的细微色度，仍需实机验证照片、录像、切换镜头与其他 GPU 的表现。PanVK 的 kbase 同步分支在八个 PanVK 架构目标中均已编译。
- 未使用实际手机图形设备运行应用。没有真机帧率或显色结论。Tile 的反馈循环扩展仍只由 Plus 的 zircon、MT6886、PanVK、全 GPU 路径开启。

## 本轮 Android 输出

以下为构建时各库的 SHA-256，可用于复核候选包内 lib/arm64-v8a 的内容。

```
d494e273d96c4b108a8f633518e19ef4184832558932900e93461dcae03c005b  libvulkan_panfrost.so
c709090a373eec37b491324a07b40449ab9dd1c2c7b5a78d7a3eb95fc282d681  libreims_vgpu.so
fe3c0ff5678ec95ec46f7c42167604f1ff11cf408cd4e04114c36223269e01ff  libreims_vgpu_compile.so
```
