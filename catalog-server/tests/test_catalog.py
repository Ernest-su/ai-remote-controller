from hashlib import sha256
from io import BytesIO
import json
import os
from pathlib import Path
import shutil
from zipfile import ZipFile

from fastapi.testclient import TestClient
from PIL import Image
import pytest
import zxingcpp

from airc_catalog.apk import inspect_apk, DEFAULT_ICON
from airc_catalog.library import Library
from airc_catalog.web import create_app, Settings

ROOT = Path(__file__).resolve().parents[2]
FIXTURE = Path(os.environ.get("AIRC_TEST_APK", ROOT / "inputFixture/build/outputs/apk/debug/inputFixture-debug.apk"))


@pytest.fixture
def library_dir(tmp_path):
    if not FIXTURE.is_file():
        pytest.fail("Build :inputFixture:assembleDebug first or set AIRC_TEST_APK to the inputFixture APK")
    (tmp_path / "影音").mkdir()
    shutil.copyfile(FIXTURE, tmp_path / "影音/播放器.apk")
    return tmp_path


def test_real_apk_fields_and_content_hash(library_dir):
    store = Library(library_dir, "测试库")
    store.scan()
    assert not store.snapshot.errors
    entry = store.snapshot.entries[0]
    assert entry.metadata.package == "ernest.airc.inputfixture"
    assert entry.metadata.name == "AIRC input fixture"
    assert entry.metadata.version_name == "fixture"
    assert entry.metadata.version_code == 1
    assert entry.metadata.min_sdk == 24
    assert entry.metadata.abis == ("universal",)
    assert entry.category == "影音"
    assert entry.digest == sha256(FIXTURE.read_bytes()).hexdigest()
    assert entry.size == FIXTURE.stat().st_size
    assert store.catalog()["categories"][0]["apps"][0]["url"].endswith(entry.digest + ".apk")


def test_description_name_icon_sidecar_and_incremental_cache(library_dir):
    calls = []
    def inspect(path):
        calls.append(path)
        return inspect_apk(path)
    store = Library(library_dir, "测试", inspect)
    sidecar = library_dir / "影音/播放器.apk.json"
    sidecar.write_text(json.dumps({"name": "我的播放器", "description": "大屏视频播放"}), "utf-8")
    store.scan()
    first = store.snapshot.revision
    assert store.snapshot.entries[0].metadata.description == "大屏视频播放"
    store.scan()
    assert len(calls) == 1
    assert store.snapshot.revision == first
    sidecar.write_text(json.dumps({"name": "新版名称", "description": "已修改", "icon": "icon.png"}), "utf-8")
    Image.new("RGB", (48, 48), "red").save(library_dir / "影音/icon.png")
    store.scan()
    assert store.snapshot.revision != first
    assert store.snapshot.entries[0].metadata.name == "新版名称"
    assert not store.snapshot.entries[0].metadata.icon_default
    assert store.snapshot.entries[0].metadata.icon != DEFAULT_ICON


def test_moves_deletes_new_files_and_partial_bad_apks(library_dir):
    broken = library_dir / "影音/broken.apk"
    broken.write_bytes(b"not an apk")
    store = Library(library_dir, "test")
    store.scan()
    assert len(store.snapshot.entries) == 1
    assert store.snapshot.errors[0]["file"] == "影音/broken.apk"
    old = store.snapshot.entries[0]
    (library_dir / "工具").mkdir()
    (library_dir / old.relative).rename(library_dir / "工具/new.apk")
    store.scan()
    assert store.snapshot.entries[0].category == "工具"
    assert store.snapshot.entries[0].id != old.id
    (library_dir / "工具/new.apk").unlink()
    store.scan()
    assert not store.snapshot.entries


def test_does_not_publish_symlinks_or_escape_via_custom_icon(library_dir, tmp_path_factory):
    outside = tmp_path_factory.mktemp("outside") / "outside.apk"
    shutil.copyfile(FIXTURE, outside)
    (library_dir / "leak.apk").symlink_to(outside)
    (library_dir / "linked-folder").symlink_to(outside.parent, target_is_directory=True)
    store = Library(library_dir, "test")
    store.scan()
    assert len(store.snapshot.entries) == 1
    assert any(e["file"] == "leak.apk" for e in store.snapshot.errors)
    (library_dir / "影音/播放器.apk.json").write_text('{"icon":"../../outside.png"}', "utf-8")
    store.scan()
    assert not store.snapshot.entries
    assert any("相对路径" in e["message"] for e in store.snapshot.errors)


def test_corrupt_sidecar_cannot_override_package_or_other_identity(library_dir):
    sidecar = library_dir / "影音/播放器.apk.json"
    sidecar.write_text('{"versionCode":999}', "utf-8")
    store = Library(library_dir, "test")
    store.scan()
    assert not store.snapshot.entries
    assert store.snapshot.errors
    sidecar.write_text('{"description":"修复说明"}', "utf-8")
    store.scan()
    assert store.snapshot.entries[0].metadata.version_code == 1


