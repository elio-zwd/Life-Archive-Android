# Linux 云端构建

适用于 Codex Cloud 的 Linux x86_64 镜像。使用 Bash、Python 3.9+、curl、tar、unzip、Node.js 24 和 npm。浏览器测试另需 Chromium。Windows 的构建入口保持不变。

1. 按 [Live2D 配置说明](../core/live2d/README.md)取得许可。将有权使用的原版 Java 5 R5 ZIP 的 Google Drive 文件 ID 存入云环境变量 `CUBISM_DRIVE_ID`。压缩包顶层为 `CubismSdkForJava/`，下载需要云端能直接访问文件。请勿公开分享 SDK 或提交链接。也可以预置 SDK 到仓库同级的 `.life-archive-cloud/CubismSdkForJava/`，此时无需变量。
2. 在仓库根目录运行 `bash cloud/setup.sh`。脚本在仓库同级的 `.life-archive-cloud/` 中准备 JDK 17、Android SDK 36、Build Tools 35.0.0 和 Cubism，检查 SDK、模块边界与阅读器资源。首次安装 Android SDK 时需要已接受对应许可，或在交互终端按提示处理。已有 Cubism 目录不会被覆盖，校验失败时请先核对版本及目录内容。
3. 日常运行 `bash cloud/gradlew :app:assembleDebug`。仅检查宠物界面编译可运行 `bash cloud/gradlew :feature:pet:compileDebugKotlin`。后者不验证 APK 打包或设备行为。

入口启用 Gradle 本地构建缓存和并行执行，沿用项目的两个 worker。保留构建输出和缓存，日常无需 clean。可传入 `--no-parallel --no-build-cache` 排查问题。APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
