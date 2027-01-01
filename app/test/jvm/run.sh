#!/usr/bin/env bash
# Runs the JVM tests for code that normally needs a phone: type_text's typing logic against fake
# text fields, and Thumbwire Lite's tool limit (TiersTest). Needs a JDK and Robolectric's android-all jar (the Android framework as plain Java):
#   curl -LO https://repo.maven.apache.org/maven2/org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar
#   ANDROID_ALL=android-all-14-robolectric-10818077.jar app/test/jvm/run.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_ALL:?set ANDROID_ALL to the android-all jar}"
OUT=$(mktemp -d)
# Java's path separator: ';' on Windows (Git Bash, MSYS, Cygwin), ':' elsewhere.
# There Java also needs C:/… paths, not Git Bash's /c/… ones.
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) S=';'; OUT=$(cygpath -m "$OUT"); ANDROID_ALL=$(cygpath -m "$ANDROID_ALL") ;; *) S=':' ;; esac
javac --release 11 -nowarn -Xlint:-options -d "$OUT/log" test/jvm/android/util/Log.java
(find src -name '*.java'; find test/jvm/dev -name '*.java') > "$OUT/sources.txt"
javac --release 11 -nowarn -Xlint:-options -cp "$ANDROID_ALL" -d "$OUT/classes" @"$OUT/sources.txt"
# The stand-in Log comes first: Android's own Log is native code. The tests don't share anything, so
# they run side by side; each one's output is printed in this order, and any failure fails the run.
TESTS=(
  # type_text against fake text fields.
  dev.phonebridge.app.a11y.TypeTwiceTest
  # Thumbwire Lite has only its own tools; the full app has every tool.
  dev.phonebridge.app.bridge.TiersTest
  # Locked-phone mode: only the harmless list while the phone is locked, and the call/timer tools' logic.
  dev.phonebridge.app.bridge.LockedModeTest
  # The fixes from the v2 device run: Settings pages, PIN retry, dark mode switch, hidden codes.
  dev.phonebridge.app.bridge.DeviceFixesTest
  # Pages that hide their content from Thumbwire (Android 14+): named, screenshot suggested, no long wait.
  dev.phonebridge.app.bridge.HiddenPageTest
  # Claude's call card: spotted, swiped aside before a touch, other floating windows left alone, never tapped through.
  dev.phonebridge.app.bridge.CallCardTest
  # The line at the top that says what Claude is doing: the words, what never shows, and when it goes.
  dev.phonebridge.app.bridge.NowLineTest
  # "New link": the old link stops at once (kept-open connections too), and the relay connection is never closed on the main thread.
  dev.phonebridge.app.bridge.NewLinkTest
  # Another app's floating window (Maps, a video) over a button: marked in the screen read, and never tapped by mistake.
  dev.phonebridge.app.bridge.FloatingTest
  # The relay connection's ups and downs kept for "Copy logs".
  dev.phonebridge.app.bridge.LinkLogTest
  # A silent relay connection is noticed within 35 seconds, and one that is only quiet between pings is kept.
  dev.phonebridge.app.bridge.QuietLinkTest
  # Taps on a pretend phone: a button under a floating window is still tapped, once, and a tap that changes nothing says so.
  dev.phonebridge.app.bridge.TouchTest
  # Closing a floating video, pausing the right player and saying whether it stopped; home, recent apps and other keys checked.
  dev.phonebridge.app.bridge.NavMediaTest
  # Lists that ignore touches which aren't a finger's (Android's file picker): pressed through the row's own action, once.
  dev.phonebridge.app.bridge.IgnoredTapTest
  # The connection drops in the middle of a tap: noticed and back in under 5 seconds, and never a second tap.
  dev.phonebridge.app.bridge.DropTest
  # The same over the private link, where the relay only carries encrypted bytes.
  "dev.phonebridge.app.bridge.DropTest private"
  # Connections left open and unused never hold up the next request, however often the network changes.
  dev.phonebridge.app.bridge.OpenLinksTest
  # What Claude is told after an answer got lost with the connection.
  dev.phonebridge.app.bridge.JournalTest
  # "Finish what I ask", and a verification code entered to the end, one box or one per digit, without Claude seeing it.
  dev.phonebridge.app.bridge.FinishTest
  # The private link: both links work until Claude uses it, then only it; and which one the app shows.
  dev.phonebridge.app.bridge.PrivateLinkTest
  # The link that opens Claude's "add connector" form with the name and the person's link filled in.
  dev.phonebridge.app.bridge.AddPageTest
  # Connecting Claude with a tap on Allow: the whole way over the private link, and what strangers and old keys get.
  dev.phonebridge.app.bridge.SignInTest
  # The first setup: which screen comes next, what opens by itself, and what "It works" says.
  dev.phonebridge.app.bridge.SetupFlowTest
  # Setup's floating guide: what it points at, and that it never covers a word or a button.
  dev.phonebridge.app.a11y.GuideTest
  # ChatGPT beside Claude: who is asking, Claude's tool list unchanged, and ChatGPT's look-only tools that only look.
  dev.phonebridge.app.bridge.AssistantTest
  # Showing an assistant more takes the person's own finger; hiding more doesn't.
  dev.phonebridge.app.bridge.OwnHandTest
)
PIDS=()
for t in "${TESTS[@]}"; do
  java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" $t > "$OUT/${t// /-}.txt" 2>&1 &
  PIDS+=($!)
done
FAILED=()
for i in "${!TESTS[@]}"; do
  wait "${PIDS[$i]}" || FAILED+=("${TESTS[$i]}")
  echo "--- ${TESTS[$i]}"
  cat "$OUT/${TESTS[$i]// /-}.txt"
done
[ ${#FAILED[@]} -eq 0 ] || { echo "FAILED: ${FAILED[*]}"; exit 1; }
