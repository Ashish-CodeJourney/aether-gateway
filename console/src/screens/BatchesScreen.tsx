import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useAdminApi } from '@/lib/useAdminApi'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Badge } from '@/components/ui/badge'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'

const FINISHED = ['completed', 'failed', 'expired', 'cancelled']

function statusVariant(status: string) {
  if (status === 'completed') return 'default' as const
  if (FINISHED.includes(status)) return 'destructive' as const
  return 'secondary' as const
}

export function BatchesScreen() {
  const api = useAdminApi()
  const [keyId, setKeyId] = useState('')

  const keysQuery = useQuery({ queryKey: ['api-keys'], queryFn: api.listApiKeys })
  const batchesQuery = useQuery({
    queryKey: ['batches', keyId],
    queryFn: () => api.batches(keyId),
    enabled: keyId !== '',
    refetchInterval: 15000,
  })

  return (
    <Card>
      <CardHeader>
        <CardTitle>Batch jobs</CardTitle>
      </CardHeader>
      <CardContent>
        <label className="mb-1 block text-sm text-muted-foreground" htmlFor="batch-key">
          API key
        </label>
        <select
          id="batch-key"
          className="mb-4 rounded-md border bg-background px-3 py-2 text-sm"
          value={keyId}
          onChange={(e) => setKeyId(e.target.value)}
        >
          <option value="">Choose a key</option>
          {keysQuery.data?.map((key) => (
            <option key={key.id} value={key.id}>
              {key.name} ({key.key_prefix})
            </option>
          ))}
        </select>

        {batchesQuery.isLoading && <p>Loading...</p>}
        {batchesQuery.isError && <p className="text-destructive">Failed to load: {(batchesQuery.error as Error).message}</p>}
        {batchesQuery.data && (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Batch</TableHead>
                <TableHead>Status</TableHead>
                <TableHead>Route / provider</TableHead>
                <TableHead>Requests (ok / failed / total)</TableHead>
                <TableHead>Tokens</TableHead>
                <TableHead>Cost</TableHead>
                <TableHead>Created</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {batchesQuery.data.map((batch) => (
                <TableRow key={batch.id}>
                  <TableCell className="font-mono text-xs">{batch.id}</TableCell>
                  <TableCell>
                    <Badge variant={statusVariant(batch.status)}>{batch.status}</Badge>
                  </TableCell>
                  <TableCell>
                    {batch.route} / {batch.provider}
                  </TableCell>
                  <TableCell>
                    {batch.completed} / {batch.failed} / {batch.total}
                  </TableCell>
                  <TableCell>
                    {batch.inputTokens !== undefined
                      ? batch.inputTokens + (batch.outputTokens ?? 0)
                      : `${batch.reservedTokens} reserved`}
                  </TableCell>
                  <TableCell>{batch.costUsd !== undefined ? `$${batch.costUsd}` : '-'}</TableCell>
                  <TableCell>{new Date(batch.createdAt).toLocaleString()}</TableCell>
                </TableRow>
              ))}
              {batchesQuery.data.length === 0 && (
                <TableRow>
                  <TableCell colSpan={7} className="text-center text-muted-foreground">
                    No batches for this key yet. Submit one through /v1/batches or /v1/messages/batches.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        )}
      </CardContent>
    </Card>
  )
}
