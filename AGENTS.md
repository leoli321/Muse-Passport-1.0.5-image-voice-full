# Muse Passport 项目记忆

## 恢复工作

先核对远端分支头、当前工作区和未提交修改。下面记录的是 2026-12-31 的交接基线。发现更新版本时，先比较差异，保留现有改动。

- [1.0.48 分支](https://github.com/leoli321/Muse-Passport-1.0.5-image-voice-full/tree/muse-passport-1.0.48-reef) 的[发布提交 946f3ed](https://github.com/leoli321/Muse-Passport-1.0.5-image-voice-full/commit/946f3ed1632bf9876cf2007ea6a38ae32581ec3a) 包含 Android 源码、ESP32 固件、APK 分卷和应用 BIN。原 main 分支保持不变。
- [安装与兼容说明](README-MOTION-1.0.48.md) · [下载目录](downloads/) · [SHA-256 清单](downloads/1.0.48.sha256)
- Windows 工作区在 `%USERPROFILE%\Documents\ChatGPT\talents-ai`。源码在 `passport48`，本机完整 APK 和 BIN 在 `outputs48`，构建缓存为 `lab-build48` 和 `rvx47`。本地提交与 GitHub 由不同流程生成，核对内容时请比较文件哈希。
- 原 Codex 工作副本在 `%USERPROFILE%\Documents\Codex\2026-12-29\new-chat\work\muse43`。该目录曾含未提交的 1.0.47 代码，已保存到 [1.0.47 分支](https://github.com/leoli321/Muse-Passport-1.0.5-image-voice-full/tree/muse-passport-1.0.47-motion)。

## 用户偏好

- 用中文沟通。每次重要版本同步后，立即报告 GitHub 分支、提交链接、本地源码和产物路径。若可见剩余额度降至 1%，优先报告以上信息。无法读取额度时按里程碑主动报告，不猜测余额。
- 保留安卓伴侣通过蓝牙传输文字、音频、图片的方式，兼容 Muse 和小智。优先在 Android 端优化，保持现有 Muse 功能。
- DeepSeek 与千问由用户在小智控制台切换。用户允许小智图片请求失败时将该轮录音转给 Muse，下一轮回到小智。
- 电视使用原生播放器。视频应支持全程压缩投送，保留可选短片模式。鱼缸采用写实鱼类素材和动态游动。

## 1.0.48 验证与待办

- Android 包 `ai.muse.passport.xztest.lab`，版本 `1.0.48-xz-test`，版本码 54。主机回归复跑 131 项通过。使用既有样本在三种 MTU 下共模拟解码 324 帧。
- FoloToy Passport 使用 ESP32-C3、ESP-IDF 6.0.1 和 8 MB 双槽配置。开发签名、镜像校验及分区检查通过。应用分区剩余 60 KiB。修改固件前阅读 [ESP32 开发说明](esp32/AGENTS.md)。应用 BIN 不能从地址 0 写入。
- 当前连续模式上限为 8 帧/秒，声音在手机播放。未实测板端帧率。旧固件可能只能逐图显示。
- 下次先检查 ADB、串口和板子分区。上次可见 COM4，ADB 未列出手机。尚未安装本版 APK 或刷写本版固件。实机验收应检查超过 6 秒的视频、电视连续播放、鱼缸循环、停止后语音恢复和电台可用性。
