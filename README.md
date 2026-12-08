# RokidCapture

面向 **Rokid Glasses**（YodaOS-Sprite，Android 12 / API 31）的裸机音视频采集应用。启动后以约 12fps 抓取 1080p 画面并持续录音，按会话归档到本地公共存储，方便后续通过 `adb pull` 导出做数据集。

界面刻意保持极简：中央视野完全空白、不遮挡佩戴者观察，仅用右上角状态点与左上角电量指示反馈当前状态。全程不依赖 Rokid SDK，使用标准 Android / CameraX / AudioRecord API。

## 功能特性

- **图像采集**：CameraX `ImageAnalysis` 从视频流抓帧，1080p（1920×1080）、JPEG 质量 100、约 12fps。采用 RGBA_8888 直出 + 后台单线程编码，并对未编完的帧做背压丢弃，避免低功耗设备上 OOM。
- **音频采集**：`AudioRecord` 按眼镜硬件要求以 8 通道 / 16kHz 采集，实时抽取通道 0（算法处理后音频）并降采样为 8kHz 单声道落盘，数据量约为原始流的 1/16；会话结束时自动封装为 WAV。
- **会话归档**：每次采集生成独立会话目录，图像按毫秒级时间戳命名、音频按起止时间命名，附带 `meta.txt`。
- **低电保护**：电量低于 5% 时自动归档并停止采集；采集期间持有 WakeLock，防止 CPU 休眠导致丢帧丢音。
- **眼镜交互**：通过镜腿功能键 / TouchPad 手势统一分发输入，拦截系统 AI、设置、关机等有序广播，避免误触默认行为。
- **省电显示**：OLED 屏亮度降至 30%，全屏沉浸。

## 环境要求

| 项目 | 版本 |
| --- | --- |
| JDK | 17 |
| Gradle（Wrapper） | 8.9 |
| Android Gradle Plugin | 8.5.2 |
| Kotlin | 2.0.20 |
| compileSdk / targetSdk | 34 |
| minSdk | 31（Android 12，YodaOS-Sprite / Android Go） |

主要依赖：Jetpack Compose（Material 3）、CameraX 1.3.4、AndroidX Lifecycle / Core KTX。

## 构建与安装

CI 会在推送到 `main` / `master` 时自动构建 Debug APK，并以 `v<短 SHA>` 为标签发布到 [Releases](https://github.com/matchaeryin/RokidCapture/releases)，可直接下载。

本地构建：

```bash
gradle assembleDebug --no-daemon
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

通过 adb 安装到眼镜：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 使用方法

首次进入会申请权限，随后：

| 操作 | 行为 |
| --- | --- |
| TouchPad 单指单击 / 镜腿单击 | 开始 / 停止采集（停止时自动归档） |
| TouchPad 单指双击 / 镜腿双击 | 退出应用（采集中会先归档再退出） |
| 单指长按 | 保留给系统手势（已拦截，不触发 AI） |

状态点颜色：**红色 = 正在录制**，**绿色 = 其他状态**（准备中 / 失败 / 已归档 / 等待开始 / 需要权限）。

需要的权限：`CAMERA`、`RECORD_AUDIO`、`WAKE_LOCK`，以及写入公共目录所需的 **所有文件访问权限**（`MANAGE_EXTERNAL_STORAGE`）。首次单击时若未授予，会依次拉起对应授权页。

## 数据输出

采集数据落盘到公共目录（便于 `adb pull`），不可写时回退到应用专属目录：

```
/sdcard/Pictures/bare_capture/
└── session_yyyyMMdd_HHmmss/
    ├── images/
    │   └── frame_HHmmssSSS.jpg          # 单帧图像（毫秒级时间戳避免同秒冲突）
    ├── audio/
    │   └── audio_HHmmss_HHmmss.wav      # 8kHz / 单声道 / 16bit
    └── meta.txt
```

回退路径：`/sdcard/Android/data/com.rokid.capture/files/Pictures/bare_capture/`。

导出示例：

```bash
adb pull /sdcard/Pictures/bare_capture ./captures
```

## 项目结构

```
app/src/main/java/com/rokid/capture/
├── MainActivity.kt                 # 入口、权限申请、全屏与按键分发
├── app/CONSTANT.kt                 # 屏幕 / 分辨率 / 音频硬件常量
├── camera/PhotoCaptureManager.kt   # 视频流抓帧 → JPEG 落盘
├── audio/AudioCaptureManager.kt    # 8 通道录音 → 抽取降采样 → PCM
├── media/CaptureCoordinator.kt     # 统一采集调度与状态机
├── storage/BareMediaStorage.kt     # 会话目录与 PCM→WAV 归档
├── power/                          # 电量监听、WakeLock
├── input/                          # TouchPad / 镜腿按键与广播分发
├── ui/                             # ViewModel、Compose 界面与主题
└── utils/BarePermissions.kt        # 权限检查工具
```

## 许可

未指定许可证。
