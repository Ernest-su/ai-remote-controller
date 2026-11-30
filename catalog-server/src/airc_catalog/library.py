from dataclasses import dataclass, replace
from datetime import datetime, timezone
from hashlib import sha256
import json
import logging
import os
from pathlib import Path
import stat
from threading import Lock
from typing import Callable

from .apk import ApkMetadata, MAX_APK, inspect_apk, file_digest, png_icon

log = logging.getLogger(__name__)


def fingerprint(path: Path) -> tuple[int, int, int, int]:
    info = path.stat(follow_symlinks=False)
    if not stat.S_ISREG(info.st_mode):
        raise ValueError("不收录符号链接或非普通文件")
    return info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns


def contained(root: Path, path: Path) -> Path:
    relative = path.relative_to(root)
    current = root
    for part in relative.parts:
        if part in (".", ".."):
            raise ValueError("文件路径无效")
        current = current / part
        if current.is_symlink():
            raise ValueError("不允许符号链接")
    if not path.resolve().is_relative_to(root):
        raise ValueError("文件超出应用库目录")
    return path


@dataclass(frozen=True)
class Entry:
    id: str
    relative: str
    category: str
    metadata: ApkMetadata
    digest: str
    size: int
    stamp: tuple[int, int, int, int]
    modified: str

    @property
    def icon_digest(self) -> str:
        return sha256(self.metadata.icon).hexdigest()[:24]

    def public(self, base: str = "") -> dict:
        return {"name": self.metadata.name, "packageName": self.metadata.package,
                "versionName": self.metadata.version_name, "versionCode": self.metadata.version_code,
                "sizeBytes": self.size, "icon": f"{base}/icons/{self.id}/{self.icon_digest}.png",
                "description": self.metadata.description, "minSdk": self.metadata.min_sdk,
                "abis": list(self.metadata.abis), "url": f"{base}/downloads/{self.id}/{self.digest}.apk",
                "sha256": self.digest}


@dataclass(frozen=True)
class Snapshot:
    entries: tuple[Entry, ...] = ()
    errors: tuple[dict, ...] = ()
    scanned: str | None = None
    revision: str = ""


