#!/usr/bin/env bash
# Build the opt-in arm64 debug library. Regular builds need neither Rust nor the NDK.
set -euo pipefail
cd "$(dirname "$0")/../native/editor-search"
if [[ -z "${CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER:-}" ]]; then
    : "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to an installed Android NDK}"
    case "$(uname -s)" in
        Linux) host=linux-x86_64 ;;
        Darwin) host=darwin-x86_64 ;;
        *) echo 'Set CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER for this host' >&2; exit 1 ;;
    esac
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android26-clang"
fi
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 ${CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS:-}"
cargo build --locked --release --target aarch64-linux-android --target-dir target
mkdir -p "$1/arm64-v8a"
cp target/aarch64-linux-android/release/libdroidx_search.so "$1/arm64-v8a/"
