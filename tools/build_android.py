"""Build the SCSP Android APK against the pinned MaaFwApp checkout."""

import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

if __package__:
    from .sign_release import sign
    from .translation_bundle import stage_translation
else:
    from sign_release import sign
    from translation_bundle import stage_translation

ROOT = Path(__file__).resolve().parents[1]
ANDROID = ROOT / "android"
UPSTREAM = "https://github.com/Aliothmoon/MaaFwApp.git"
REVISION = "1736e50deef562dc7bc0addf7c232a64897b55ac"
MAAFW_TAG = "v5.15.0"
AGENT_CORE_TAG = "3.13.15-maafw5.15.0"
VERSION_CODE = 173


def prepare_frontend(translation_source: Path | None = None) -> None:
    if not ANDROID.exists():
        subprocess.run(["git", "init", str(ANDROID)], check=True)
    head = subprocess.run(["git", "rev-parse", "--verify", "HEAD"], cwd=ANDROID, capture_output=True, text=True)
    if head.returncode:
        subprocess.run(["git", "-C", str(ANDROID), "fetch", "--depth", "1", UPSTREAM, REVISION], check=True)
        subprocess.run(["git", "-C", str(ANDROID), "checkout", "--detach", "FETCH_HEAD"], check=True)
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ANDROID, text=True).strip()
    if revision != REVISION:
        raise SystemExit(f"android/ is at {revision}. This build requires MaaFwApp {REVISION}.")

    # One custom action can drain 1,000 ST across repeated rounds. The agent applies
    # a timeout to each stage so a stalled round can still end promptly.
    runner = ANDROID / "app/src/main/java/com/aliothmoon/maafw/remote/MaaRunner.kt"
    source = runner.read_bytes()
    patched, count = re.subn(
        rb"const val AGENT_REQUEST_TIMEOUT_MILLIS = (?:10|50|18 \* 60) \* 60_000L",
        b"const val AGENT_REQUEST_TIMEOUT_MILLIS = 18 * 60 * 60_000L", source,
    )
    if count != 1:
        raise SystemExit(f"Unexpected agent timeout in {runner}")
    if patched != source:
        runner.write_bytes(patched)

    # SCSP docks controls to the active display. Allow foreground operation
    # without forcing a system-wide resolution change.
    gateway = ANDROID / "app/src/main/java/com/aliothmoon/maafw/privileged/DisplaySizeGateway.kt"
    source = gateway.read_bytes()
    aspect = b"(minOf(width, height) > 0 && maxOf(width, height) * 9 <= 32 * minOf(width, height))"
    patched = source.replace(b"ScreenSize.isAspect16x9(width, height)", aspect)
    patched = patched.replace(
        b"(minOf(width, height) > 0 && maxOf(width, height) <= 2.6 * minOf(width, height))", aspect,
    )
    patched = patched.replace(b"is not 16:9", b"has unsupported aspect ratio")
    if aspect not in patched:
        raise SystemExit(f"Unexpected foreground check in {gateway}")
    if patched != source:
        gateway.write_bytes(patched)

    # Set the scale on the native controller before connecting. AgentServer
    # versions may not relay option changes from the Python client.
    api = gateway.parent.parent / "maa/MaaFrameworkLibrary.kt"
    if b"fun MaaControllerSetOption(" not in api.read_bytes():
        api.write_bytes(api.read_bytes().replace(
            b"    fun MaaControllerDestroy(",
            b"    fun MaaControllerSetOption(ctrl: Pointer?, key: Int, value: Pointer?, size: Long): Byte\n"
            b"    fun MaaControllerDestroy("))
    source = runner.read_bytes()
    anchor = b"            lib.MaaControllerAddSink(ctrl, eventSink, null)"
    if b"lib.MaaControllerSetOption(ctrl" not in source:
        if anchor not in source:
            raise SystemExit("Unexpected native controller setup")
        runner.write_bytes(source.replace(anchor, anchor + b"""\n            if (payload.displayMode == DisplayMode.PRIMARY) {
                PrimaryDisplayManager.getCaptureSize()?.let { (w, h) ->
                    // MaaCtrlOption ScreenshotTargetLongSide = 1, ShortSide = 2
                    val tablet = maxOf(w, h) * 9 < minOf(w, h) * 16
                    val size = Memory(4L)
                    size.setInt(0L, if (tablet) 1280 else 720)
                    lib.MaaControllerSetOption(ctrl, if (tablet) 1 else 2, size, 4L)
                }
            }
""".rstrip()))
    for folder, hint, required in (
        ("values", "日常任务自动适配横屏。手动打歌建议使用 16:9。修改前自动保存当前分辨率，重置时恢复此前的设置。",
         "无法识别屏幕尺寸或屏幕比例超出支持范围"),
        ("values-en", "Daily tasks adapt to landscape screens. Use 16:9 for manual Live. Reset restores the screen size saved before the change.",
         "Screen size unavailable or aspect ratio unsupported"),
    ):
        strings = ANDROID / "app/src/main/res" / folder / "strings.xml"
        raw = strings.read_bytes()
        restored = "已恢复修改前的分辨率" if folder == "values" else "Previous resolution restored"
        for key, label in (("hint", hint), ("required", required), ("cleared", restored)):
            tag = f'<string name="foreground_resolution_{key}">'.encode()
            raw = re.sub(tag + b"[^<]+", tag + label.encode(), raw)
        if raw != strings.read_bytes():
            strings.write_bytes(raw)

    # The pinned shallow checkout always reports one commit. Increase this for resource updates.
    convention = ANDROID / (
        "build-logic/convention/src/main/kotlin/com/aliothmoon/maafw/gradle/AndroidApplicationConventionPlugin.kt"
    )
    source = convention.read_bytes()
    patched, count = re.subn(
        rb"versionCode = (?:gitVersionCode\(\)|[0-9]+)", f"versionCode = {VERSION_CODE}".encode(), source,
    )
    if count != 1:
        raise SystemExit(f"Unexpected Android version code in {convention}")
    if patched != source:
        convention.write_bytes(patched)
    if translation_source is None and os.environ.get("SCSP_TRANSLATION_SOURCE"):
        translation_source = Path(os.environ["SCSP_TRANSLATION_SOURCE"])
    stage_translation(ANDROID, translation_source.resolve() if translation_source else None)


