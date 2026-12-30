{{- define "aether-gateway.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "aether-gateway.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default .Chart.Name .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{- define "aether-gateway.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- define "aether-gateway.selectorLabels" -}}
app.kubernetes.io/name: {{ include "aether-gateway.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{- define "aether-gateway.labels" -}}
helm.sh/chart: {{ include "aether-gateway.chart" . }}
{{ include "aether-gateway.selectorLabels" . }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{- define "aether-gateway.serviceAccountName" -}}
{{- if .Values.serviceAccount.create }}
{{- default (include "aether-gateway.fullname" .) .Values.serviceAccount.name }}
{{- else }}
{{- default "default" .Values.serviceAccount.name }}
{{- end }}
{{- end }}

{{/* "true" in lite mode, empty in full mode. Fails on any other mode. */}}
{{- define "aether-gateway.lite" -}}
{{- if eq .Values.mode "lite" }}true
{{- else if ne .Values.mode "full" }}
{{- fail (printf "mode must be \"full\" or \"lite\", got %q" (toString .Values.mode)) }}
{{- end }}
{{- end }}

{{- define "aether-gateway.image" -}}
{{- $defaultTag := .Chart.AppVersion }}
{{- if include "aether-gateway.lite" . }}
{{- $defaultTag = printf "%s-lite" .Chart.AppVersion }}
{{- end }}
{{- printf "%s:%s" .Values.image.repository (default $defaultTag .Values.image.tag) }}
{{- end }}

{{- define "aether-gateway.configMapName" -}}
{{- default (printf "%s-config" (include "aether-gateway.fullname" .)) .Values.existingConfigMap }}
{{- end }}

{{/* A config value given as a string is used as written; a map is rendered as YAML. */}}
{{- define "aether-gateway.yamlText" -}}
{{- if kindIs "string" . }}
{{- . | trimSuffix "\n" }}
{{- else }}
{{- toYaml . }}
{{- end }}
{{- end }}

{{- define "aether-gateway.routingYaml" -}}
{{- if .Values.routing.config }}
{{- include "aether-gateway.yamlText" .Values.routing.config }}
{{- else }}
{{- .Files.Get "files/routing.yaml" | trimSuffix "\n" }}
{{- end }}
{{- end }}

{{- define "aether-gateway.costModelYaml" -}}
{{- if .Values.costModel.config }}
{{- include "aether-gateway.yamlText" .Values.costModel.config }}
{{- else }}
{{- .Files.Get "files/cost-model.yaml" | trimSuffix "\n" }}
{{- end }}
{{- end }}

{{/* Name of the Secret this release owns. Rendered only when a secret value is set inline. */}}
{{- define "aether-gateway.secretName" -}}
{{- include "aether-gateway.fullname" . }}
{{- end }}

{{/* The data of the release-owned Secret: only values the user set inline, only for the active mode. */}}
{{- define "aether-gateway.secretData" -}}
{{- $lite := include "aether-gateway.lite" . }}
{{- if and .Values.adminKey.value (not .Values.adminKey.existingSecret) }}
{{ .Values.adminKey.key }}: {{ .Values.adminKey.value | toString | b64enc | quote }}
{{- end }}
{{- if and (not $lite) .Values.postgres.password (not .Values.postgres.existingSecret) }}
{{ .Values.postgres.passwordKey }}: {{ .Values.postgres.password | toString | b64enc | quote }}
{{- end }}
{{- if and (not $lite) .Values.redis.password (not .Values.redis.existingSecret) }}
{{ .Values.redis.passwordKey }}: {{ .Values.redis.password | toString | b64enc | quote }}
{{- end }}
{{- if and $lite .Values.lite.bootstrapApiKey.value (not .Values.lite.bootstrapApiKey.existingSecret) }}
{{ .Values.lite.bootstrapApiKey.key }}: {{ .Values.lite.bootstrapApiKey.value | toString | b64enc | quote }}
{{- end }}
{{- end }}

{{/* Name of the release-owned Secret holding inline provider keys. */}}
{{- define "aether-gateway.providerKeysSecretName" -}}
{{- printf "%s-provider-keys" (include "aether-gateway.fullname" .) }}
{{- end }}

{{/*
An env entry read from a Secret: the user's existing Secret when one is
named, otherwise the release-owned Secret when the value is set inline,
otherwise nothing.
Call with (dict "root" . "name" ENV_NAME "existingSecret" ... "key" ... "value" ...).
*/}}
{{- define "aether-gateway.secretEnv" -}}
{{- if or .existingSecret .value }}
- name: {{ .name }}
  valueFrom:
    secretKeyRef:
      name: {{ default (include "aether-gateway.secretName" .root) .existingSecret }}
      key: {{ .key }}
{{- end }}
{{- end }}

{{- define "aether-gateway.databaseUrl" -}}
{{- if .Values.postgres.url }}
{{- .Values.postgres.url }}
{{- else }}
{{- printf "jdbc:postgresql://%s:%v/%s" .Values.postgres.host .Values.postgres.port .Values.postgres.database }}
{{- end }}
{{- end }}

{{/* "true" for any value other than null and the empty string, so 0 counts as set. */}}
{{- define "aether-gateway.isSet" -}}
{{- if not (or (kindIs "invalid" .) (eq (toString .) "")) }}true{{- end }}
{{- end }}

{{- define "aether-gateway.validate" -}}
{{- $lite := include "aether-gateway.lite" . }}
{{- if and $lite .Values.autoscaling.enabled }}
{{- fail "autoscaling.enabled needs mode: full. Lite mode supports exactly one replica." }}
{{- end }}
{{- if not $lite }}
{{- if and (not .Values.postgres.url) (not .Values.postgres.host) (not (and .Values.postgres.existingSecret .Values.postgres.urlKey)) }}
{{- fail "Full mode needs Postgres: set postgres.host, postgres.url, or postgres.existingSecret with postgres.urlKey. Use mode: lite to run without Postgres and Redis." }}
{{- end }}
{{- if not .Values.redis.host }}
{{- fail "Full mode needs Redis: set redis.host. Use mode: lite to run without Postgres and Redis." }}
{{- end }}
{{- if and .Values.podDisruptionBudget.enabled (include "aether-gateway.isSet" .Values.podDisruptionBudget.minAvailable) (include "aether-gateway.isSet" .Values.podDisruptionBudget.maxUnavailable) }}
{{- fail "podDisruptionBudget: set minAvailable or maxUnavailable, not both (set the other to \"\")." }}
{{- end }}
{{- end }}
{{- if lt (int .Values.terminationGracePeriodSeconds) (add (int .Values.preStopSleepSeconds) 30) }}
{{- fail (printf "terminationGracePeriodSeconds (%v) must be at least preStopSleepSeconds (%v) + 30, the gateway's shutdown phase timeout, or in-flight streams are killed mid-drain." .Values.terminationGracePeriodSeconds .Values.preStopSleepSeconds) }}
{{- end }}
{{- end }}

{{/*
Seconds a step of the gateway's shutdown may take: the default, or the
setting's variable from extraEnv when that is in whole seconds.
  include "aether-gateway.shutdownSeconds" (dict "env" .Values.extraEnv "name" "AETHER_..." "default" "3")
*/}}
{{- define "aether-gateway.shutdownSeconds" -}}
{{- $seconds := .default }}
{{- $name := .name }}
{{- range .env }}
{{- if and (eq .name $name) (regexMatch "^[0-9]+s$" (toString .value)) }}
{{- $seconds = trimSuffix "s" .value }}
{{- end }}
{{- end }}
{{- $seconds }}
{{- end }}
