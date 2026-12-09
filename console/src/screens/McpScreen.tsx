import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAdminApi } from '@/lib/useAdminApi'
import { problemDetail, type McpAccess } from '@/lib/api'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Badge } from '@/components/ui/badge'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { toast } from 'sonner'

type BadgeVariant = 'default' | 'secondary' | 'destructive' | 'outline'

const outcomeVariant = (outcome: string): BadgeVariant => {
  if (outcome === 'ok') return 'default'
  if (outcome === 'tool_error' || outcome === 'rate_limited') return 'secondary'
  if (outcome === 'response_too_large') return 'outline'
  return 'destructive'
}

const parseTools = (text: string): string[] =>
  text.split(',').map((tool) => tool.trim()).filter((tool) => tool !== '')

const optionalInt = (text: string): number | null => (text.trim() === '' ? null : Number(text))

export function McpScreen() {
  return (
    <div className="space-y-4">
      <ServersSection />
      <AccessSection />
      <ToolCallsSection />
    </div>
  )
}

function ServersSection() {
  const api = useAdminApi()
  const queryClient = useQueryClient()
  const [name, setName] = useState('')
  const [url, setUrl] = useState('')
  const [credentialEnv, setCredentialEnv] = useState('')
  const servers = useQuery({ queryKey: ['mcp-servers'], queryFn: () => api.mcpServers() })

  const register = useMutation({
    mutationFn: () =>
      api.registerMcpServer({
        name: name.trim(),
        url: url.trim(),
        ...(credentialEnv.trim() === '' ? {} : { credential_env: credentialEnv.trim() }),
      }),
    onSuccess: () => {
      setName('')
      setUrl('')
      setCredentialEnv('')
      queryClient.invalidateQueries({ queryKey: ['mcp-servers'] })
      toast.success('MCP server registered')
    },
  })

  const remove = useMutation({
    mutationFn: (serverName: string) => api.deleteMcpServer(serverName),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['mcp-servers'] }),
    onError: (error) => toast.error(`Failed to delete server: ${problemDetail(error)}`),
  })

  return (
    <Card>
      <CardHeader>
        <CardTitle>MCP servers</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        <div className="flex gap-2">
          <Input aria-label="Server name" placeholder="Name" value={name} onChange={(e) => setName(e.target.value)} />
          <Input aria-label="Server URL" placeholder="https://..." value={url} onChange={(e) => setUrl(e.target.value)} />
          <Input
            aria-label="Credential environment variable"
            placeholder="Credential env var (optional)"
            value={credentialEnv}
            onChange={(e) => setCredentialEnv(e.target.value)}
          />
          <Button disabled={!name.trim() || !url.trim() || register.isPending} onClick={() => register.mutate()}>
            Register
          </Button>
        </div>
        {register.isError && (
          <p role="alert" className="text-sm text-destructive">
            Failed to register server: {problemDetail(register.error)}
          </p>
        )}
        {servers.isError && <p className="text-destructive">Failed to load servers: {problemDetail(servers.error)}</p>}
        <Table aria-label="MCP servers">
          <TableHeader>
            <TableRow>
              <TableHead>Name</TableHead>
              <TableHead>URL</TableHead>
              <TableHead>Credential env</TableHead>
              <TableHead>Registered</TableHead>
              <TableHead>Actions</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {(servers.data ?? []).map((server) => (
              <TableRow key={server.name}>
                <TableCell>{server.name}</TableCell>
                <TableCell>
                  <code>{server.url}</code>
                </TableCell>
                <TableCell>{server.credential_env ?? '-'}</TableCell>
                <TableCell>{server.created_at}</TableCell>
                <TableCell>
                  <Button
                    size="sm"
                    variant="destructive"
                    aria-label={`Delete ${server.name}`}
                    onClick={() => remove.mutate(server.name)}
                  >
                    Delete
                  </Button>
                </TableCell>
              </TableRow>
            ))}
            {servers.data?.length === 0 && (
              <TableRow>
                <TableCell colSpan={5} className="text-center text-muted-foreground">
                  No MCP servers registered.
                </TableCell>
              </TableRow>
            )}
          </TableBody>
        </Table>
      </CardContent>
    </Card>
  )
}

function AccessSection() {
  const api = useAdminApi()
  const [keyId, setKeyId] = useState('')
  const keys = useQuery({ queryKey: ['api-keys'], queryFn: () => api.listApiKeys() })

  return (
    <Card>
      <CardHeader>
        <CardTitle>Key access</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        <p className="text-sm text-muted-foreground">
          Grant a key tools per server, separated by commas; use * for every tool. Leave tools empty to deny the server.
          Leave the rate empty for unlimited tool calls.
        </p>
        <select
          aria-label="API key"
          className="rounded-md border bg-background px-2 py-1 text-sm"
          value={keyId}
          onChange={(e) => setKeyId(e.target.value)}
        >
          <option value="">Select a key</option>
          {(keys.data ?? []).map((key) => (
            <option key={key.id} value={key.id}>
              {key.name}
            </option>
          ))}
        </select>
        {keyId && <AccessEditor key={keyId} keyId={keyId} />}
      </CardContent>
    </Card>
  )
}

