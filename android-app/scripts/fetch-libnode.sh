#!/usr/bin/env bash
set -euo pipefail

# Node.js 24.20.0 LTS mobile build. The pinned checksum prevents a silent
# runtime substitution in the Android APK build.
VERSION="24.20.0-0"
ARCHIVE="nodejs-mobile-android-${VERSION}.zip"
URL="https://github.com/digidem/nodejs-mobile/releases/download/v${VERSION}/${ARCHIVE}"
SHA256="f5ffbaf4f2679fa9180b0758c637c2f8fc8828300f95129badf213a028fb37bb"

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${APP_DIR}/app/libnode"

if [[ -f "${DEST}/VERSION" ]] && [[ "$(cat "${DEST}/VERSION")" == "${VERSION}" ]]; then
  echo "libnode ${VERSION} already installed"
  exit 0
fi

WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
curl --fail --location --silent --show-error --retry 3 --output "${WORK}/${ARCHIVE}" "${URL}"
echo "${SHA256}  ${WORK}/${ARCHIVE}" | sha256sum --check -

mkdir -p "${WORK}/extract"
unzip -q "${WORK}/${ARCHIVE}" "bin/arm64-v8a/libnode.so" "include/node/*" -d "${WORK}/extract"

rm -rf "${DEST}"
mkdir -p "${DEST}/bin/arm64-v8a" "${DEST}/include"
cp "${WORK}/extract/bin/arm64-v8a/libnode.so" "${DEST}/bin/arm64-v8a/libnode.so"
cp -R "${WORK}/extract/include/node" "${DEST}/include/node"
printf '%s\n' "${VERSION}" > "${DEST}/VERSION"

echo "Embedded Node.js Mobile ${VERSION} ready for arm64-v8a"
