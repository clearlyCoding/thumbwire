#!/usr/bin/env bash
# Checks each subscription level on a test phone or emulator (TierCheck.java): what Claude is
# offered, that every Lite request works, and the fail tests (every request Plus allows is refused
# in Thumbwire Lite and in the full app without Plus, and never refused with Plus).
#
# Needs a JDK, adb on PATH with one device (or ANDROID_SERIAL set to the one to test), and Robolectric's android-all jar (for org.json):
#   ANDROID_ALL=android-all-14-robolectric-10818077.jar app/test/device/tiers-e2e.sh full
#       The full app, already set up: runs full-free, then full-plus, then puts its plan back.
#       Turn on its accessibility service first, so full-plus also shows the Plus tools working.
#   ANDROID_ALL=... app/test/device/tiers-e2e.sh lite '<connector address from Thumbwire Lite>'
#       Thumbwire Lite, already set up (Lite has no test hooks, so give the address it shows).
#       Also checks that the installed Lite package has no accessibility service and none of the
#       permissions Google Play restricts.
set -uo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_ALL:?set ANDROID_ALL to the android-all jar}"
MODE=${1:-}
OUT=$(mktemp -d)
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';'; OUT=$(cygpath -m "$OUT"); ANDROID_ALL=$(cygpath -m "$ANDROID_ALL") ;; *) S=':' ;; esac
javac --release 11 -nowarn -Xlint:-options -cp "$ANDROID_ALL" -d "$OUT" \
  src/dev/phonebridge/app/bridge/Tiers.java test/device/TierCheck.java || exit 2
check() { java -cp "$OUT$S$ANDROID_ALL" TierCheck "$@"; }
FULL=dev.phonebridge.app
LITE=${LITE_PACKAGE:-com.thumbwire.lite}
hook() { adb shell am broadcast -n "$FULL/.TestControlReceiver" -a "dev.phonebridge.$1" "${@:2}" | tr -d '\r' | sed -n 's/.*data="\(.*\)".*/\1/p'; }
rc=0
case "$MODE" in
  full)
    before=$(hook STATUS | sed -n 's/.* plan=\([a-z-]*\).*/\1/p')
    echo "full app plan before: ${before:-unknown}"
    url=$(hook LOCAL_URL)
    [ -n "$url" ] || { echo "No address from the full app: is it installed and set up?"; exit 2; }
    port=$(echo "$url" | sed -n 's#http://127.0.0.1:\([0-9]*\)/.*#\1#p')
    adb forward "tcp:$port" "tcp:$port" > /dev/null
    hook PLUS --ez on false; check "$url" full-free || rc=1
    hook PLUS --ez on true;  check "$url" full-plus || rc=1
    adb shell cmd statusbar collapse > /dev/null 2>&1  # full-plus pulled the notification shade down
    case "$before" in plus) hook PLUS --ei state 1 ;; ended) hook PLUS --ei state 2 ;; *) hook PLUS --ei state 0 ;; esac
    echo "full app plan after: $(hook STATUS | sed -n 's/.* plan=\([a-z-]*\).*/\1/p')"
    ;;
  lite)
    [ -n "${2:-}" ] || { echo "usage: $0 lite '<connector address>'"; exit 2; }
    echo "== Lite package $LITE"
    dump=$(adb shell dumpsys package "$LITE" | tr -d '\r')
    if [ -z "$dump" ] || ! echo "$dump" | grep -q "Package \[$LITE\]"; then echo "FAIL $LITE isn't installed"; rc=1
    else
      for p in BIND_ACCESSIBILITY_SERVICE QUERY_ALL_PACKAGES READ_SMS READ_CALL_LOG MANAGE_EXTERNAL_STORAGE WRITE_SETTINGS REQUEST_DELETE_PACKAGES REQUEST_IGNORE_BATTERY_OPTIMIZATIONS; do
        if echo "$dump" | grep -q "android.permission.$p"; then echo "FAIL Lite declares or holds $p"; rc=1; else echo "ok   Lite has no $p"; fi
      done
      if adb shell settings get secure enabled_accessibility_services | grep -q "$LITE"; then echo "FAIL an accessibility service of Lite is on"; rc=1
      else echo "ok   no accessibility service of Lite is on"; fi
    fi
    check "$2" lite-build || rc=1
    ;;
  *) echo "usage: $0 full | lite '<connector address>'"; exit 2 ;;
esac
echo; [ $rc = 0 ] && echo "TIERS: ALL PASS" || echo "TIERS: SOME FAILED"
exit $rc
