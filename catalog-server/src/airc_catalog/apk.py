"""Read only the manifest, resource table and selected icon; never load DEX or extract files."""
from dataclasses import dataclass
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
from zipfile import ZipFile

from apkutils.axml import AXMLPrinter, ARSCParser
from PIL import Image, ImageDraw

ANDROID = "{http://schemas.android.com/apk/res/android}"
ABIS = {"armeabi-v7a", "arm64-v8a", "x86", "x86_64"}
MAX_APK = 4 * 1024**3
Image.MAX_IMAGE_PIXELS = 16_000_000


@dataclass(frozen=True)
class ApkMetadata:
    name: str
    package: str
    version_name: str
    version_code: int
    min_sdk: int
    abis: tuple[str, ...]
    icon: bytes
    icon_default: bool
    description: str


def png_icon(data: bytes) -> bytes:
    if len(data) > 8 * 1024**2:
        raise ValueError("图标原图超过 8 MiB")
    with Image.open(BytesIO(data)) as image:
        if image.width * image.height > 16_000_000:
            raise ValueError("图标像素过大")
        image.thumbnail((256, 256))
        output = BytesIO()
        image.convert("RGBA").save(output, "PNG", optimize=True)
        result = output.getvalue()
        if len(result) > 512 * 1024:
            raise ValueError("图标超过 512 KiB")
        return result


def default_icon() -> bytes:
    image = Image.new("RGB", (128, 128), "#e8f5ec")
    draw = ImageDraw.Draw(image)
    for x, y in ((30, 30), (70, 30), (30, 70), (70, 70)):
        draw.rounded_rectangle((x, y, x+27, y+27), radius=5, outline="#087b40", width=4)
    output = BytesIO()
    image.save(output, "PNG")
    return output.getvalue()


DEFAULT_ICON = default_icon()


def _number(value: str | None, default: int | None = None) -> int:
    if value is None and default is not None:
        return default
    if value is None:
        raise ValueError("APK 缺少版本号")
    return int(value, 16 if value.lower().startswith("0x") else 10)


def inspect_apk(path: Path) -> ApkMetadata:
    with ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) > 100_000 or len(names) != len(set(names)):
            raise ValueError("APK 条目过多或包含重复条目")

        def read(name: str, limit: int) -> bytes:
            entry = archive.getinfo(name)
            if entry.file_size > limit:
                raise ValueError(f"APK 资源超过解析上限：{name}")
            return archive.read(entry)

        root = AXMLPrinter(read("AndroidManifest.xml", 8 * 1024**2)).get_xml_obj()
        if root is None or root.tag != "manifest":
            raise ValueError("无法解析 APK 清单")
        if root.get("split"):
            raise ValueError("仅收录可独立安装的 APK，不收录 split APK")
        package = root.get("package", "")
        if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+", package):
            raise ValueError("APK 包名无效")
        application = root.find("application")
        if application is None:
            raise ValueError("APK 缺少 application")
        references = [root.get(ANDROID + "versionName")] + [application.get(ANDROID + field) for field in ("label", "icon", "description")]
        resources = ARSCParser(read("resources.arsc", 64 * 1024**2)) if "resources.arsc" in names and any(v and v.startswith("@") for v in references) else None

        def values(value: str | None) -> list[str]:
            if not value:
                return []
            if not value.startswith("@"):
                return [value]
            if resources is None:
                return []
            try:
                resolved = ARSCParser.ResourceResolver(resources).resolve(int(value[1:], 16))
                return [item for _, item in resolved if isinstance(item, str) and not item.startswith("@")]
            except (ValueError, KeyError, RecursionError):
                return []

        label = values(application.get(ANDROID + "label"))
        version = values(root.get(ANDROID + "versionName"))
        version_code = (_number(root.get(ANDROID + "versionCodeMajor"), 0) << 32) | _number(root.get(ANDROID + "versionCode"), 0)
        if not version or not version[0].strip():
            raise ValueError("APK 未声明可解析的 versionName，无法生成客户端所需版本信息")
        sdk = root.find("uses-sdk")
        min_sdk = _number(sdk.get(ANDROID + "minSdkVersion") if sdk is not None else None, 1)
        native = {name.split("/")[1] for name in names if name.startswith("lib/") and name.endswith(".so") and len(name.split("/")) == 3}
        if native - ABIS:
            raise ValueError("APK 包含当前应用库格式不支持的架构：" + ", ".join(sorted(native - ABIS)))
        if not 0 <= version_code <= 2**63-1 or min_sdk < 1:
            raise ValueError("APK 版本号或最低 API 无效")
        icon = DEFAULT_ICON
        for candidate in values(application.get(ANDROID + "icon")):
            if candidate.lower().endswith((".png", ".webp", ".jpg", ".jpeg")) and candidate in names:
                try:
                    icon = png_icon(read(candidate, 8 * 1024**2))
                    break
                except (ValueError, OSError, Image.DecompressionBombError):
                    continue
        description = values(application.get(ANDROID + "description"))
        return ApkMetadata(label[0] if label else package, package, version[0],
                           version_code, min_sdk, tuple(sorted(native)) or ("universal",), icon,
                           icon == DEFAULT_ICON, description[0] if description else "")


def file_digest(path: Path) -> str:
    digest = sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()
