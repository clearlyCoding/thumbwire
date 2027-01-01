#!/usr/bin/env bash
# End-to-end check of the app's relay client (WebSocket.java, RelayClient.java) against a real
# relay (relay/), both on this computer: requests, a 3 MB answer, parallel requests, ping/pong,
# reconnecting to the same address after the relay restarts, and a connection that drops mid-action.
# Needs Go and a JDK. JSON_JAR=path/to/org.json jar (downloaded from Maven Central if missing).
set -euo pipefail
cd "$(dirname "$0")/../.."
W=$(mktemp -d)
RELAY=
trap '[ -n "$RELAY" ] && kill $RELAY 2>/dev/null; rm -rf "$W"' EXIT
JSON_JAR=${JSON_JAR:-$W/json.jar}
if [ ! -f "$JSON_JAR" ]; then
  curl -fsSL -o "$JSON_JAR" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
  echo "0ebb88e8fb5122b7506d5cf1d69f1ccdb790d22a  $JSON_JAR" | sha1sum -c --quiet
fi
(cd relay && go build -o "$W/relay" .)
PORT=${PORT:-18080}
"$W/relay" -dev-listen 127.0.0.1:$PORT -data "$W/data" > "$W/relay.log" 2>&1 & RELAY=$!
sleep 1
mkdir -p "$W/classes"
javac -nowarn -d "$W/classes" -cp "$JSON_JAR" app/src/dev/phonebridge/app/bridge/WebSocket.java \
  app/src/dev/phonebridge/app/bridge/{RelayClient,PhoneCert,PrivateLink,SignIn}.java app/test/RelayClientTest.java app/test/RelayDropTest.java \
  app/test/jvm/dev/phonebridge/app/bridge/LocalServer.java
java -cp "$W/classes:$JSON_JAR" RelayClientTest ws://127.0.0.1:$PORT restart > "$W/test.log" 2>&1 & T=$!
for _ in $(seq 1 120); do grep -q -e PINGS-OK -e FAIL "$W/test.log" && break; sleep 1; done
kill $RELAY; wait $RELAY 2>/dev/null || true
sleep 2
"$W/relay" -dev-listen 127.0.0.1:$PORT -data "$W/data" >> "$W/relay.log" 2>&1 & RELAY=$!
set +e
wait $T; rc=$?
set -e
cat "$W/test.log"
if [ $rc = 0 ]; then
  # The connection cut or going silent in the middle of an action: back fast, and nothing twice.
  java -cp "$W/classes:$JSON_JAR" dev.phonebridge.app.bridge.RelayDropTest $PORT || rc=$?
fi
echo "--- relay log"
cat "$W/relay.log"
exit $rc
