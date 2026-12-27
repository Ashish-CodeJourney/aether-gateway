#!/usr/bin/env bash
# Checks aether-gateway/fetch-embedding-model.sh against a local web
# server and a small lock file, so nothing large is downloaded: a file
# that verifies is kept, a second run needs no server, and a file that
# fails its checksum is refused with status 2, not kept and not asked for
# twice. Needs python3.
#
#   fetch-embedding-model-test.sh
set -euo pipefail

script="$(cd "$(dirname "$0")/../.." && pwd)/aether-gateway/fetch-embedding-model.sh"
work="$(mktemp -d)"
server_pid=""
cleanup() {
  if [ -n "$server_pid" ]; then kill "$server_pid" 2> /dev/null || true; fi
  rm -rf "$work"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $1" >&2
  exit 1
}

mkdir -p "$work/upstream" "$work/mirror" "$work/tampered"
printf 'the-model' > "$work/upstream/model.onnx"
printf 'the-tokenizer' > "$work/upstream/tokenizer.json"
cp "$work/upstream/"* "$work/mirror/"
printf 'the-m0del' > "$work/tampered/model.onnx"
printf 'the-tokenizer' > "$work/tampered/tokenizer.json"

port="$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')"
(cd "$work" && exec python3 -u -m http.server "$port" --bind 127.0.0.1 > "$work/access.log" 2>&1) &
server_pid=$!
for _ in $(seq 1 50); do
  if curl -sf -o /dev/null "http://127.0.0.1:$port/upstream/model.onnx"; then break; fi
  sleep 0.1
done

sha() { sha256sum "$1" | cut -d ' ' -f 1; }
size() { wc -c < "$1" | tr -d ' '; }
export EMBEDDING_MODEL_LOCK="$work/embedding-model.lock"
{
  echo "# sha256  bytes  name  source"
  for name in model.onnx tokenizer.json; do
    echo "$(sha "$work/upstream/$name")  $(size "$work/upstream/$name")  $name  http://127.0.0.1:$port/upstream/$name"
  done
} > "$EMBEDDING_MODEL_LOCK"

echo "1. downloads both files from their pinned sources and verifies them"
"$script" "$work/out"
cmp "$work/out/model.onnx" "$work/upstream/model.onnx" || fail "model.onnx differs"
cmp "$work/out/tokenizer.json" "$work/upstream/tokenizer.json" || fail "tokenizer.json differs"

echo "2. a mirror serves the files by name"
EMBEDDING_MODEL_MIRROR="http://127.0.0.1:$port/mirror/" "$script" "$work/from-mirror"
cmp "$work/from-mirror/model.onnx" "$work/upstream/model.onnx" || fail "the mirror's model.onnx differs"
grep -q 'GET /mirror/model.onnx' "$work/access.log" || fail "the mirror was not asked"

echo "3. a mirror serving a different file is refused with status 2, once, and nothing is kept"
before="$(grep -c 'GET /tampered/model.onnx' "$work/access.log" || true)"
status=0
EMBEDDING_MODEL_MIRROR="http://127.0.0.1:$port/tampered" "$script" "$work/refused" 2> "$work/refused.err" || status=$?
[ "$status" -eq 2 ] || fail "expected status 2 for a checksum mismatch, got $status"
grep -q 'REFUSED model.onnx' "$work/refused.err" || fail "the refusal does not name the file"
[ ! -e "$work/refused/model.onnx" ] || fail "the refused file was kept"
[ -z "$(find "$work/refused" -name '*.part')" ] || fail "a partial file was left behind"
after="$(grep -c 'GET /tampered/model.onnx' "$work/access.log" || true)"
[ "$((after - before))" -eq 1 ] || fail "a refused file was asked for $((after - before)) times"

echo "4. a file longer than its pinned size is refused with status 2"
printf 'the-model-and-then-some' > "$work/tampered/model.onnx"
status=0
EMBEDDING_MODEL_MIRROR="http://127.0.0.1:$port/tampered" "$script" "$work/too-long" 2> "$work/too-long.err" || status=$?
[ "$status" -eq 2 ] || fail "expected status 2 for an oversized file, got $status"
[ ! -e "$work/too-long/model.onnx" ] || fail "the oversized file was kept"

kill "$server_pid"
wait "$server_pid" 2> /dev/null || true
server_pid=""

echo "5. files already there and verified need no network"
again="$("$script" "$work/out")"
case "$again" in
  *"model.onnx: already in"*"tokenizer.json: already in"*) ;;
  *) fail "a verified file was fetched again" ;;
esac

echo "6. an unreachable source is a failure, but not a refusal"
status=0
EMBEDDING_MODEL_ATTEMPTS=1 "$script" "$work/unreachable" 2> /dev/null || status=$?
[ "$status" -eq 1 ] || fail "expected status 1 for an unreachable source, got $status"

echo "fetch-embedding-model.sh: all checks passed"
