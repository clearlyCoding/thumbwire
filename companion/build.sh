#!/usr/bin/env bash
# Build the Thumbwire helper (companion) APK with the plain Android SDK tools (no Gradle).
# Needs: ANDROID_HOME with build-tools;35.0.1 and platforms;android-35, a JDK (javac, keytool), zip.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?set ANDROID_HOME to your Android SDK}"
BT="$ANDROID_HOME/build-tools/${BUILD_TOOLS:-35.0.1}"
JAR="$ANDROID_HOME/platforms/android-${PLATFORM:-35}/android.jar"
VERSION_CODE=5
VERSION_NAME=1.0.4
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

rm -rf build && mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml \
  --min-sdk-version 30 --target-sdk-version 34 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" build/res.zip
find src -name '*.java' > build/sources.txt
javac --release 11 -Xlint:-options -Xlint:deprecation -classpath "$JAR" -d build/classes @build/sources.txt
find build/classes -name '*.class' -print0 | xargs -0 "$BT/d8" --release --min-api 30 --lib "$JAR" --output build/dex
cp build/base.apk build/unaligned.apk
(cd build/dex && zip -q ../unaligned.apk classes.dex)
"$BT/zipalign" -f -p 4 build/unaligned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out build/thumbwire-helper.apk build/aligned.apk
"$BT/apksigner" verify --print-certs build/thumbwire-helper.apk | head -3
printf '{"versionCode": %s, "versionName": "%s"}\n' "$VERSION_CODE" "$VERSION_NAME" > build/companion-version.json
ls -la build/thumbwire-helper.apk
