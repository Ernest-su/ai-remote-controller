import argparse
import os
from pathlib import Path

import uvicorn
from .web import Settings, create_app


def main():
    parser = argparse.ArgumentParser(description="按目录分类的 AIRC APK 应用库")
    parser.add_argument("--library", type=Path, default=Path(os.getenv("AIRC_LIBRARY_DIR", "library")))
    parser.add_argument("--name", default=os.getenv("AIRC_CATALOG_NAME", "AIRC 应用库"))
    parser.add_argument("--host", default=os.getenv("AIRC_HOST", "0.0.0.0"))
    parser.add_argument("--port", type=int, default=int(os.getenv("AIRC_PORT", "8080")))
    parser.add_argument("--public-url", default=os.getenv("AIRC_PUBLIC_URL", ""))
    parser.add_argument("--scan-interval", type=float, default=float(os.getenv("AIRC_SCAN_INTERVAL", "10")))
    parser.add_argument("--root-path", default=os.getenv("AIRC_ROOT_PATH", ""))
    args = parser.parse_args()
    if not args.library.is_dir():
        parser.error("应用库目录不存在，请先创建 --library 指定的目录")
    try:
        settings = Settings(args.library, args.name, args.public_url, args.scan_interval)
    except ValueError as error:
        parser.error(str(error))
    uvicorn.run(create_app(settings), host=args.host, port=args.port, root_path=args.root_path,
                proxy_headers=False, server_header=False)


if __name__ == "__main__":
    main()
