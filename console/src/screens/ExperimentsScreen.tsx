import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useAdminApi } from '@/lib/useAdminApi'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'

const percent = (rate: number) => `${(rate * 100).toFixed(1)}%`
const millis = (ms: number) => `${Math.round(ms)} ms`
const dollars = (usd: number) => `$${Number(usd).toFixed(6)}`

function ShadowRecords({ route }: { route: string }) {
  const api = useAdminApi()
  const recordsQuery = useQuery({
    queryKey: ['shadow-records', route],
    queryFn: () => api.shadowRecords(route, 20),
  })

  if (recordsQuery.isLoading) return <p>Loading...</p>
  if (recordsQuery.isError) return <p className="text-destructive">Failed to load: {(recordsQuery.error as Error).message}</p>
  return (
    <div className="overflow-x-auto">
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>Time</TableHead>
            <TableHead>Status</TableHead>
            <TableHead>Primary ms</TableHead>
            <TableHead>Shadow ms</TableHead>
            <TableHead>Cost</TableHead>
            <TableHead>Judge</TableHead>
            <TableHead>Primary answer</TableHead>
            <TableHead>Shadow answer</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {(recordsQuery.data ?? []).map((record) => (
            <TableRow key={record.id}>
              <TableCell>{new Date(record.created_at).toLocaleTimeString()}</TableCell>
              <TableCell>
                <Badge variant={record.status === 'OK' ? 'default' : 'destructive'}>{record.status}</Badge>
              </TableCell>
              <TableCell>{record.primary_latency_ms}</TableCell>
              <TableCell>{record.latency_ms}</TableCell>
              <TableCell>{dollars(Number(record.cost_usd) + Number(record.judge_cost_usd))}</TableCell>
              <TableCell>{record.judge_score ?? '-'}</TableCell>
              <TableCell className="max-w-64 truncate" title={record.primary_output ?? ''}>{record.primary_output ?? '-'}</TableCell>
              <TableCell className="max-w-64 truncate" title={record.output ?? ''}>{record.output ?? '-'}</TableCell>
            </TableRow>
          ))}
          {recordsQuery.data?.length === 0 && (
            <TableRow>
              <TableCell colSpan={8} className="text-center text-muted-foreground">
                No shadow records yet.
              </TableCell>
            </TableRow>
          )}
        </TableBody>
      </Table>
    </div>
  )
}

export function ExperimentsScreen() {
  const api = useAdminApi()
  const [openRoute, setOpenRoute] = useState<string | null>(null)

  const experimentsQuery = useQuery({
    queryKey: ['experiments'],
    queryFn: () => api.experiments(),
    refetchInterval: 10000,
  })

  if (experimentsQuery.isLoading) return <p>Loading...</p>
  if (experimentsQuery.isError) {
    return <p className="text-destructive">Failed to load: {(experimentsQuery.error as Error).message}</p>
  }
  const { ab_arms: arms = [], shadows = [] } = experimentsQuery.data ?? { ab_arms: [], shadows: [] }

  return (
    <div className="space-y-4">
      <Card>
        <CardHeader>
          <CardTitle>A/B arms</CardTitle>
        </CardHeader>
        <CardContent className="overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Route</TableHead>
                <TableHead>Arm</TableHead>
                <TableHead>Requests</TableHead>
                <TableHead>Error rate</TableHead>
                <TableHead>Avg latency</TableHead>
                <TableHead>Total cost</TableHead>
                <TableHead>Avg cost</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {arms.map((arm) => (
                <TableRow key={`${arm.route}/${arm.arm}`}>
                  <TableCell>{arm.route}</TableCell>
                  <TableCell>{arm.arm}</TableCell>
                  <TableCell>{arm.requests}</TableCell>
                  <TableCell>{percent(arm.error_rate)}</TableCell>
                  <TableCell>{millis(arm.avg_latency_ms)}</TableCell>
                  <TableCell>{dollars(arm.cost_usd)}</TableCell>
                  <TableCell>{dollars(arm.avg_cost_usd)}</TableCell>
                </TableRow>
              ))}
              {arms.length === 0 && (
                <TableRow>
                  <TableCell colSpan={7} className="text-center text-muted-foreground">
                    No A/B traffic logged yet.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </CardContent>
      </Card>

      <Card>
        <CardHeader>
          <CardTitle>Shadow traffic</CardTitle>
        </CardHeader>
        <CardContent className="space-y-4 overflow-x-auto">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Route</TableHead>
                <TableHead>Candidate</TableHead>
                <TableHead>Mirrored</TableHead>
                <TableHead>Candidate error rate</TableHead>
                <TableHead>Primary avg latency</TableHead>
                <TableHead>Candidate avg latency</TableHead>
                <TableHead>Shadow spend</TableHead>
                <TableHead>Judge score</TableHead>
                <TableHead />
              </TableRow>
            </TableHeader>
            <TableBody>
              {shadows.map((shadow) => (
                <TableRow key={`${shadow.route}/${shadow.candidate_route}`}>
                  <TableCell>{shadow.route}</TableCell>
                  <TableCell>{shadow.candidate_route}</TableCell>
                  <TableCell>{shadow.mirrored}</TableCell>
                  <TableCell>{percent(shadow.error_rate)}</TableCell>
                  <TableCell>{millis(shadow.avg_primary_latency_ms)}</TableCell>
                  <TableCell>{millis(shadow.avg_latency_ms)}</TableCell>
                  <TableCell>{dollars(shadow.cost_usd)}</TableCell>
                  <TableCell>
                    {shadow.avg_judge_score === null ? '-' : `${shadow.avg_judge_score.toFixed(1)} / 10 (${shadow.judged})`}
                  </TableCell>
                  <TableCell>
                    <Button
                      variant="outline"
                      size="sm"
                      onClick={() => setOpenRoute(openRoute === shadow.route ? null : shadow.route)}
                    >
                      {openRoute === shadow.route ? 'Hide records' : 'Records'}
                    </Button>
                  </TableCell>
                </TableRow>
              ))}
              {shadows.length === 0 && (
                <TableRow>
                  <TableCell colSpan={9} className="text-center text-muted-foreground">
                    No shadow traffic yet. Add a shadow block to a route in routing.yaml.
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
          {openRoute && <ShadowRecords route={openRoute} />}
        </CardContent>
      </Card>
    </div>
  )
}
