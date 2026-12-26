#!/usr/bin/env bash
# Every automated check and the full build, in one go. Stops at the first failure.
# Needs Go, a JDK, zip, ANDROID_HOME (build-tools;35.0.1, platforms;android-35) and ANDROID_ALL
# (Robolectric's android-all jar, see app/test/jvm/run.sh). Optional: JSON_JAR=path/to/org.json jar,
# KEYSTORE/KEYSTORE_PASS for the APK (as app/build.sh).
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_HOME:?set ANDROID_HOME for the APK build}"
: "${ANDROID_ALL:?set ANDROID_ALL for the JVM tests (app/test/jvm/run.sh)}"
step() { echo; echo "=== $*"; }
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT
JSON_JAR=${JSON_JAR:-$W/json.jar}
if [ ! -f "$JSON_JAR" ]; then
  curl -fsSL -o "$JSON_JAR" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
  echo "0ebb88e8fb5122b7506d5cf1d69f1ccdb790d22a  $JSON_JAR" | sha1sum -c --quiet
fi
export JSON_JAR

step "relay: formatting, go vet, tests (race detector), build"
bad=$(cd relay && gofmt -l .)
[ -z "$bad" ] || { echo "not gofmt'd: $bad"; exit 1; }
(cd relay && go vet ./... && go test -race -count=1 ./... && go build -o /dev/null .)

step "app: masking rules (RedactorTest)"
javac -nowarn -d "$W/rt" app/src/dev/phonebridge/app/bridge/MaskVault.java app/src/dev/phonebridge/app/bridge/Redactor.java app/test/RedactorTest.java
java -cp "$W/rt" RedactorTest app/test/redaction_corpus.json

step "app: JVM tests (app/test/jvm/run.sh)"
bash app/test/jvm/run.sh

step "app: phone key check with the relay (RelayKeyTest)"
javac -nowarn -d "$W/rkt" -cp "$JSON_JAR" app/src/dev/phonebridge/app/bridge/WebSocket.java \
  app/src/dev/phonebridge/app/bridge/RelayClient.java app/src/dev/phonebridge/app/bridge/Undelivered.java app/test/RelayKeyTest.java
java -cp "$W/rkt:$JSON_JAR" RelayKeyTest

step "app ↔ relay: requests, big answers, reconnecting (relay-e2e.sh)"
bash app/test/relay-e2e.sh > "$W/relay-e2e.log" 2>&1 || { cat "$W/relay-e2e.log"; exit 1; }
grep -E "^(ok|PASS)" "$W/relay-e2e.log" | tail -3

step "app: APK build (app/build.sh)"
OUT="$W/thumbwire.apk" bash app/build.sh 2>&1 | grep -v "^Note:" | tail -2

echo
echo "ALL CHECKS PASSED"
