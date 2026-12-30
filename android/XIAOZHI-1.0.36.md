# Passport 小智 1.0.36 语音上传测试版

可覆盖同签名的 1.0.34 和 1.0.35 实验包。保留已有配对和板子固件。先断开其他版本伴侣的蓝牙连接，打开「Passport 小智 1.0.36」，选择「小智官方」并连接板子。等小智在线后按住 OK 说话 4 秒再松开，检查回复，再连续测试两个短句。

沿用 1.0.35 的修复，收到最后一段音频才向板子返回本轮结束响应。1.0.36 在手机蓝牙写入队列中优先发送小智录音确认包，当前正在写入的分片保留在队首。板子在普通消息重组前单独处理确认包。普通消息分片、图片、Muse 请求沿用原顺序。

## 桌面验证

使用 JDK 17 在 android 目录中执行以下命令。

```sh
javac -d build/check app/src/main/java/ai/muse/passport/BridgeProtocol.java app/src/main/java/ai/muse/passport/XiaoUpload.java tests/XiaoUploadTest.java tests/ProtocolTest.java
java -cp build/check ai.muse.passport.XiaoUploadTest
java -cp build/check ProtocolTest
```

本地模拟采用固件的发送与编码逻辑、48 项队列、每 20 毫秒一块音频，手机端使用实际 APK 的小智 Python 模块，替代了无线链路、任务调度与云服务。在首个音频确认包前模拟已有 65、120、240 个待写操作，每次耗时 20 毫秒。1.0.35 三种情况下队列都满了。1.0.36 的确认包仅等待当前写入，三种情况下均传完 216 块，队列峰值 17。真实蓝牙停顿 1.3 秒的模拟仍能触发队列满，实机需结合串口与手机日志确认。
