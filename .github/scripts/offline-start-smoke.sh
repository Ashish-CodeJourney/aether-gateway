#!/usr/bin/env bash
# Issue #217: the full-mode image must not need the internet to start.
#
# Part 1 starts the gateway with Postgres, Redis and a mock provider on a
# Docker network that has no route out (--internal) and checks that it
# becomes healthy, reports its embedding model ready, answers a paraphrase
# from the semantic cache, and never loaded DJL's PyTorch library. A volume
# is mounted at /onnx-cache, as deployments written for releases up to
# 1.6.0 do: it must not hide the model the image carries.
#
# Part 2 starts a second gateway whose model directory is empty, the
# stand-in for a model that cannot be fetched: it must start anyway, stay
# ready, serve chat with exact-match caching, report the state in health
# and in the metric, and turn the semantic cache on by itself once the
# files are put in place.
#
# Nothing is published on the host: every request is made from inside the
# gateway's container, with the wget the image already has.
#
#   offline-start-smoke.sh <full-mode gateway image> <mock provider image>
set -euo pipefail

GATEWAY_IMAGE="${1:?usage: offline-start-smoke.sh <full-mode gateway image> <mock provider image>}"
MOCK_IMAGE="${2:?usage: offline-start-smoke.sh <full-mode gateway image> <mock provider image>}"
REPO_ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PREFIX="aether-offline-smoke"
NETWORK="$PREFIX"
POSTGRES="$PREFIX-postgres"
REDIS="$PREFIX-redis"
MOCK="$PREFIX-mock"
GATEWAY="$PREFIX-gateway"
DEGRADED="$PREFIX-degraded"
VOLUME="$PREFIX-onnx-cache"
ADMIN_KEY="offline-smoke-admin-key"
MODEL_DIR="/opt/aether/embedding-model"
WORK="$(mktemp -d)"

