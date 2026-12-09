import { afterEach, describe, expect, it, vi } from 'vitest'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { SettingsProvider } from '@/lib/settings'
import type { ApiKeySummary, McpServer, McpToolCall } from '@/lib/api'
import { McpScreen } from './McpScreen'

type Recorded = { method: string; path: string; body: unknown }

type Route = { method: string; path: string; status?: number; body?: unknown }

const aServer = (overrides: Partial<McpServer> = {}): McpServer => ({
  name: 'github',
  url: 'https://mcp.example.com/github',
  credential_env: 'GITHUB_TOKEN',
  created_at: '2026-12-01T10:00:00Z',
  ...overrides,
})

const aToolCall = (overrides: Partial<McpToolCall> = {}): McpToolCall => ({
  id: 'call-1',
  api_key_id: 'key-1',
  server: 'github',
  tool: 'search_issues',
  arguments_sha256: 'abc',
  duration_ms: 42,
  outcome: 'ok',
  session_id: 'sess-9',
  created_at: '2026-12-01T10:05:00Z',
  ...overrides,
})

const aKey = (overrides: Partial<ApiKeySummary> = {}): ApiKeySummary => ({
  id: 'key-1',
  name: 'support-bot',
  key_prefix: 'ae_abc',
  tags: [],
  rps_limit: null,
  concurrency_limit: null,
  monthly_token_budget: null,
  monthly_usd_budget: null,
  enabled: true,
  created_at: '2026-12-01T09:00:00Z',
  max_reasoning_budget_tokens: null,
  ...overrides,
})

