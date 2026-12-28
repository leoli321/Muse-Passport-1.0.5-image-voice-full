# Muse-Passport-1.0.5-image-voice-full

FoloToy AI Passport（ESP32-C3，8 MB Flash，240×320 ST7789，ES8311 音频）固件：
基于 [FalkoWing/muse-passport](https://github.com/FalkoWing/muse-passport) `passport` 分支 `664f5c2`（1.0.5）构建，
保留 1.0.5 全部功能，并加入 **回复图片显示** 与 **v5 常驻轮询镜像手机对话（文字 + 图片推送 + 语音朗读）**。

- **回复朗读 / 语音播放（1.0.5 原生）**：伴侣 App 按句合成 TTS → Opus（16 kHz，60 ms / 120 字节帧）→ BLE → 设备端解码 → ES8311 扬声器播放；支持播放中短按 OK 停止、按句段自动跟页。
- **回复图片显示**：解析 Muse 回复文本中的 `![alt](url)`、`<img src="...">` 或图片直链（.jpg/.jpeg/.png/.webp/.gif/.bmp），在朗读结束后按需连接已保存的 Wi-Fi，用 `esp_http_client`（crt_bundle 校验 HTTPS）下载 baseline JPEG，经 ROM `tjpgd` 分带解码（16 行/带，约 7.7 KB 缓冲）直接绘制到 ST7789 回复文字区域（240×161），支持 1/2、1/4、1/8 缩小；下载完自动断开 Wi-Fi。不是 JPEG 或下载失败时回退显示文字。图片显示期间文字暂时隐藏、头像切到左上角小头像；上下翻页 / 新一轮对话 / 打开菜单时恢复文字。
- **常驻轮询镜像手机对话（v5）**：设备待机时由语音任务常驻调用 `muse_hatch_idle_tick()`（`muse_voice.c`），每 3 秒向伴侣 App 轮询 `/chat/history?limit=1&after_seq=…&caption=1&mirror=1`（`mirror=1` 需要伴侣 App **1.0.6+**；旧版 App 忽略该参数、仍只返回设备语音 note 的回复）。连上后先静默播种游标（`phone watcher: seeding cache cursor`，跳过历史旧行），收到**手机端打字对话产生的新 `message.assistant`**（文本已就绪）时：
  1. 若设备在睡眠则 `muse_input_wake_for_reply()` 唤醒（`muse_state_asleep(false)` + 通知输入任务）；
  2. 等待屏幕变亮（`muse_ui_dark()` 时让位），设 `note = reply_to_message_id`（App 在 mirror 模式下把该字段改写为回复自己的 `message_id` 作自锚点）；
  3. 字幕显示回复文字（`muse_state_set_caption`）+ 刷新阅读器（`muse_passport_reader_note`）+ 请求伴侣 App 合成并播放该文字的语音（`muse_speech_request(note, msg)`，App 端 `speech_text()`/`reader_page()` 支持以缓存里任意消息为锚点）；
  4. 解析并推送文字中的图片链接（`muse_passport_image_reply_text(text)`），朗读结束后自动连 Wi-Fi 显示；
  5. 打印 `phone reply: seq=… chars=…` 并前进游标。
  设备正在播放语音或打开菜单时，`idle_pending` 会延后处理，不打断当前朗读；对话结束后回到语音任务，空闲再次轮询。长时间没有回复（15 秒）自动放弃挂起的行请求，避免卡死。`muse_passport_image.c` 同时做了稳定性加固：下载中收到隐藏/新回复请求时立即取消、解码过程响应 `muse_state_poke()`、`flush_band` 检查 `esp_lcd_panel_draw_bitmap` 返回值、行跨度按 `out_w` 计算，语音忙时图片任务挂回 pending 而不是超时放弃。

## 文件

| 文件 | 说明 |
| --- | --- |
| `Muse-Passport-1.0.5-image-voice-full.bin` | 8 MB 完整合并镜像（从地址 `0x0` 刷入） |
| `Muse-Passport-1.0.6-companion-debug.apk` | 配套伴侣 App 1.0.6（Android 8.0+，debug 签名，支持 `mirror=1` 镜像手机对话；Release 附件同名） |
| `patch/reply-image.patch` | 相对上游 `664f5c2` 的全部改动（v3+v4+v5，16 个文件：新增 `muse_passport_image.c/.h`，改动 `CMakeLists.txt`、`muse_chat.h`、`muse_chat_link.c`、`muse_input.c/.h`、`muse_link.c/.h`、`muse_passport_reader.c`、`muse_speech.c`、`muse_ui.h`、`muse_ui_passport.c`、`muse_voice.c`、`muse_wifi.h`、`main/muse_glue.c`） |

- 大小：4,001,792 字节
- SHA-256：`5C209F1DEC1E2E14EDBF0224B717E721DF450E5E0D1879CBA7EB2E6BEF036A82`
- 构建：ESP-IDF 6.0.1，`IDF_TARGET=esp32c3`，`PROJECT_VER=1.0.5`，默认配置 `sdkconfig.defaults;devices/sdkconfig.muse;devices/sdkconfig.muse-folotoy-passport;devices/sdkconfig.muse-passport-ble`（发布配置，空 SDK token），`CONFIG_MUSE_PHONE_BRIDGE=y`。合并镜像 = `bootloader.bin`@0x0 + `partition-table.bin`@0x10000 + `ota_data_initial.bin`@0x1d000 + `muse-gadget.bin`@0x20000（v5 app 3,870,720 字节，app 分区剩余 5%）。
- 配套伴侣 App（仓库根目录与 Release 附件 `Muse-Passport-1.0.6-companion-debug.apk`，22,711,894 字节，SHA-256 `A365E81309423BBFFA1EFAFEDB45836BB93DD2E587C2D536F17F9A05E92C09D8`）：在官方 1.0.5 基础上给 `reply_cache.py` 增加 `mirror=1` 支持——`page()` 在 `mirror=1` 时返回订阅缓存里任意就绪的 `message.assistant`（不再限定本设备 note），并把它改写为自锚点 `reply_to_message_id = message_id`；`speech_text()` / `reader_page()` 的锚点放宽为 `note == self.note_id` 或 `note in self.rows`。不带 `mirror=1` 时行为与官方完全一致。版本号 1.0.6（versionCode 10），debug 签名，安装前需卸载官方版 App 并重新配对。
- 修订记录：
  - 2026-12-27 v5：常驻轮询镜像手机对话。`muse_chat_link.c`：`poll_row(bool mirror)` 追加 `&mirror=1`（仅空闲轮询路径），重写 `muse_hatch_idle_tick()`（播种/轮询/`idle_pending` 处理/唤醒/字幕+图片+语音/15 秒超时丢弃），`s_turn` 增加 `idle_deadline`/`idle_pending`/`idle_priming`；`muse_voice.c`：`rest = rest && !muse_speech_busy()`，空闲分支每 20 ms 调 `muse_hatch_idle_tick()` 并用 `muse_state_wait_awake(1000)` 睡等，语音忙时 `pre_reset()` + 延迟 20 ms 不抢音频；`muse_input.c/.h`：新增 `muse_input_wake_for_reply()`；`muse_passport_image.c`：取消/超时/返回值/行跨度加固（见上）。配套 App 1.0.6 `reply_cache.py` 支持 `mirror=1`。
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

1. 固件 1.0.5 + 配套伴侣 App：Android 1.0.5 / iOS 1.1.0（v5 镜像手机对话需要 Android 配套版 1.0.6）。
2. 设备端：长按下键打开设置，确认"回复朗读"已开启、音量不为 0。
3. 伴侣 App 首页"语音回复"：默认使用本机中文 TTS（Android 需要系统中文声包；首选引擎需为系统 TextToSpeech 支持的引擎，如系统语音/Google 语音；选择不被标准 TextToSpeech 支持的三方引擎时日志会出现 `frames=0 state=5`），也可在"云端模型配置"里开启云端 TTS（豆包语音，需联网并可能产生费用）。
4. 蓝牙连接需协商到 MTU ≥ 140（固件请求 247，Android 端会自动协商）。

## 回复图片的使用说明

- 1.0.5 手机桥固件对话走手机（BLE），设备配对后 Wi-Fi 默认空闲。图片下载前固件会自动用**配对时官方 Muse App 保存的 Wi-Fi** 按需连接（最长等 15 秒），朗读结束才连 Wi-Fi 和下载，下完自动断开；如果保存的 Wi-Fi 改密码/不在范围，图片会失败回退文字。
- HTTPS 图片经 `esp_crt_bundle` 校验证书；重定向最多 4 次，总下载限时 30 秒。
- 仅支持 baseline JPEG（PNG/WebP 等 URL 会下载失败并回退为文字）；图片显示区域为 240×161，超出时自动缩小，最小缩小到 1/8 仍放不下则不显示。
- 图片 URL 从回复的 caption 文本（最多 768 字节）里解析，很长的回复如果图片链接在 768 字节之后会被截断，串口日志会打印 `passport_image: reply has no image link`。
- 图片由设备直接发起 HTTP(S) 请求，伴侣 App 不参与图片下载。
- 排障串口日志关键字（tag `passport_image`）：`reply has no image link`（回复里没解析到图片 URL）、`reply image: joining saved Wi-Fi` / `reply image: Wi-Fi joined|join failed`、`reply image fetch (heap …)`、`reply image shown|not shown`。
- 排障串口日志关键字（tag `reply_speech`）：`not requested: stopped=.. speaker_on=.. link_ready=..`（被跳过朗读及原因）、`frames=.. state=..`（朗读结束：state 2 成功 / 3 取消 / 5 失败）。

## v5 镜像手机对话排障（tag `chat_link`）

- `chat link v5: phone reply watcher on`：v5 手机回复监听已启用。
- `phone watcher: seeding cache cursor`：刚连上，正在静默播种游标（历史旧行不朗读）。
- `phone watcher: live`：播种完成，之后手机里的新回复会被镜像。
- `phone reply: seq=… chars=…`：收到并处理了一条手机对话回复（字幕 + 图片 + 朗读请求）。
- `phone watcher: history status=… parsed=…`：App 返回异常或解析失败（多半是 App 还是旧版，或蓝牙断开）。
- `phone watcher: no eligible note for TTS; caption only`：回复没有可用锚点，只显示文字不朗读。

## 源码补丁

```sh
git clone --branch passport https://github.com/FalkoWing/muse-passport.git
cd muse-passport
git apply patch/reply-image.patch
```

## 已知说明

- 语音朗读、BLE 吞吐与音质仍以真机为准；文本分页、回复关联、图片解析、语音分段等已通过仓库的 Python / Java 主机测试；App 侧 `reply_cache` mirror 模式通过了 40 项单测（跳过 2）。
- 官方 README 中的其他边界说明（分页长度、配对重置等）同样适用于本固件。