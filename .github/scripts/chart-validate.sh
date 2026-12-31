#!/usr/bin/env bash
# Checks the Helm chart in charts/aether-gateway without a cluster:
#   1. helm lint, with the default values and every values file in ci/
#   2. helm template, validated against the Kubernetes schemas by kubeconform
#   3. assertions on what the chart renders (secrets, lite mode, drain
#      settings, the bundled cost model)
#
# Needs helm, kubeconform and yq (mikefarah, v4) on PATH. kubeconform
# downloads schemas, so it needs network access.
#
#   .github/scripts/chart-validate.sh
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
CHART="$ROOT/charts/aether-gateway"
APPLICATION_YML="$ROOT/aether-gateway/gateway-proxy/src/main/resources/application.yml"
KUBE_VERSION=${KUBE_VERSION:-1.31.0}
CRD_SCHEMAS='https://raw.githubusercontent.com/datreeio/CRDs-catalog/main/{{.Group}}/{{.ResourceKind}}_{{.ResourceAPIVersion}}.json'

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

failures=0

fail() {
  echo "FAIL: $*" >&2
  failures=$((failures + 1))
}

# check <description> <expected> <actual>
check() {
  if [ "$2" = "$3" ]; then
    echo "ok: $1"
  else
    fail "$1: expected '$2', got '$3'"
  fi
}

# render <name> [helm template args...] -> $WORK/<name>.yaml
render() {
  local name=$1
  shift
  helm template aether "$CHART" --namespace aether-gateway "$@" > "$WORK/$name.yaml"
}

# query <name> <yq expression>
query() {
  yq eval-all "$2" "$WORK/$1.yaml"
}

# validate_schemas <file>: kubeconform, retried when a schema could not be
# downloaded. Schemas already fetched are kept in a cache between attempts,
# and between runs when SCHEMA_CACHE_DIR points outside the work directory.
validate_schemas() {
  local attempt output schema_cache=${SCHEMA_CACHE_DIR:-$WORK/schema-cache}
  mkdir -p "$schema_cache"
  for attempt in 1 2 3 4; do
    if output=$(kubeconform -strict -summary -kubernetes-version "$KUBE_VERSION" -cache "$schema_cache" \
      -schema-location default -schema-location "$CRD_SCHEMAS" "$1" 2>&1); then
      echo "$output"
      return 0
    fi
    echo "$output"
    if [ "$attempt" = 4 ] || ! grep -q "failed downloading schema" <<< "$output"; then
      return 1
    fi
    echo "schema download failed, retrying in $((attempt * 10))s"
    sleep $((attempt * 10))
  done
}

kinds() {
  query "$1" '[.kind] | sort | unique | join(",")'
}

deployment() {
  query "$1" "select(.kind == \"Deployment\") | $2"
}

container_env() {
  deployment "$1" ".spec.template.spec.containers[0].env[] | select(.name == \"$2\") | $3"
}

app_version=$(yq '.appVersion' "$CHART/Chart.yaml")

