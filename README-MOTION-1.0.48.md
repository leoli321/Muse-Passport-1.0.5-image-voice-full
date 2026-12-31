# Muse Passport 1.0.48 测试版

## 安装包

在 downloads 下下载两个同名的 .tar.xz.001 和 .tar.xz.002 分卷，放在同一目录。用 7-Zip 打开第一卷，依次解出 tar 和 APK。也可以在 Windows PowerShell 运行以下命令。

```powershell
$name = 'Muse-Passport-1.0.48-XiaoZhi-lab.tar.xz'
[IO.File]::WriteAllBytes("$PWD/$name", ([IO.File]::ReadAllBytes("$PWD/$name.001") + [IO.File]::ReadAllBytes("$PWD/$name.002")))
tar.exe -xf $name
Get-FileHash .\Muse-Passport-1.0.48-XiaoZhi-lab.apk
```

安装前核对 downloads/1.0.48.sha256。包名 ai.muse.passport.xztest.lab，版本码 54。

## 播放与投送

- 在小智模式连接 Passport，选择本地视频或打开电视，等画面开始播放再点「连续投送」。保持播放器开启，声音在手机播放。关闭播放器结束投送。「前6秒短片」可单独选。
- 与 1.0.45 的短片投送相比，连续模式随手机播放进度取最新画面。沿用本地 1.0.47 的原生电视播放器、PixelCopy 和 0x15b 协议。视频为 192×128 JPEG，单帧上限 3071 字节，最多两次 1536 字节读取。旧固件只支持逐图显示。
- 鱼缸沿用四种写实贴图，增加三条远景鱼、转向过渡和变速摆尾。板端循环播放 72 帧，240×152，每帧最多 4607 字节。手机负责生成画面。
- 广播预设从 4 个增至 12 个。支持语音换台和 4 个境外电视预设的语音选择。直播源可用性受地区、网络及源站影响。
- 固件限制每秒最多 8 帧。蓝牙传输和解码均需要时间，实际帧率可能更低。手机暂停或网络缓冲时，板端可能保持最后一帧。

## 板端兼容性

Muse-Passport-1.0.48-motion-app.bin 是 ESP32-C3 FoloToy Passport 应用镜像，使用 ESP-IDF 6.0.1、ESP Clang 和项目开发密钥构建。仅适配匹配的 8 MB 双槽分区和签名配置。应用分区大小 0x3e0000，镜像 0x3d1000，余量 60 KiB。请勿将应用镜像从偏移 0 烧录。升级前核实设备型号、分区表和当前启动槽，保留可回退版本。

## 验证范围

主机回归测试 131 项通过。以 APK 内的传输代码和既有样本在 MTU 23、140、247 下模拟解码 324 帧。已检查 APK 签名与对齐、固件签名、校验和、镜像大小。未实测本版手机与板子连接后的帧率、长时间播放、全部频道可用性和升级过程。
