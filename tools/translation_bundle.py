"""Stage the local SCSP translation checkout as part of MaaFwApp."""

import hashlib
import io
import json
import re
import shutil
import subprocess
import urllib.request
import zipfile
from pathlib import Path


INTEGRATION = Path(__file__).resolve().parents[1] / "android-integration"
# MaaFramework v5.15.0 ships ONNX Runtime 1.29.0. JNI links its versioned ELF symbols.
ORT_VERSION = "1.29.0"
ORT_URL = (
    "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/"
    f"onnxruntime-android/{ORT_VERSION}/onnxruntime-android-{ORT_VERSION}.aar"
)
ORT_SHA256 = "e97540ca78fe36f6fe2013f82843414fb843b6c7681fb04644cba5e1406662dd"
MODELS = ("ch_det.onnx", "japan_rec.onnx", "japan_dict.txt")


def frontend_patch_applied(frontend: Path, name: str) -> bool:
    command = ["git", "-C", str(frontend), "apply"]
    patch = str(INTEGRATION / name)
    reverse_check = subprocess.run([*command, "--check", "--reverse", patch], capture_output=True)
    return reverse_check.returncode == 0


def apply_frontend_patch(frontend: Path, name: str) -> None:
    if not frontend_patch_applied(frontend, name):
        subprocess.run(["git", "-C", str(frontend), "apply", str(INTEGRATION / name)], check=True)


def stage_onnx(destination: Path) -> None:
    cached = destination.with_name(f"onnxruntime-android-{ORT_VERSION}-original.aar")
    if cached.is_file():
        content = cached.read_bytes()
    else:
        with urllib.request.urlopen(ORT_URL, timeout=90) as response:
            content = response.read()
    if hashlib.sha256(content).hexdigest() != ORT_SHA256:
        raise ValueError(f"ONNX Runtime Android {ORT_VERSION} archive failed SHA-256 verification")
    if not cached.is_file():
        cached.write_bytes(content)

    # Keep MaaFramework's existing ONNX core and add the compatible Java/JNI bindings.
    filtered = io.BytesIO()
    with zipfile.ZipFile(io.BytesIO(content)) as original, zipfile.ZipFile(filtered, "w") as binding:
        for entry in original.infolist():
            if entry.filename.startswith("jni/") and entry.filename.endswith("/libonnxruntime.so"):
                continue
            binding.writestr(entry, original.read(entry))
    if not destination.is_file() or destination.read_bytes() != filtered.getvalue():
        destination.write_bytes(filtered.getvalue())


ASSET_APK = "https://github.com/Anorakz/scsp_mobile_maa/releases/download/v1.0.172/SCSP-MAA.apk"
ASSET_HASH = "124e7183af7ccd308bdd126b077c555b2576e7c29b9fbdb85ee1812a5a4732a5"


def bundled_data(assets: Path) -> None:
    # Only read the seven runtime data files. Never execute code from the downloaded APK.
    cache = INTEGRATION.parent / ".cache/translation-v172.apk"
    cache.parent.mkdir(exist_ok=True)
    if not cache.exists():
        with urllib.request.urlopen(ASSET_APK, timeout=120) as response, cache.with_suffix(".part").open("wb") as out:
            shutil.copyfileobj(response, out)
        cache.with_suffix(".part").replace(cache)
    digest = hashlib.sha256()
    with cache.open("rb") as package:
        for block in iter(lambda: package.read(1024 * 1024), b""):
            digest.update(block)
    if digest.hexdigest() != ASSET_HASH:
        cache.unlink()
        raise ValueError("Unexpected translation data APK digest")
    with zipfile.ZipFile(cache) as package:
        for name in (*MODELS, "chapter.json", "corpus_sources.json", "corpus.sqlite3", "templates.json"):
            with package.open("assets/" + name) as src, (assets / name).open("wb") as dst:
                shutil.copyfileobj(src, dst)


def stage_translation(frontend: Path, source: Path | None = None) -> None:
    java = source / "android/src" if source else INTEGRATION / "translation-src"
    if not (java / "dev/scsp/subtitles/CaptureService.java").is_file():
        raise SystemExit(f"SCSP translation sources were not found in {java}.")

    staging = frontend / "app/scsp-translation"
    shutil.copytree(java, staging / "src", dirs_exist_ok=True)
    subprocess.run([
        "git", "-C", str(frontend), "apply", "--directory=app/scsp-translation",
        str(INTEGRATION / "plugin.patch"),
    ], check=True)
    shutil.copytree(INTEGRATION / "src", staging / "kotlin", dirs_exist_ok=True)
    shutil.copytree(INTEGRATION / "res", staging / "res", dirs_exist_ok=True)
    assets = staging / "assets"
    assets.mkdir(exist_ok=True)
    root = INTEGRATION.parent
    shutil.copytree(root / "licenses", assets / "licenses", dirs_exist_ok=True)
    shutil.copyfile(root / "LICENSE", assets / "licenses/AGPL-3.0.txt")
    shutil.copyfile(root / "NOTICE.md", assets / "licenses/NOTICE.md")
    if source is None:
        bundled_data(assets)
    else:
        shutil.copytree(source / "android/assets", assets, dirs_exist_ok=True)
        for name in MODELS:
            shutil.copyfile(source / "models" / name, assets / name)

        pairs = json.loads((source / "localify_pairs.json").read_text(encoding="utf-8"))
        pairs.update(json.loads((source / "extra_pairs.json").read_text(encoding="utf-8"))["pairs"])
        slots = re.compile(r"\{\d+(?::[^{}]+)?\}")
        templates = [(jp, zh) for jp, zh in pairs.items() if slots.search(jp) and zh.strip()]
        (assets / "templates.json").write_text(json.dumps(templates, ensure_ascii=False), encoding="utf-8")
    stage_onnx(staging / "onnxruntime.aar")
    (staging / "res/drawable-nodpi/madoka_higuchi.png").unlink(missing_ok=True)
    if not frontend_patch_applied(frontend, "github-chibi.patch") and not frontend_patch_applied(frontend, "prism.patch"):
        apply_frontend_patch(frontend, "frontend.patch")
        apply_frontend_patch(frontend, "prism.patch")
    apply_frontend_patch(frontend, "github-chibi.patch")
    apply_frontend_patch(frontend, "foreground-border.patch")
    # Check the newest binder changes before their predecessors, which share the same hunks.
    if not frontend_patch_applied(frontend, "manual-live-event.patch"):
        if not frontend_patch_applied(frontend, "manual-live-batch.patch"):
            if not frontend_patch_applied(frontend, "manual-live-review.patch"):
                apply_frontend_patch(frontend, "manual-live.patch")
                apply_frontend_patch(frontend, "manual-live-review.patch")
            apply_frontend_patch(frontend, "manual-live-batch.patch")
        apply_frontend_patch(frontend, "manual-live-event.patch")
    apply_frontend_patch(frontend, "normal-task-ownership.patch")
    apply_frontend_patch(frontend, "foreground-controller.patch")
    apply_frontend_patch(frontend, "display-restore.patch")
    apply_frontend_patch(frontend, "resource-update.patch")
