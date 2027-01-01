#!/usr/bin/env bash
# Build the Thumbwire app (single APK) with the plain Android SDK tools (no Gradle).
# FLAVOR=lite builds Thumbwire Lite, the Google Play app: AndroidManifest.lite.xml (no accessibility
# service, none of the permissions Play restricts), package com.thumbwire.lite, Lite tools only.
# Needs: ANDROID_HOME (build-tools;35.0.1, platforms;android-35), a JDK and zip. The app has no
# native code, so one APK runs on every CPU type.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?set ANDROID_HOME}"
BT="$ANDROID_HOME/build-tools/${BUILD_TOOLS:-35.0.1}"
JAR="$ANDROID_HOME/platforms/android-${PLATFORM:-35}/android.jar"
VERSION_CODE=10
VERSION_NAME=2.4.0
# Signing. Official releases: KEYSTORE=/path/to/release.keystore KEYSTORE_PASS=... (never commit it).
# Without KEYSTORE you get a local development key (unofficial builds; they can't update an official install).
KS="${KEYSTORE:-$HOME/.thumbwire/dev.keystore}"
KS_PASS="${KEYSTORE_PASS:-thumbwire-dev}"
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias thumbwire \
    -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=Thumbwire development build" >/dev/null 2>&1
  echo "Created a development signing key at $KS (unofficial build)."
fi
FLAVOR="${FLAVOR:-full}"
case "$FLAVOR" in
  full) MANIFEST=AndroidManifest.xml; RENAME=(); OUT="${OUT:-build/thumbwire.apk}" ;;
  lite)
    MANIFEST=AndroidManifest.lite.xml
    # Its own app on Play: it never updates the full app, and the full app never updates it.
    RENAME=(--rename-manifest-package "${LITE_PACKAGE:-com.thumbwire.lite}")
    OUT="${OUT:-build/thumbwire-lite.apk}"
    # Google Play: no accessibility service and none of the permissions it restricts.
    if grep -qE 'BIND_ACCESSIBILITY_SERVICE|QUERY_ALL_PACKAGES|READ_SMS|READ_CALL_LOG|MANAGE_EXTERNAL_STORAGE|WRITE_SETTINGS|REQUEST_DELETE_PACKAGES|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS' "$MANIFEST" \
       || ! grep -q 'android:value="lite"' "$MANIFEST"; then
      echo "AndroidManifest.lite.xml declares something Lite must not (or lost its thumbwire.flavor=lite)." >&2
      exit 1
    fi ;;
  *) echo "FLAVOR must be full or lite" >&2; exit 1 ;;
esac

rm -rf build && mkdir -p build/classes build/dex build/gen
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest "$MANIFEST" ${RENAME[@]+"${RENAME[@]}"} -A assets --java build/gen \
  --min-sdk-version 30 --target-sdk-version 33 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" build/res.zip
find src build/gen -name '*.java' > build/sources.txt
javac --release 11 -Xlint:-options -classpath "$JAR" -d build/classes @build/sources.txt
find build/classes -name '*.class' > build/classes.txt
"$BT/d8" --release --min-api 30 --lib "$JAR" --output build/dex @build/classes.txt
cp build/base.apk build/unaligned.apk
(cd build/dex && zip -q ../unaligned.apk classes.dex)
"$BT/zipalign" -f -p 4 build/unaligned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --out "$OUT" build/aligned.apk
"$BT/apksigner" verify "$OUT"
ls -la "$OUT"
