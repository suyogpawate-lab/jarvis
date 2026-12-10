#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP="${ROOT}/android-app/app"
NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/ndk/26.3.11579264}"
TOOLCHAIN="${NDK_ROOT}/toolchains/llvm/prebuilt/linux-x86_64"
TARGET="aarch64-linux-android"

if [[ ! -x "${TOOLCHAIN}/bin/aarch64-linux-android29-clang" ]]; then
  echo "Android NDK 26.3.11579264 clang toolchain is missing." >&2
  exit 1
fi
command -v cargo >/dev/null || { echo "Rust Cargo is required to build Phonon." >&2; exit 1; }
rustup target add "${TARGET}"

export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="${TOOLCHAIN}/bin/aarch64-linux-android29-clang"
export CC_aarch64_linux_android="${TOOLCHAIN}/bin/aarch64-linux-android29-clang"
export CXX_aarch64_linux_android="${TOOLCHAIN}/bin/aarch64-linux-android29-clang++"
export AR_aarch64_linux_android="${TOOLCHAIN}/bin/llvm-ar"
export RANLIB_aarch64_linux_android="${TOOLCHAIN}/bin/llvm-ranlib"
export CFLAGS_aarch64_linux_android="-fPIC"
export CXXFLAGS_aarch64_linux_android="-fPIC"
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"
export CARGO_HTTP_TIMEOUT=180
export CARGO_NET_RETRY=4

MANIFEST="${ROOT}/voice/phonon_worker/Cargo.toml"
cargo build --release --target "${TARGET}" --manifest-path "${MANIFEST}"

DEST="${APP}/src/main/assets/phonon"
mkdir -p "${DEST}"
cp "${ROOT}/voice/phonon_worker/target/${TARGET}/release/jarvis-phonon-worker" "${DEST}/jarvis-phonon-worker"
chmod 0755 "${DEST}/jarvis-phonon-worker"

file "${DEST}/jarvis-phonon-worker"
readelf -h "${DEST}/jarvis-phonon-worker" | grep -q 'AArch64'
readelf -l "${DEST}/jarvis-phonon-worker" | grep -q '/system/bin/linker64'
echo "Phonon native ARM64 worker built and staged for the standalone APK."
