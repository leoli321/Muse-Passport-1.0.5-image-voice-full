# Muse Passport 1.0.34 音频队列修复（实体 Passport）

## 解决的问题

实体 Passport 在按住 OK 录音时提示：

> 语音传输繁忙，请重试

根因在实体端固件 `esp32/main/phone_bridge.c`，不是小智 401 或模型错误：

- `audio_messages` 队列只有 48 个 ADPCM 块（约 960 ms）。
- `audio_worker` 稳态每次只攒 4 块（80 ms）就发一个 DATA 消息，并且每条消息都要等手机 ACK；BLE 连接间隔稍慢或手机被其他任务占用时，队列很快填满。
- 入队是 0 等待，队列满就直接把整轮录音判为失败；`muse_chat_link.c` 把该失败统一显示成“语音传输繁忙，请重试”。

手机端 1.0.34 没有、也无法单独改变这个固件队列。

## 本分支改动

在 1.0.34 分支上合入 v8 图片/朗读固件补丁后，修改 `esp32/main/phone_bridge.c`：

1. **稳态批量 8 块（160 ms），积压时最多一次 16 块（320 ms）**：减少 ACK 往返次数，给 BLE 留出更大余量。
2. **批量缓冲只在录音进行时分配，空闲 250 ms 后释放**：不永久占用堆，避免影响回复朗读的 18 KB Opus 解码器分配。
3. **队列满时短暂等待（最多 60 ms）而不是立刻失败**：发送时不再持有 `slots_lock`，避免 `audio_worker` 的 `active_audio()` 被锁住而无法排空队列；只有仍然入队失败才结束本轮。
4. 队列本身仍保持 48 块（约 960 ms），不增加常驻 RAM。

> 同时保留 v8 固件的 `/passport/image?id=...` 回复图片和朗读支持，与 1.0.34 APK 兼容。

## 编译验证

- 160 项固件 Python 单元测试通过（2 项跳过）。
- ESP-IDF 6.0.1 / ESP32-C3 编译成功。
- app 镜像大小 `0x3B1000`，`ota_0` 分区 `0x3E0000`，剩余 5%。
- app 镜像内已确认包含 `audio queue full for %d ms; cancelling turn`、`/passport/image?id=` 与 `reply_speech`。

镜像文件：`Muse-Passport-1.0.34-audiofix-app.bin`

- 大小：3,870,720 字节（与旧 app 镜像等长）
- SHA256：`9347248d2acf776909800184ca4cf8ab1464c6edd0f562d6fa491581f4a00f10`

## 刷写方式（只刷 app 分区，保留蓝牙配对和 NVS 设置）

```bash
python -m esptool --chip esp32c3 -p <PORT> -b 460800 \
  write-flash 0x20000 Muse-Passport-1.0.34-audiofix-app.bin
```

刷完重启设备；不需要重新刷 bootloader / 分区表 / otadata，也不需要卸载 1.0.34 APK。

## 使用注意

- 手机只保留一个伴侣 App 连接 Passport；旧版 1.0.33（`ai.muse.passport.xztest`）必须先强制停止，否则会和 1.0.34 抢蓝牙。
- 如果刷完仍出现提示，说明问题不在音频队列，需要看固件串口日志里的 `audio queue full` / `audio transmission failed` / `BT` 事件进一步定位。