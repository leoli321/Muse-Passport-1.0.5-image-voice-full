# Muse-Passport-1.0.5-image-voice-full

FoloToy AI Passport（ESP32-C3，8 MB Flash，240×320 ST7789，ES8311 音频）固件：
基于 [FalkoWing/muse-passport](https://github.com/FalkoWing/muse-passport) `passport` 分支 `664f5c2`（1.0.5）构建，
保留 1.0.5 全部功能，并加入 **回复图片显示**、**v5 常驻轮询镜像手机对话（文字 + 图片推送 + 语音朗读）**、**v6 语音朗读修复 + 手机桥接图片（无 Wi-Fi 也能看图、支持 PNG/WebP）** 以及 **伴侣 App 1.0.8（版本号显示修复）**、**v7 代码审查修复（桥接优先/等待超时/fetch_headers/任务栈/同图去重/朗读栈回退）**。

## App 1.0.28（最新）：Muse 请求授权时提醒

固件继续用 v8，直接覆盖安装 1.0.27 或更早版本。

- Muse 弹出授权卡时，Passport 显示并朗读“需要授权，请到手机上确认”。Allow / Deny 仍要在手机的 Muse App 里点。
- 每个授权只提醒一次；还没提醒就已在手机上处理的，不再提醒。
- 诊断结果写明授权提醒走到哪一步。
- Passport 刚连上时就已经在等待的授权，可能不会提醒。

识别依据是真机诊断里的 `approvals.snapshot` 事件，但诊断里还没有出现过等待中的授权。**尚未在真机上验证。**

App 92 项测试中 91 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.27 并打开。

`Muse-Passport-1.0.28-companion-debug.apk`（versionCode 34）：22,761,026 字节，SHA-256 `754592FE36B455E9FB04D147BE3855FB49D5E2DEFF101D30260C4D8AC6C89610`。源码：`patch/android-1.0.28.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.27：Muse 通道下载遇到 429 时不再连续重试

固件继续用 v8，直接覆盖安装 1.0.26 或更早版本。包含 1.0.26 的加密通道下载。

- 从 Muse 通道下载语音或图片遇到 429 后，默认 1 分钟内不再向 Muse 请求文件；Muse 用 `Retry-After` 要求更久时照办，最长 15 分钟。以前 Passport 会让 App 隔 1 秒重新请求图片，最多 2 次。
- 这个等待只影响文件下载，不影响收发消息和重连。

App 90 项测试中 89 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.26 并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.27-companion-debug.apk`（versionCode 33）：22,847,669 字节，SHA-256 `78A2E021FEC0C0C721D5FD1D57E0A787562665A222641EB72755D7DF1345E814`。源码：`patch/android-1.0.27.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.26：Muse 服务器上的语音和图片改走加密通道

固件继续用 v8，直接覆盖安装 1.0.25 或更早版本。

- 地址是 `https://*.metaaivm.com/media/...` 的语音和图片，改从 App 已经连上的 Muse 加密通道下载。实测的那个域名在公共 DNS 查不到，直接下载会失败。
- 其他网站（包括 `muse.ai`）的下载方式不变。
- 下载失败时写明 Muse 通道返回的状态，例如 403（不允许）或 404（找不到）。单个文件最大 16 MB。

Muse 服务器是否允许 Passport 这样取文件还不知道，**尚未在真机上验证**。

App 89 项测试中 88 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。测试用的是模拟的 Muse 服务器。安卓模拟器上能覆盖安装 1.0.25 并打开。

`Muse-Passport-1.0.26-companion-debug.apk`（versionCode 32）：22,761,026 字节，SHA-256 `7370B4C66344DE779EFD4EF13D6C0B292E6A6A2ED923B34EB2480F4D65D80D1B`。源码：`patch/android-1.0.26.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.25：429 默认等 1 分钟

固件继续用 v8，直接覆盖安装 1.0.24 或更早版本。

- 遇到 429 默认等 1 分钟再重试，以前是 2 分钟。Muse 用 `Retry-After` 要求更久时照办，最长 15 分钟。
- 连接反复断开时，重连间隔从 2 秒逐次加倍到 1 分钟，以前最长 30 秒。手机连不上网时仍最长 30 秒。
- 重启 App 后，429 提示仍写明是哪一步被限流。

语音播放没有改动。429 的上限由 Muse 服务器决定，App 不能取消。

App 86 项测试中 85 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.24 并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.25-companion-debug.apk`（versionCode 31）：22,761,026 字节，SHA-256 `37645619230E1EA8A30BFB06F05A0663916E8FB3CA628CBD1E2F311E94B8D2B4`。源码：`patch/android-1.0.25.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.24：修正诊断里的网站名和断线原因

固件继续用 v8，直接覆盖安装 1.0.23 或更早版本。

- 语音链接跳转到另一个网站、而那个网站的域名解析失败时，写明实际失败的域名。
- 图片下载失败时也写明网站名。
- 服务器返回的内部错误不再写成“拒绝了加密方式”。

和 1.0.23 一样只改了诊断，没有改变下载方式。

App 85 项测试中 84 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.23 并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.24-companion-debug.apk`（versionCode 30）：22,761,138 字节，SHA-256 `60049C3EDA89517745C915632D624A8E27A46561159245224288E99F1D8C4D25`。源码：`patch/android-1.0.24.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.23：诊断写明语音所在的网站和断线原因

固件继续用 v8，直接覆盖安装 1.0.22 或更早版本。

- “复制结果”加入最近一条语音的完整地址。拿到地址的人可能可以收听，请只发给信任的人。
- 语音下载失败时写明网站名、实际连接的 IP，以及连接是被重置、被关闭还是被服务器拒绝。
- 图片的诊断也写明网站名，方便和语音对比。

这一版用来查明原因，没有改变下载方式。

App 85 项测试中 84 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.23-companion-debug.apk`（versionCode 29）：22,842,839 字节，SHA-256 `1B60C62D00BA157AA107C665EF2DD9EC7F849E5153669D6C2D4131AB4C26EB01`。源码：`patch/android-1.0.23.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.22：重连时少请求 Muse，减少触发 429

固件继续用 v8，直接覆盖安装 1.0.21 或更早版本。

- 10 分钟内重连时直接使用上次的账号信息，不再每次都向 Muse 重新获取。Muse 拒绝连接或 App 重启后会重新获取。
- 429 提示写明是哪一步被限流，剩余分钟数会随时间更新。

429 的上限由 Muse 服务器决定，App 只能减少请求，不能取消限流。

App 85 项测试中 84 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.21 并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.22-companion-debug.apk`（versionCode 28）：22,761,138 字节，SHA-256 `5F2DB519C3109C4D677256CC1F880367D9ECAD810415C46EB4F25E8CA4512261`。源码：`patch/android-1.0.22.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.21：遇到 429 固定等 2 分钟，修正断点续传

固件继续用 v8，直接覆盖安装 1.0.20 或更早版本。

- 遇到 429 时固定等 2 分钟再自动重连，以前从 1 分钟逐次加倍到 15 分钟。Muse 要求等更久时按它的要求等，最长 15 分钟。旧版本留下的长等待也缩短到最多 2 分钟。
- 网站只返回一部分续传内容时继续下载剩余部分，不再丢掉语音结尾。
- 下载时要求网站不压缩传输，避免续传时拼错数据。
- 等待蓝牙重试期间收到 Passport 消息，不再提前用完重试次数。

App 84 项测试中 83 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.20 并打开，能从 muse.ai 下载并解码 14 秒的 MP3。**尚未在真机上验证。**

`Muse-Passport-1.0.21-companion-debug.apk`（versionCode 27）：22,761,984 字节，SHA-256 `40776B7987E49E38DBF94656D31378C4329E97576C548ED084CA68EFBCC04244`。源码：`patch/android-1.0.21.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.20：下载断线后续传，轮换连接方式

固件继续用 v8，直接覆盖安装 1.0.19 或更早版本。

- 语音下载中途断开后，从断点继续下载，不再从头开始；最多试 8 次（以前 4 次），总时间仍不超过 50 秒。
- 每次失败后换新连接，并在系统默认方式和“HTTP/1.1 + 优先 IPv4”之间轮换。
- 手机蓝牙短暂拒绝发送时，最多等约 1 秒再重连，以前一次被拒就断开。
- “复制结果”增加最近 10 次音频记录：时间、断在建立连接还是下载途中、是不是 `muse.ai`、试了几次，以及已发给 Passport 多少秒。

**已知问题**：真机诊断显示失败原因是手机下载 mp3 时加密连接中断。断线的根本原因还没有查明，1.0.20 是否解决要看真机结果。

App 84 项测试中 83 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.18 并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.20-companion-debug.apk`（versionCode 26）：22,841,416 字节，SHA-256 `E8B4E61BB7D04CC630BB84CBCB240A9BBD2ECADE1672FA9C2E4592EDB992A271`。源码：`patch/android-1.0.20.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.19：修正两处 429 等待

固件继续用 v8，直接覆盖安装 1.0.18 或更早版本。语音播放部分与 1.0.18 相同。

- 连接稳定 1 分钟从登录 Muse 成功后开始算，登录过程慢不再被当成连接稳定。
- 手机时间被往回调后重启 App，仍会继续等待（最多 15 分钟），不会丢掉 429 等待时间。手机时间被往前调的情况无法识别。

App 83 项测试中 82 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。**尚未在模拟器或真机上运行。**

`Muse-Passport-1.0.19-companion-debug.apk`（versionCode 25）：22,761,142 字节，SHA-256 `128618B613B0AB17CC914060821DEEE4738E4A28BF81A2DA49A5B2590135F2EF`。源码：`patch/android-1.0.19.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.18：减少触发 429，写明语音下载失败的原因

固件继续用 v8，直接覆盖安装 1.0.17 或 1.0.16.1。

- 429 的等待时间会保存到手机里，重启 App 不会跳过等待、又马上请求 Muse。
- 蓝牙反复断开重连时，登录 Muse 的间隔从 2 秒逐步延长到 30 秒；连接稳定 1 分钟后恢复。诊断结果会写明哪一步被限流。
- 语音下载失败时，App 和诊断结果会写明原因：域名解析、连接超时、证书不受信任或加密连接被中断，并注明是不是 `muse.ai`。下载遇到 429 时不再连续重试。

**已知问题**：真机诊断显示语音没有播放是因为手机下载 mp3 时报 `SSLHandshakeException`，App 已识别语音，Passport 也请求了播放。同类 mp3 在其他网络能正常下载，证书也有效，所以需要检查手机网络或 VPN 能否打开 `https://muse.ai`。1.0.18 只能写明原因，不能修复网络。

App 81 项测试中 80 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。安卓模拟器上能覆盖安装 1.0.17 并打开。**尚未在真机上验证。**

`Muse-Passport-1.0.18-companion-debug.apk`（versionCode 24）：22,859,496 字节，SHA-256 `F289AB7414EC8D5F806FAAF5BD24D5A0D292E81DF73A72DCFAD731EA3E5EF216`。源码：`patch/android-1.0.18.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.17：语音附件下载重试，诊断写明卡在哪一步

固件继续用 v8，直接覆盖安装 1.0.16.1。

- 语音附件下载失败时自动重试，最多 4 次、总共不超过 50 秒。之前失败一次就改为朗读“收到一条语音，但播放失败。”。
- “图片和语音诊断”的结果会写明语音走到哪一步：App 已识别 → Passport 已读取 → Passport 请求播放 → 下载或播放的结果。“清空记录”会同时清掉上一次的音频结果。

App 78 项测试中 77 项通过，剩下 1 项需要先编译 ESP-IDF，没有运行。**尚未在真机上验证，也还没有确认真机上语音附件不播放的原因。**

`Muse-Passport-1.0.17-companion-debug.apk`（versionCode 23）：22,744,650 字节，SHA-256 `1D633DA598E27A6C3FF46306F13BBFD56A72C1F56164489D38BA6D016CEDBEE3`。源码：`patch/android-1.0.17.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.16.1：播放 Muse 单独发来的语音卡片

固件继续用 v8，直接覆盖安装 1.0.16。

- 真机诊断结果显示，Muse 用单独的 `delta.presentation` 事件发送语音，里面带 mp3 链接，但没有“开始”和“完成”事件。1.0.16 一直当它没发完，所以不播放。现在收到后就作为“[语音消息]”显示并播放原声。
- 语音卡片比文字先到时，后写完的文字仍会显示和朗读。

App 76 项测试通过，其中包括按诊断结果还原的语音卡片。两个 Muse MP3 也在模拟器里完整播放。**尚未在真机上验证。**

`Muse-Passport-1.0.16.1-companion-debug.apk`（versionCode 22）：22,744,614 字节，SHA-256 `AE2C04787FDF1B329182E3111E32434A6F31806416CD7443B9CC4B47386EE288`。源码：`patch/android-1.0.16.1.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.16：语音条、Muse 音频链接与 429

固件继续用 v8，直接覆盖安装 1.0.13、1.0.14 或 1.0.15。

- Muse 先发文字、再补语音条时，语音条会作为单独一条“[语音消息]”显示并播放原声。之前 Passport 读完文字后不会再看这条消息，语音条就被漏掉。
- 识别省略域名的 Muse 文件链接（`/files/…`）。1.0.15 会把完整的 `https://muse.ai/files/…` 重复拼上域名，导致无法下载和播放，1.0.16 已修正。
- Muse 返回 429（请求过于频繁）时，至少等 1 分钟再重连，连续出现时逐步延长到 15 分钟；蓝牙重连不会跳过等待。连上后很快又断开时，也不再每 2 秒重连一次。

App 74 项测试通过。Muse 生成的 3 秒和 19.5 秒两个 MP3 都跑通了下载、解码、编码，以及模拟器里 v8 固件的完整播放。**尚未用真实的 Muse 语音条和真机验证。**

`Muse-Passport-1.0.16-companion-debug.apk`（versionCode 21）：22,728,230 字节，SHA-256 `D82C144F32809EBE378D7D07BC22A63BC974045C1805D6450DDE0B8062B8350B`。源码：`patch/android-1.0.16.patch`（相对上游 `664f5c2` 的累计改动）。

## App 1.0.13：播放 Muse 的语音和音乐

固件继续用 v8，**不用重刷**，App 可直接覆盖安装 v8 Release 里的 1.0.9、1.0.10-diag2、1.0.11 和 1.0.12。

- Muse 的回复带音频时播放原声，不再朗读文字；还没开播就失败时，改为朗读文字。只有文字的回复照常朗读。
- 支持消息里的音频直链、附件链接和内嵌音频：MP3、M4A、AAC、WAV、OGG、Opus、FLAC、WebM，最大 50 MB。先下载完再播放，短按 OK 停止。
- 网易云、QQ 音乐等分享页面不是音频文件，不能播放。音质为 16 kHz 单声道。
- 图片除了文字里的链接，也支持附件链接和内嵌图片。同一条回复既有音频又有图片时，播完再显示图片。
- 图片或语音没有出来时，用 App 首页的“图片和语音诊断”：清空记录 → 让 Muse 重发 → 复制结果。结果只含字段名、类型、长度和失败原因，不含聊天内容、完整链接和密钥。

验证范围：App 68 项测试通过；Android 14 模拟器上解码了上述各种格式和一首 6 分钟的 MP3。用 Muse 生成的一段 19.5 秒 MP3（`muse.ai/files/…`）跑通了下载、解码、编码，以及模拟器里 v8 固件的解码播放。**尚未在真机上验证蓝牙和喇叭。**

`Muse-Passport-1.0.13-companion-debug.apk`（versionCode 18）：22,820,992 字节，SHA-256 `856BBB96E8BB90A6AFF2C175AA4C26EE17E743454A240FE8FAEB7566F3F7676F`。源码：`patch/android-1.0.13.patch`（相对上游 `664f5c2` 的累计改动）。

## v8 固件 + App 1.0.9（需一起升级）

| 问题 | 原因 | 处理 |
| --- | --- | --- |
| 朗读没有声音 | 图片功能常驻占用内存，朗读任务栈和解码器分不到足够的连续内存 | 图片缓冲改为用时分配；朗读任务栈 16 KB → 12 KB |
| 朗读没有声音 | 部分手机语音引擎的中文离线声音用了不同的语言标记，App 认不出就报失败 | App 改为再请求一次中文语言，由引擎自选；只接受离线声音，不会上传回复文字 |
| 朗读、轮询被卡住 | App 下载图片时停止处理其他蓝牙请求 | 图片下载改到后台 |
| 图片不显示 | 固件只接受 400 字节以内的图片链接 | 回复只带 `image: true`；固件按消息编号请求 `/passport/image?id=<seq>&off=<偏移>&n=<长度>`，链接留在手机端 |
| 图片不显示 | 朗读期间屏幕熄灭后，图片被放弃 | 朗读结束后先唤醒屏幕再显示，失败最多试 3 次 |
| 连续运行数天后请求失效 | 蓝牙请求编号用到 65535 后不再分配 | 编号循环使用 |

- 图片只经手机下载，**去掉了设备直连 Wi-Fi 的回退**。v8 固件必须配 App 1.0.9，旧版 App 不能给 v8 传图。
- App 会把 `http://` 图片链接改为 `https://`，只支持 HTTP 的图片站仍无法显示。
- 验证范围：ESP32-C3 模拟器跑通朗读解码（194 帧）和图片绘制；固件 160 项主机测试通过（跳过 1），App 49 项测试通过。**尚未在真机上验证蓝牙、喇叭和屏幕。**

### 升级步骤

1. 保留配对和设置，只刷 app 分区（适用于已在运行 v6/v7 的设备）：
   ```sh
   esptool --chip esp32c3 write_flash 0x20000 Muse-Passport-1.0.5-image-voice-v8-app-0x20000.bin
   ```
2. 安装 `Muse-Passport-1.0.9-companion-debug.apk`。它的 debug 签名与 1.0.8 不同，需先卸载旧版；卸载会清除 App 内的登录和设置，装好后要重新登录并连接设备。
3. App 首页打开“语音回复”，设备端打开“回复朗读”，音量调到非 0。

正常日志：`reply_speech: start session=… stack=12288`、`reply_speech: frames=<大于 0> … state=2`、`passport_image: reply image shown: 240x135, …`。

### v8 校验值

| 文件 | 字节 | SHA-256 |
| --- | --- | --- |
| `Muse-Passport-1.0.5-image-voice-full-v8.bin`（完整镜像，`0x0`） | 4,001,792 | `8E499555C950C74974BE852383667C38FBBEEC5DBADEF54757D3F86E98472552` |
| `Muse-Passport-1.0.5-image-voice-v8-app-0x20000.bin`（仅 app，`0x20000`） | 3,870,720 | `0F66F1CD8B5FD8940F8CF3F6319262280E4919C477917766C325DEE74F639362` |
| `Muse-Passport-1.0.9-companion-debug.apk`（versionCode 13） | 22,808,183 | `C458984A9C19E82D76A26FD4A491A097DCE516C2FAB7407B8290591F647C9CD7` |

源码：`patch/reply-image-v8.patch`（固件）和 `patch/android-1.0.9.patch`（App），都是相对上游 `664f5c2` 的累计改动。

## v6 + App 1.0.7 解决的两个问题

### 1. 回复朗读没有声音 —— 根因在设备端解码器分配失败

旧日志里每次朗读都是 `reply_speech: frames=0 decode_peak_us=0 ... state=5`，且从请求到失败只隔 1–2 ms。
原因是 `opus_decoder_get_size(1) = 18,340` 字节，而旧代码先 `xTaskCreate(play, 24576)` 吃掉最大空闲块（心跳 `int=58K/38K`），
再在 play 任务里分配 18 KB 解码器必然失败 → `failed=!decoder` → 直接退出。

v6 `muse_speech.c` 修复：
- `muse_speech_request()` 先分配 Opus 解码器（失败会打 `reply_speech: decoder alloc failed: free=… largest=…` 并显示“朗读失败，请阅读文字”）；
- 解码器成功后才创建 play 任务，任务栈从 24 KB 降到 16 KB；
- 启动打印 `reply_speech: start session=… free=… largest=…`，结束打印 `frames / decode_peak_us / stack_free / heap_free / heap_largest / state`。

排除过的其他三项：①设备“回复朗读”设置已开、音量 85（启动日志 `muse_settings: vol 85 …` 无 `(speaker off)`）；②伴侣 App 1.0.6+ `mirror` 已支持（但串口此前从未出现 `phone_bridge: Muse ready through Android BLE`，说明 App 桥接要先连上）；③手机中文 TTS 需系统引擎支持中文（首选引擎不要选第三方 TTS Accessibility Engine）。修好解码器后若仍无声，再查 App 日志里 TTS 是否报 “System TTS failed / Chinese voice output unavailable”，或改用支持普通 `TextToSpeech` 的系统引擎 / 开启云端 TTS。

### 2. 回复图片不显示 —— 三条链路同时补齐

1. **长回复丢掉图片链接**：固件只从 caption（≤768 字节）里解析图片 URL。
   App 1.0.7 `reply_cache.py` 新增 `caption_text()`：截断时若图片链接被截掉，就把 `![img](url)` 追加到末尾（总长 ≤1000 字节，固件 TEXT_MAX=1024）。
2. **Passport 只解码 JPEG，PNG/WebP 不行 + 设备没有 Wi-Fi**：v6 固件 `muse_passport_image.c` 新增 **手机桥接取图**：
   - `show_url()` 在 `!wifi_connected && muse_link_req_ready()` 时改走 `GET /passport/image?u=<percent-encoded url>`（`muse_link_req_open`）；
   - 响应分片（≤1800 B）进入 4 KB 环形缓冲，由 `jpeg_in` 流式喂给 ROM `tjpgd`，复用原有 16 行分带绘制 / 取消 / 45 秒限时；
   - 桥接失败且设备保存过 Wi-Fi 时仍回退到原有的 Wi-Fi 直连 HTTPS 下载。
3. **App 侧下载并转码**：新增 `ReplyImage.java` + `BridgeService.replyImage(String url)`，Python 端点 `/passport/image` 调用它：
   - OkHttp GET（限 8 MB，跟随重定向），`BitmapFactory` 解码 JPG/PNG/WebP/GIF/BMP（首帧），透明底填白；
   - 按 `inSampleSize` 采样后缩放至 ≤ **240×161**（设备回复图片区），`JPEG quality 78`；
   - 以 RESPONSE 帧经 BLE 流式返回；失败/404 返回 `404` 帧，设备回退文字。

## v7 修复（对应《对比优化检查报告》）

| 报告项 | 处理 | 说明 |
| --- | --- | --- |
| 1.1 `muse_link.h` 死声明 | 已修复 | 删除 `muse_link_wifi_join_saved/drop` 两行错误声明，统一用 `muse_wifi_*`（`muse_wifi.h`） |
| 1.2 等语音结束无超时 | 已修复 | `image_task` 等待 `muse_speech_busy()` 最长 90 秒（`IMG_SPEECH_WAIT_US`），超时打告警并继续取图，不再永久阻塞 |
| 1.3 桥接优先级/重复 join | 已修复 | `show_url()` 改为手机桥接优先（`muse_link_req_ready()` 时先 `show_image(..., true)`），失败再回退保存的 Wi-Fi；去掉提前 `muse_wifi_join_saved()`，由 `show_image(false)` 自己 join 并在结束后 drop，同时修掉 `s_image_wifi` 不释放导致 Wi-Fi 一直保持的隐患 |
| 2.1 `fetch_headers` 返回值未检查 | 已修复 | 按 IDF 实际签名检查 `int64_t hdr = esp_http_client_fetch_headers()`：`<0` 记录 `fetch headers failed` 后退出（0=chunked 正常，不是 `esp_err_t`） |
| 2.2 image 任务栈余量 | 已修复 | `IMG_STACK` 8192 → 10240 |
| 2.3 同图二次回复不显示 | 已修复 | `restore_ui()` 回到文字界面时在锁内清空 `s_last`，同一 URL 后续可再次显示 |
| 3.1 裸链接扫描可读性 | 未改 | 现有 `find_ci("http")` + `is_http_url()` 逻辑正确，属可读性优化，保持不动降低风险 |
| 3.2 `hold_wifi` 期间断链不重连 | 未改 | keeper 与 image_task 并发 `wifi_mgr_connect` 有冲突风险，继续交给 `wifi_mgr` 的重连；如需再加需单独串行化 |

附带朗读加固：`muse_speech_request()` 先分配 Opus 解码器后，若 16 KB 任务栈分配失败会自动按 12 KB → 10 KB 重试（避免大回复/高碎片时 `task alloc failed` 直接朗读失败），日志 `reply_speech: start session=… stack=…` 打印实际栈大小。

## 文件

| 文件 | 说明 |
| --- | --- |
| `Muse-Passport-1.0.5-image-voice-full-v7.bin` | **v7** 8 MB 完整合并镜像（从 `0x0` 刷入；含语音/图片修复 + 代码审查 6 项修复 + 朗读栈回退）；旧版 v6 仍保留 |
| `patch/reply-image-v7.patch` | 固件相对上游 `664f5c2` 的累计改动（v3–v7，16 个文件，60,883 字节） |
| `Muse-Passport-1.0.5-image-voice-full-v6.bin` | **v6** 8 MB 完整合并镜像（从地址 `0x0` 刷入）；旧版 v5 仍保留为 `Muse-Passport-1.0.5-image-voice-full.bin` |
| `Muse-Passport-1.0.8-companion-debug.apk` | 配套伴侣 App **1.0.8**（Android 8.0+，debug 签名，versionCode 12；“社区项目”底部版本号改为动态读取当前 App 版本，不再写死 1.0.2；User-Agent 1.0.8；含 `mirror=1`、caption 图片链接保留、手机端下载转 JPEG 与全部朗读代码）；旧版 1.0.7 / 1.0.6 仍保留 |
| `Muse-Passport-1.0.7-companion-debug.apk` | 上一版 App 1.0.7（versionCode 11） |
| `patch/reply-image.patch` | 固件相对上游 `664f5c2` 的全部改动（v3–v6，16 个文件，含 `muse_speech.c` 朗读修复） |
| `patch/android-1.0.8.patch` | Android 伴侣 App 相对基线的累计改动（1.0.7 + 1.0.8：`ReplyImage.java`、`BridgeService`、`passport_bridge.py`、`reply_cache.py`、`MainActivity.java`、`build.gradle`、测试） |
| `patch/android-1.0.7.patch` | 1.0.7 时的 Android 改动快照 |

- **V6 bin**：4,001,792 字节，SHA-256 `52BEE8A27418AA21FCBF8093EE0BD34DA6BA579C4A0F68F7382EECB70CA29D37`
  （合并 = `bootloader.bin`@0x0 + `partition-table.bin`@0x10000 + `ota_data_initial.bin`@0x1d000 + `muse-gadget.bin`@0x20000；app 3,870,720 字节，ESP-IDF 6.0.1，`IDF_TARGET=esp32c3`，`PROJECT_VER=1.0.5`）。
- **App 1.0.7 APK**：22,711,898 字节，SHA-256 `AE63A0772581FAC498F0613EC0F80E41F4CCA6E225A1C9350B8EAC705F21BBCC`（versionCode 11，debug 签名）。
- **V7 bin**：4,001,792 字节，SHA-256 `A870D876225E5AB11F3CE558290BDE1F9728EDFC55536044D5862DD90256A606`
  （app `muse-gadget.bin` 3,870,720 字节，SHA-256 `DD73A94F28EAB62AC5E2DB1B32EC8CCEE58CEE54599FD5EE6162F6F78146CBA4`）。
- **App 1.0.8 APK**：22,711,898 字节，SHA-256 `E42B461591A8E4B37C3E1B45B6287F3379D02FDE2DB0B0CD9E96DBEDA06C5597`（versionCode 12，debug 签名；设置页“社区项目 · 1.0.8”由 PackageManager 动态读取 versionName）。

## 修订记录

- 2026-12-28 **v7 固件**（对应《对比优化检查报告》，已刷入实机，`setup=done ble=companion`，ready free heap 41,332 B）：
  - 修掉报告 3 项必须 + 3 项建议：`muse_link.h` 死声明、`image_task` 等语音最长 90 秒、`show_url` 手机桥接优先并消除重复 join/`s_image_wifi` 泄漏、`fetch_headers` 返回值检查、`IMG_STACK` 10240、`restore_ui()` 清 `s_last`。
  - 可选 3.1/3.2 未改（理由见上表）。
  - 朗读：`muse_speech_request()` 任务栈 16 KB 失败自动回退 12 KB → 10 KB。
  - 本轮未改动 App 代码（仍为 1.0.8，此前 44 项 Python 单测通过、跳过 2）。

- 2026-12-28 **App 1.0.8**：
  - `MainActivity.java`：“社区项目 · 1.0.2”改为动态读取 `PackageManager.getPackageInfo().versionName`，显示当前版本（1.0.8）。
  - `passport_bridge.py` / `ReplyImage.java`：User-Agent 同步为 `MusePassport/1.0.8`。
  - `app/build.gradle`：versionCode 12 / versionName 1.0.8；其余朗读（`SpeechEngine` 调用链）、图片桥接、caption 代码与 1.0.7 一致，44 项单测通过（跳过 2）。

- 2026-12-28 **v6 + App 1.0.7**：
  - 固件 `muse_speech.c`：Opus 解码器预分配（修“朗读无声”根因）、play 任务栈 16 KB、新增 `start session / decoder alloc failed / task alloc failed / heap_free` 日志。
  - 固件 `muse_passport_image.c`：新增手机桥接取图 `show_image(..., bridge=true)` + `image_on_frame` / `bridge_in` 4 KB 环形缓冲 + `/passport/image?u=` + 桥接失败回退 Wi-Fi。
  - App `reply_cache.py`：`caption_text()` / `_image_link()` 保留图片链接；`passport_bridge.py`：`/passport/image` 本地端点；新增 `ReplyImage.java`、`BridgeService.replyImage()`；版本 1.0.7（versionCode 11）；新增 4 项 caption 单测（共 44 项通过，跳过 2）。
- 2026-12-27 v5：常驻轮询镜像手机对话（`mirror=1`）；App 1.0.6 支持镜像；见旧 Release `v1.0.5-image-voice`。
- 2026-12-27 v4：手机端对话回复监听；v3：修复配对后 Wi-Fi 被 keeper 断开；v2：按需连保存的 Wi-Fi 下载图片。

## 刷机

```sh
esptool --chip esp32c3 write_flash 0x0 Muse-Passport-1.0.5-image-voice-full-v8.bin
```

- 只刷 app 分区保留配对/Wi-Fi（v7 实机即用此方式覆盖 v6）：`esptool --chip esp32c3 write_flash 0x20000 muse-gadget.bin`（v7 app 在 `esp32/build-muse-folotoy-passport-release/muse-gadget.bin`）。

- 本次若板子已在跑 v5，可只刷 app 分区保留配对/Wi-Fi：`esptool --chip esp32c3 write_flash 0x20000 muse-gadget.bin`（从固件 build 目录取）。
- 刷完整合并镜像会清空设备配置（Wi-Fi、蓝牙配对、设置），刷完需要在官方 Muse App 里重新添加设备。
- 升级 App 前需先卸载官方版（签名不同），然后在伴侣 App 里重新连接 `MuseGadget-XXXXXX` 并输入六位配对码。

## 使用条件与排障

以下图片日志和 Wi-Fi 回退说明适用于 v6/v7；v8 见上文。

- 语音回复：设备端“回复朗读”开启、音量非 0；App 首页“语音回复”打开；手机首选 TTS 引擎需为标准 `TextToSpeech` 支持中文的引擎（如系统语音/Google 语音）。蓝牙 MTU ≥ 140。
- 回复图片：
  - 无 Wi-Fi 时由伴侣 App 1.0.7/1.0.8 代下（支持 JPG/PNG/WebP/GIF/BMP 并转 JPEG），设备端日志：`passport_image: reply image queued` → `reply image fetch via phone (heap …)` → `phone bridge stream opened` → `drawing WxH JPEG (… shown, 1/n) at y=…` → `reply image shown`。
  - App 端 logcat 标签 `MuseReplyImage`：`converted 1920x1080 image/png -> 240x135 JPEG (sample 4)`、`picture ready: …B -> …B JPEG`、`picture HTTP 404`。
  - 有 Wi-Fi（或 App 未连接但保存过 Wi-Fi）时回退设备直连 HTTPS，仍只支持 baseline JPEG。
  - 失败关键字：`phone bridge image answered -1/404`、`JPEG draw bridge stream failed / cancelled / incomplete`、`reply image not shown`。
- 镜像手机对话（tag `chat_link`）：`chat link v5: phone reply watcher on`、`phone watcher: seeding cache cursor`、`phone watcher: live`、`phone reply: seq=… chars=…`。

## 源码补丁

```sh
git clone --branch passport https://github.com/FalkoWing/muse-passport.git
cd muse-passport
git checkout 664f5c2
git apply /path/to/patch/reply-image-v8.patch
git apply /path/to/patch/android-1.0.9.patch
```

## 已知说明

- 语音朗读、BLE 吞吐与音质以真机为准；App 侧 `reply_cache` / caption 等 44 项 Python 单测通过（跳过 2）。
- 官方 README 中的其他边界说明（分页长度、配对重置等）同样适用于本固件。