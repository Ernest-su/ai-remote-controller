#!/usr/bin/env python3
"""Run phone file/mirror acceptance against an owned, disposable binary target service."""
import argparse
import hashlib
import json
import re
from pathlib import Path
import subprocess
import shlex
import uuid
import zipfile
from instrumentation_result import require_passed

ROOT = Path(__file__).resolve().parent.parent
SUITES = {
    "mouse-ui": ("ernest.airc.MouseUiTest,ernest.airc.MouseNavigationUiTest,ernest.airc.MouseHapticsUiTest", 6),
    "device-recovery-ui": ("ernest.airc.ConnectionRecoveryIntegrationTest,ernest.airc.DeviceRecoveryUiTest,ernest.airc.ConnectionStatusUiTest", 15),
    "remote-composer-ui": ("ernest.airc.RemoteLayoutUiTest,ernest.airc.RemoteExecutionUiTest#unconfiguredStatusPreservesComposerButDisablesSubmitUntilConfigured,ernest.airc.RemoteExecutionUiTest#remoteInputSendsOnlyTextAndPreservesDraftAcrossNavigationAndRotation,ernest.airc.RemoteNavigationUiTest#textDraftSurvivesFeatureSwitchAndOfflineRemoteActionsStayDisabled,ernest.airc.RemoteNavigationUiTest#remoteTypePickerRestoresAndKeepsStandardRemoteDraft", 8),
    "voice-input-ui": ("ernest.airc.VoiceInputUiTest,ernest.airc.RemoteCommandInputUiTest", 6),
    "file-editing-ui": ("ernest.airc.FileEditingUiTest,ernest.airc.FileTaskTabsUiTest", 8),
    "apk-file-selection-ui": ("ernest.airc.ApkFileSelectionUiTest", 2),
    "project-information-ui": ("ernest.airc.ProjectInformationUiTest", 2),
    "storage-task-tabs-ui": ("ernest.airc.StorageFriendlyUiTest,ernest.airc.FileTaskTabsUiTest", 4),
    "upload-local-picker-ui": ("ernest.airc.UploadLocalPickerUiTest,ernest.airc.FileTaskNavigationUiTest#completedDownloadsDoNotDisableLocalSelectionOrLeakFeedbackToUpload", 2),
    "file-task-navigation-ui": ("ernest.airc.FileTaskNavigationUiTest,ernest.airc.ManagementUiTest#closeToolsRetainsTransferDraftAndTaskEntry", 5),
    "batch-download-mode-ui": ("ernest.airc.BatchDownloadModeUiTest,ernest.airc.BatchDocumentSaveTest", 3),
    "file-multiselect-ui": ("ernest.airc.FileMultiSelectUiTest", 3),
    "url-conflict-ui": ("ernest.airc.UrlDownloadConflictUiTest", 2),
    "launcher-shortcut-ui": ("ernest.airc.LauncherShortcutUiTest", 3),
    "scheduled-features-ui": ("ernest.airc.ScheduledFeaturesUiTest", 8),
    "tv-input-ui": ("ernest.airc.TvInputUiTest,ernest.airc.TvInputFocusUiTest", 2),
    "remote-volume-target": ("ernest.airc.LiveRemoteVolumeTargetTest", 1),
    "screen-power-ui": ("ernest.airc.ScreenPowerUiTest", 1),
    "app-task-notice-ui": ("ernest.airc.AppTaskNoticeUiTest,ernest.airc.FileTaskNoticeUiTest", 2),
    "app-sorting-ui": ("ernest.airc.ApplicationSortingUiTest", 1),
    "media-control-ui": ("ernest.airc.MediaControlUiTest", 2),
    "remote-volume-ui": ("ernest.airc.RemoteVolumeUiTest", 1),
    "remote-menu-ui": ("ernest.airc.RemoteQuickMenuUiTest,ernest.airc.RemoteLayoutUiTest", 5),
    "file-page-ui": ("ernest.airc.FilePageLayoutUiTest,ernest.airc.FileLinkUiTest,ernest.airc.FileTaskNoticeUiTest", 4),
    "library-layout-ui": ("ernest.airc.LibraryLayoutUiTest", 1),
    "mobile-convenience-ui": ("ernest.airc.MobileConvenienceUiTest", 5),
    "remote-haptics-input-ui": ("ernest.airc.RemoteHapticsInputUiTest", 8),
    "remote-haptics-ui": ("ernest.airc.RemoteHapticsUiTest", 1),
    "lan-connection-ui": ("ernest.airc.LanConnectionUiTest,ernest.airc.DeviceNamesUiTest", 12),
    "appearance": ("ernest.airc.AppearanceUiTest", 2),
    "app-details-ui": ("ernest.airc.AppDetailsUiTest,ernest.airc.AppDetailsLayoutUiTest", 2),
    "management-ui": ("ernest.airc.ManagementUiTest", 15),
    "file-preview-ui": ("ernest.airc.FilePreviewUiTest", 3),
    "app-packages-ui": ("ernest.airc.AppPackagesUiTest", 3),
    "profile-isolation": ("ernest.airc.EncryptedProfilesIsolationTest", 3),
    "product-pages": ("ernest.airc.ProductPagesUiTest", 1),
    "controller-ui": ("ernest.airc.RemoteNavigationUiTest,ernest.airc.GamepadOrientationUiTest,ernest.airc.RemoteExecutionUiTest,ernest.airc.RemoteLayoutUiTest,ernest.airc.DeviceInformationUiTest,ernest.airc.SystemActionUiTest,ernest.airc.SystemObservationUiTest,ernest.airc.InputToolsUiTest", 38),
    "models": ("ernest.airc.ModelProfilesUiTest", 1),
    "model-sync": ("ernest.airc.ModelProfileSyncTargetTest", 1),
    "gamepad-lifecycle": ("ernest.airc.GamepadLifecycleTargetTest", 5),
    "mirror-toolbar-ui": ("ernest.airc.MirrorToolbarUiTest,ernest.airc.MirrorOverlayUiTest,ernest.airc.MirrorFloatingDragUiTest,ernest.airc.FloatingRemoteBehaviorUiTest,ernest.airc.MirrorQualityUiTest", 9),
    "mirror-surface-ui": ("ernest.airc.MirrorSurfaceUiTest", 5),
    "mirror-ui": ("ernest.airc.RemoteNavigationUiTest#dynamicSurfaceRecreatesWithoutStartingOfflineCapture,ernest.airc.RemoteNavigationUiTest#ascrcpyAppParametersSurviveRotationAndReturnWithoutCapture,ernest.airc.RemoteNavigationUiTest#ascrcpyReplacesLegacyPngPreviewAfterRotation,ernest.airc.RemoteExecutionUiTest#everyPreviewVisitAutomaticallyStartsButLeavingStopsCapture", 4),
    "mirror-floating-target": ("ernest.airc.LiveFloatingRemoteTargetTest", 1),
    "ascrcpy": ("ernest.airc.AscrcpyPreviewTargetTest", 4),
    "files": ("ernest.airc.FileTransferTargetTest", 1),
    "touchpad": ("ernest.airc.TouchpadTargetTest", 1),
    "screenshots": ("ernest.airc.ScreenshotSaveTargetTest", 2),
    "screenshot-share": ("ernest.airc.ScreenshotShareTargetTest", 1),
    "pickers": ("ernest.airc.FilePickerTargetTest", 1),
    "picker-success": ("ernest.airc.FilePickerSuccessTargetTest", 1),
    "mirror": ("ernest.airc.ScreenMirrorLifecycleTargetTest", 2),
    "gamepad-ui": ("ernest.airc.GamepadOrientationUiTest,ernest.airc.VirtualGamepadUiTest,ernest.airc.GamepadTypeUiTest", 10),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--phone", required=True, help="ADB serial of the authorized controller phone")
    parser.add_argument("--target", help="ADB serial of the authorized Android target")
    parser.add_argument("--host", help="Target address reachable directly from the phone")
    parser.add_argument("--with-touch-receiver", action="store_true", help="Install owned static touch receiver for focused mirror diagnostics")
    parser.add_argument("--use-installed-phone", action="store_true", help="Verify matching installed phone APK hashes instead of reinstalling")
    parser.add_argument("--preview-quality", choices=["流畅", "均衡", "清晰"], help="Initial quality for live floating-remote validation")
    parser.add_argument("--suite", choices=[*SUITES, "all"], default="all")
    args = parser.parse_args()
    phone_only=args.suite in ("mouse-ui", "app-task-notice-ui", "app-sorting-ui", "media-control-ui", "device-recovery-ui", "remote-composer-ui", "voice-input-ui", "screen-power-ui", "file-editing-ui", "apk-file-selection-ui", "project-information-ui", "storage-task-tabs-ui", "upload-local-picker-ui", "file-task-navigation-ui", "batch-download-mode-ui", "file-multiselect-ui", "url-conflict-ui", "launcher-shortcut-ui", "scheduled-features-ui", "tv-input-ui", "remote-menu-ui", "remote-volume-ui", "file-page-ui", "library-layout-ui", "mobile-convenience-ui", "app-details-ui", "remote-haptics-input-ui", "remote-haptics-ui", "lan-connection-ui", "product-pages", "appearance", "management-ui", "file-preview-ui", "app-packages-ui", "mirror-surface-ui", "mirror-toolbar-ui", "mirror-ui", "gamepad-ui", "models", "profile-isolation", "controller-ui")
    if not phone_only and (not args.target or not args.host):
        parser.error("This suite requires --target and --host")
    if not phone_only and args.phone == args.target:
        parser.error("phone and target must be different devices")

    root_target=args.suite=="gamepad-lifecycle"

    def adb(serial, *command, timeout=60):
        try:
            return subprocess.check_output(["adb", "-s", serial, *command], cwd=ROOT,
                                           text=True, timeout=timeout)
        except subprocess.TimeoutExpired as error:
            if command[:3] == ("shell", "am", "instrument"):
                subprocess.run(["adb", "-s", serial, "shell", "am", "force-stop", "ernest.airc"], cwd=ROOT, check=True, timeout=30)
            if error.stdout:
                print(error.stdout.decode(errors="replace") if isinstance(error.stdout, bytes) else error.stdout, flush=True)
            raise

    def target_shell(command):
        return adb(args.target,"shell",f"su 0 sh -c {shlex.quote(command)}" if root_target else command)

    app = ROOT / "androidApp/build/outputs/apk/debug/androidApp-debug.apk"
    tests = ROOT / "androidApp/build/outputs/apk/androidTest/debug/androidApp-debug-androidTest.apk"
    for path in (app, tests):
        if not path.is_file():
            parser.error("Build :androidApp:assembleDebug and :androidApp:assembleDebugAndroidTest first")
    for serial in ((args.phone,) if phone_only else (args.phone,args.target)):
        if adb(serial, "get-state").strip() != "device":
            parser.error(f"Device is not ready: {serial}")
    asset=None
    if not phone_only:
        abi = adb(args.target, "shell", "getprop ro.product.cpu.abi").strip()
        if abi not in ("armeabi-v7a", "arm64-v8a", "x86_64"):
            parser.error(f"Unsupported target ABI: {abi}")
        asset = ROOT / "androidApp/src/main/assets/runtime" / f"airc-runtime-{abi}"
        with zipfile.ZipFile(app) as archive:
            embedded = archive.read(f"assets/runtime/airc-runtime-{abi}")
        if not asset.is_file() or hashlib.sha256(asset.read_bytes()).digest() != hashlib.sha256(embedded).digest():
            parser.error("Runtime asset differs from the app APK; rebuild before testing")

    selected = [value for name,value in SUITES.items() if name not in ("device-recovery-ui", "file-editing-ui", "apk-file-selection-ui", "project-information-ui", "remote-volume-target", "app-details-ui", "remote-haptics-input-ui", "remote-haptics-ui", "lan-connection-ui", "product-pages", "appearance", "management-ui", "file-preview-ui", "app-packages-ui", "mirror-toolbar-ui", "mirror-floating-target", "gamepad-lifecycle", "models", "model-sync", "profile-isolation", "controller-ui")] if args.suite == "all" else [SUITES[args.suite]]
    directory = f"/data/local/tmp/airc-phone-acceptance-{uuid.uuid4()}"
    binary = f"{directory}/airc-runtime"
    touch_selected = not phone_only and (args.suite in ("all", "touchpad", "ascrcpy", "gamepad-lifecycle", "mirror-floating-target") or args.with_touch_receiver)
    receiver_apk = ROOT / "mediaFixture/build/outputs/apk/debug/mediaFixture-debug.apk"
    receiver_package = "ernest.airc.mediafixture"
    if touch_selected:
        if not receiver_apk.is_file():
            parser.error("Build :mediaFixture:assembleDebug first")
        if f"package:{receiver_package}" in adb(args.target, "shell", "pm", "list", "packages", "--user", "all", receiver_package).splitlines():
            parser.error("Refusing to replace an existing target fixture package")
    target_original_activity = None
    if args.suite == "mirror-floating-target":
        activities = adb(args.target, "shell", "dumpsys", "activity", "activities")
        resumed = re.search(r"(?:mResumedActivity:|topResumedActivity=).*? ([A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+)(?: |})", activities)
        if not resumed:
            parser.error("Cannot identify target Activity to restore")
        target_original_activity = resumed.group(1)
    receiver_installed = False
    created = copied = False
    tests_installed = False
    service=None
    original_audio = None
    def target_audio_command(action="status", percent=None):
        dex = adb(args.target, "shell", f"ls {directory}/state/platform/android-*.dex").strip()
        if not dex.startswith(directory + "/state/platform/") or "\n" in dex:
            raise RuntimeError("Cannot identify the owned audio bridge")
        user = int(adb(args.target, "shell", "am get-current-user").strip())
        extra = "" if percent is None else f" {percent}"
        output = adb(args.target, "shell", f"CLASSPATH={shlex.quote(dex)} app_process /system/bin ernest.airc.bridge.AudioBridge {action} {user}{extra}")
        return json.loads(output)
    def target_audio():
        snapshot = target_audio_command()
        if snapshot.get("stream") != "media" or snapshot.get("verified") is not True:
            raise RuntimeError("Cannot read verified target media volume and mute state")
        return snapshot["volumeIndex"], snapshot["muted"], snapshot["minVolumeIndex"], snapshot["maxVolumeIndex"]
    def other_audio_streams():
        dump = adb(args.target, "shell", "dumpsys audio")
        result = {}
        for stream in ("RING", "ALARM"):
            block = re.search(rf"- STREAM_{stream}:\n(.*?)(?=\n- STREAM_|\n\n)", dump, re.S)
            if not block:
                raise RuntimeError(f"Cannot read target {stream} stream")
            fields = {}
            for name in ("Muted", "Current", "Devices"):
                match = re.search(rf"^\s+{name}: (.*)$", block[1], re.M)
                if not match:
                    raise RuntimeError(f"Cannot read target {stream} {name}")
                fields[name] = match[1]
            result[stream] = fields
        return result
    def restore_target_audio():
        if original_audio is None:
            return
        index, muted, minimum, maximum = original_audio
        if target_audio() != original_audio:
            percent = int((index - minimum) * 100 / (maximum - minimum) + .5)
            target_audio_command("set_volume", percent)
            target_audio_command("mute" if muted else "unmute")
            if target_audio() != original_audio:
                raise RuntimeError("Target audio restoration failed")
        print(f"Restored TV audio: index={index}, muted={muted}", flush=True)
    try:
        if args.use_installed_phone:
            for package, apk in (("ernest.airc", app), ("ernest.airc.test", tests)):
                paths = adb(args.phone, "shell", "pm", "path", package).splitlines()
                base = next((line.removeprefix("package:") for line in paths if line.endswith("/base.apk")), None)
                if base is None:
                    raise RuntimeError(f"Required phone package is not installed: {package}")
                digest = adb(args.phone, "shell", f"sha256sum {shlex.quote(base)}").split()[0]
                if digest != hashlib.sha256(apk.read_bytes()).hexdigest():
                    raise RuntimeError(f"Installed phone APK differs from the current build: {package}")
        else:
            print(adb(args.phone, "install", "-r", str(app), timeout=120), end="", flush=True)
            print(adb(args.phone, "install", "-r", str(tests), timeout=120), end="", flush=True)
        tests_installed = True
        if not phone_only:
            adb(args.target, "shell", f"mkdir -m 700 {directory}"); created = True
            adb(args.target, "push", str(asset), binary); copied = True
            adb(args.target, "shell", f"chmod 700 {binary}")
            service = json.loads(target_shell(
                f"{binary} service start --state-dir {directory}/state --port 0 --no-mdns"))
            if not service.get("ready") or not service.get("running"):
                raise RuntimeError("Independent target service did not become ready")
            if args.suite == "remote-volume-target":
                original_audio = target_audio()
                original_other_audio = other_audio_streams()
                print(f"Original TV audio: {original_audio}; other streams={original_other_audio}", flush=True)
            if touch_selected:
                adb(args.target, "install", str(receiver_apk)); receiver_installed = True
                adb(args.target, "shell", "am", "start", "-W", "-n", f"{receiver_package}/{'.GamepadActivity' if root_target else '.ColorActivity' if args.suite == 'mirror-floating-target' else '.TouchActivity'}")
        command = ["shell", "am", "instrument", "-w", "-r", "-e", "class",
                   ",".join(item[0] for item in selected)]
        if service is not None:
            for prefix in ("file", "mirror"):
                command += ["-e", f"{prefix}TargetHost", args.host,
                            "-e", f"{prefix}TargetPort", str(service["port"])]
            command += ["-e", "ascrcpyTargetHost", args.host, "-e", "ascrcpyTargetPort", args.target.rsplit(":",1)[1] if ":" in args.target else "5555"]
        if args.preview_quality:
            command += ["-e", "livePreviewQuality", args.preview_quality]
        command += ["ernest.airc.test/androidx.test.runner.AndroidJUnitRunner"]
        output = adb(args.phone, *command, timeout=120 if args.suite == "mirror-floating-target" else 300)
        print(output, flush=True)
        count = sum(item[1] for item in selected)
        require_passed(output, count)
        if args.suite == "remote-volume-target":
            final_other_audio = other_audio_streams()
            if final_other_audio != original_other_audio:
                raise RuntimeError(f"Ringtone/alarm changed: before={original_other_audio}, after={final_other_audio}")
            print(f"Verified ringtone/alarm unchanged: {final_other_audio}", flush=True)
    finally:
        try:
            if copied:
                try:
                    restore_target_audio()
                finally:
                    target_shell(f"{binary} service stop --state-dir {directory}/state")
        finally:
            try:
                if created:
                    target_shell(f"rm -rf -- {directory}")
                    if adb(args.target, "shell", f"if [ -e {directory} ]; then echo remains; fi").strip():
                        raise RuntimeError("Owned target directory was not removed")
            finally:
                try:
                    try:
                        if receiver_installed:
                            adb(args.target, "uninstall", receiver_package)
                    finally:
                        if tests_installed:
                            if args.suite in ("mirror-floating-target", "remote-volume-target"):
                                adb(args.phone, "shell", "am", "force-stop", "ernest.airc")
                                recovery = adb(args.phone, "shell", "am", "instrument", "-w", "-r", "-e", "class",
                                    "ernest.airc.DeviceHistoryRecoveryTest", "ernest.airc.test/androidx.test.runner.AndroidJUnitRunner", timeout=60)
                                require_passed(recovery, 1)
                            adb(args.phone, "uninstall", "ernest.airc.test")
                finally:
                    try:
                        if target_original_activity:
                            adb(args.target, "shell", "am", "start", "-W", "-n", target_original_activity)
                    finally:
                        adb(args.phone, "shell", "am", "start", "-n", "ernest.airc/.MainActivity")


if __name__ == "__main__":
    main()
