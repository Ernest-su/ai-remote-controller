# AIRC 应用库辅助后台

用文件夹维护 APK，自动生成与 AIRC Android 应用库兼容的 HTTP 列表、分类首页、应用详情和二维码。网页只读，不上传、移动或删除文件。不需要 Android SDK、Java 或 ADB。

## 本地运行

需要 Python 3.11+ 和 [uv](https://docs.astral.sh/uv/)。从本目录运行：

```sh
mkdir -p library/影音 library/工具
uv sync --locked --no-dev
uv run --no-dev airc-catalog --library ./library --public-url http://服务器IP:8080
```

打开 `http://服务器IP:8080/`。将 APK 放进 `library` 的分类子文件夹，默认每10秒检查变化。手机必须能访问公开地址；二维码不能使用手机无法访问的服务器 `localhost` 地址。未设置 `--public-url` 时，根据访问页面时的地址生成链接。

## 目录约定

```text
library/
├── 影音/
│   ├── player.apk
│   ├── player.apk.json
│   └── player.png
├── 工具/
│   └── keyboard.apk
└── standalone.apk
```

- 包含 APK 的文件夹路径就是分类；嵌套目录显示为 `影音/直播`。根目录 APK 归入“未分类”。
- `.apk` 后缀不区分大小写。隐藏文件、隐藏文件夹和符号链接不收录。
- 建议先复制为 `.part` 临时文件，完成后改名为 `.apk`。扫描发现文件变化会在下一轮重试。
- 新增、替换、移动、删除 APK 均会更新列表；未变化的文件复用内存中的解析与摘要缓存。重启重新扫描，无额外数据库。
- 版本由文件管理。同一应用的多个 APK 可以分别保留；不会自动删除旧版本。每个文件有独立详情与下载地址。

## 简介和显示信息

与 APK 同目录创建 `<文件名>.apk.json`，只支持以下可选字段：

```json
{
  "name": "电视播放器",
  "description": "适用于大屏的视频播放器。\n支持本地视频与网络媒体。",
  "icon": "player.png"
}
```

`name` 只修改展示名，`description` 覆盖 APK 声明的简介；未填写则使用 APK 内容，没有简介时明确显示未提供。`icon` 为当前分类目录内的相对文件路径，支持 PNG、JPEG、WebP，不能越过目录或使用符号链接。名称最多256字符、简介最多4096字符，JSON 不超过32 KiB。

包名、版本名、版本号、大小、SHA-256、最低 Android API 与适用架构只能从 APK 生成，不能通过说明文件伪造。图标优先使用 APK 中的位图资源，自动缩放为 PNG；只有 Android XML/自适应矢量图标而没有位图时使用默认图标，也可通过上述文件指定展示图标。

## HTTP 接口

| 路径 | 内容 |
| --- | --- |
| `/` | 分类、搜索、应用库二维码 |
| `/api/catalog` | 可直接添加到 AIRC 的应用列表 JSON |
| `/apps/{id}` | 应用详情与 APK 下载二维码 |
| `/api/apps/{id}` | 单个应用元数据及详情地址 |
| `/downloads/{id}/{sha256}.apk` | APK 文件，支持 HEAD 和 Range 断点下载 |
| `/icons/{id}/{digest}.png` | 应用图标 |
| `/qr/catalog.png` | 应用列表 URL 的二维码 |
| `/qr/apps/{id}.png` | APK 直链二维码 |
| `/api/status` | 扫描状态、更新时间、版本标记和未收录文件原因 |

首页二维码指向 `/api/catalog`；详情二维码指向 APK **直链**，不是 HTML 详情页。列表接口使用 ETag，图标使用内容摘要缓存。替换文件后，过期下载链接返回404或409，客户端应重新读取列表。

APK 上限4 GiB，最多100个分类、5000个文件，且生成的列表必须低于客户端2 MiB限制；先达到的限制生效。无效 APK、split APK、不受支持的 ABI、无法解析版本信息、错误说明文件和超限条目在页面及状态接口中逐项报告，不影响其他可用文件。支持 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64`；不含原生库时标为 `universal`。不验证签名合法性，最终安装由电视包管理器校验。

## Docker Compose

```sh
mkdir -p library/影音 library/工具
docker compose build
AIRC_PUBLIC_URL=http://服务器IP:8080 docker compose up -d --no-build --pull never
```

默认将本目录 `library` 只读挂载到容器 `/library`。使用现有目录：

```sh
AIRC_LIBRARY_DIR=/path/to/apks \
AIRC_PUBLIC_URL=https://apps.example.com \
docker compose up -d --no-build --pull never
```

容器使用 UID 10001，目录和文件需允许该用户遍历、读取；不会修改宿主机权限。服务不写 APK 目录，不运行 APK，也没有网页文件管理接口。对不希望公开的库，在反向代理限制访问。

### 基础镜像拉取超时

如果构建在 `FROM python:3.11-slim` 处报 registry 连接超时，说明基础镜像元数据尚未取到，服务代码还没有开始构建。先检查本地是否已有成品镜像：

```sh
docker image inspect airc-catalog:local
```

镜像存在时，无须重新构建或联网拉取，直接启动：

```sh
AIRC_PUBLIC_URL=http://服务器IP:8080 docker compose up -d --no-build --pull never
```

Compose 使用 `airc-catalog:local`，通过 `AIRC_IMAGE` 可指定其他已加载镜像。`--no-build` 跳过构建，`--pull never` 禁止启动时拉取镜像；显式执行 `docker compose build` 仍需要构建所需的网络连接。

另一台离线部署机器可以接收成品镜像：

```sh
# 在已经成功构建的机器执行
docker save -o airc-catalog.tar airc-catalog:local
# 将文件传到部署机器后执行
docker load -i airc-catalog.tar
```

完全没有镜像、需要首次构建时，应修复 Docker 守护进程或 BuildKit 的 DNS、代理及仓库连通性。Shell 的 HTTP_PROXY 或构建步骤的代理参数不能替代基础镜像拉取端的配置；方法见 [Docker 守护进程代理文档](https://docs.docker.com/engine/daemon/proxy/)。不需要为此修改 APK 目录或重启其他应用容器。

## 配置

命令行参数优先于同名环境变量：

| 参数 | 环境变量 | 默认值 |
| --- | --- | --- |
| `--library` | `AIRC_LIBRARY_DIR` | 当前目录下的 `library` |
| `--name` | `AIRC_CATALOG_NAME` | `AIRC 应用库` |
| `--host` | `AIRC_HOST` | `0.0.0.0` |
| `--port` | `AIRC_PORT` | `8080` |
| `--public-url` | `AIRC_PUBLIC_URL` | 按请求地址生成 |
| `--scan-interval` | `AIRC_SCAN_INTERVAL` | `10`，最低1秒 |
| `--root-path` | `AIRC_ROOT_PATH` | 空 |

公开地址可含路径前缀。例如反向代理将 `/library/` 转发到服务根路径时，同时设置 `AIRC_PUBLIC_URL=https://apps.example.com/library` 和 `AIRC_ROOT_PATH=/library`。服务不信任任意 `X-Forwarded-*` 请求头；外部地址以显式配置为准。单实例启动即可，使用多个 worker 会各自扫描与缓存。

## 验证

从仓库根目录构建真实 APK fixture，再进入本目录：

```sh
./gradlew :inputFixture:assembleDebug --no-daemon
cd catalog-server
uv sync --locked
uv run pytest -q
```

如果 inputFixture APK 存放在其他位置，可通过 `AIRC_TEST_APK` 指定它；字段断言固定使用该测试应用。测试覆盖真实 APK、目录更新、说明文件、路径边界、HTTP 下载和二维码实际解码。纯后台改动不需要重新构建控制端 APK。
