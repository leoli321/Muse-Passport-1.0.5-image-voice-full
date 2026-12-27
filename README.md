# Muse-Passport-1.0.5-image-voice-full

FoloToy AI Passport（ESP32-C3，8 MB Flash，240×320 ST7789，ES8311 音频）固件：
基于 [FalkoWing/muse-passport](https://github.com/FalkoWing/muse-passport) `passport` 分支 `664f5c2`（1.0.5）构建，
保留 1.0.5 全部功能，并加入 **回复图片显示**。

- **回复朗读 / 语音播放（1.0.5 原生）**：伴侣 App 按句合成 TTS → Opus（16 kHz，60 ms / 120 字节帧）→ BLE → 设备端解码 → ES8311 扬声器播放；支持播放中短按 OK 停止、按句段自动跟页。
- **回复图片显示（新增）**：解析 Muse 回复文本中的 `![alt](url)`、`<img src="...">` 或图片直链（.jpg/.jpeg/.png/.webp/.gif/.bmp），在朗读结束后按需连接已保存的 Wi-Fi，用 `esp_http_client`（crt_bundle 校验 HTTPS）下载 baseline JPEG，经 ROM `tjpgd` 分带解码（16 行/带，约 7.7 KB 缓冲）直接绘制到 ST7789 回复文字区域（240×161），支持 1/2、1/4、1/8 缩小；下载完自动断开 Wi-Fi。不是 JPEG 或下载失败时回退显示文字。图片显示期间文字暂时隐藏、头像切到左上角小头像；上下翻页 / 新一轮对话 / 打开菜单时恢复文字。
- **手机端对话回复监听（v4 新增）**：设备完成一轮语音对话后，空闲时每 3 秒继续轮询当前会话历史（`/chat/history?limit=1&after_seq=…`）。即使在**手机 Muse App 里聊天**、回复不是设备语音问出来的，只要它是本会话的 `message.assistant` 且文本已就绪，设备同样会自动：解析并显示回复里的图片、请求伴侣 App 朗读该回复（沿用本轮 note id）、并在串口打印 `phone reply: …`。前提是伴侣 App 的 `/chat/subscribe` 订阅能收到该回复，且 App 侧 TTS 可用才会真正出声。

## 文件

| 文件 | 说明 |
| --- | --- |
| `Muse-Passport-1.0.5-image-voice-full.bin` | 8 MB 完整合并镜像（从地址 `0x0` 刷入） |
| `patch/reply-image.patch` | 相对上游 `664f5c2` 的全部改动（新增 `muse_passport_image.c/.h`，改动 `muse_ui_passport.c`、`muse_ui.h`、`muse_chat.h`、`muse_chat_link.c`、`muse_passport_reader.c`、`muse_speech.c`、`muse_voice.c`、`muse_link.c/.h`、`muse_wifi.h`、`main/muse_glue.c`、`CMakeLists.txt`，共 14 个文件） |

- 大小：4,001,792 字节
- SHA-256：`E60FED2E82F6A736E883E0D60214FAEEB5281D97B9F9458F175CED82CB41A928`
- 构建：ESP-IDF 6.0.1，`IDF_TARGET=esp32c3`，`PROJECT_VER=1.0.5`，默认配置 `sdkconfig.defaults;devices/sdkconfig.muse;devices/sdkconfig.muse-folotoy-passport;devices/sdkconfig.muse-passport-ble`（发布配置，空 SDK token），`CONFIG_MUSE_PHONE_BRIDGE=y`。合并镜像 = `bootloader.bin`@0x0 + `partition-table.bin`@0x10000 + `ota_data_initial.bin`@0x1d000 + `muse-gadget.bin`@0x20000（v4 app 3,870,720 字节）。
- 修订记录：
  - 2026-12-27 v4：新增“手机端对话回复监听”——`muse_chat_link.c` 的 `muse_hatch_idle_tick()`（由 `muse_voice.c` 空闲循环每 20 ms 调用）在每轮对话结束后继续轮询 `/chat/history`：收到新的 `message.assistant`（`display_text_ready` 且非空）时调用 `muse_passport_image_reply_text()` 解析显示图片、调用 `muse_speech_request(note_id, msg)` 请求伴侣 App 朗读并打印 `phone reply: %.80s`；`muse_passport_reader.c` 在页面文本变化时打印 `page x/y reply|user ready=..: …` 诊断日志。已知限制：手机端回复能否下发取决于伴侣 App 回复缓存（会话内需先有一次设备语音 note，App 才会按 note 归属返回历史行）。
  - 2026-12-27 v3：修复“配对后 Wi-Fi 被后台任务立刻断开”的竞态——配对后 `muse_glue.c keeper_task` 每秒都会检查 `phone_only && wifi_mgr_is_connected()` 并断开 Wi-Fi，会打断图片下载；新增 `s_image_wifi` 标记，图片持有 Wi-Fi 时 keeper 不 Join 也不断线。另在 `muse_speech.c muse_speech_request()` 跳过朗读时打印原因（`reply_speech: not requested: stopped=.. speaker_on=.. link_ready=..`），方便排查“没朗读”。
  - 2026-12-27 v2：修复配对后图片不显示——1.0.5 手机桥固件配对后 Wi-Fi 状态恒为 OFF（`muse_glue.c op_wifi_status` 报 "Through Android BLE"），图片模块原先把 `muse_wifi_connected()` 当下载前置条件所以永远不下载。现改为 `muse_wifi_join_saved()` 按需连接已保存 Wi-Fi（配对时由官方 Muse App 写入），朗读结束后下载，完成即断开；`op_wifi_status` 连接期间如实上报；图片模式强制小头像布局避免大头像遮挡。
  - v1（旧包 SHA-256 `fa7e7073…c803c`）：首版，未修 Wi-Fi 前置问题，配对后不会显示图片。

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

- 1.0.5 手机桥固件对话走手机（BLE），设备配对后 Wi-Fi 默认空闲。图片下载前固件会自动用**配对时官方 Muse App 保存的 Wi-Fi** 按需连接（最长等 15 秒），朗读结束才连 Wi-Fi 和下载，下完自动断开；如果保存的 Wi-Fi 改密码/不在范围，图片会失败回退文字。
- HTTPS 图片经 `esp_crt_bundle` 校验证书；重定向最多 4 次，总下载限时 30 秒。
- 仅支持 baseline JPEG（PNG/WebP 等 URL 会下载失败并回退为文字）；图片显示区域为 240×161，超出时自动缩小，最小缩小到 1/8 仍放不下则不显示。
- 图片 URL 从回复的 caption 文本（最多 768 字节）里解析，很长的回复如果图片链接在 768 字节之后会被截断，串口日志会打印 `passport_image: reply has no image link`。
- 图片由设备直接发起 HTTP(S) 请求，伴侣 App 不参与图片下载。
- 排障串口日志关键字（tag `passport_image`）：`reply has no image link`（回复里没解析到图片 URL）、`reply image: joining saved Wi-Fi` / `reply image: Wi-Fi joined|join failed`、`reply image: <url>`、`reply image shown|not shown`。
- 排障串口日志关键字（tag `reply_speech`）：`not requested: stopped=.. speaker_on=.. link_ready=..`（被跳过朗读及原因）、`frames=.. state=..`（朗读结束：state 2 成功 / 3 取消 / 5 失败）。

## 源码补丁

```sh
git clone --branch passport https://github.com/FalkoWing/muse-passport.git
cd muse-passport
git apply patch/reply-image.patch
```

## 已知说明

- 语音朗读、BLE 吞吐与音质仍以真机为准；文本分页、回复关联、图片解析、语音分段等已通过仓库的 Python / Java 主机测试。
- 官方 README 中的其他边界说明（分页长度、配对重置等）同样适用于本固件。