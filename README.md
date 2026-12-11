# AI 遥控 · AIRC

用 Android 或鸿蒙手机遥控 Android 电视、机顶盒和其他支持 ADB 的 Android 设备。控制端通过 ADB 部署配套的 `airc-runtime`，日常操作通过局域网连接。普通遥控按键无需配置模型，AI 文字任务可通过兼容模型调用设备工具。

<p>
  <img src="docs/assets/remote-screen.png" width="320" alt="Android 控制端的遥控器">
  <img src="docs/assets/menu-screen.png" width="320" alt="Android 控制端的功能菜单">
</p>

## 安装与连接

| 控制端 | 获取方式 |
| --- | --- |
| Android（`ernest.airc`） | 从 [GitHub Releases](https://github.com/Ernest-su/ai-remote-controller/releases) 获取已公开的签名 APK，或[从源码构建并安装](docs/development/build.md#build-install-apk) |
| 鸿蒙（`ernest.airc.hos`） | [从源码构建 HAP](docs/development/build.md#build-install-hap)，在模拟器运行或使用调试签名安装到真机 |
| JVM 桌面 | 用 `./gradlew --no-daemon :desktopApp:run` 启动[桌面测试工具](docs/guide/desktop.md) |

让手机与目标 Android 设备接入可互通的局域网，在目标设备启用 ADB。打开遥控器右上角的连接状态，选择发现的设备或手动填写地址，通过 TCP ADB、配对码或二维码部署服务。已有配套服务时可直接连接。详见[快速开始](docs/getting-started.md)和[连接设备](docs/guide/connections.md)。

## 主要功能

- [遥控与文字](docs/guide/remote.md)提供标准遥控、触控板、电视文字输入、快捷操作和 AI 任务。
- [设备预览](docs/guide/screenshots.md)支持查看目标屏幕、触控镜像和使用悬浮遥控。[播放控制](docs/guide/media.md)支持查看媒体状态与调整进度。
- [应用管理](docs/guide/apps.md)和[文件管理](docs/guide/files.md)支持管理目标应用、从应用库安装 APK，以及浏览、传输和预览文件。可部署[应用库辅助后台](catalog-server/README.md)生成自己的应用列表。
- [定时操作](docs/guide/schedules.md)由被控端服务保存与执行。[服务与更新](docs/guide/services.md)说明如何部署、升级、重启和停止被控端服务。

各平台的功能差异与设备要求见对应指南。设备端协议没有登录鉴权，请在可信局域网中使用。

## 仓库结构

| 路径 | 内容 |
| --- | --- |
| `androidApp/`、`harmonyApp/` | Android APK 与鸿蒙 HAP 控制端 |
| `shared/`、`sharedUi/` | 两种手机控制端与桌面工具复用的协议、业务模型和 Compose 界面 |
| `client/`、`desktopApp/` | Android/JVM 客户端适配与桌面测试工具 |
| `runtime/`、`tvInputMethod/` | 被控 Android 设备上的 Rust 遥控服务与配套输入法 |
| `catalog-server/`、`docs/` | 自建应用库服务与 MkDocs 文档 |

开发入口见[架构](docs/development/architecture.md)、[构建](docs/development/build.md)和[测试](docs/development/testing.md)。集成接口见[设备端协议](docs/protocol.md)和[工具参考](docs/reference/tools.md)。

## 贡献与发布

阅读[贡献指南](CONTRIBUTING.md)和[文档维护](docs/development/documentation.md)。GitHub Actions 在 main 构建 Android debug APK 和三 ABI runtime，并发布文档站点；版本标签生成生产签名 Android APK 与 runtime 发布资产。鸿蒙调试包由独立工程构建，签名和分发范围见[发布指南](docs/development/releasing.md)。

原创代码采用 [MIT License](LICENSE)，第三方组件保留原许可证，见[第三方声明](THIRD_PARTY_NOTICES.md)。
