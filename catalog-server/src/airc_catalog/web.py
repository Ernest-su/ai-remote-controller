from contextlib import asynccontextmanager
from dataclasses import dataclass
from hashlib import sha256
from io import BytesIO
import asyncio
import json
from pathlib import Path
from urllib.parse import urlsplit

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import FileResponse, HTMLResponse, Response
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates
import qrcode

from .library import Library

ASSETS = Path(__file__).parent


@dataclass(frozen=True)
class Settings:
    library: Path
    name: str = "AIRC 应用库"
    public_url: str = ""
    interval: float = 10

    def __post_init__(self):
        if not self.name.strip() or len(self.name) > 128:
            raise ValueError("应用库名称须为 1–128 字符")
        if self.interval < 1:
            raise ValueError("扫描间隔至少 1 秒")
        if self.public_url:
            url = urlsplit(self.public_url)
            if (url.scheme not in {"http", "https"} or not url.netloc or url.username or url.password
                    or url.query or url.fragment or len(self.public_url) > 512):
                raise ValueError("公开地址须为 HTTP/HTTPS 地址，可带路径前缀，不含凭据、查询或片段")


def file_size(value: int) -> str:
    number = float(value)
    for unit in ("B", "KB", "MB", "GB"):
        if number < 1024 or unit == "GB":
            return f"{number:.1f} {unit}" if unit != "B" else f"{int(number)} B"
        number /= 1024
    raise AssertionError


def android_version(api: int) -> str:
    versions = {21: "5.0", 22: "5.1", 23: "6.0", 24: "7.0", 25: "7.1", 26: "8.0", 27: "8.1",
                28: "9", 29: "10", 30: "11", 31: "12", 32: "12L", 33: "13", 34: "14", 35: "15", 36: "16"}
    return f"Android {versions[api]} · API {api}" if api in versions else f"Android API {api}"