const fakeGateway = (routes: Route[]) => {
  const calls: Recorded[] = []
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
    const url = new URL(input)
    const method = init?.method ?? 'GET'
    const path = url.pathname + url.search
    calls.push({ method, path, body: init?.body ? JSON.parse(String(init.body)) : undefined })
    const route = routes.find((r) => r.method === method && (r.path === path || r.path === url.pathname))
    const status = route?.status ?? (route ? 200 : 404)
    return new Response(route?.body === undefined ? null : JSON.stringify(route.body), {
      status: status === 200 && route?.body === undefined ? 204 : status,
    })
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

const baseRoutes = (overrides: Route[] = []): Route[] => [
  ...overrides,
  { method: 'GET', path: '/admin/mcp/servers', body: [aServer()] },
  { method: 'GET', path: '/admin/mcp/tool-calls', body: [aToolCall()] },
  { method: 'GET', path: '/admin/api-keys', body: [aKey()] },
  {
    method: 'GET',
    path: '/admin/api-keys/key-1/mcp-access',
    body: { servers: { github: ['search_issues', 'get_issue'] }, tool_calls_per_minute: 30 },
  },
]

const renderScreen = () =>
  render(
    <SettingsProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <McpScreen />
      </QueryClientProvider>
    </SettingsProvider>,
  )

afterEach(() => vi.unstubAllGlobals())

describe('MCP screen', () => {
  it('lists registered servers', async () => {
    fakeGateway(baseRoutes())
    renderScreen()
    const table = await screen.findByRole('table', { name: 'MCP servers' })
    expect(await within(table).findByText('https://mcp.example.com/github')).toBeInTheDocument()
    expect(within(table).getByText('GITHUB_TOKEN')).toBeInTheDocument()
  })

  it('registers a server with an optional credential env var', async () => {
    const calls = fakeGateway(baseRoutes([{ method: 'POST', path: '/admin/mcp/servers', status: 201, body: aServer({ name: 'jira' }) }]))
    renderScreen()
    const user = userEvent.setup()
    await user.type(screen.getByLabelText('Server name'), 'jira')
    await user.type(screen.getByLabelText('Server URL'), 'https://mcp.example.com/jira')
    await user.click(screen.getByRole('button', { name: 'Register' }))
    await waitFor(() =>
      expect(calls).toContainEqual({
        method: 'POST',
        path: '/admin/mcp/servers',
        body: { name: 'jira', url: 'https://mcp.example.com/jira' },
      }),
    )
  })

  it('shows the gateway reason when a server URL is rejected', async () => {
    fakeGateway(
      baseRoutes([
        {
          method: 'POST',
          path: '/admin/mcp/servers',
          status: 400,
          body: { title: 'invalid_request', status: 400, detail: 'URL resolves to a private address' },
        },
      ]),
    )
    renderScreen()
    const user = userEvent.setup()
    await user.type(screen.getByLabelText('Server name'), 'evil')
    await user.type(screen.getByLabelText('Server URL'), 'http://10.0.0.1')
    await user.click(screen.getByRole('button', { name: 'Register' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('URL resolves to a private address')
  })

  it('deletes a server', async () => {
    const calls = fakeGateway(baseRoutes([{ method: 'DELETE', path: '/admin/mcp/servers/github' }]))
    renderScreen()
    const table = await screen.findByRole('table', { name: 'MCP servers' })
    await userEvent.setup().click(await within(table).findByRole('button', { name: 'Delete github' }))
    await waitFor(() => expect(calls).toContainEqual({ method: 'DELETE', path: '/admin/mcp/servers/github', body: undefined }))
  })

  it('shows the tool-call audit with outcomes', async () => {
    fakeGateway(
      baseRoutes([
        {
          method: 'GET',
          path: '/admin/mcp/tool-calls',
          body: [aToolCall(), aToolCall({ id: 'call-2', tool: 'delete_repo', outcome: 'denied', duration_ms: 3, session_id: null })],
        },
      ]),
    )
    renderScreen()
    const table = await screen.findByRole('table', { name: 'MCP tool calls' })
    expect(await within(table).findByText('delete_repo')).toBeInTheDocument()
    expect(within(table).getByText('denied')).toBeInTheDocument()
    expect(within(table).getByText('ok')).toBeInTheDocument()
    expect(within(table).getByText('42 ms')).toBeInTheDocument()
    expect(within(table).getByText('sess-9')).toBeInTheDocument()
  })

  it('loads and saves a key\'s MCP grants and tool-call rate', async () => {
    const calls = fakeGateway(
      baseRoutes([{ method: 'PUT', path: '/admin/api-keys/key-1/mcp-access', body: { servers: {}, tool_calls_per_minute: null } }]),
    )
    renderScreen()
    const user = userEvent.setup()
    await screen.findByRole('option', { name: 'support-bot' })
    await user.selectOptions(screen.getByLabelText('API key'), 'key-1')
    const tools = await screen.findByLabelText('Tools for github')
    await waitFor(() => expect(tools).toHaveValue('search_issues, get_issue'))
    expect(screen.getByLabelText('Tool calls per minute')).toHaveValue(30)

    await user.clear(tools)
    await user.type(tools, '*')
    await user.clear(screen.getByLabelText('Tool calls per minute'))
    await user.click(screen.getByRole('button', { name: 'Save access' }))
    await waitFor(() =>
      expect(calls).toContainEqual({
        method: 'PUT',
        path: '/admin/api-keys/key-1/mcp-access',
        body: { servers: { github: ['*'] }, tool_calls_per_minute: null },
      }),
    )
  })

  it('drops servers with no tools from the saved grants', async () => {
    const calls = fakeGateway(
      baseRoutes([{ method: 'PUT', path: '/admin/api-keys/key-1/mcp-access', body: { servers: {}, tool_calls_per_minute: 30 } }]),
    )
    renderScreen()
    const user = userEvent.setup()
    await screen.findByRole('option', { name: 'support-bot' })
    await user.selectOptions(screen.getByLabelText('API key'), 'key-1')
    const tools = await screen.findByLabelText('Tools for github')
    await waitFor(() => expect(tools).toHaveValue('search_issues, get_issue'))
    await user.clear(tools)
    await user.click(screen.getByRole('button', { name: 'Save access' }))
    await waitFor(() =>
      expect(calls).toContainEqual({
        method: 'PUT',
        path: '/admin/api-keys/key-1/mcp-access',
        body: { servers: {}, tool_calls_per_minute: 30 },
      }),
    )
  })
})
