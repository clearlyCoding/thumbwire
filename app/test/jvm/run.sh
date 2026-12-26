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
# The stand-in Log comes first: Android's own Log is native code.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.a11y.TypeTwiceTest
# Thumbwire Lite has only its own tools; the full app has every tool.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.TiersTest
# Locked-phone mode: only the harmless list while the phone is locked, and the call/timer tools' logic.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.LockedModeTest
# The fixes from the v2 device run: Settings pages, PIN retry, dark mode switch, hidden codes.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.DeviceFixesTest
# Pages that hide their content from Thumbwire (Android 14+): named, screenshot suggested, no long wait.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.HiddenPageTest
# Claude's call card: spotted, swiped aside before a touch, other floating windows left alone, never tapped through.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.CallCardTest
# The line at the top that says what Claude is doing: the words, what never shows, and when it goes.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.NowLineTest
# "New link": the old link stops at once (kept-open connections too), and the relay connection is never closed on the main thread.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.NewLinkTest
# Another app's floating window (Maps, a video) over a button: marked in the screen read, and never tapped by mistake.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.FloatingTest
# The relay connection's ups and downs kept for "Copy logs".
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.LinkLogTest
# A silent relay connection is noticed within 35 seconds, and one that is only quiet between pings is kept.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.QuietLinkTest
# Taps on a pretend phone: a button under a floating window is still tapped, once, and a tap that changes nothing says so.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.TouchTest
# The connection drops in the middle of a tap: noticed and back in under 5 seconds, and never a second tap.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.DropTest
# The same over the private link, where the relay only carries encrypted bytes.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.DropTest private
# What Claude is told after an answer got lost with the connection.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.JournalTest
# "Finish what I ask", and a verification code entered to the end, one box or one per digit, without Claude seeing it.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.FinishTest
# The private link: both links work until Claude uses it, then only it; and which one the app shows.
java -cp "$OUT/log$S$ANDROID_ALL$S$OUT/classes" dev.phonebridge.app.bridge.PrivateLinkTest
