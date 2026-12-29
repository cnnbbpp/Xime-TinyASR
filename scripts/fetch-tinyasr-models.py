#!/usr/bin/env python3
"""Download pinned TinyASR Chinese model files and verify SHA-256 + exact size.

Files are pinned to a Hugging Face commit revision (not moving `main`) and checked
both as compressed .gz and uncompressed assets. Safe to re-run (idempotent).
"""
import argparse
import gzip
import hashlib
import os
from pathlib import Path
import shutil
import sys
import urllib.request

HF_REPO = "TelegramMessenger/TinyASR"
HF_REVISION = "fd84d0d9d53869464859e521b7e783ddae89f056"
DEFAULT_BASE_URLS = [
    f"https://huggingface.co/{HF_REPO}/resolve/{HF_REVISION}/models",
    f"https://hf-mirror.com/{HF_REPO}/resolve/{HF_REVISION}/models",
]

MODELS = [
    {
        "gz_name": "zh.tzf.gz",
        "raw_name": "zh.tzf",
        "gz_sha256": "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59",
        "raw_size": 49_852_403,
        "raw_sha256": "77e634e6b16298862169df056b9f279dc9d4fd13f982eccc4f690c86a35e1bdd",
    },
    {
        "gz_name": "silero_vad.onnx.gz",
        "raw_name": "silero_vad.onnx",
        "gz_sha256": "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
        "raw_size": 2_204_103,
        "raw_sha256": "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31",
    },
]


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def download_verified_gz(base_urls: list[str], spec: dict, cache_dir: Path) -> Path:
    cache_dir.mkdir(parents=True, exist_ok=True)
    cached = cache_dir / spec["gz_name"]
    if cached.is_file() and sha256_file(cached) == spec["gz_sha256"]:
        return cached

    last_err = None
    for base in base_urls:
        url = f"{base.rstrip('/')}/{spec['gz_name']}"
        part = cache_dir / f"{spec['gz_name']}.part"
        part.unlink(missing_ok=True)
        try:
            print(f"Downloading {url}", flush=True)
            req = urllib.request.Request(url, headers={"User-Agent": "Xime-TinyASR-CI/1.0"})
            with urllib.request.urlopen(req, timeout=90) as resp, part.open("wb") as out:
                shutil.copyfileobj(resp, out, length=1024 * 1024)
            if sha256_file(part) != spec["gz_sha256"]:
                raise RuntimeError(f"gz SHA-256 mismatch for {url}: {sha256_file(part)}")
            os.replace(part, cached)
            return cached
        except Exception as e:  # noqa: BLE001 - try next mirror
            last_err = e
            print(f"Source failed ({url}): {e}", file=sys.stderr, flush=True)
            part.unlink(missing_ok=True)
    raise RuntimeError(f"All model sources failed for {spec['gz_name']}: {last_err}")


def main() -> int:
    repo_root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser()
    parser.add_argument("--dest", type=Path, default=repo_root / "app/src/main/assets/tinyasr")
    parser.add_argument("--cache-dir", type=Path, default=repo_root / "build/tinyasr-models")
    args = parser.parse_args()

    env_urls = os.environ.get("TINYASR_MODEL_BASE_URLS", "").strip()
    base_urls = [u.strip() for u in env_urls.split(",") if u.strip()] or DEFAULT_BASE_URLS

    args.dest.mkdir(parents=True, exist_ok=True)
    (args.dest / "tinypar.tpar").unlink(missing_ok=True)

    for spec in MODELS:
        target = args.dest / spec["raw_name"]
        if target.is_file() and target.stat().st_size == spec["raw_size"] and sha256_file(target) == spec["raw_sha256"]:
            print(f"Already present and verified: {target}")
            continue

        gz_path = download_verified_gz(base_urls, spec, args.cache_dir)
        tmp = args.dest / f"{spec['raw_name']}.part"
        tmp.unlink(missing_ok=True)
        h = hashlib.sha256()
        total = 0
        with gzip.open(gz_path, "rb") as src, tmp.open("wb") as out:
            while True:
                chunk = src.read(1024 * 1024)
                if not chunk:
                    break
                h.update(chunk)
                total += len(chunk)
                out.write(chunk)
        if total != spec["raw_size"] or h.hexdigest() != spec["raw_sha256"]:
            tmp.unlink(missing_ok=True)
            raise RuntimeError(f"Uncompressed verification failed for {spec['raw_name']}: size={total}, sha={h.hexdigest()}")
        os.replace(tmp, target)
        print(f"Verified and installed: {target} ({total} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
