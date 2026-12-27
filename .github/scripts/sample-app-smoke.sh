#!/usr/bin/env bash
# Starts the support-assistant sample from its boot jar and calls both
# endpoints: with the default profile, where the primary echo provider
# answers, and with the outage profile, where the primary refuses
# connections and the answer must come from the fallback.
# Usage: sample-app-smoke.sh <boot jar> [port]
# Set EXPECT_JAVA (e.g. 21) to also require that the application reports
# running on that Java version.
set -euo pipefail

JAR="${1:?usage: sample-app-smoke.sh <boot jar> [port]}"
PORT="${2:-18177}"
BASE="http://localhost:${PORT}"
LOG="$(mktemp)"
PID=""
QUESTION='{"question":"Where is my order A-1001?"}'

stop() {
  if [ -n "$PID" ]; then
    kill "$PID" 2> /dev/null || true
    wait "$PID" 2> /dev/null || true
    PID=""
  fi
}
trap 'stop; rm -f "$LOG"' EXIT

fail() {
  echo "FAIL: $*" >&2
  cat "$LOG" >&2
  exit 1
}

start() {
  local profile="$1"
  SERVER_PORT="$PORT" SPRING_PROFILES_ACTIVE="$profile" java -jar "$JAR" > "$LOG" 2>&1 &
  PID=$!
  for _ in $(seq 1 60); do
    # Any HTTP answer, a 404 included, means the server is up.
    curl -s -o /dev/null "${BASE}/" && return 0
    kill -0 "$PID" 2> /dev/null || fail "the application exited during startup (profile: ${profile})"
    sleep 1
  done
  fail "the application did not start within 60 seconds (profile: ${profile})"
}

post() {
  curl -sS -f -N -X POST "${BASE}$1" -H "Content-Type: application/json" -d "$QUESTION"
}

expect() {
  local what="$1" body="$2" needle="$3"
  case "$body" in
    *"$needle"*) ;;
    *) fail "${what}: expected ${needle} in: ${body}" ;;
  esac
}

# The starter wires in-memory stores only, so an application that adds it
# gets no JDBC driver and no database or Redis client in its boot jar. This
# is the check on what the published POM and module metadata really give a
# consumer; StarterPublishedDependenciesTest checks the build's own view.
DATABASE_LIBS="$(unzip -Z1 "$JAR" 'BOOT-INF/lib/*' \
  | grep -Ei 'jdbc|r2dbc|sqlite-|postgres|mysql|mariadb|hikari|redis|lettuce|jedis|mongo|onnx' \
  | grep -v 'aether-gateway-sqlite-' || true)"
[ -z "$DATABASE_LIBS" ] || fail "the boot jar carries a database driver or client: ${DATABASE_LIBS}"

start default
if [ -n "${EXPECT_JAVA:-}" ]; then
  grep -q "using Java ${EXPECT_JAVA}\." "$LOG" || fail "the application is not running on Java ${EXPECT_JAVA}"
fi
ANSWER="$(post /support/answers)"
echo "default profile, /support/answers: ${ANSWER}"
expect "default answer" "$ANSWER" '"answer":"Echo: Where is my order A-1001?"'
expect "default answer" "$ANSWER" '"provider":"primary"'
expect "default answer" "$ANSWER" '"totalTokens":'
expect "default answer" "$ANSWER" '"estimatedCostUsd":0.'
STREAM="$(post /support/answers/stream)"
echo "default profile, /support/answers/stream:"
echo "$STREAM"
expect "default stream" "$STREAM" 'event:delta'
expect "default stream" "$STREAM" 'data:{"text":"Echo: "}'
expect "default stream" "$STREAM" 'event:summary'
expect "default stream" "$STREAM" '"provider":"primary"'
stop

start outage
ANSWER="$(post /support/answers)"
echo "outage profile, /support/answers: ${ANSWER}"
expect "outage answer" "$ANSWER" '"provider":"fallback"'
STREAM="$(post /support/answers/stream)"
expect "outage stream" "$STREAM" 'event:summary'
expect "outage stream" "$STREAM" '"provider":"fallback"'
grep -q "failed_over" "$LOG" || fail "the outage profile logged no failed attempt on the primary"
stop

echo "PASS: the sample answers and streams on the default and outage profiles"
