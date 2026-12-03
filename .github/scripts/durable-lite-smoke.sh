#!/usr/bin/env bash
# Proves durable lite mode keeps its data across a container restart.
# Usage: durable-lite-smoke.sh <lite image> [host port]
set -euo pipefail

IMAGE="${1:?usage: durable-lite-smoke.sh <lite image> [host port]}"
PORT="${2:-18080}"
NAME="aether-durable-lite-smoke"
VOLUME="aether-durable-lite-smoke-data"
ADMIN_KEY="smoke-admin-key"
BASE="http://localhost:${PORT}"

cleanup() {
  docker rm -f "$NAME" > /dev/null 2>&1 || true
  docker volume rm "$VOLUME" > /dev/null 2>&1 || true
}
trap cleanup EXIT
cleanup

fail() {
  echo "FAIL: $*" >&2
  docker logs "$NAME" >&2 || true
  exit 1
}

start() {
  docker run -d --name "$NAME" -p "${PORT}:8080" \
    -v "${VOLUME}:/data" -e AETHER_LITE_DATA_DIR=/data \
    -e AETHER_ADMIN_API_KEY="$ADMIN_KEY" \
    "$IMAGE" > /dev/null
  for _ in $(seq 1 60); do
    curl -sf "${BASE}/healthz" > /dev/null && return 0
    [ "$(docker inspect -f '{{.State.Running}}' "$NAME")" = "true" ] || fail "container exited during startup"
    sleep 2
  done
  fail "gateway did not become healthy"
}

chat() {
  curl -sf -D - -o /dev/null -X POST "${BASE}/v1/chat/completions" \
    -H "Content-Type: application/json" -H "Authorization: Bearer $1" \
    -d '{"model": "echo", "messages": [{"role": "user", "content": "durable"}]}'
}

start
# Capture output before searching it: with pipefail, `producer | grep -q`
# fails whenever grep exits early and the producer gets SIGPIPE.
contains() { grep -qi -- "$2" <<< "$1"; }

contains "$(docker logs "$NAME" 2>&1)" "Restricted methods will be blocked" \
  && fail "the JVM warns about native access; the image should enable it for the SQLite driver"

RAW_KEY=$(curl -sf -X POST "${BASE}/admin/api-keys" -H "X-Aether-Admin-Key: ${ADMIN_KEY}" \
  -H "Content-Type: application/json" -d '{"name": "durable-smoke"}' \
  | sed -n 's/.*"raw_key":"\([^"]*\)".*/\1/p')
[ -n "$RAW_KEY" ] || fail "could not create an API key"

contains "$(chat "$RAW_KEY")" '^x-aether-cache: MISS' || fail "first request was not a cache miss"

docker restart "$NAME" > /dev/null
for _ in $(seq 1 60); do curl -sf "${BASE}/healthz" > /dev/null && break; sleep 2; done

contains "$(chat "$RAW_KEY")" '^x-aether-cache: EXACT_HIT' \
  || fail "after a restart the key or the cached reply was lost"
contains "$(curl -sf "${BASE}/admin/requests?limit=10" -H "X-Aether-Admin-Key: ${ADMIN_KEY}")" '"echo' \
  || fail "after a restart the request log was empty"

echo "durable lite mode survived a restart: key, cached reply and request log intact"
