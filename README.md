# Muse-Passport-1.0.5-image-voice-full

FoloToy AI Passport（ESP32-C3，8 MB Flash，240×320 ST7789，ES8311 音频）固件：
基于 [FalkoWing/muse-passport](https://github.com/FalkoWing/muse-passport) `passport` 分支 `664f5c2`（1.0.5）构建，
保留 1.0.5 全部功能，并加入 **回复图片显示**。

- **回复朗读 / 语音播放（1.0.5 原生）**：伴侣 App 按句合成 TTS → Opus（16 kHz，60 ms / 120 字节帧）→ BLE → 设备端解码 → ES8311 扬声器播放；支持播放中短按 OK 停止、按句段自动跟页。
- **回复图片显示（新增）**：解析 Muse 回复文本中的 `![alt](url)`、`<img src="...">` 或图片直链（.jpg/.jpeg/.png/.webp/.gif/.bmp），设备用自身 Wi-Fi 下载 baseline JPEG，经 ROM `tjpgd` 分带解码（16 行/带，约 7.7 KB 缓冲）直接绘制到 ST7789 回复文字区域（240×161），支持 1/2、1/4、1/8 缩小；不是 JPEG 或下载失败时回退显示文字。图片显示期间文字暂时隐藏，上下翻页 / 新一轮对话 / 打开菜单时恢复文字。

## 文件

| 文件 | 说明 |
| --- | --- |
| `Muse-Passport-1.0.5-image-voice-full.bin` | 8 MB 完整合并镜像（从地址 `0x0` 刷入） |
| `patch/reply-image.patch` | 相对上游 `664f5c2` 的回复图片源码改动（新增 `muse_passport_image.c/.h`，改动 `muse_ui_passport.c`、`muse_ui.h`、`muse_chat_link.c`、`muse_passport_reader.c`、`CMakeLists.txt`） |

- 大小：4,001,792 字节
- SHA-256：`fa7e7073ec3e62f15784b75d50b57e314e5e80d881baef0a2e9c1c5dc06c803c`
- 构建：ESP-IDF 6.0.1，`IDF_TARGET=esp32c3`，`PROJECT_VER=1.0.5`，默认配置 `sdkconfig.defaults;devices/sdkconfig.muse;devices/sdkconfig.muse-folotoy-passport;devices/sdkconfig.muse-passport-ble`（发布配置，空 SDK token），`CONFIG_MUSE_PHONE_BRIDGE=y`。

## 刷机

```sh
esptool --chip esp32c3 write_flash 0x0 Muse-Passport-1.0.5-image-voice-full.bin
```

- 合并镜像会清空设备配置（Wi-Fi、蓝牙配对、设置），刷完需要在官方 Muse App 里重新添加设备。
- 若之前刷过别的镜像，先在手机系统蓝牙设置里对该 `MuseGadget-XXXXXX` 取消配对，再回伴侣 App 重新连接并输入六位配对码。
- 本固件不提供 OTA，升级只能通过 USB 串口刷写。

## 语音回复的使用条件（1.0.5 原生能力）

1. 固件 1.0.5 + 配套伴侣 App：Android 1.0.5 / iOS 1.1.0。
2. 设备端：长按下键打开设置，确认"回复朗读"已开启、音量不为 0。
3. 伴侣 App 首页"语音回复"：默认使用本机中文 TTS（Android 需要系统中文声包；缺少时按 App 提示下载），也可在"云端模型配置"里开启云端 TTS（豆包语音，需联网并可能产生费用）。
4. 蓝牙连接需协商到 MTU ≥ 140（固件请求 247，Android 端会自动协商）。

## 回复图片的使用说明

- 设备需要先联网（Wi-Fi 配置由伴侣 App 完成）才能下载图片；HTTPS 图片经 `esp_crt_bundle` 校验证书。
- 仅支持 baseline JPEG（PNG/WebP 等 URL 会下载失败并回退为文字）；图片显示区域为 240×161，超出时自动缩小，最小缩小到 1/8 仍放不下则不显示。
- 图片由设备直接发起 HTTP(S) 请求，伴侣 App 不参与图片下载。

## 源码补丁

```sh
git clone --branch passport https://github.com/FalkoWing/muse-passport.git
cd muse-passport
git apply patch/reply-image.patch
```

## 已知说明

- 语音朗读、BLE 吞吐与音质仍以真机为准；文本分页、回复关联、图片解析、语音分段等已通过仓库的 Python / Java 主机测试。
- 官方 README 中的其他边界说明（分页长度、配对重置等）同样适用于本固件。