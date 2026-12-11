# AI 遥控 · AIRC

用 Android 或鸿蒙手机遥控 Android 电视、机顶盒与其他支持 ADB 的 Android 设备。连接后可以直接操作按键、浏览文件和应用，或配置模型用自然语言执行任务。

![Android 控制端的遥控器](assets/remote-screen.png){ width="320" }

## 选择控制端

| 控制端 | 安装与运行 |
| --- | --- |
| Android 8.0 / API 26 及以上（`ernest.airc`） | [安装 Android APK](getting-started.md#android-install) |
| 鸿蒙（`ernest.airc.hos`） | [构建 HAP，在模拟器运行或签名安装真机](development/build.md#build-install-hap) |
| JVM 桌面测试工具 | [启动桌面工具](guide/desktop.md) |

被控端为支持 ADB 的 Android 设备。配套 runtime 提供 ARM64、ARMv7 和 x86_64 构建，以 Android API 24 为构建下限。具体功能取决于目标系统版本和权限。

## 使用与开发

- 第一次使用从[快速开始](getting-started.md)进入，按[连接设备](guide/connections.md)配置 TCP ADB、无线配对或局域网直连。
- 日常功能参见[遥控与文字](guide/remote.md)、[设备预览](guide/screenshots.md)、[应用管理](guide/apps.md)和[文件管理](guide/files.md)。
- AI 任务需配置兼容工具调用的[模型服务](guide/models.md)。
- 参与开发或集成请查阅[架构](development/architecture.md)、[构建](development/build.md)和[协议](protocol.md)。
