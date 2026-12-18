"""Sign and validate the SCSP release before copying it to dist/."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def sign(apk: Path, sdk: Path, target: Path, *, rotate: bool = False):
    tools = sdk / "build-tools" / "36.0.0"
    signer = tools / "lib/apksigner.jar"
    command = ["java", "-jar", str(signer)]
    args = ["sign"]
    if rotate:
        args += ["--ks", os.environ["OLD_KEYSTORE_PATH"], "--ks-key-alias", os.environ["OLD_KEY_ALIAS"],
                 "--ks-pass", "env:OLD_STORE_PASSWORD", "--key-pass", "env:OLD_KEY_PASSWORD",
                 "--next-signer"]
    args += ["--ks", os.environ["KEYSTORE_PATH"], "--ks-key-alias", os.environ["KEY_ALIAS"],
             "--ks-pass", "env:KEYSTORE_PASSWORD", "--key-pass", "env:KEY_PASSWORD"]
    if rotate:
        args += ["--lineage", os.environ["SIGNING_LINEAGE"], "--rotation-min-sdk-version", "28"]
    for version in (1, 2, 3, 4):
        args += [f"--v{version}-signing-enabled", "true" if version <= 3 else "false"]
    target.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target.parent) as tmp:
        output = Path(tmp) / "signed.apk"
        subprocess.run([*command, *args, "--out", str(output), str(apk)], check=True)
        for api in (23, 27, 28, 32, 33, 36):
            report = subprocess.check_output([*command, "verify", "--verbose", "--print-certs",
                                              "--min-sdk-version", str(api), "--max-sdk-version", str(api),
                                              str(output)], text=True)
            for line in report.splitlines():
                if "scheme" in line and line.endswith(": true") or "certificate SHA-256" in line:
                    print(api, line)
            if api >= 28 and "CN=Android Debug" in report:
                raise ValueError("Debug certificate on a supported Android version")
        with zipfile.ZipFile(output) as archive:
            for name in ("AGPL-3.0.txt", "GPL-3.0.txt", "LGPL-3.0.txt", "NOTICE.md"):
                if not archive.read("assets/licenses/" + name):
                    raise ValueError(name)
            pi = archive.read("assets/pi.zip")
        output.replace(target)
        (target.parent / "SCSP-MAA-resources.zip").write_bytes(pi)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sdk", type=Path, required=True)
    parser.add_argument("--rotate", action="store_true")
    parser.add_argument("--apk", type=Path, default=ROOT / "android/app/build/outputs/apk/release/app-release-unsigned.apk")
    parser.add_argument("--out", type=Path, default=ROOT / "dist/SCSP-MAA.apk")
    options = parser.parse_args()
    sign(options.apk, options.sdk, options.out, rotate=options.rotate)
