#!/usr/bin/env bash
# Puts a lite gateway container in front of a real Ollama on the Docker host
# and proves the provider host allow-list both ways (issue #166, ADR-032):
#
#   1. without AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS the gateway refuses to
#      start, and says which provider and which setting;
#   2. with the host listed it serves a chat completion and a streamed one
#      from Ollama, and passes Ollama's "model not found" on as an error.
#
#   ollama-gateway-e2e.sh <lite image> [gateway port]
#
# The setup is the one in docs/guides/providers.md, "Ollama on the same
# machine as a Docker gateway": the container reaches the host's Ollama as
# host.docker.internal, so Ollama must listen on the Docker bridge address
# (or on every address), not only on 127.0.0.1.
#
#   OLLAMA_PORT                       Ollama's port on this machine (11434)
#   AETHER_LIVE_OLLAMA_MODEL          a chat model Ollama has already pulled
#   AETHER_LIVE_GATEWAY_RESULTS_FILE  if set, one
#                                     "ollama-gateway<TAB>check<TAB>status<TAB>detail"
#                                     line per result is written there, the
#                                     format live-summary.sh reads
#
# Needs docker, curl and python3. Exits 0 only if every step passed.
set -euo pipefail

if [ "$#" -lt 1 ]; then
  echo "usage: ollama-gateway-e2e.sh <lite image> [gateway port]" >&2
  exit 2
fi

IMAGE="$1"
PORT="${2:-18089}"
OLLAMA_PORT="${OLLAMA_PORT:-11434}"
MODEL="${AETHER_LIVE_OLLAMA_MODEL:-qwen2.5:0.5b-instruct-q4_K_M}"
UNKNOWN_MODEL="aether-live-no-such-model"
RESULTS_FILE="${AETHER_LIVE_GATEWAY_RESULTS_FILE:-}"

OLLAMA_HOST_NAME="host.docker.internal"
ALLOW_LIST_SETTING="AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS"
REFUSED="aether-ollama-e2e-refused"
ALLOWED="aether-ollama-e2e-allowed"
API_KEY="aeth_ollama_e2e_key"
BASE="http://localhost:${PORT}"
WORK="$(mktemp -d)"

# record <check> <status> [detail]
record() {
  if [ -n "$RESULTS_FILE" ]; then
    printf 'ollama-gateway\t%s\t%s\t%s\n' "$1" "$2" "$(printf '%s' "${3:-}" | tr '\t\n' '  ')" >> "$RESULTS_FILE"
  fi
}