def build(sdk: Path, gradle_path: Path | None = None, translation_source: Path | None = None,
          *, release: bool = False) -> Path:
    if release and not all(os.getenv(key) for key in ("KEYSTORE_PATH", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")):
        raise SystemExit("Release builds require KEYSTORE_PATH, KEYSTORE_PASSWORD, KEY_ALIAS and KEY_PASSWORD.")
    sdk = sdk.resolve()
    if not any((sdk / "platforms" / platform / "android.jar").is_file() for platform in ("android-37", "android-37.0")):
        raise SystemExit(f"Android SDK Platform 37 was not found in {sdk}")
    prepare_frontend(translation_source)
    subprocess.run([sys.executable, "scripts/setup_maa_framework.py", "--tag", MAAFW_TAG], cwd=ANDROID, check=True)
    subprocess.run([
        sys.executable, "scripts/build_agent_bundle.py",
        "--out", str(ROOT / ".cache/agent-dist"), "--core-tag", AGENT_CORE_TAG,
        "--abi", "arm64-v8a", "--abi", "x86_64",
    ], cwd=ANDROID, check=True)

    env = os.environ.copy()
    env.update(BUILD_VERSION_NAME=f"1.0.{VERSION_CODE}", ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk), PI_PROFILE=str(ROOT / "pi-profile.yaml"))
    gradle = str(gradle_path.resolve()) if gradle_path else ("gradlew.bat" if sys.platform == "win32" else "./gradlew")
    command = ["cmd.exe", "/d", "/c", gradle] if sys.platform == "win32" and gradle.lower().endswith(".bat") else [gradle]
    # Gradle produces an unsigned APK. Only the isolated signing step needs the credentials.
    for secret in ("KEYSTORE_PATH", "KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD",
                   "OLD_KEYSTORE_PATH", "OLD_KEY_ALIAS", "OLD_STORE_PASSWORD", "OLD_KEY_PASSWORD"):
        env.pop(secret, None)
    variant = "release" if release else "debug"
    subprocess.run([*command, f":app:assemble{variant.title()}"], cwd=ANDROID, env=env, check=True)

    apk = ANDROID / f"app/build/outputs/apk/{variant}/app-{variant}.apk"
    target = ROOT / "dist" / ("SCSP-MAA.apk" if release else "SCSP-MAA-debug.apk")
    target.parent.mkdir(exist_ok=True)
    if release:
        unsigned = apk.with_name("app-release-unsigned.apk")
        sign(unsigned, sdk, target, rotate=bool(os.environ.get("SIGNING_LINEAGE")))
    else:
        shutil.copyfile(apk, target)
    return target


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"))
    parser.add_argument("--gradle", type=Path, help="Use an installed Gradle 9.4.1 executable")
    parser.add_argument("--translation-source", type=Path, help="Path to the scsp_mobile_tr checkout")
    parser.add_argument("--release", action="store_true", help="Build a signed release APK and export its PI archive")
    args = parser.parse_args()
    if args.sdk is None:
        parser.error("set ANDROID_HOME or provide --sdk")
    print(build(args.sdk, args.gradle, args.translation_source, release=args.release))
