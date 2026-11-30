# 自建应用库后台

AIRC 提供一个可自部署的辅助后台，用目录管理电视 APK。它自动解析应用名称、包名、版本、文件大小、图标、最低 Android API、适用架构与 SHA-256，并生成与手机应用库一致的 JSON。网页提供分类、搜索、应用详情、下载和二维码，不修改目录中的文件。

## 快速启动

在仓库的 `catalog-server` 目录中执行：

```sh
mkdir -p library/影音 library/工具
uv sync --locked --no-dev
uv run --no-dev airc-catalog --library ./library --public-url http://服务器IP:8080
```

将 APK 放到 `library/影音/` 或 `library/工具/`，打开 `http://服务器IP:8080/` 浏览。默认每10秒检查目录，新增、替换、移动和删除文件会更新列表；页面检测到更新后提示刷新。Python 服务不依赖 Android SDK 或 Java。

首页的“应用库二维码”编码的是 `http://服务器IP:8080/api/catalog`，用手机 AI 遥控的“应用库 → 扫描二维码”添加整个列表。每个应用详情页另有 **APK 下载直链二维码**，扫码后可下载解析并推送电视安装。

也可使用 Docker：

```sh
mkdir -p library/影音 library/工具
docker compose build
AIRC_PUBLIC_URL=http://服务器IP:8080 docker compose up -d --no-build --pull never
```

首次构建需要访问基础镜像仓库；已有 `airc-catalog:local` 镜像时跳过 `docker compose build`。基础镜像拉取超时不影响使用已有成品镜像，也可在可联网机器构建后通过 `docker save`／`docker load` 传入部署机器。

容器只读挂载库目录，以 UID 10001 运行。使用现有目录时设置 `AIRC_LIBRARY_DIR=/path/to/apks`，并保证目录和文件可读。二维码中的地址必须能从手机访问；使用域名和反向代理时，将 `AIRC_PUBLIC_URL` 设置为实际外部地址。

## 分类和说明文件

```text
library/
├── 影音/
│   ├── player.apk
│   ├── player.apk.json
│   └── player.png
└── 工具/
    └── keyboard.apk
```

文件夹对应分类；子目录可以继续嵌套，根目录 APK 归入“未分类”。同一应用的不同版本可使用不同文件名保留，分别有独立详情与下载链接。建议先复制为 `.part`，复制完毕后再改为 `.apk`。

APK 的简介通常不完整，可以添加同名 `player.apk.json`：

```json
{
  "name": "电视播放器",
  "description": "适合电视的视频播放器，支持本地视频和网络媒体。",
  "icon": "player.png"
}
```

三个字段均可选。显示名和简介可以补充，包名、版本、大小、最低 API 和架构始终由实际 APK 决定。图标优先提取 APK 的位图；只有 Android XML 矢量图标时使用默认图标，可用本地 PNG、JPEG、WebP 覆盖。

坏包、split APK、复制中的文件、错误说明和超出客户端限制的条目在页面中显示未收录原因，不会影响其他应用。隐藏目录与符号链接不收录。网页不提供上传和删除入口，文件直接在服务器目录维护。

## 接口和反向代理

- `/api/catalog`：手机应用列表接口。
- `/api/apps/{id}`：单个应用的元数据。
- `/apps/{id}`：应用详情页。
- `/downloads/{id}/{sha256}.apk`：下载，支持 Range 和 HEAD。
- `/qr/catalog.png`：应用库二维码。
- `/qr/apps/{id}.png`：应用下载二维码。
- `/api/status`：扫描状态与未收录原因。

使用 `/library/` 路径前缀部署时，反向代理剥离此前缀，并同时设置 `AIRC_PUBLIC_URL=https://apps.example.com/library`、`AIRC_ROOT_PATH=/library`。默认不根据任意转发头改变二维码地址。

完整参数与运行说明见仓库 `catalog-server/README.md`。客户端 JSON 字段说明见[应用库](apps.md#app-library)。
