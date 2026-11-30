#!/usr/bin/env python3
"""Validate the app catalog on an authorized phone and an isolated runtime on an owned TV."""
import argparse
import hashlib
import http.server
import json
from pathlib import Path
import re
import shlex
import subprocess
import threading
import uuid
import zipfile
from instrumentation_result import require_passed

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "ernest.airc.inputfixture"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--phone", required=True)
    parser.add_argument("--target", required=True)
    parser.add_argument("--host", required=True, help="TV address reachable directly from the phone")
    args = parser.parse_args()
    if args.phone == args.target:
        parser.error("Phone and target must differ")

    def adb(serial, *command, timeout=120):
        return subprocess.check_output(["adb", "-s", serial, *command], text=True, timeout=timeout)

    def shell(command):
        return adb(args.target, "shell", command)

    app = ROOT / "androidApp/build/outputs/apk/debug/androidApp-debug.apk"
    tests = ROOT / "androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk"
    fixture = ROOT / "inputFixture/build/outputs/apk/debug/inputFixture-debug.apk"
    for path in (app, tests, fixture):
        if not path.is_file():
            parser.error(f"Build artifact missing: {path}")
    for serial in (args.phone, args.target):
        if adb(serial, "get-state").strip() != "device":
            parser.error(f"Device unavailable: {serial}")
    if f"package:{PACKAGE}" in shell(f"pm list packages --user all {PACKAGE}").splitlines():
        parser.error("Refusing to replace an existing input fixture")
    if "package:ernest.airc.test" in adb(args.phone, "shell", "pm", "list", "packages", "ernest.airc.test").splitlines():
        parser.error("Phone already has a test package; preserve it or remove it explicitly before this test")
    abi = shell("getprop ro.product.cpu.abi").strip()
    asset = ROOT / f"androidApp/src/main/assets/runtime/airc-runtime-{abi}"
    with zipfile.ZipFile(app) as archive:
        if archive.read(f"assets/runtime/airc-runtime-{abi}") != asset.read_bytes():
            parser.error("Runtime asset differs from the App; rebuild")
    activity = re.search(r"(?:mResumedActivity:|topResumedActivity=).*? ([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)(?: |})", shell("dumpsys activity activities"))
    original_activity = activity.group(1) if activity else None
    apk = fixture.read_bytes()
    directory = f"/data/local/tmp/airc-catalog-validation-{uuid.uuid4()}"
    binary = f"{directory}/airc-runtime"
    source_url = None

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, *unused):
            pass

        def do_GET(self):
            if self.path == "/catalog":
                payload = json.dumps({"name": "应用库真机验证", "categories": [{"name": "测试工具", "apps": [{
                    "name": "AIRC 安装运行验证", "packageName": PACKAGE, "versionName": "fixture", "versionCode": 1,
                    "sizeBytes": len(apk), "icon": "/icon", "description": "仅用于验证下载、安装与启动的项目测试应用",
                    "minSdk": 24, "abis": ["universal"], "url": "/apk", "sha256": hashlib.sha256(apk).hexdigest()
                }]}]}, ensure_ascii=False).encode()
                kind = "application/json"
            elif self.path == "/apk":
                payload, kind = apk, "application/octet-stream"
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    reverse = None
    created = test_installed = service_started = False
    try:
        print(adb(args.phone, "install", "-r", str(app)), end="", flush=True)
        print(adb(args.phone, "install", str(tests)), end="", flush=True)
        test_installed = True
        reverse = int(adb(args.phone, "reverse", "tcp:0", f"tcp:{server.server_port}").strip())
        source_url = f"http://127.0.0.1:{reverse}/catalog"
        shell(f"mkdir -m 700 {directory}")
        created = True
        adb(args.target, "push", str(asset), binary)
        shell(f"chmod 700 {binary}")
        service = json.loads(shell(f"{binary} service start --state-dir {directory}/state --port 0 --no-mdns"))
        service_started = True
        if not service.get("ready") or not service.get("running"):
            raise RuntimeError("Isolated TV runtime did not become ready")
        output = adb(args.phone, "shell", "am", "instrument", "-w", "-r", "-e", "class", "ernest.airc.AppCatalogTargetTest",
                     "-e", "catalogTargetHost", args.host, "-e", "catalogTargetPort", str(service["port"]),
                     "-e", "catalogSourceUrl", source_url, "ernest.airc.test/androidx.test.runner.AndroidJUnitRunner", timeout=300)
        print(output, flush=True)
        require_passed(output, 1)
        activities = shell("dumpsys activity activities")
        if not re.search(r"(?:mResumedActivity:|topResumedActivity=).*?ernest\.airc\.inputfixture/", activities):
            raise RuntimeError("Installation succeeded but fixture is not the resumed TV activity")
        print(f"Verified: controller {args.phone} downloaded and parsed APK, pushed to TV, installed, and launched the fixture.", flush=True)
    finally:
        cleanup_errors = []
        def cleanup(action):
            try:
                action()
            except Exception as error:
                cleanup_errors.append(str(error))
        cleanup(server.shutdown)
        cleanup(server.server_close)
        if service_started:
            cleanup(lambda: shell(f"{binary} service stop --state-dir {directory}/state"))
        if created:
            cleanup(lambda: shell(f"rm -rf -- {directory}"))
        def remove_fixture():
            if f"package:{PACKAGE}" in shell(f"pm list packages --user all {PACKAGE}").splitlines():
                adb(args.target, "uninstall", PACKAGE)
        cleanup(remove_fixture)
        if reverse is not None:
            cleanup(lambda: adb(args.phone, "reverse", "--remove", f"tcp:{reverse}"))
        if test_installed:
            def restore_history():
                recovery = adb(args.phone, "shell", "am", "instrument", "-w", "-r", "-e", "class",
                    "ernest.airc.DeviceHistoryRecoveryTest", "ernest.airc.test/androidx.test.runner.AndroidJUnitRunner")
                require_passed(recovery, 1)
            cleanup(restore_history)
            cleanup(lambda: adb(args.phone, "uninstall", "ernest.airc.test"))
        if original_activity:
            cleanup(lambda: shell(f"am start -W -n {shlex.quote(original_activity)}"))
        cleanup(lambda: adb(args.phone, "shell", "am", "start", "-n", "ernest.airc/.MainActivity"))
        if cleanup_errors:
            raise RuntimeError("Cleanup failed: " + "; ".join(cleanup_errors))



if __name__ == "__main__":
    main()