echo "== helm lint"
helm lint --strict "$CHART"
for values in "$CHART"/ci/*-values.yaml; do
  helm lint --strict "$CHART" -f "$values"
done

echo "== helm template + kubeconform (Kubernetes $KUBE_VERSION)"
render default
for values in "$CHART"/ci/*-values.yaml; do
  render "$(basename "$values" -values.yaml)" -f "$values"
done
for rendered in "$WORK"/*.yaml; do
  echo "-- $(basename "$rendered" .yaml)"
  validate_schemas "$rendered"
done

echo "== default values"
check "no Secret, Ingress, ServiceMonitor, NetworkPolicy or HPA is rendered" \
  "ConfigMap,Deployment,Pod,PodDisruptionBudget,Service,ServiceAccount" "$(kinds default)"
check "image is the chart's appVersion" \
  "ashishvaghelaa/aether-gateway-proxy:$app_version" "$(deployment default '.spec.template.spec.containers[0].image')"
check "three replicas" "3" "$(deployment default '.spec.replicas')"
check "rolling update" "RollingUpdate" "$(deployment default '.spec.strategy.type')"
check "grace period covers the preStop sleep and the 30s shutdown phase" \
  "60" "$(deployment default '.spec.template.spec.terminationGracePeriodSeconds')"
check "preStop sleeps while the endpoint is removed" \
  "sleep 10" "$(deployment default '.spec.template.spec.containers[0].lifecycle.preStop.exec.command[2]')"
drain_seconds=$(yq '.spring.lifecycle["timeout-per-shutdown-phase"] | sub("s$", "")' "$APPLICATION_YML")
quota_seconds=$(yq '.aether.quota["shutdown-wait"] | sub("^\$\{AETHER_QUOTA_SHUTDOWN_WAIT:(\d+)s\}$", "${1}")' "$APPLICATION_YML")
log_seconds=$(yq '.aether["request-log"]["shutdown-wait"] | sub("^\$\{AETHER_REQUEST_LOG_SHUTDOWN_WAIT:(\d+)s\}$", "${1}")' "$APPLICATION_YML")
grace_seconds=$(deployment default '.spec.template.spec.terminationGracePeriodSeconds')
prestop_seconds=$(deployment default '.spec.template.spec.containers[0].lifecycle.preStop.exec.command[2] | sub("^sleep ", "")')
if [ $((prestop_seconds + drain_seconds + quota_seconds + log_seconds)) -le "$grace_seconds" ]; then
  echo "ok: preStop ${prestop_seconds}s + drain ${drain_seconds}s + quota ${quota_seconds}s + request log ${log_seconds}s fit into the grace period of ${grace_seconds}s"
else
  fail "preStop ${prestop_seconds}s + drain ${drain_seconds}s + quota ${quota_seconds}s + request log ${log_seconds}s do not fit into the grace period of ${grace_seconds}s"
fi
for compose in docker-compose.yml docker-compose.lite.yml; do
  check "$compose gives the gateway the same time to stop" "${grace_seconds}s" "$(yq '.services.gateway.stop_grace_period' "$ROOT/$compose")"
done
check "readiness probe path" "/actuator/health/readiness" \
  "$(deployment default '.spec.template.spec.containers[0].readinessProbe.httpGet.path')"
check "liveness probe path" "/actuator/health/liveness" \
  "$(deployment default '.spec.template.spec.containers[0].livenessProbe.httpGet.path')"
check "startup probe path" "/actuator/health/readiness" \
  "$(deployment default '.spec.template.spec.containers[0].startupProbe.httpGet.path')"
check "runs as non-root" "true" "$(deployment default '.spec.template.spec.securityContext.runAsNonRoot')"
check "read-only root filesystem" "true" \
  "$(deployment default '.spec.template.spec.containers[0].securityContext.readOnlyRootFilesystem')"
check "no privilege escalation" "false" \
  "$(deployment default '.spec.template.spec.containers[0].securityContext.allowPrivilegeEscalation')"
check "no admin key env var without a secret" "" "$(container_env default AETHER_ADMIN_API_KEY '.name')"
check "no database password env var without a secret" "" "$(container_env default GATEWAY_DB_PASSWORD '.name')"
check "no provider host allow-list unless hosts are listed" "" \
  "$(container_env default AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS '.name')"

echo "== bundled cost model"
if cmp -s "$CHART/files/cost-model.yaml" "$ROOT/aether-gateway/cost-model.yaml"; then
  echo "ok: files/cost-model.yaml is a copy of aether-gateway/cost-model.yaml"
else
  fail "charts/aether-gateway/files/cost-model.yaml differs from aether-gateway/cost-model.yaml; copy the file into the chart"
fi
rendered_cost_model=$(query default 'select(.kind == "ConfigMap") | .data["cost-model.yaml"]')
if [ "$rendered_cost_model" = "$(cat "$ROOT/aether-gateway/cost-model.yaml")" ]; then
  echo "ok: the default ConfigMap carries aether-gateway/cost-model.yaml unchanged"
else
  fail "the cost-model.yaml rendered into the ConfigMap differs from aether-gateway/cost-model.yaml"
fi
check "the default routing policy has the echo route" "echo" \
  "$(query default 'select(.kind == "ConfigMap") | .data["routing.yaml"] | from_yaml | .routes[0].alias')"

echo "== config changes roll the pods"
render rerouted --set-json 'routing.config={"providers":{"echo":{"type":"echo"}},"routes":[{"alias":"other","chain":[{"provider":"echo","model":"echo-1"}]}]}'
before=$(deployment default '.spec.template.metadata.annotations["checksum/config"]')
after=$(deployment rerouted '.spec.template.metadata.annotations["checksum/config"]')
if [ -n "$before" ] && [ "$before" != "null" ] && [ "$before" != "$after" ]; then
  echo "ok: a routing change changes the pod template's checksum/config annotation"
else
  fail "checksum/config did not change with the routing policy (before '$before', after '$after')"
fi
check "a routing policy given as a map is rendered as YAML" "other" \
  "$(query rerouted 'select(.kind == "ConfigMap") | .data["routing.yaml"] | from_yaml | .routes[0].alias')"

echo "== provider host allow-list"
render allowed-hosts --set-json 'security.allowedProviderHosts=["ollama","10.20.0.0/16"]'
check "listed hosts are joined with commas into the allow-list variable" "ollama,10.20.0.0/16" \
  "$(container_env allowed-hosts AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS '.value')"
render allowed-hosts-lite --set mode=lite --set-json 'security.allowedProviderHosts=["ollama"]'
check "lite mode takes the allow-list too" "ollama" \
  "$(container_env allowed-hosts-lite AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS '.value')"
if helm template aether "$CHART" --set security.allowedProviderHosts=ollama > /dev/null 2>&1; then
  fail "security.allowedProviderHosts given as a string, not a list, should not render"
else
  echo "ok: an allow-list that is not a list is refused"
fi

echo "== full mode with existing secrets (ci/full-existing-secrets-values.yaml)"
full=full-existing-secrets
check "no Secret is rendered" "0" "$(query $full '[select(.kind == "Secret")] | length')"
check "database password comes from the existing secret" "aether-postgres" \
  "$(container_env $full GATEWAY_DB_PASSWORD '.valueFrom.secretKeyRef.name')"
check "redis password comes from the existing secret" "aether-redis" \
  "$(container_env $full SPRING_DATA_REDIS_PASSWORD '.valueFrom.secretKeyRef.name')"
check "admin key comes from the existing secret" "aether-admin" \
  "$(container_env $full AETHER_ADMIN_API_KEY '.valueFrom.secretKeyRef.name')"
check "provider keys are loaded with envFrom" "aether-provider-keys" \
  "$(deployment $full '.spec.template.spec.containers[0].envFrom[0].secretRef.name')"
check "database URL is built from host, port and database" "jdbc:postgresql://pg.internal.example.com:5432/aether" \
  "$(container_env $full GATEWAY_DB_URL '.value')"
check "the HPA owns the replica count" "null" "$(deployment $full '.spec.replicas')"
check "HPA scales on in-flight streams" "aether_gateway_in_flight_streams" \
  "$(query $full 'select(.kind == "HorizontalPodAutoscaler") | .spec.metrics[0].pods.metric.name')"
check "network policy is rendered" "1" "$(query $full '[select(.kind == "NetworkPolicy")] | length')"

echo "== lite mode (ci/lite-values.yaml)"
check "one replica" "1" "$(deployment lite '.spec.replicas')"
check "Recreate, never two pods on one data directory" "Recreate" "$(deployment lite '.spec.strategy.type')"
check "lite image tag" "ashishvaghelaa/aether-gateway-proxy:$app_version-lite" \
  "$(deployment lite '.spec.template.spec.containers[0].image')"
check "lite profile" "lite" "$(container_env lite SPRING_PROFILES_ACTIVE '.value')"
check "data directory is the mounted volume" "/data" "$(container_env lite AETHER_LITE_DATA_DIR '.value')"
check "a PersistentVolumeClaim holds the data" "1" "$(query lite '[select(.kind == "PersistentVolumeClaim")] | length')"
check "no Postgres settings" "" "$(container_env lite GATEWAY_DB_URL '.name')"
check "no Redis settings" "" "$(container_env lite SPRING_DATA_REDIS_HOST '.name')"
check "no PodDisruptionBudget or HPA" "0" \
  "$(query lite '[select(.kind == "PodDisruptionBudget" or .kind == "HorizontalPodAutoscaler")] | length')"

echo "== ingress and ServiceMonitor (ci/ingress-servicemonitor-values.yaml)"
edge=ingress-servicemonitor
check "ingress exposes /v1 only" "/v1" \
  "$(query $edge 'select(.kind == "Ingress") | [.spec.rules[].http.paths[].path] | join(",")')"
check "ServiceMonitor scrapes the Prometheus endpoint" "/actuator/prometheus" \
  "$(query $edge 'select(.kind == "ServiceMonitor") | .spec.endpoints[0].path')"

echo "== inline secrets are rendered only when set"
render inline --set adminKey.value=test-admin --set postgres.password=test-db
check "a Secret is rendered for inline values" "1" "$(query inline '[select(.kind == "Secret")] | length')"
check "the admin key env var reads the chart's Secret" "aether-aether-gateway" \
  "$(container_env inline AETHER_ADMIN_API_KEY '.valueFrom.secretKeyRef.name')"

echo "== a grace period too short to give back quota and write the request log is warned about, not refused"
# "helm template" leaves the install notes out, so a copy of the chart renders them as a document.
cp -r "$CHART" "$WORK/chart-with-notes"
cp "$CHART/templates/NOTES.txt" "$WORK/chart-with-notes/NOTES.txt"
cat > "$WORK/chart-with-notes/templates/notes.yaml" <<'TEMPLATE'
kind: Notes
notes: |
  {{- tpl (.Files.Get "NOTES.txt") . | nindent 2 }}
TEMPLATE
# grace_warnings <helm args...>: how many such warnings the install notes have
grace_warnings() {
  if ! helm template aether "$WORK/chart-with-notes" --show-only templates/notes.yaml "$@" > "$WORK/notes.txt"; then
    echo "not rendered"
    return
  fi
  grep -c "^  WARNING: terminationGracePeriodSeconds" "$WORK/notes.txt" || true
}
check "no warning for the default values" "0" "$(grace_warnings)"
check "no warning when they add up exactly" "0" "$(grace_warnings --set terminationGracePeriodSeconds=48)"
check "a warning when one second is missing" "1" "$(grace_warnings --set terminationGracePeriodSeconds=47)"
check "a warning when a longer preStop sleep leaves too little" "1" "$(grace_warnings --set preStopSleepSeconds=23)"
check "a warning when extraEnv raises the quota wait above what is left" "1" \
  "$(grace_warnings --set-json 'extraEnv=[{"name":"AETHER_QUOTA_SHUTDOWN_WAIT","value":"16s"}]')"
check "no warning when extraEnv sets a quota wait that fits" "0" \
  "$(grace_warnings --set-json 'extraEnv=[{"name":"AETHER_QUOTA_SHUTDOWN_WAIT","value":"15s"}]')"
check "a warning when extraEnv raises the request log's wait above what is left" "1" \
  "$(grace_warnings --set-json 'extraEnv=[{"name":"AETHER_REQUEST_LOG_SHUTDOWN_WAIT","value":"18s"}]')"
check "no warning when extraEnv sets a request-log wait that fits" "0" \
  "$(grace_warnings --set-json 'extraEnv=[{"name":"AETHER_REQUEST_LOG_SHUTDOWN_WAIT","value":"17s"}]')"
check "a quota wait the chart cannot read is taken as the default" "0" \
  "$(grace_warnings --set-json 'extraEnv=[{"name":"AETHER_QUOTA_SHUTDOWN_WAIT","valueFrom":{"configMapKeyRef":{"name":"a","key":"b"}}}]')"

echo "== invalid values are refused"
if helm template aether "$CHART" --set mode=lite --set autoscaling.enabled=true > /dev/null 2>&1; then
  fail "lite mode with autoscaling enabled should not render"
else
  echo "ok: lite mode refuses autoscaling"
fi
if helm template aether "$CHART" --set mode=hybrid > /dev/null 2>&1; then
  fail "an unknown mode should not render"
else
  echo "ok: an unknown mode is refused"
fi

if [ "$failures" -gt 0 ]; then
  echo "$failures chart check(s) failed" >&2
  exit 1
fi
echo "All chart checks passed."
