#!/bin/sh
# Runs a command that downloads things, and runs it again only when its
# output shows a transport failure: a timeout, a dropped connection, DNS,
# HTTP 408/429/5xx, or Gradle's "plugin ... was not found", which the
# plugin portal has produced for plugins that exist. Any other failure,
# and every 4xx, fails at once. POSIX sh: the Dockerfiles run it too.
#
# Never wrap tests in it.
#
#   retry-transport.sh <command> [args...]
#   RETRY_ATTEMPTS (default 3), RETRY_DELAY_SECONDS (default 10, doubled)

attempts=${RETRY_ATTEMPTS:-3}
delay=${RETRY_DELAY_SECONDS:-10}

transient='timed out|timeout|SocketException|UnknownHostException|Connection (reset|refused)|connection (reset|refused)'
transient="$transient|Temporary failure in name resolution|[Nn]o route to host|Network is unreachable|i/o timeout|Remote host terminated|Premature EOF|unexpected EOF"
transient="$transient|(status code|response code:?|HTTP) (408|429|5[0-9][0-9])"
transient="$transient|toomanyrequests|Bad Gateway|Service Unavailable|Gateway Time-?out|Internal Server Error"
transient="$transient|Plugin \\[id: '[^']*'.*\\] was not found"

output=$(mktemp)
status_file=$(mktemp)
trap 'rm -f "$output" "$status_file"' EXIT

attempt=1
while true; do
    { "$@" 2>&1; echo "$?" > "$status_file"; } | tee "$output"
    status=$(cat "$status_file")
    if [ "$status" -eq 0 ] || [ "$attempt" -ge "$attempts" ] || ! grep -Eq "$transient" "$output"; then
        exit "$status"
    fi
    echo "retry-transport: attempt $attempt of $attempts hit a transport failure, retrying in ${delay}s" >&2
    sleep "$delay"
    attempt=$((attempt + 1))
    delay=$((delay * 2))
done
