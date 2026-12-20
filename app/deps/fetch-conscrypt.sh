#!/usr/bin/env bash
# Fetch Conscrypt for Android (Apache-2.0) from Maven Central and unpack it for build.sh.
# Only Android 11 uses it: Android 11 has no public API to export TLS keying material,
# which Wireless debugging pairing needs. Android 12+ uses the platform's own TLS.
set -euo pipefail
cd "$(dirname "$0")"
V=2.10.0
SHA256=ac0f6c1b6ae6625603b8f68bb1dd5b9120115d97f2428e98679bf97c3e520551
AAR="conscrypt-android-$V.aar"
if [ ! -f "$AAR" ]; then
  curl -fsSL -o "$AAR.tmp" "https://repo1.maven.org/maven2/org/conscrypt/conscrypt-android/$V/$AAR"
  mv "$AAR.tmp" "$AAR"
fi
echo "$SHA256  $AAR" | sha256sum -c --quiet -
rm -rf conscrypt && mkdir conscrypt
unzip -q "$AAR" classes.jar 'jni/*' -d conscrypt
echo "conscrypt $V ready in $(pwd)/conscrypt"