def create_app(settings: Settings, library: Library | None = None) -> FastAPI:
    store = library or Library(settings.library, settings.name)

    @asynccontextmanager
    async def lifespan(app):
        await asyncio.to_thread(store.scan)
        async def refresh():
            while True:
                await asyncio.sleep(settings.interval)
                await asyncio.to_thread(store.scan)
        task = asyncio.create_task(refresh())
        try:
            yield
        finally:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass

    app = FastAPI(title=settings.name, lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
    app.state.library = store
    templates = Jinja2Templates(directory=str(ASSETS / "templates"))
    templates.env.filters["filesize"] = file_size
    templates.env.filters["android"] = android_version
    app.mount("/static", StaticFiles(directory=str(ASSETS / "static")), name="static")

    def base(request: Request) -> str:
        # Explicit external URL wins; otherwise use the address the visitor actually opened.
        return settings.public_url.rstrip("/") or str(request.base_url).rstrip("/")

    def local(request: Request) -> str:
        # root_path is supplied by the ASGI server for a reverse-proxy deployment.
        return request.scope.get("root_path", "").rstrip("/")

    def context(request: Request) -> dict:
        snapshot = store.snapshot
        return {"request": request, "name": settings.name, "snapshot": snapshot,
                "base": base(request), "local": local(request), "catalog_url": base(request) + "/api/catalog",
                "count": len(snapshot.entries), "categories": tuple(dict.fromkeys(e.category for e in snapshot.entries)),
                "total_size": sum(e.size for e in snapshot.entries), "interval": settings.interval}

    @app.middleware("http")
    async def headers(request, call_next):
        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "same-origin"
        response.headers["Content-Security-Policy"] = "default-src 'self'; img-src 'self'; script-src 'self'; style-src 'self'; base-uri 'none'; frame-ancestors 'none'"
        return response

    @app.get("/", response_class=HTMLResponse)
    def home(request: Request, q: str = "", category: str = ""):
        data = context(request)
        query = q.strip().casefold()[:256]
        groups: dict[str, list] = {}
        for entry in data["snapshot"].entries:
            if category and entry.category != category:
                continue
            if query and query not in (entry.metadata.name + " " + entry.metadata.package + " " + entry.metadata.description).casefold():
                continue
            groups.setdefault(entry.category, []).append(entry)
        data.update(groups=groups, q=q[:256], selected_category=category)
        return templates.TemplateResponse(request=request, name="index.html", context=data)

    @app.get("/apps/{identifier}", response_class=HTMLResponse)
    def details(request: Request, identifier: str):
        entry = store.entry(identifier)
        if entry is None:
            raise HTTPException(404, "应用不存在或已移除")
        data = context(request)
        data.update(entry=entry, download_url=entry.public(base(request))["url"])
        return templates.TemplateResponse(request=request, name="detail.html", context=data)

    @app.api_route("/api/catalog", methods=["GET", "HEAD"])
    def catalog(request: Request):
        payload = json.dumps(store.catalog(base(request)), ensure_ascii=False, separators=(",", ":")).encode()
        if len(payload) > 2 * 1024**2:
            raise HTTPException(503, "应用列表超过客户端上限，请缩短公开地址或拆分目录")
        etag = '"' + sha256(payload).hexdigest() + '"'
        headers = {"ETag": etag, "Cache-Control": "no-cache"}
        if request.headers.get("if-none-match") == etag:
            return Response(status_code=304, headers=headers)
        return Response(payload, media_type="application/json", headers=headers)

    @app.get("/api/apps/{identifier}")
    def app_info(request: Request, identifier: str):
        entry = store.entry(identifier)
        if entry is None:
            raise HTTPException(404, "应用不存在或已移除")
        return entry.public(base(request)) | {"category": entry.category, "detailsUrl": base(request) + f"/apps/{identifier}",
                                              "iconDefault": entry.metadata.icon_default, "modified": entry.modified}

    @app.get("/api/status")
    def status():
        snapshot = store.snapshot
        return {"scanning": store.scanning, "lastScan": snapshot.scanned, "revision": snapshot.revision,
                "apps": len(snapshot.entries), "categories": len({e.category for e in snapshot.entries}),
                "errors": snapshot.errors}

    @app.api_route("/downloads/{identifier}/{digest}.apk", methods=["GET", "HEAD"])
    def download(identifier: str, digest: str):
        entry = store.entry(identifier)
        if entry is None or digest != entry.digest:
            raise HTTPException(404, "应用不存在或版本已变化，请刷新列表")
        try:
            path = store.download_path(entry)
        except (ValueError, OSError):
            raise HTTPException(409, "文件已变化，请刷新应用库后重新下载") from None
        return FileResponse(path, media_type="application/vnd.android.package-archive", filename=path.name,
                            headers={"ETag": f'"{digest}"', "Cache-Control": "no-cache"})

    @app.get("/icons/{identifier}/{digest}.png")
    def icon(identifier: str, digest: str):
        entry = store.entry(identifier)
        if entry is None or digest != entry.icon_digest:
            raise HTTPException(404, "图标不存在")
        return Response(entry.metadata.icon, media_type="image/png", headers={"Cache-Control": "public, max-age=31536000, immutable"})

    def qr_response(value: str) -> Response:
        code = qrcode.QRCode(error_correction=qrcode.constants.ERROR_CORRECT_M, box_size=8, border=4)
        code.add_data(value)
        code.make(fit=True)
        output = BytesIO()
        code.make_image(fill_color="black", back_color="white").save(output, format="PNG")
        return Response(output.getvalue(), media_type="image/png", headers={"Cache-Control": "no-cache"})

    @app.get("/qr/catalog.png")
    def catalog_qr(request: Request):
        return qr_response(base(request) + "/api/catalog")

    @app.get("/qr/apps/{identifier}.png")
    def download_qr(request: Request, identifier: str):
        entry = store.entry(identifier)
        if entry is None:
            raise HTTPException(404, "应用不存在或已移除")
        return qr_response(entry.public(base(request))["url"])

    return app
