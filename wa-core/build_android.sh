#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
JNI_LIBS="$ROOT_DIR/app/src/main/jniLibs"

GO_BIN="${GO_BIN:-/home/eli/go/pkg/mod/golang.org/toolchain@v0.0.1-go1.26.12.linux-amd64/bin/go}"
NDK_DIR="${NDK_DIR:-/home/eli/Android/Sdk/ndk/26.1.10909125}"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"
API=30

cd "$SCRIPT_DIR"

build_abi() {
    local abi="$1"
    local goarch="$2"
    local goarm="$3"
    local cc="$4"
    local out_dir="$JNI_LIBS/$abi"
    mkdir -p "$out_dir"
    echo "==> Building $abi ($goarch)..."
    local env_args=(
        "CGO_ENABLED=1"
        "GOOS=android"
        "GOARCH=$goarch"
        "CC=$TOOLCHAIN/$cc"
        "CGO_LDFLAGS=-Wl,-z,max-page-size=16384"
    )
    if [[ -n "$goarm" ]]; then
        env_args+=("GOARM=$goarm")
    fi
    env "${env_args[@]}" "$GO_BIN" build -buildmode=c-shared -trimpath -ldflags="-s -w" -o "$out_dir/libwacore.so" .
    rm -f "$out_dir/libwacore.h"
}

build_abi "arm64-v8a"   "arm64" ""  "aarch64-linux-android${API}-clang"
build_abi "armeabi-v7a" "arm"   "7" "armv7a-linux-androideabi${API}-clang"
build_abi "x86_64"      "amd64" ""  "x86_64-linux-android${API}-clang"

echo "Done! Rebuilt libwacore.so for arm64-v8a, armeabi-v7a, and x86_64."