# A run that stops for a reason no step reported still leaves a failed row.
finish() {
  local code=$?
  if [ "$code" -ne 0 ] && [ -n "$RESULTS_FILE" ] && ! grep -q "$(printf '\tfail\t')" "$RESULTS_FILE" 2> /dev/null; then
    record "*" fail "the script stopped unexpectedly (exit code ${code})"
  fi
  docker rm -f "$REFUSED" "$ALLOWED" > /dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap finish EXIT

if [ -n "$RESULTS_FILE" ]; then
  mkdir -p "$(dirname "$RESULTS_FILE")"
  : > "$RESULTS_FILE"
fi

ok() {
  echo "ok: $*"
}

# fail <check> <what went wrong> [container whose log to show]
fail() {
  echo "FAIL: $2" >&2
  record "$1" fail "$2"
  if [ -n "${3:-}" ]; then
    echo "--- last log lines of $3 ---" >&2
    docker logs --tail 40 "$3" >&2 || true
  fi
  exit 1
}

# json <file> <python expression over d>: prints the value, or nothing if the body is not that shape.
json() {
  python3 -I -c '
import json, sys
try:
    d = json.load(open(sys.argv[1]))
    print(eval(sys.argv[2]))
except Exception:
    pass
' "$1" "$2"
}

run_gateway() {
  local name="$1"
  shift
  docker run -d --name "$name" \
    --add-host="${OLLAMA_HOST_NAME}:host-gateway" \
    -e AETHER_LITE_BOOTSTRAP_API_KEY="$API_KEY" \
    -v "${WORK}/routing.yaml:/app/config/routing.yaml:ro" \
    "$@" "$IMAGE" > /dev/null
}

running() {
  [ "$(docker inspect -f '{{.State.Running}}' "$1" 2> /dev/null)" = "true" ]
}

# chat <model alias> <stream: true|false> <body file>: prints the HTTP status.
chat() {
  curl -s -N -m 180 -o "$3" -w '%{http_code}' -D "${3}.headers" -X POST "${BASE}/v1/chat/completions" \
    -H "Content-Type: application/json" -H "Authorization: Bearer ${API_KEY}" \
    -d "{\"model\": \"$1\", \"stream\": $2, \"max_tokens\": 64, \"messages\": [{\"role\": \"user\", \"content\": \"Reply with exactly one word: pong\"}]}"
}

curl -sf -m 10 "http://localhost:${OLLAMA_PORT}/api/version" > "${WORK}/ollama-version.json" \
  || fail "*" "Ollama is not answering on http://localhost:${OLLAMA_PORT}"
echo "Ollama $(json "${WORK}/ollama-version.json" 'd["version"]') on port ${OLLAMA_PORT}, model ${MODEL}, gateway image ${IMAGE}"

cat > "${WORK}/routing.yaml" << EOF
providers:
  ollama-local:
    baseUrl: http://${OLLAMA_HOST_NAME}:${OLLAMA_PORT}
    type: ollama

routes:
  - alias: local
    chain:
      - provider: ollama-local
        model: ${MODEL}
  - alias: local-missing
    chain:
      - provider: ollama-local
        model: ${UNKNOWN_MODEL}
EOF
# The gateway runs as its own user inside the container and has to read these.
chmod 755 "$WORK"
chmod 644 "${WORK}/routing.yaml"

echo
echo "1. Without ${ALLOW_LIST_SETTING}: the gateway must refuse to start"
run_gateway "$REFUSED" -p "127.0.0.1:${PORT}:8080"
for _ in $(seq 1 90); do
  running "$REFUSED" || break
  if curl -sf -m 2 "${BASE}/healthz" > /dev/null; then
    fail "*" "the gateway started although ${OLLAMA_HOST_NAME} is a private address and ${ALLOW_LIST_SETTING} is not set" "$REFUSED"
  fi
  sleep 1
done
running "$REFUSED" && fail "*" "without ${ALLOW_LIST_SETTING} the gateway neither started nor stopped within 90 seconds" "$REFUSED"
exit_code="$(docker inspect -f '{{.State.ExitCode}}' "$REFUSED")"
[ "$exit_code" -ne 0 ] || fail "*" "without ${ALLOW_LIST_SETTING} the gateway stopped with exit code 0, not a failure" "$REFUSED"
docker logs "$REFUSED" > "${WORK}/refused.log" 2>&1
refusal="$(grep -o -m 1 "Provider 'ollama-local' base URL resolves to a private/reserved address[^\"]*${ALLOW_LIST_SETTING})" "${WORK}/refused.log" || true)"
[ -n "$refusal" ] \
  || fail "*" "the gateway stopped (exit code ${exit_code}) without the documented message naming provider 'ollama-local' and ${ALLOW_LIST_SETTING}" "$REFUSED"
ok "exit code ${exit_code}; it said: ${refusal}"
docker rm -f "$REFUSED" > /dev/null

echo
echo "2. With ${ALLOW_LIST_SETTING}=${OLLAMA_HOST_NAME}: the gateway must serve Ollama"
run_gateway "$ALLOWED" -p "127.0.0.1:${PORT}:8080" -e "${ALLOW_LIST_SETTING}=${OLLAMA_HOST_NAME}"
healthy=""
for _ in $(seq 1 90); do
  if curl -sf -m 2 "${BASE}/healthz" > /dev/null; then
    healthy=yes
    break
  fi
  running "$ALLOWED" || fail "*" "with ${ALLOW_LIST_SETTING}=${OLLAMA_HOST_NAME} the gateway stopped during startup" "$ALLOWED"
  sleep 2
done
[ -n "$healthy" ] || fail "*" "with ${ALLOW_LIST_SETTING}=${OLLAMA_HOST_NAME} the gateway did not become healthy within 3 minutes" "$ALLOWED"
ok "the gateway is healthy"

status="$(chat local false "${WORK}/chat.json")" || true
[ "$status" = "200" ] || fail chat "a chat completion through the gateway answered HTTP ${status}: $(head -c 300 "${WORK}/chat.json")" "$ALLOWED"
served_by="$(grep -i '^x-aether-provider:' "${WORK}/chat.json.headers" | tr -d '\r' | cut -d' ' -f2- || true)"
[ "$served_by" = "ollama-local" ] || fail chat "the chat completion was served by '${served_by}', not by ollama-local" "$ALLOWED"
text="$(json "${WORK}/chat.json" 'd["choices"][0]["message"]["content"].strip()')"
[ -n "$text" ] || fail chat "the chat completion carries no text: $(head -c 300 "${WORK}/chat.json")" "$ALLOWED"
completion_tokens="$(json "${WORK}/chat.json" 'int(d["usage"]["completion_tokens"])')"
[ "${completion_tokens:-0}" -gt 0 ] || fail chat "the chat completion reports no completion tokens: $(head -c 300 "${WORK}/chat.json")" "$ALLOWED"
record chat pass
ok "chat completion from ollama-local: \"${text}\" (${completion_tokens} completion tokens)"

status="$(chat local true "${WORK}/stream.txt")" || true
[ "$status" = "200" ] || fail streaming "a streamed completion through the gateway answered HTTP ${status}: $(head -c 300 "${WORK}/stream.txt")" "$ALLOWED"
grep '^data:' "${WORK}/stream.txt" | sed 's/^data: *//' | tr -d '\r' > "${WORK}/stream.data"
[ "$(tail -n 1 "${WORK}/stream.data")" = "[DONE]" ] || fail streaming "the stream did not end with [DONE]: $(tail -c 300 "${WORK}/stream.txt")" "$ALLOWED"
streamed="$(python3 -I -c '
import json, sys
text = ""
chunks = 0
for line in open(sys.argv[1]):
    line = line.strip()
    if not line or line == "[DONE]":
        continue
    chunks += 1
    for choice in json.loads(line).get("choices", []):
        text += (choice.get("delta") or {}).get("content") or ""
print(chunks, text.strip())
' "${WORK}/stream.data" || true)"
chunks="${streamed%% *}"
streamed_text="${streamed#* }"
{ [ "${chunks:-0}" -ge 2 ] && [ -n "$streamed_text" ] && [ "$streamed_text" != "$streamed" ]; } \
  || fail streaming "the stream carried no text in its chunks: $(head -c 300 "${WORK}/stream.txt")" "$ALLOWED"
record streaming pass
ok "streamed completion from ollama-local: \"${streamed_text}\" in ${chunks} chunks, then [DONE]"

status="$(chat local-missing false "${WORK}/missing.json")" || true
[ "$status" = "404" ] \
  || fail error "a model Ollama does not have was answered with HTTP ${status}, not Ollama's 404: $(head -c 300 "${WORK}/missing.json")" "$ALLOWED"
problem="$(json "${WORK}/missing.json" 'd["detail"].strip()')"
case "$problem" in
  *"$UNKNOWN_MODEL"*) ;;
  *) fail error "the 404 for a model Ollama does not have does not carry Ollama's message: $(head -c 300 "${WORK}/missing.json")" "$ALLOWED" ;;
esac
record error pass
ok "a model Ollama does not have is passed on as an error: HTTP ${status}, ${problem}"

echo
echo "The provider host allow-list works both ways against a real Ollama."
