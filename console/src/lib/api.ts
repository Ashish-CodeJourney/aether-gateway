/**
 * Thin fetch wrapper for the gateway's admin API (ADR-009: the console
 * is a driving adapter, HTTP only, never the database directly).
 *
 * Field names below are deliberately snake_case, matching the wire
 * format exactly: gateway-proxy's application.yml sets
 * spring.jackson.property-naming-strategy: SNAKE_CASE globally, for
 * both serialization and deserialization, so every admin endpoint
 * (and every other endpoint in this project) speaks snake_case JSON -
 * confirmed live against the real running gateway, not assumed.
 */

export class AdminApiError extends Error {
  status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

async function request<T>(
  gatewayUrl: string,
  adminKey: string,
  path: string,
  init?: RequestInit,
): Promise<T> {
  const response = await fetch(`${gatewayUrl}${path}`, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      'X-Aether-Admin-Key': adminKey,
      ...init?.headers,
    },
  })
  if (!response.ok) {
    const body = await response.text().catch(() => '')
    throw new AdminApiError(response.status, body || response.statusText)
  }
  if (response.status === 204) return undefined as T
  return (await response.json()) as T
}

export interface ApiKeySummary {
  id: string
  name: string
  key_prefix: string
  tags: string[]
  rps_limit: number | null
  concurrency_limit: number | null
  monthly_token_budget: number | null
  monthly_usd_budget: string | null
  enabled: boolean
  created_at: string
  max_reasoning_budget_tokens: number | null
}

export interface CreatedApiKey {
  summary: ApiKeySummary
  raw_key: string
}

export interface CacheStats {
  namespace: string
  entry_count: number
}

export interface UsageAggregate {
  group_value: string
  request_count: number
  input_tokens: number
  output_tokens: number
  cost_usd: string
  saved_usd: string
}

export interface RequestLogEntry {
  id: string
  api_key_id: string
  route_alias: string | null
  provider: string | null
  model: string | null
  streamed: boolean
  cache_outcome: string
  similarity: number | null
  input_tokens: number | null
  output_tokens: number | null
  cost_usd: string | null
  saved_usd: string | null
  ttfb_ms: number | null
  total_ms: number | null
  status: string
  error_code: string | null
  created_at: string
}

export interface BatchJobSummary {
  id: string
  status: string
  provider: string
  route: string
  model: string
  createdAt: string
  total: number
  completed: number
  failed: number
  reservedTokens: number
  inputTokens?: number
  outputTokens?: number
  costUsd?: number
  customerId?: string
  featureId?: string
}

export interface SessionSummary {
  session_id: string
  turns: number
  input_tokens: number
  output_tokens: number
  total_tokens: number
  cost_usd: string
  started_at: string
  last_activity_at: string
  duration_ms: number
}

export interface SessionTurn {
  request_id: string
  created_at: string
  route_alias: string | null
  model: string | null
  provider: string | null
  status: string
  error_code: string | null
  input_tokens: number | null
  output_tokens: number | null
  cost_usd: string | null
  total_ms: number | null
  tool_calls: string[]
}

export interface SessionTimeline {
  session_id: string
  turns: SessionTurn[]
}

export interface BreakerStatus {
  provider: string
  model: string
  state: string
}

export interface PromptVersionResponse {
  prompt_id: string
  prompt_name: string
  version: number
}

export interface EvaluationExpectation {
  type: 'exact' | 'contains' | 'regex' | 'json_schema' | 'judge'
  value: string
}

export interface EvaluationSuite {
  gate_required: boolean
  cases: { name: string; variables: Record<string, string>; expect: EvaluationExpectation }[]
}

export interface EvaluationCaseResult {
  name: string
  passed: boolean
  output: string | null
  failure: string | null
  latency_ms: number
  cost_usd?: string | null
  input_tokens?: number | null
  output_tokens?: number | null
}

export interface EvaluationRun {
  id: string
  prompt: string
  version: number
  model: string
  min_score: number
  score: number
  passed: boolean
  created_at: string
  cases: EvaluationCaseResult[]
}

export type AnomalyAction = 'alert' | 'block'

export interface SpendAnomalyState {
  anomaly_action: AnomalyAction
  multiplier: number
  min_spend_usd: number
  paused: boolean
  paused_at: string | null
  resumed_at: string | null
  alert_count: number
  last_alert_at: string | null
}

