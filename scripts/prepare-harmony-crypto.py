#!/usr/bin/env python3
"""Prepare the pinned BoringSSL sources and license for the HarmonyOS HAP."""

import argparse
import hashlib
from pathlib import Path
import shutil
import tarfile
import tempfile
import urllib.request

VERSION = "5.6.0"
SHA256 = "30c5445059ff90c02d95d05345f2b5f13c135150eb8ac6432ea182d47420799e"
ARCHIVE = f"boring-sys-{VERSION}.crate"
URL = f"https://static.crates.io/crates/boring-sys/{ARCHIVE}"
ROOT = Path(__file__).resolve().parents[1] / "harmonyApp"
PREFIX = f"boring-sys-{VERSION}/deps/boringssl/"


def prepare(archive: Path, temporary: Path) -> None:
    if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256:
        raise SystemExit("BoringSSL source archive SHA-256 mismatch")
    extracted = temporary / "source"
    extracted.mkdir()
    with tarfile.open(archive, "r:gz") as bundle:
        for member in bundle:
            if not member.isfile() or not member.name.startswith(PREFIX):
                continue
            relative = Path(member.name.removeprefix(PREFIX))
            if relative.is_absolute() or ".." in relative.parts:
                raise SystemExit("Unexpected path in source archive")
            destination = extracted / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            with bundle.extractfile(member) as source, destination.open("wb") as output:
                shutil.copyfileobj(source, output)
    destination = ROOT / ".local/boringssl"
    if destination.exists():
        shutil.rmtree(destination)
    extracted.rename(destination)
    resources = ROOT / "entry/src/main/resources/rawfile"
    resources.mkdir(exist_ok=True)
    shutil.copyfile(destination / "LICENSE", resources / "BoringSSL-LICENSE")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", type=Path, help="Use an already downloaded archive")
    args = parser.parse_args()
    local = ROOT / ".local"
    local.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=local) as directory:
        temporary = Path(directory)
        archive = args.archive
        if archive is None:
            archive = temporary / ARCHIVE
            with urllib.request.urlopen(URL, timeout=45) as source, archive.open("wb") as output:
                shutil.copyfileobj(source, output)
        prepare(archive, temporary)


if __name__ == "__main__":
    main()
