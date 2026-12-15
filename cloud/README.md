# Linux 云端构建

适用于 Codex Cloud 的 Linux x86_64 镜像。使用 Bash、Python 3.9+、curl、tar、unzip、Node.js 24 和 npm。浏览器测试另需 Chromium。Windows 的构建入口保持不变。

1. 按 [Live2D 配置说明](../core/live2d/README.md)取得许可。将有权使用的原版 Java 5 R5 ZIP 的 Google Drive 文件 ID 存入云环境变量 `CUBISM_DRIVE_ID`。压缩包顶层为 `CubismSdkForJava/`，下载需要云端能直接访问文件。请勿公开分享 SDK 或提交链接。也可以预置 SDK 到仓库同级的 `.life-archive-cloud/CubismSdkForJava/`，此时无需变量。
2. 在仓库根目录运行 `bash cloud/setup.sh`。脚本在仓库同级的 `.life-archive-cloud/` 中准备 JDK 17、Android SDK 36、Build Tools 35.0.0 和 Cubism，检查 SDK、模块边界与阅读器资源。首次安装 Android SDK 时需要已接受对应许可，或在交互终端按提示处理。已有 Cubism 目录不会被覆盖，校验失败时请先核对版本及目录内容。
3. 准备可复用的云环境快照时运行一次 `cloud/gradlew :app:assembleDebug`，保留编译输出和缓存。常规编辑无需重复安装或清理。

## 日常开发

- 提交前执行 `cloud/check`，自动根据相对 HEAD 的改动（含暂存和未跟踪文件）选择任务。只改文档或未识别到模块时会明确提示未执行检查。
- 提交后或工作区有其他人的改动时，直接指定模块，例如 `cloud/check feature/pet data/pet`。多个目标合并为一次 Gradle 调用。
- 修改普通源码时只编译所在模块。修改单测时运行对应模块单测，修改设备测试时只编译设备测试 Kotlin。阅读器资源改动会运行两套桌面浏览器回归，可用 `cloud/check reader` 单独执行。
- 快速检查不验证所有调用方、打包或设备行为。修改跨模块接口时可加上调用方，或运行 `cloud/gradlew :app:compileDebugKotlin`。需要安装包时运行 `cloud/gradlew :app:assembleDebug`，发布前再运行 `cloud/gradlew :app:assembleRelease`。

入口启用 Gradle 本地构建缓存和并行执行，沿用项目的两个 worker。保留构建输出和缓存，日常无需 clean。可传入 `--no-parallel --no-build-cache` 排查问题。APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