export interface AbArmStats {
  route: string
  arm: string
  requests: number
  errors: number
  error_rate: number
  avg_latency_ms: number
  cost_usd: number
  avg_cost_usd: number
}

export interface ShadowRouteStats {
  route: string
  candidate_route: string
  mirrored: number
  errors: number
  error_rate: number
  avg_latency_ms: number
  avg_primary_latency_ms: number
  cost_usd: number
  judged: number
  avg_judge_score: number | null
}

export interface Experiments {
  ab_arms: AbArmStats[]
  shadows: ShadowRouteStats[]
}

export interface ShadowRecord {
  id: string
  candidate_route: string
  status: string
  error_code: string | null
  primary_latency_ms: number
  latency_ms: number
  input_tokens: number
  output_tokens: number
  cost_usd: number
  primary_output: string | null
  output: string | null
  judge_score: number | null
  judge_cost_usd: number
  created_at: string
}

export interface McpServer {
  name: string
  url: string
  credential_env: string | null
  created_at: string
}

export type McpOutcome =
  | 'ok'
  | 'tool_error'
  | 'denied'
  | 'upstream_error'
  | 'rate_limited'
  | 'response_too_large'
  | 'pii_blocked'

export interface McpToolCall {
  id: string
  api_key_id: string
  server: string
  tool: string
  arguments_sha256: string
  duration_ms: number
  outcome: McpOutcome | string
  session_id: string | null
  created_at: string
}

export interface McpAccess {
  servers: Record<string, string[]>
  tool_calls_per_minute: number | null
}

export const problemDetail = (error: unknown): string => {
  if (!(error instanceof Error)) return String(error)
  try {
    const parsed: unknown = JSON.parse(error.message)
    if (parsed && typeof parsed === 'object' && 'detail' in parsed && typeof parsed.detail === 'string') {
      return parsed.detail
    }
  } catch {
    return error.message
  }
  return error.message
}

