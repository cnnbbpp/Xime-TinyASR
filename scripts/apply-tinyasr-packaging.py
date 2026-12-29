#!/usr/bin/env python3
"""Apply packaging-only overrides to app/build.gradle.kts (never committed on branch).

CI mode keeps the official externalNativeBuild (full CMake build from source).
local-phone mode additionally disables CMake/ndkVersion for Termux phone builds
that use prebuilt jniLibs. Pass -PversionCode / -PversionName to Gradle (upstream
androidComponents already honors them).
"""
import argparse
from pathlib import Path
import re
import sys


def sub_once(text: str, pattern: str, repl: str, label: str, flags: int = 0) -> str:
    out, n = re.subn(pattern, repl, text, count=1, flags=flags)
    if n != 1:
        raise SystemExit(f"packaging patch failed: expected 1 occurrence of {label}, found {n}")
    return out


def main() -> int:
    repo_root = Path(__file__).resolve().parent.parent
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=["ci", "local-phone"], default="ci")
    parser.add_argument("--file", type=Path, default=repo_root / "app/build.gradle.kts")
    args = parser.parse_args()

    text = args.file.read_text(encoding="utf-8")
    text = sub_once(text, r'applicationId\s*=\s*"[^"]+"', 'applicationId = "com.kingzcheung.xime.tinyasr"', "applicationId")
    text = sub_once(
        text,
        r'abiFilters\s*\+=\s*listOf\([^)]*\)',
        'abiFilters += listOf("arm64-v8a")',
        "ndk abiFilters",
    )
    # AGP forbids non-empty ndk.abiFilters together with active splits.abi: keep abiFilters, disable abi splits.
    text = sub_once(text, r'isEnable\s*=\s*true', 'isEnable = false', "splits abi isEnable")
    text = sub_once(text, r'\?:\s*"universal"', '?: "arm64-v8a"', "single APK output suffix")

    if args.mode == "local-phone":
        text = sub_once(
            text,
            r'\n    // NDK 构建配置\n    externalNativeBuild \{.*?\n    \}\n',
            '\n    // 本地手机构建使用预编译 jniLibs，不在此跑 CMake\n',
            "externalNativeBuild block",
            flags=re.S,
        )
        text = sub_once(text, r'\n    ndkVersion = "[^"]+"', "", "ndkVersion")
        if "buildToolsVersion" not in text:
            text = sub_once(text, r'(compileSdkMinor\s*=\s*2\n)', r'\1    buildToolsVersion = "37.0.0"\n', "compileSdkMinor")

    args.file.write_text(text, encoding="utf-8")
    print(f"Applied {args.mode} packaging overrides to {args.file}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