function AccessEditor({ keyId }: { keyId: string }) {
  const api = useAdminApi()
  const queryClient = useQueryClient()
  const [toolDrafts, setToolDrafts] = useState<Readonly<Record<string, string>>>({})
  const [rateDraft, setRateDraft] = useState<string | null>(null)
  const servers = useQuery({ queryKey: ['mcp-servers'], queryFn: () => api.mcpServers() })
  const access = useQuery({ queryKey: ['mcp-access', keyId], queryFn: () => api.mcpAccess(keyId) })

  const save = useMutation({
    mutationFn: (body: McpAccess) => api.setMcpAccess(keyId, body),
    onSuccess: () => {
      setToolDrafts({})
      setRateDraft(null)
      queryClient.invalidateQueries({ queryKey: ['mcp-access', keyId] })
      toast.success('MCP access saved')
    },
    onError: (error) => toast.error(`Failed to save MCP access: ${problemDetail(error)}`),
  })

  if (access.isLoading) return <p>Loading...</p>
  if (access.isError) return <p className="text-destructive">Failed to load access: {problemDetail(access.error)}</p>

  const granted = access.data?.servers ?? {}
  const serverNames = [...new Set([...(servers.data ?? []).map((s) => s.name), ...Object.keys(granted)])]
  const toolsText = (server: string) => toolDrafts[server] ?? (granted[server] ?? []).join(', ')
  const rateText = rateDraft ?? (access.data?.tool_calls_per_minute?.toString() ?? '')

  const submit = () =>
    save.mutate({
      servers: Object.fromEntries(
        serverNames.map((server) => [server, parseTools(toolsText(server))] as const).filter(([, tools]) => tools.length > 0),
      ),
      tool_calls_per_minute: optionalInt(rateText),
    })

  return (
    <div className="space-y-2">
      {serverNames.length === 0 && <p className="text-sm text-muted-foreground">Register an MCP server first.</p>}
      {serverNames.map((server) => (
        <div key={server} className="flex items-center gap-2">
          <span className="w-40 text-sm font-medium">{server}</span>
          <Input
            aria-label={`Tools for ${server}`}
            placeholder="tool_a, tool_b or *"
            value={toolsText(server)}
            onChange={(e) => setToolDrafts({ ...toolDrafts, [server]: e.target.value })}
          />
        </div>
      ))}
      <div className="flex items-center gap-2">
        <Input
          type="number"
          min={1}
          aria-label="Tool calls per minute"
          placeholder="Tool calls per minute (empty = unlimited)"
          value={rateText}
          onChange={(e) => setRateDraft(e.target.value)}
        />
        <Button disabled={save.isPending} onClick={submit}>
          Save access
        </Button>
      </div>
    </div>
  )
}

function ToolCallsSection() {
  const api = useAdminApi()
  const calls = useQuery({ queryKey: ['mcp-tool-calls'], queryFn: () => api.mcpToolCalls(100), refetchInterval: 10_000 })

  return (
    <Card>
      <CardHeader>
        <CardTitle>Tool-call audit</CardTitle>
      </CardHeader>
      <CardContent>
        {calls.isError && <p className="text-destructive">Failed to load tool calls: {problemDetail(calls.error)}</p>}
        <Table aria-label="MCP tool calls">
          <TableHeader>
            <TableRow>
              <TableHead>Time</TableHead>
              <TableHead>Key</TableHead>
              <TableHead>Server</TableHead>
              <TableHead>Tool</TableHead>
              <TableHead>Outcome</TableHead>
              <TableHead>Duration</TableHead>
              <TableHead>Session</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {(calls.data ?? []).map((call) => (
              <TableRow key={call.id}>
                <TableCell>{call.created_at}</TableCell>
                <TableCell>
                  <code>{call.api_key_id}</code>
                </TableCell>
                <TableCell>{call.server}</TableCell>
                <TableCell>{call.tool}</TableCell>
                <TableCell>
                  <Badge variant={outcomeVariant(call.outcome)}>{call.outcome}</Badge>
                </TableCell>
                <TableCell>{call.duration_ms} ms</TableCell>
                <TableCell>{call.session_id ?? '-'}</TableCell>
              </TableRow>
            ))}
            {calls.data?.length === 0 && (
              <TableRow>
                <TableCell colSpan={7} className="text-center text-muted-foreground">
                  No tool calls yet.
                </TableCell>
              </TableRow>
            )}
          </TableBody>
        </Table>
      </CardContent>
    </Card>
  )
}