def test_http_pages_catalog_qr_download_range_and_cache(library_dir):
    app = create_app(Settings(library_dir, "电视库", "https://tv.example.test/library"))
    with TestClient(app) as client:
        response = client.get("/api/catalog")
        assert response.status_code == 200
        assert response.headers["content-type"].startswith("application/json")
        assert client.get("/api/catalog", headers={"If-None-Match": response.headers["etag"]}).status_code == 304
        payload = response.json()
        item = payload["categories"][0]["apps"][0]
        assert payload["name"] == "电视库"
        assert item["url"].startswith("https://tv.example.test/library/downloads/")
        entry = app.state.library.snapshot.entries[0]
        assert client.get("/").status_code == 200
        detail = client.get("/apps/" + entry.id)
        assert detail.status_code == 200
        assert "扫描下载应用" in detail.text
        assert item["url"] in detail.text
        library_qr = Image.open(BytesIO(client.get("/qr/catalog.png").content))
        download_qr = Image.open(BytesIO(client.get(f"/qr/apps/{entry.id}.png").content))
        assert zxingcpp.read_barcodes(library_qr)[0].text == "https://tv.example.test/library/api/catalog"
        assert zxingcpp.read_barcodes(download_qr)[0].text == item["url"]
        route = item["url"].removeprefix("https://tv.example.test/library")
        download = client.get(route)
        assert download.content == FIXTURE.read_bytes()
        assert "attachment" in download.headers["content-disposition"]
        partial = client.get(route, headers={"Range": "bytes=0-15"})
        assert partial.status_code == 206
        assert partial.content == FIXTURE.read_bytes()[:16]
        assert client.head(route).status_code == 200
        assert not client.head(route).content
        icon = client.get(item["icon"].removeprefix("https://tv.example.test/library"))
        assert Image.open(BytesIO(icon.content)).format == "PNG"
        info = client.get("/api/apps/" + entry.id).json()
        assert info["sha256"] == item["sha256"]
        assert client.get("/api/status").json()["apps"] == 1
        assert client.post("/api/catalog").status_code == 405
        assert client.get("/static/style.css").status_code == 200
        assert "frame-ancestors 'none'" in detail.headers["content-security-policy"]


def test_stale_download_or_replaced_symlink_never_serves_new_bytes(library_dir):
    app = create_app(Settings(library_dir))
    with TestClient(app) as client:
        entry = app.state.library.snapshot.entries[0]
        url = entry.public()["url"]
        path = library_dir / entry.relative
        path.write_bytes(b"changed")
        assert client.get(url).status_code == 409
        path.unlink()
        path.symlink_to(FIXTURE)
        assert client.get(url).status_code == 409
        assert client.get("/downloads/missing/none.apk").status_code == 404
        assert client.get("/apps/missing").status_code == 404


def test_search_category_and_html_escaping(library_dir):
    (library_dir / "影音/播放器.apk.json").write_text(json.dumps({"name": '<script>alert("x")</script>', "description": "<img src=x onerror=alert(1)>"}), "utf-8")
    with TestClient(create_app(Settings(library_dir))) as client:
        page = client.get("/").text
        assert '<script>alert("x")</script>' not in page
        assert "&lt;script&gt;" in page
        assert "没有找到匹配的应用" in client.get("/?q=does-not-exist").text
        assert "没有找到匹配的应用" in client.get("/?category=absent").text
        assert "app-card" in client.get("/?q=ernest.airc.inputfixture").text


def test_settings_reject_bad_public_urls(library_dir):
    for url in ("file:///etc/passwd", "https://user:password@example.test", "https://example.test/?key=value"):
        with pytest.raises(ValueError):
            Settings(library_dir, public_url=url)


def test_invalid_binary_manifest_is_rejected(library_dir):
    with pytest.raises(Exception):
        path = library_dir / "fake.apk"
        with ZipFile(path, "w") as archive:
            archive.writestr("AndroidManifest.xml", b"not binary Android XML")
        inspect_apk(path)


def test_background_scan_updates_without_restarting(library_dir):
    import time
    with TestClient(create_app(Settings(library_dir, interval=1))) as client:
        assert client.get("/api/status").json()["apps"] == 1
        shutil.copyfile(FIXTURE, library_dir / "new.apk")
        deadline = time.monotonic() + 5
        while client.get("/api/status").json()["apps"] != 2 and time.monotonic() < deadline:
            time.sleep(.1)
        assert client.get("/api/status").json()["apps"] == 2


def test_reverse_proxy_prefix_and_public_qr_addresses(library_dir):
    app = create_app(Settings(library_dir, public_url="https://example.test/library"))
    with TestClient(app, root_path="/library") as client:
        page = client.get("/")
        assert page.status_code == 200
        assert 'href="/library/static/style.css"' in page.text
        assert 'src="/library/qr/catalog.png"' in page.text
        assert "https://example.test/library/api/catalog" in page.text
        image = Image.open(BytesIO(client.get("/qr/catalog.png").content))
        assert zxingcpp.read_barcodes(image)[0].text == "https://example.test/library/api/catalog"
        assert client.get("/api/catalog").status_code == 200
