#!/usr/bin/env bash
# Builds the rclone binary that CloudMerge bundles for other clouds (OneDrive, Dropbox, MEGA,
# pCloud, FTP, SFTP, WebDAV).
#
# rclone publishes no Android builds, and Go programs built for Linux can't resolve DNS on Android,
# so it is built here from the official source release with the Android NDK (cgo resolver).
#
# Output:
#   <out>/jniLibs/arm64-v8a/librclone.so      (Android, 64-bit ARM)
#   <out>/jniLibs/armeabi-v7a/librclone.so    (Android, 32-bit ARM)
#   <out>/host/rclone                         (this machine; used by the unit tests)
# The ".so" name only makes Android extract it next to the app's native libraries, where it may
# be executed. It is the unmodified rclone program.
#
# Requirements: Go (any version that can download the toolchain rclone asks for), the Android NDK
# (ANDROID_NDK_HOME, or the newest one under $ANDROID_HOME/ndk), curl, sha256sum.
# Usage: tools/build-rclone.sh <out-dir> [android|host|all]
set -euo pipefail

RCLONE_VERSION="v1.76.0"
# SHA-256 of rclone-v1.76.0.tar.gz from https://downloads.rclone.org/v1.76.0/SHA256SUMS
RCLONE_SHA256="fa2b2e4ae56c4f1b91102285b736596e2a028be77cb2aaa5a0df53f3a7fc5902"
API=29

OUT="$(mkdir -p "${1:?usage: build-rclone.sh <out-dir> [android|host|all]}" && cd "$1" && pwd)"
WHAT="${2:-all}"
WORK="$OUT/work"
mkdir -p "$WORK"

SRC="$WORK/rclone-$RCLONE_VERSION"
if [ ! -d "$SRC" ]; then
  curl -fsSL --retry 4 -o "$WORK/src.tar.gz" "https://downloads.rclone.org/$RCLONE_VERSION/rclone-$RCLONE_VERSION.tar.gz"
  echo "$RCLONE_SHA256  $WORK/src.tar.gz" | sha256sum -c -
  tar -xzf "$WORK/src.tar.gz" -C "$WORK"
fi

export GOTOOLCHAIN=auto GOFLAGS=-trimpath
LDFLAGS="-s -w -X github.com/rclone/rclone/fs.Version=$RCLONE_VERSION"

build_android() { # goarch goarm clang-prefix abi
  local ndk="${ANDROID_NDK_HOME:-}"
  if [ -z "$ndk" ]; then ndk="$(ls -d "${ANDROID_HOME:-$HOME/android-sdk}"/ndk/* 2>/dev/null | sort -V | tail -1)"; fi
  [ -d "$ndk" ] || { echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2; exit 2; }
  local cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/$3${API}-clang"
  mkdir -p "$OUT/jniLibs/$4"
  (cd "$SRC" && CGO_ENABLED=1 GOOS=android GOARCH="$1" GOARM="$2" CC="$cc" \
     go build -tags noselfupdate -ldflags "$LDFLAGS" -o "$OUT/jniLibs/$4/librclone.so" .)
  echo "built $OUT/jniLibs/$4/librclone.so"
}

if [ "$WHAT" = android ] || [ "$WHAT" = all ]; then
  build_android arm64 "" aarch64-linux-android arm64-v8a
  build_android arm 7 armv7a-linux-androideabi armeabi-v7a
fi
if [ "$WHAT" = host ] || [ "$WHAT" = all ]; then
  mkdir -p "$OUT/host"
  (cd "$SRC" && CGO_ENABLED=0 go build -tags noselfupdate -ldflags "$LDFLAGS" -o "$OUT/host/rclone" .)
  echo "built $OUT/host/rclone"
fi