cleanup() {
  docker rm -f "$GATEWAY" "$DEGRADED" "$MOCK" "$REDIS" "$POSTGRES" > /dev/null 2>&1 || true
  docker volume rm "$VOLUME" > /dev/null 2>&1 || true
  docker network rm "$NETWORK" > /dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT
cleanup
mkdir -p "$WORK"

fail() {
  echo "FAIL: $*" >&2
  for container in "$GATEWAY" "$DEGRADED"; do
    echo "--- last log lines of $container ---" >&2
    docker logs --tail 80 "$container" >&2 2>&1 || true
  done
  exit 1
}

# Capture output before searching it: with pipefail, `producer | grep -q`
# fails whenever grep exits early and the producer gets SIGPIPE.
contains() { grep -qi -- "$2" <<< "$1"; }

# GET a gateway path from inside its container.
get() { docker exec "$1" wget -q -T 10 -O - "http://localhost:8080$2"; }

# POST a chat completion from inside the container; prints the response headers.
chat() {
  docker exec "$1" wget -q -S -T 30 -O /dev/null \
    --header "Content-Type: application/json" --header "Authorization: Bearer $2" \
    --post-data "{\"model\": \"mock\", \"messages\": [{\"role\": \"user\", \"content\": \"$3\"}]}" \
    http://localhost:8080/v1/chat/completions 2>&1
}

expect_cache() {
  local headers
  headers="$(chat "$1" "$2" "$3")" || fail "chat request failed on $1 for \"$3\": $headers"
  contains "$headers" "x-aether-cache: $4" || fail "expected X-Aether-Cache: $4 on $1 for \"$3\", got: $headers"
}

wait_healthy() {
  for _ in $(seq 1 90); do
    if get "$1" /healthz > /dev/null 2>&1; then return 0; fi
    [ "$(docker inspect -f '{{.State.Running}}' "$1")" = "true" ] || fail "$1 exited during startup"
    sleep 2
  done
  fail "$1 did not become healthy"
}

wait_for_state() {
  local health=""
  for _ in $(seq 1 60); do
    health="$(get "$1" /actuator/health/semantic-cache 2> /dev/null || true)"
    if contains "$health" "\"state\":\"$2\""; then return 0; fi
    sleep 1
  done
  fail "$1 never reported the semantic cache as $2; last health: $health"
}

start_gateway() {
  local name="$1"
  shift
  docker run -d --name "$name" --network "$NETWORK" \
    -e GATEWAY_DB_URL="jdbc:postgresql://$POSTGRES:5432/aether" \
    -e GATEWAY_DB_USER=postgres -e GATEWAY_DB_PASSWORD=postgres \
    -e SPRING_DATA_REDIS_HOST="$REDIS" -e SPRING_DATA_REDIS_PORT=6379 \
    -e ROUTING_CONFIG_PATH=/config/routing.yaml -e COST_MODEL_CONFIG_PATH=/config/cost-model.yaml \
    -e AETHER_ADMIN_API_KEY="$ADMIN_KEY" \
    -e AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS="$MOCK" \
    "$@" \
    -v "$WORK/config:/config:ro" \
    "$GATEWAY_IMAGE" > /dev/null
  wait_healthy "$name"
}

mkdir -p "$WORK/config"
cat > "$WORK/config/routing.yaml" << EOF
providers:
  mock:
    baseUrl: http://$MOCK:8081
routes:
  - alias: mock
    chain:
      - provider: mock
        model: mock
    cache:
      enabled: true
      threshold: 0.75
      ttl: 1h
EOF
cp "$REPO_ROOT/aether-gateway/cost-model.yaml" "$WORK/config/cost-model.yaml"
chmod -R a+rX "$WORK"

docker network create --internal "$NETWORK" > /dev/null
docker run -d --name "$POSTGRES" --network "$NETWORK" \
  -e POSTGRES_DB=aether -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres pgvector/pgvector:pg17 > /dev/null
docker run -d --name "$REDIS" --network "$NETWORK" redis:8 > /dev/null
docker run -d --name "$MOCK" --network "$NETWORK" -e MOCK_PROVIDER_PORT=8081 "$MOCK_IMAGE" > /dev/null
for _ in $(seq 1 60); do
  if docker exec "$POSTGRES" pg_isready -h 127.0.0.1 -U postgres > /dev/null 2>&1; then break; fi
  sleep 1
done

echo "== Part 1: start with no route to the internet =="
start_gateway "$GATEWAY" -v "$VOLUME:/onnx-cache"

if docker exec "$GATEWAY" wget -q -T 5 -t 1 -O /dev/null https://raw.githubusercontent.com/ > /dev/null 2>&1; then
  fail "the container can reach the internet, so this run proves nothing"
fi
echo "ok: the gateway is healthy and its container cannot reach the internet"

health="$(get "$GATEWAY" /actuator/health/semantic-cache)"
contains "$health" '"state":"ready"' || fail "the embedding model is not ready: $health"
contains "$(docker logs "$GATEWAY" 2>&1)" "semantic cache is off" \
  && fail "the gateway logged that the semantic cache is off"
echo "ok: the embedding model loaded from the image: $health"

RAW_KEY="$(docker exec "$GATEWAY" wget -q -T 10 -O - \
  --header "X-Aether-Admin-Key: $ADMIN_KEY" --header "Content-Type: application/json" \
  --post-data '{"name": "offline-smoke"}' http://localhost:8080/admin/api-keys \
  | sed -n 's/.*"raw_key":"\([^"]*\)".*/\1/p')"
[ -n "$RAW_KEY" ] || fail "could not create an API key"

expect_cache "$GATEWAY" "$RAW_KEY" "What is the capital of France?" MISS
expect_cache "$GATEWAY" "$RAW_KEY" "Can you tell me France's capital city?" SEMANTIC_HIT
echo "ok: a paraphrase was answered from the semantic cache"

torch="$(docker exec "$GATEWAY" sh -c 'find / -xdev \( -name "libtorch*" -o -name "*djl_torch*" \) 2> /dev/null' || true)"
[ -z "$torch" ] || fail "DJL's PyTorch library is in the container: $torch"
downloaded="$(docker exec "$GATEWAY" sh -c 'find /onnx-cache /tmp/aether-onnx-cache -type f 2> /dev/null' || true)"
[ -z "$downloaded" ] || fail "the gateway downloaded model files at run time: $downloaded"
bundled="$(docker exec "$GATEWAY" ls "$MODEL_DIR" | tr '\n' ' ')"
[ "$bundled" = "model.onnx tokenizer.json " ] || fail "unexpected content in $MODEL_DIR: $bundled"
docker exec "$GATEWAY" sh -c "touch $MODEL_DIR/probe 2> /dev/null" \
  && fail "the gateway user can write to the bundled model directory"
echo "ok: no PyTorch library, nothing downloaded, and the bundled model is read-only"

echo "== Part 2: start without the model, then let it arrive =="
start_gateway "$DEGRADED" \
  -e AETHER_CACHE_EMBEDDING_MODEL_DIR=/tmp/model-later -e AETHER_CACHE_SEMANTIC_RETRY_BACKOFF=PT2S

health="$(get "$DEGRADED" /actuator/health/semantic-cache)"
contains "$health" '"state":"unavailable"' || fail "expected the semantic cache to be unavailable: $health"
contains "$health" '"status":"UP"' || fail "a missing model must not fail health: $health"
contains "$(get "$DEGRADED" /actuator/health/readiness)" '"status":"UP"' || fail "a missing model must not fail readiness"
warnings="$(docker logs "$DEGRADED" 2>&1 | grep -c 'WARN.*semantic cache is off' || true)"
[ "$warnings" -eq 1 ] || fail "expected exactly one startup warning about the semantic cache, found $warnings"
metrics="$(get "$DEGRADED" /actuator/prometheus)"
contains "$metrics" 'aether_gateway_semantic_cache_state{.*state="unavailable".*} 1' \
  || fail "the metric does not report the unavailable state"
echo "ok: started without the model: $health"

expect_cache "$DEGRADED" "$RAW_KEY" "What is the capital of Italy?" MISS
expect_cache "$DEGRADED" "$RAW_KEY" "What is the capital of Italy?" EXACT_HIT
expect_cache "$DEGRADED" "$RAW_KEY" "Can you tell me Italy's capital city?" MISS
echo "ok: chat works and exact-match caching is unaffected"

# Copied under another name and renamed into place, as an operator should:
# the gateway must never see a file that is still being written.
docker cp "$GATEWAY:$MODEL_DIR" "$WORK/model" > /dev/null
docker cp "$WORK/model" "$DEGRADED:/tmp/model-arriving" > /dev/null
docker exec -u root "$DEGRADED" mv /tmp/model-arriving /tmp/model-later
wait_for_state "$DEGRADED" ready
contains "$(docker logs "$DEGRADED" 2>&1)" "The semantic cache is on" || fail "recovery was not logged"
metrics="$(get "$DEGRADED" /actuator/prometheus)"
contains "$metrics" 'aether_gateway_semantic_cache_state{.*state="ready".*} 1' \
  || fail "the metric does not report the ready state after recovery"

expect_cache "$DEGRADED" "$RAW_KEY" "What is the capital of Spain?" MISS
expect_cache "$DEGRADED" "$RAW_KEY" "Can you tell me Spain's capital city?" SEMANTIC_HIT
echo "ok: the model arrived and the semantic cache turned on without a restart"

echo "offline-start-smoke: all checks passed"
