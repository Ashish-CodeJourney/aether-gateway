import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useAdminApi } from '@/lib/useAdminApi'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Badge } from '@/components/ui/badge'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'

function SessionTimeline({ keyId, sessionId }: { keyId: string; sessionId: string }) {
  const api = useAdminApi()
  const timelineQuery = useQuery({
    queryKey: ['session-timeline', keyId, sessionId],
    queryFn: () => api.sessionTimeline(keyId, sessionId),
  })

  return (
    <Card className="mt-4">
      <CardHeader>
        <CardTitle>Timeline: {sessionId}</CardTitle>
      </CardHeader>
      <CardContent>
        {timelineQuery.isLoading && <p>Loading...</p>}
        {timelineQuery.isError && <p className="text-destructive">Failed to load: {(timelineQuery.error as Error).message}</p>}
        {timelineQuery.data && (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Time</TableHead>
                <TableHead>Model</TableHead>
                <TableHead>Provider</TableHead>
                <TableHead>Tokens</TableHead>
                <TableHead>Cost</TableHead>
                <TableHead>Tool calls</TableHead>
                <TableHead>Status</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {timelineQuery.data.turns.map((turn) => (
                <TableRow key={turn.request_id}>
                  <TableCell>{new Date(turn.created_at).toLocaleTimeString()}</TableCell>
                  <TableCell>{turn.model ?? '-'}</TableCell>
                  <TableCell>{turn.provider ?? '-'}</TableCell>
                  <TableCell>{(turn.input_tokens ?? 0) + (turn.output_tokens ?? 0)}</TableCell>
                  <TableCell>{turn.cost_usd ? `$${turn.cost_usd}` : '-'}</TableCell>
                  <TableCell>{turn.tool_calls.length > 0 ? turn.tool_calls.join(', ') : '-'}</TableCell>
                  <TableCell>
                    <Badge variant={turn.status === 'OK' ? 'default' : 'destructive'}>{turn.error_code ?? turn.status}</Badge>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </CardContent>
    </Card>
  )
}

export function SessionsScreen() {
  const api = useAdminApi()
  const [keyId, setKeyId] = useState('')
  const [selectedSession, setSelectedSession] = useState<string | null>(null)

  const keysQuery = useQuery({ queryKey: ['api-keys'], queryFn: api.listApiKeys })
  const sessionsQuery = useQuery({
    queryKey: ['sessions', keyId],
    queryFn: () => api.sessions(keyId),
    enabled: keyId !== '',
    refetchInterval: 10000,
  })

  return (
    <Card>
      <CardHeader>
        <CardTitle>Agent sessions</CardTitle>
      </CardHeader>
      <CardContent>
        <label className="mb-1 block text-sm text-muted-foreground" htmlFor="session-key">
          API key
        </label>
        <select
          id="session-key"
          className="mb-4 rounded-md border bg-background px-3 py-2 text-sm"
          value={keyId}
          onChange={(e) => {
            setKeyId(e.target.value)
            setSelectedSession(null)
          }}
        >
          <option value="">Choose a key</option>
          {keysQuery.data?.map((key) => (
            <option key={key.id} value={key.id}>
              {key.name} ({key.key_prefix})
            </option>
          ))}
        </select>

        {sessionsQuery.isLoading && <p>Loading...</p>}
        {sessionsQuery.isError && <p className="text-destructive">Failed to load: {(sessionsQuery.error as Error).message}</p>}
        {sessionsQuery.data && (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Session</TableHead>
                <TableHead>Turns</TableHead>
                <TableHead>Tokens</TableHead>
                <TableHead>Cost</TableHead>
                <TableHead>Duration</TableHead>
                <TableHead>Last activity</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {sessionsQuery.data.map((session) => (
                <TableRow
                  key={session.session_id}
                  className="cursor-pointer"
                  onClick={() => setSelectedSession(session.session_id)}
                >
                  <TableCell>{session.session_id}</TableCell>
                  <TableCell>{session.turns}</TableCell>
                  <TableCell>{session.total_tokens}</TableCell>
                  <TableCell>${session.cost_usd}</TableCell>
                  <TableCell>{(session.duration_ms / 1000).toFixed(1)}s</TableCell>
                  <TableCell>{new Date(session.last_activity_at).toLocaleString()}</TableCell>
                </TableRow>
              ))}
              {sessionsQuery.data.length === 0 && (
                <TableRow>
                  <TableCell colSpan={6} className="text-center text-muted-foreground">
                    No sessions for this key yet. Send requests with an X-Aether-Session-Id header.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        )}

        {selectedSession && <SessionTimeline keyId={keyId} sessionId={selectedSession} />}
      </CardContent>
    </Card>
  )
}
