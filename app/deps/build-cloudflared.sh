#!/usr/bin/env bash
# Build cloudflared (Apache-2.0, github.com/cloudflare/cloudflared) for Android, as the
# lib/<abi>/libcloudflared.so executables that app/build.sh bundles (CLOUDFLARED_DIR=<OUT>).
# cgo through the NDK is required: Go's pure resolver reads /etc/resolv.conf, which Android lacks.
# Needs: Go (version from cloudflared's go.mod), git, and an Android NDK (r28 or newer).
set -euo pipefail
: "${ANDROID_NDK:?set ANDROID_NDK to the NDK folder}"
V="${CLOUDFLARED_VERSION:-2026.12.2}"
OUT="${OUT:-$(pwd)/cloudflared-android}"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
WORK="$(mktemp -d)"
git clone -q --depth 1 --branch "$V" https://github.com/cloudflare/cloudflared "$WORK/src"
TC="$(ls -d "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin | head -1)"
for abi in $ABIS; do
  case "$abi" in
    arm64-v8a)   goarch=arm64; goarm=;  cc=aarch64-linux-android30-clang ;;
    armeabi-v7a) goarch=arm;   goarm=7; cc=armv7a-linux-androideabi30-clang ;;
    x86_64)      goarch=amd64; goarm=;  cc=x86_64-linux-android30-clang ;;
    *) echo "unknown ABI $abi"; exit 1 ;;
  esac
  mkdir -p "$OUT/$abi"
  (cd "$WORK/src" && CGO_ENABLED=1 GOOS=android GOARCH=$goarch GOARM=$goarm CC="$TC/$cc" \
     go build -trimpath -ldflags "-s -w -X main.Version=$V-thumbwire -extldflags=-Wl,-z,max-page-size=16384" \
     -o "$OUT/$abi/libcloudflared.so" ./cmd/cloudflared)
  echo "built $OUT/$abi/libcloudflared.so"
done
