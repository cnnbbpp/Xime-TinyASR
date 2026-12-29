#!/usr/bin/env python3
"""Verify TinyASR APK signature, ABI set, model assets, and package metadata; stage for release."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

EXPECTED_MODELS = {
    "assets/tinyasr/zh.tzf": (49_852_403, "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd"),
    "assets/tinyasr/silero_vad.onnx": (2_204_103, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"),
}
REQUIRED_LIBS = [
    "lib/arm64-v8a/libtinyasr_jni.so",
    "lib/arm64-v8a/librime_jni.so",
    "lib/arm64-v8a/libasr_jni.so",
    "lib/arm64-v8a/libmnn_jni.so",
    "lib/arm64-v8a/libquickjs.so",
]


def sha256_stream(data) -> str:
    h = hashlib.sha256()
    for chunk in iter(lambda: data.read(1024 * 1024), b""):
        h.update(chunk)
    return h.hexdigest()


def sha256_file(path: Path) -> str:
    with path.open("rb") as f:
        return sha256_stream(f)


def find_tool(env_name: str, pattern: str) -> str:
    if os.environ.get(env_name):
        return os.environ[env_name]
    android_home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/opt/android-sdk"
    candidates = sorted(Path(android_home).glob(pattern))
    if not candidates:
        raise SystemExit(f"tool not found: set {env_name} or install {pattern} under {android_home}")
    return str(candidates[-1])


def main() -> int:
    root = Path(__file__).resolve().parent.parent
    conf = json.loads((root / "tinyasr-upstream.json").read_text(encoding="utf-8"))
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--dest-dir", type=Path, required=True)
    args = parser.parse_args()

    apk = args.apk
    if apk is None:
        matches = sorted((root / "app/build/outputs/apk/release").glob(f"*-{args.version_name}-arm64-v8a.apk"))
        if not matches:
            matches = sorted((root / "app/build/outputs/apk/release").glob("*arm64-v8a.apk"))
        if len(matches) != 1:
            raise SystemExit(f"expected exactly 1 arm64 APK, found: {matches}")
        apk = matches[0]
    if not apk.is_file():
        raise SystemExit(f"APK not found: {apk}")

    apksigner = find_tool("APKSIGNER", "build-tools/*/apksigner")
    sig_out = subprocess.run([apksigner, "verify", "--verbose", "--print-certs", str(apk)], capture_output=True, text=True, check=True).stdout
    print(sig_out)
    cert_match = re.search(r"certificate SHA-256 digest:\s*([0-9a-fA-F:]+)", sig_out)
    if not cert_match:
        raise SystemExit("certificate SHA-256 digest not found in apksigner output")
    cert_sha = cert_match.group(1).replace(":", "").lower()
    expected_cert = conf["expected_cert_sha256"].lower()
    if cert_sha != expected_cert:
        raise SystemExit(f"signature certificate mismatch: got {cert_sha}, expected {expected_cert}")

    aapt2 = find_tool("AAPT2", "build-tools/*/aapt2")
    badging = subprocess.run([aapt2, "dump", "badging", str(apk)], capture_output=True, text=True)
    if badging.returncode != 0:
        raise SystemExit(f"aapt2 dump badging failed: {badging.stderr}")
    first = badging.stdout.splitlines()[0] if badging.stdout else ""
    print(first)
    expected_pkg = conf["application_id"]
    if f"name='{expected_pkg}'" not in first:
        raise SystemExit(f"unexpected package name in badging: {first}")
    vc_match = re.search(r"versionCode='(\d+)'", first)
    vn_match = re.search(r"versionName='([^']+)'", first)
    if not vc_match or not vn_match or int(vc_match.group(1)) <= conf["min_version_code_floor"]:
        raise SystemExit(f"versionCode/versionName invalid in badging: {first}")

    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        for lib in REQUIRED_LIBS:
            if lib not in names:
                raise SystemExit(f"missing native library in APK: {lib}")
        bad_abis = [n for n in names if re.match(r"^lib/(armeabi-v7a|x86|x86_64)/", n)]
        if bad_abis:
            raise SystemExit(f"unexpected non-arm64 native libs in APK: {bad_abis[:5]}")
        for path, (size, sha) in EXPECTED_MODELS.items():
            info = z.getinfo(path) if path in names else None
            if info is None or info.file_size != size:
                raise SystemExit(f"missing or wrong-sized model asset: {path}")
            with z.open(path) as f:
                got = sha256_stream(f)
            if got != sha:
                raise SystemExit(f"model SHA-256 mismatch in APK: {path}")
        if any("tinypar" in n for n in names):
            raise SystemExit("unexpected tinypar asset packaged")

    args.dest_dir.mkdir(parents=True, exist_ok=True)
    final_name = f"Xime-TinyASR-{vn_match.group(1)}-arm64-v8a.apk"
    final_apk = args.dest_dir / final_name
    shutil.copy2(apk, final_apk)
    sha = sha256_file(final_apk)
    (args.dest_dir / "SHA256SUMS.txt").write_text(f"{sha}  {final_name}\n", encoding="utf-8")
    print(f"Verified and staged: {final_apk} (versionCode={vc_match.group(1)}, sha256={sha})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
