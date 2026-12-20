#!/usr/bin/env bash
# Build the Thumbwire app (single APK) with the plain Android SDK tools (no Gradle).
# Needs: ANDROID_HOME (build-tools;35.0.1, platforms;android-35), a JDK, zip, and
#   ../companion/build/thumbwire-helper.apk (companion/build.sh)
#   cloudflared built for Android in $CLOUDFLARED_DIR/<abi>/libcloudflared.so
#   Conscrypt for Android 11 pairing (deps/fetch-conscrypt.sh downloads and checks it)
# ABIS (default "arm64-v8a armeabi-v7a") picks which CPU types to include.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?set ANDROID_HOME}"
: "${CLOUDFLARED_DIR:?set CLOUDFLARED_DIR to the folder with <abi>/libcloudflared.so}"
BT="$ANDROID_HOME/build-tools/${BUILD_TOOLS:-35.0.1}"
JAR="$ANDROID_HOME/platforms/android-${PLATFORM:-35}/android.jar"
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
VERSION_CODE=3
VERSION_NAME=1.0.0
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
OUT="${OUT:-build/thumbwire.apk}"

CONSCRYPT_DIR="${CONSCRYPT_DIR:-deps/conscrypt}"
[ -f "$CONSCRYPT_DIR/classes.jar" ] || deps/fetch-conscrypt.sh

rm -rf build && mkdir -p build/classes build/dex build/apk/lib build/gen
cp ../companion/build/thumbwire-helper.apk assets/companion.apk
cp ../companion/build/companion-version.json assets/companion-version.json
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml -A assets --java build/gen \
  --min-sdk-version 30 --target-sdk-version 33 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" build/res.zip
find src build/gen -name '*.java' > build/sources.txt
javac --release 11 -Xlint:-options -classpath "$JAR:$CONSCRYPT_DIR/classes.jar" -d build/classes @build/sources.txt
find build/classes -name '*.class' > build/classes.txt
"$BT/d8" --release --min-api 30 --lib "$JAR" --output build/dex @build/classes.txt "$CONSCRYPT_DIR/classes.jar"
cp build/base.apk build/unaligned.apk
(cd build/dex && zip -q ../unaligned.apk classes.dex)
for abi in $ABIS; do
  mkdir -p "build/apk/lib/$abi"
  cp "$CLOUDFLARED_DIR/$abi/libcloudflared.so" "build/apk/lib/$abi/"
  cp "$CONSCRYPT_DIR/jni/$abi/libconscrypt_jni.so" "build/apk/lib/$abi/"
done
(cd build/apk && zip -q -r ../unaligned.apk lib)
"$BT/zipalign" -f -p 4 build/unaligned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --out "$OUT" build/aligned.apk
"$BT/apksigner" verify "$OUT"
ls -la "$OUT"
