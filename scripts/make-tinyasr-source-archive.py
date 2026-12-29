#!/usr/bin/env python3
"""Create a GPL corresponding-source tarball of the release commit including git submodules."""
import argparse
import io
from pathlib import Path
import subprocess
import tarfile


def run(args: list[str], cwd: Path | None = None) -> bytes:
    return subprocess.check_output(args, cwd=cwd)


def append_git_archive(tf: tarfile.TarFile, cwd: Path, prefix: str) -> None:
    raw = run(["git", "archive", "--format=tar", "HEAD"], cwd=cwd)
    with tarfile.open(fileobj=io.BytesIO(raw), mode="r:") as src:
        for member in src.getmembers():
            if member.name == ".git" or member.name.startswith(".git/"):
                continue
            member.name = f"{prefix}/{member.name}" if prefix else member.name
            extracted = src.extractfile(member) if member.isfile() else None
            tf.addfile(member, extracted)


def main() -> int:
    root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.parent.mkdir(parents=True, exist_ok=True)

    with tarfile.open(args.output, "w:gz", compresslevel=6) as tf:
        append_git_archive(tf, root, "")
        listing = run(["git", "ls-files", "-s"], cwd=root).decode("utf-8").splitlines()
        for line in listing:
            meta, path = line.split("\t", 1)
            mode = meta.split()[0]
            if mode != "160000":
                continue
            sub = root / path
            probe = subprocess.run(["git", "-C", str(sub), "rev-parse", "--show-toplevel"], capture_output=True, text=True)
            if probe.returncode != 0 or Path(probe.stdout.strip()).resolve() != sub.resolve():
                print(f"Skipping uninitialized submodule in archive: {path}")
                continue
            try:
                append_git_archive(tf, sub, path)
                print(f"Included submodule source: {path}")
            except Exception as e:  # noqa: BLE001
                raise SystemExit(f"failed to archive submodule {path}: {e}")
        note = (
            "Xime TinyASR fork corresponding source archive.\n"
            "This archive includes the main repository tree at the release commit and initialized git submodules.\n"
            "TinyASR native library source: https://github.com/dkaraush/tinyasr at commit recorded in tinyasr-upstream.json\n"
            "TinyASR model files source & SHA-256 pins: scripts/fetch-tinyasr-models.py\n"
            "Build workflow: .github/workflows/tinyasr-build.yml\n"
        ).encode("utf-8")
        info = tarfile.TarInfo("TINYASR-SOURCE-ARCHIVE-INFO.txt")
        info.size = len(note)
        tf.addfile(info, io.BytesIO(note))
    print(f"Wrote source archive: {args.output} ({args.output.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
