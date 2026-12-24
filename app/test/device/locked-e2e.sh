#!/usr/bin/env bash
# Locked-phone mode on a test phone or emulator (LockedCheck.java). Sets a test PIN, turns the
# screen off so the phone locks, runs the checks with Plus on, then removes the PIN and puts the
# plan back. Use a test device only: it changes the lock screen while it runs.
#
# Needs a JDK, adb with one device (or ANDROID_SERIAL), the full app set up with its accessibility
# service on, and Robolectric's android-all jar (for org.json):
#   ANDROID_ALL=android-all-14-robolectric-10818077.jar app/test/device/locked-e2e.sh
# TEST_PIN (default 4711) is set with locksettings; if the device already has a lock, set
# OLD_PIN to it and the script puts it back afterwards.
set -uo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_ALL:?set ANDROID_ALL to the android-all jar}"
PIN=${TEST_PIN:-4711}
OLD=${OLD_PIN:-}
OUT=$(mktemp -d)
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';'; OUT=$(cygpath -m "$OUT"); ANDROID_ALL=$(cygpath -m "$ANDROID_ALL") ;; *) S=':' ;; esac
javac --release 11 -nowarn -Xlint:-options -cp "$ANDROID_ALL" -d "$OUT" \
  src/dev/phonebridge/app/bridge/Tiers.java test/device/TierCheck.java test/device/LockedCheck.java || exit 2
FULL=dev.phonebridge.app
hook() { adb shell am broadcast -n "$FULL/.TestControlReceiver" -a "dev.phonebridge.$1" "${@:2}" | tr -d '\r' | sed -n 's/.*data="\(.*\)".*/\1/p'; }
before=$(hook STATUS | sed -n 's/.* plan=\([a-z-]*\).*/\1/p')
url=$(hook LOCAL_URL)
[ -n "$url" ] || { echo "No address from the full app: is it installed and set up?"; exit 2; }
port=$(echo "$url" | sed -n 's#http://127.0.0.1:\([0-9]*\)/.*#\1#p')
adb forward "tcp:$port" "tcp:$port" > /dev/null
hook PLUS --ez on true > /dev/null
if [ -n "$OLD" ]; then adb shell locksettings set-pin --old "$OLD" "$PIN"; else adb shell locksettings set-pin "$PIN"; fi
adb shell input keyevent KEYCODE_SLEEP; sleep 3
rc=0
java -cp "$OUT$S$ANDROID_ALL" LockedCheck "$url" "$PIN" || rc=1
if [ -n "$OLD" ]; then adb shell locksettings set-pin --old "$PIN" "$OLD"; else adb shell locksettings clear --old "$PIN"; fi
case "$before" in plus) hook PLUS --ei state 1 ;; ended) hook PLUS --ei state 2 ;; *) hook PLUS --ei state 0 ;; esac > /dev/null
echo; [ $rc = 0 ] && echo "LOCKED: ALL PASS" || echo "LOCKED: SOME FAILED"
exit $rc
