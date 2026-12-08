#!/usr/bin/env bash
set -euo pipefail

# Pinned, checksum-verified Cactus 4.0.0 Android ARM64 runtime and Mirage model.
CACTUS_REV="1a028f5a3972b67dd8d8752f882113d475e7ec4c"
MIRAGE_REV="76c1e9e53381aca8fc3843c636216c96ff220122"
LIB_SHA256="4f75e975f6a859979a2715a89fdbc0fc32742cde001f8674598cf89017d39fdf"
MODEL_SHA256="4249a0f7515272ff76b9414bec17d7e7daf84b15b66c7fb4f17fce1e66f9f237"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
APP="${ROOT}/android-app/app"
ASSETS="${APP}/src/main/assets/mirage"
NDK="${ANDROID_NDK_HOME:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}/ndk/26.3.11579264}"
if [[ ! -d "${NDK}/toolchains/llvm" ]]; then
  echo "Android NDK 26.3.11579264 not found: ${NDK}" >&2
  exit 1
fi
HOST_TAG="linux-x86_64"
CXX="${NDK}/toolchains/llvm/prebuilt/${HOST_TAG}/bin/aarch64-linux-android29-clang++"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
mkdir -p "${ASSETS}"

LIB_URL="https://huggingface.co/Cactus-Compute/cactus/resolve/${CACTUS_REV}/releases/4.0.0/android-arm64/libcactus.a"
HEADER_URL="https://huggingface.co/Cactus-Compute/cactus/resolve/${CACTUS_REV}/releases/4.0.0/android-arm64/cactus.h"
MODEL_URL="https://huggingface.co/Cactus-Compute/mirage/resolve/${MIRAGE_REV}/mirage.cact"

curl --fail --location --silent --show-error --retry 3 --output "${WORK}/libcactus.a" "${LIB_URL}"
echo "${LIB_SHA256}  ${WORK}/libcactus.a" | sha256sum --check -
curl --fail --location --silent --show-error --retry 3 --output "${WORK}/cactus.h" "${HEADER_URL}"
curl --fail --location --silent --show-error --retry 3 --output "${ASSETS}/mirage.cact" "${MODEL_URL}"
echo "${MODEL_SHA256}  ${ASSETS}/mirage.cact" | sha256sum --check -

"${CXX}" \
  -std=c++17 -O2 -fPIE -fexceptions -frtti \
  -I"${WORK}" \
  "${APP}/src/main/cpp/mirage_worker.cpp" \
  "${WORK}/libcactus.a" \
  -Wl,--no-undefined -Wl,-z,relro -Wl,-z,now \
  -landroid -llog -ldl -lm -latomic -pthread \
  -o "${ASSETS}/mirage_worker"

chmod 0755 "${ASSETS}/mirage_worker"
file "${ASSETS}/mirage_worker"
readelf -h "${ASSETS}/mirage_worker" | grep -q 'AArch64'
readelf -l "${ASSETS}/mirage_worker" | grep -q '/system/bin/linker64'
readelf -d "${ASSETS}/mirage_worker" | grep -q 'libc++_shared.so'
test -s "${ASSETS}/mirage.cact"
echo "Mirage Android ARM64 worker and pinned model are ready."