class Library:
    def __init__(self, root: Path, name: str, inspector: Callable[[Path], ApkMetadata] = inspect_apk):
        self.root = root.resolve()
        self.name = name
        self.inspector = inspector
        self._lock = Lock()
        self._snapshot = Snapshot()
        self._cache: dict[str, tuple[tuple, Entry | None, str | None]] = {}
        self.scanning = False

    @property
    def snapshot(self) -> Snapshot:
        return self._snapshot

    def scan(self) -> None:
        if not self._lock.acquire(blocking=False):
            return
        self.scanning = True
        try:
            entries, errors, cache, categories = [], [], {}, set()
            if not self.root.is_dir():
                raise ValueError("应用库目录不存在或不是目录")
            paths = []
            for folder, directories, files in os.walk(self.root, followlinks=False):
                directories[:] = sorted(d for d in directories if not d.startswith(".") and not (Path(folder)/d).is_symlink())
                paths.extend(Path(folder)/f for f in sorted(files) if not f.startswith(".") and f.lower().endswith(".apk"))
            budget = 128
            for path in paths:
                relative = path.relative_to(self.root).as_posix()
                key = None
                try:
                    contained(self.root, path)
                    stamp = fingerprint(path)
                    if not 0 < stamp[1] <= MAX_APK:
                        raise ValueError("APK 大小必须在 1 字节至 4 GiB 之间")
                    sidecar = path.with_name(path.name + ".json")
                    config = {}
                    side_stamp = None
                    if sidecar.exists() or sidecar.is_symlink():
                        contained(self.root, sidecar)
                        side_stamp = fingerprint(sidecar)
                        if side_stamp[1] > 32 * 1024:
                            raise ValueError("应用说明 JSON 超过 32 KiB")
                        config = json.loads(sidecar.read_text("utf-8"))
                        if not isinstance(config, dict) or set(config) - {"name", "description", "icon"}:
                            raise ValueError("应用说明仅支持 name、description、icon 字段")
                        for field in config:
                            if not isinstance(config[field], str) or len(config[field]) > (4096 if field == "description" else 256):
                                raise ValueError(f"应用说明 {field} 无效或过长")
                        if "name" in config and not config["name"].strip():
                            raise ValueError("应用名称不能为空")
                    icon_path, icon_stamp = None, None
                    if "icon" in config:
                        value = Path(config["icon"])
                        if value.is_absolute() or ".." in value.parts or not value.name:
                            raise ValueError("自定义图标必须是当前分类目录内的相对路径")
                        icon_path = contained(self.root, path.parent/value)
                        icon_stamp = fingerprint(icon_path)
                        if icon_stamp[1] > 8 * 1024**2:
                            raise ValueError("自定义图标超过 8 MiB")
                    key = (stamp, side_stamp, icon_stamp)
                    cached = self._cache.get(relative)
                    if cached and cached[0] == key:
                        entry, error = cached[1:]
                        if error:
                            raise ValueError(error)
                    else:
                        metadata = self.inspector(path)
                        if "name" in config:
                            metadata = replace(metadata, name=config["name"].strip())
                        if "description" in config:
                            metadata = replace(metadata, description=config["description"].strip())
                        if icon_path:
                            metadata = replace(metadata, icon=png_icon(icon_path.read_bytes()), icon_default=False)
                        digest = file_digest(path)
                        if fingerprint(path) != stamp or (side_stamp is not None and fingerprint(sidecar) != side_stamp) or (icon_stamp is not None and fingerprint(icon_path) != icon_stamp):
                            raise ValueError("文件正在变化，下次扫描会重试；建议先写临时文件，再改名为 .apk")
                        parent = path.parent.relative_to(self.root).as_posix()
                        entry = Entry(sha256(relative.encode()).hexdigest()[:24], relative,
                                      "未分类" if parent == "." else parent, metadata, digest, stamp[1], stamp,
                                      datetime.fromtimestamp(path.stat().st_mtime, timezone.utc).isoformat())
                    cache[relative] = (key, entry, None)
                    if len(entries) >= 5000 or (entry.category not in categories and len(categories) >= 100):
                        raise ValueError("已达到 100 个分类或 5000 个应用的客户端上限")
                    # Reserve URL expansion space for a public URL up to 512 characters.
                    cost = len(json.dumps(entry.public("x" * 512), ensure_ascii=False).encode()) + len(entry.category.encode()) + 64
                    if budget + cost > 2 * 1024**2:
                        raise ValueError("列表已达到客户端 2 MiB 上限，请拆分应用库目录")
                    budget += cost
                    categories.add(entry.category)
                    entries.append(entry)
                except Exception as error:
                    message = str(error).replace(str(self.root), "应用库")[:240] or type(error).__name__
                    if key is not None and relative not in cache:
                        cache[relative] = (key, None, message)
                    errors.append({"file": relative, "message": message})
                    log.warning("Skipping APK %s: %s", relative, message)
            scanned = datetime.now(timezone.utc).isoformat()
            revision = sha256(json.dumps([(e.relative, e.digest, e.metadata.name, e.metadata.description, e.icon_digest) for e in entries], ensure_ascii=False).encode() + json.dumps(errors, ensure_ascii=False).encode()).hexdigest()[:24]
            self._cache = cache
            self._snapshot = Snapshot(tuple(entries), tuple(errors), scanned, revision)
        except Exception as error:
            # Preserve valid old entries on a temporary directory failure, but never hide the error.
            old = self._snapshot
            message = str(error).replace(str(self.root), "应用库")[:240]
            revision = sha256(repr([(e.relative, e.digest) for e in old.entries]).encode() + message.encode()).hexdigest()[:24]
            self._snapshot = replace(old, errors=({"file": ".", "message": message},), revision=revision)
            log.exception("Library scan failed")
        finally:
            self.scanning = False
            self._lock.release()

    def catalog(self, base: str = "") -> dict:
        categories: dict[str, list] = {}
        for entry in self.snapshot.entries:
            categories.setdefault(entry.category, []).append(entry.public(base))
        return {"name": self.name, "categories": [{"name": name, "apps": apps} for name, apps in categories.items()]}

    def entry(self, identifier: str) -> Entry | None:
        return next((entry for entry in self.snapshot.entries if entry.id == identifier), None)

    def download_path(self, entry: Entry) -> Path:
        path = contained(self.root, self.root / entry.relative)
        if fingerprint(path) != entry.stamp:
            raise ValueError("文件已变化，请刷新应用库后重新下载")
        return path