export function createAdminApi(gatewayUrl: string, adminKey: string) {
  return {
    listApiKeys: () => request<ApiKeySummary[]>(gatewayUrl, adminKey, '/admin/api-keys'),
    createApiKey: (body: { name: string; tags: string[]; rps_limit?: number; concurrency_limit?: number; monthly_token_budget?: number; max_reasoning_budget_tokens?: number }) =>
      request<CreatedApiKey>(gatewayUrl, adminKey, '/admin/api-keys', { method: 'POST', body: JSON.stringify(body) }),
    updateApiKey: (id: string, body: { enabled?: boolean; max_reasoning_budget_tokens?: number }) =>
      request<ApiKeySummary>(gatewayUrl, adminKey, `/admin/api-keys/${id}`, { method: 'PATCH', body: JSON.stringify(body) }),
    deleteApiKey: (id: string) =>
      request<void>(gatewayUrl, adminKey, `/admin/api-keys/${id}`, { method: 'DELETE' }),

    ipAllowlist: (id: string) =>
      request<{ allowed_ips: string[] }>(gatewayUrl, adminKey, `/admin/api-keys/${id}/ip-allowlist`),
    setIpAllowlist: (id: string, allowedIps: string[]) =>
      request<{ allowed_ips: string[] }>(gatewayUrl, adminKey, `/admin/api-keys/${id}/ip-allowlist`, {
        method: 'PUT',
        body: JSON.stringify({ allowed_ips: allowedIps }),
      }),
    spendAnomaly: (id: string) =>
      request<SpendAnomalyState>(gatewayUrl, adminKey, `/admin/api-keys/${id}/spend-anomaly`),
    watchSpend: (id: string, body: { anomaly_action: AnomalyAction; multiplier?: number; min_spend_usd?: number }) =>
      request<SpendAnomalyState>(gatewayUrl, adminKey, `/admin/api-keys/${id}/spend-anomaly`, { method: 'PUT', body: JSON.stringify(body) }),
    stopWatchingSpend: (id: string) =>
      request<void>(gatewayUrl, adminKey, `/admin/api-keys/${id}/spend-anomaly`, { method: 'DELETE' }),
    unpauseKey: (id: string) =>
      request<SpendAnomalyState>(gatewayUrl, adminKey, `/admin/api-keys/${id}/spend-anomaly/unpause`, { method: 'POST' }),

    cacheStats: (namespace: string) =>
      request<CacheStats>(gatewayUrl, adminKey, `/admin/cache/stats?namespace=${encodeURIComponent(namespace)}`),
    invalidateCache: (namespace: string, prefix: string) =>
      request<{ namespace: string; removed: number }>(
        gatewayUrl,
        adminKey,
        `/admin/cache?namespace=${encodeURIComponent(namespace)}&prefix=${encodeURIComponent(prefix)}`,
        { method: 'DELETE' },
      ),

    usage: (from: string, to: string, groupBy: string) =>
      request<UsageAggregate[]>(gatewayUrl, adminKey, `/admin/usage?from=${from}&to=${to}&groupBy=${groupBy}`),

    recentRequests: (limit = 100) =>
      request<RequestLogEntry[]>(gatewayUrl, adminKey, `/admin/requests?limit=${limit}`),

    batches: (keyId: string, limit = 50) =>
      request<BatchJobSummary[]>(gatewayUrl, adminKey, `/admin/api-keys/${keyId}/batches?limit=${limit}`),
    sessions: (keyId: string, limit = 50) =>
      request<SessionSummary[]>(gatewayUrl, adminKey, `/admin/api-keys/${keyId}/sessions?limit=${limit}`),
    sessionTimeline: (keyId: string, sessionId: string) =>
      request<SessionTimeline>(gatewayUrl, adminKey, `/admin/api-keys/${keyId}/sessions/${encodeURIComponent(sessionId)}`),

    experiments: () => request<Experiments>(gatewayUrl, adminKey, '/admin/experiments'),
    shadowRecords: (route: string, limit = 20) =>
      request<ShadowRecord[]>(gatewayUrl, adminKey, `/admin/experiments/shadow/${encodeURIComponent(route)}/records?limit=${limit}`),
    mcpServers: () => request<McpServer[]>(gatewayUrl, adminKey, '/admin/mcp/servers'),
    registerMcpServer: (body: { name: string; url: string; credential_env?: string }) =>
      request<McpServer>(gatewayUrl, adminKey, '/admin/mcp/servers', { method: 'POST', body: JSON.stringify(body) }),
    deleteMcpServer: (name: string) =>
      request<void>(gatewayUrl, adminKey, `/admin/mcp/servers/${encodeURIComponent(name)}`, { method: 'DELETE' }),
    mcpToolCalls: (limit = 50) =>
      request<McpToolCall[]>(gatewayUrl, adminKey, `/admin/mcp/tool-calls?limit=${limit}`),
    mcpAccess: (id: string) => request<McpAccess>(gatewayUrl, adminKey, `/admin/api-keys/${id}/mcp-access`),
    setMcpAccess: (id: string, body: McpAccess) =>
      request<McpAccess>(gatewayUrl, adminKey, `/admin/api-keys/${id}/mcp-access`, { method: 'PUT', body: JSON.stringify(body) }),

    providerHealth: () => request<BreakerStatus[]>(gatewayUrl, adminKey, '/admin/providers/health'),

    createPrompt: (name: string) =>
      request<PromptVersionResponse>(gatewayUrl, adminKey, '/admin/prompts', { method: 'POST', body: JSON.stringify({ name }) }),
    createPromptVersion: (name: string, template: { role: string; content: string }[], variables: string[]) =>
      request<PromptVersionResponse>(gatewayUrl, adminKey, `/admin/prompts/${encodeURIComponent(name)}/versions`, {
        method: 'POST',
        body: JSON.stringify({ template, variables }),
      }),
    setPromptAlias: (name: string, alias: string, version: number) =>
      request<void>(gatewayUrl, adminKey, `/admin/prompts/${encodeURIComponent(name)}/aliases/${encodeURIComponent(alias)}`, {
        method: 'PUT',
        body: JSON.stringify({ version }),
      }),
    evaluationSuite: (name: string) =>
      request<EvaluationSuite>(gatewayUrl, adminKey, `/admin/prompts/${encodeURIComponent(name)}/evaluation`),
    evaluatePromptVersion: (name: string, version: number, body: { model: string; min_score?: number; judge_model?: string }) =>
      request<EvaluationRun>(gatewayUrl, adminKey, `/admin/prompts/${encodeURIComponent(name)}/versions/${version}/evaluate`, {
        method: 'POST',
        body: JSON.stringify(body),
      }),
    evaluationRuns: (name: string, version: number) =>
      request<EvaluationRun[]>(gatewayUrl, adminKey, `/admin/prompts/${encodeURIComponent(name)}/versions/${version}/evaluations`),
  }
}

export type AdminApi = ReturnType<typeof createAdminApi>
