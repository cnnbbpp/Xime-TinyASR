#!/usr/bin/env bash
# Build TinyASR Rust staticlib + JNI bridge for Android arm64 using the standard NDK toolchain.
# Runs on x86_64 GitHub Actions runners (CI) and prints linked shared-library deps at the end.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONF="$ROOT/tinyasr-upstream.json"
TINYASR_REPO="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["tinyasr_repo"])' "$CONF")"
TINYASR_COMMIT="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["tinyasr_commit"])' "$CONF")"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Library/Android/sdk}}"
NDK="${ANDROID_NDK_HOME:-$SDK/ndk/29.0.14206865}"
NDK_BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CLANG="$NDK_BIN/aarch64-linux-android28-clang"
STRIP="$NDK_BIN/llvm-strip"
NM="$NDK_BIN/llvm-nm"
READELF="$NDK_BIN/llvm-readelf"

for tool in "$CLANG" "$STRIP" "$NM" "$READELF"; do
  if [ ! -x "$tool" ]; then
    echo "NDK tool not found: $tool (set ANDROID_NDK_HOME to NDK 29.0.14206865)" >&2
    exit 1
  fi
done

WORK="${TINYASR_WORK_DIR:-$ROOT/build/tinyasr}"
SRC="$WORK/src"
mkdir -p "$WORK" "$ROOT/app/src/main/jniLibs/arm64-v8a"

if [ ! -d "$SRC/.git" ]; then
  git clone --no-checkout "https://github.com/${TINYASR_REPO}.git" "$SRC"
fi
git -C "$SRC" fetch --depth=1 origin "$TINYASR_COMMIT"
git -C "$SRC" checkout --detach "$TINYASR_COMMIT"

# Deterministic Cargo.lock tracked by this fork (tinyasr is std-only).
cp "$ROOT/scripts/tinyasr/Cargo.lock" "$SRC/Cargo.lock"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CLANG"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_AR="$NDK_BIN/llvm-ar"

# Repo root has rust-toolchain.toml (pins another version for P2P); bypass it explicitly.
rustup target add aarch64-linux-android --toolchain 1.101.0
cargo +1.101.0 build --release --locked --target aarch64-linux-android --features c-api \
  --manifest-path "$SRC/Cargo.toml" --target-dir "$WORK/target"

STATIC_LIB="$WORK/target/aarch64-linux-android/release/libtinyasr.a"
OUT_SO="$ROOT/app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so"
JAVAC="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}/bin/javac"
JAVA_INC="$(cd "$(dirname "$JAVAC")/.." && pwd)/include"
if [ ! -f "$JAVA_INC/jni.h" ]; then
  echo "JNI headers not found at $JAVA_INC" >&2
  exit 1
fi

"$CLANG" --target=aarch64-linux-android28 -O2 -fPIC -shared \
  -I "$ROOT/app/src/main/jni/tinyasr" \
  -I "$JAVA_INC" -I "$JAVA_INC/linux" \
  "$ROOT/app/src/main/jni/tinyasr/tinyasr_jni.c" \
  "$STATIC_LIB" \
  -o "$OUT_SO" \
  -llog -lm -ldl

"$STRIP" --strip-unneeded "$OUT_SO"
chmod 0644 "$OUT_SO"

"$NM" -D --defined-only "$OUT_SO" | grep 'Java_com_kingzcheung_xime_speech_TinyAsrNative_nativeCreate'
"$NM" -D --defined-only "$OUT_SO" | grep 'Java_com_kingzcheung_xime_speech_TinyAsrNative_nativeRelease'
"$READELF" -d "$OUT_SO" | grep NEEDED || true
echo "Built $OUT_SO"
