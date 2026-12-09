import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAdminApi } from '@/lib/useAdminApi'
import { AdminApiError, type AnomalyAction, type ApiKeySummary } from '@/lib/api'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Badge } from '@/components/ui/badge'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle, DialogTrigger } from '@/components/ui/dialog'
import { toast } from 'sonner'

const parseEntries = (text: string): string[] =>
  text.split(/[\s,]+/).map((entry) => entry.trim()).filter((entry) => entry !== '')

const optionalNumber = (text: string): number | undefined =>
  text.trim() === '' ? undefined : Number(text)

const toChoice = (value: string): AnomalyAction | 'off' =>
  value === 'alert' || value === 'block' ? value : 'off'

const notWatched = (error: unknown): boolean => error instanceof AdminApiError && error.status === 404

export function KeyProtectionDialog({ apiKey }: { apiKey: ApiKeySummary }) {
  const [open, setOpen] = useState(false)
  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogTrigger asChild>
        <Button size="sm" variant="outline">Protection</Button>
      </DialogTrigger>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Protection for {apiKey.name}</DialogTitle>
          <DialogDescription>
            Limit where the key may be used from, and alert on or pause it when its spend spikes.
          </DialogDescription>
        </DialogHeader>
        {open && <IpAllowlistSection keyId={apiKey.id} />}
        {open && <SpendAnomalySection keyId={apiKey.id} />}
      </DialogContent>
    </Dialog>
  )
}

function IpAllowlistSection({ keyId }: { keyId: string }) {
  const api = useAdminApi()
  const queryClient = useQueryClient()
  const [draft, setDraft] = useState<string | null>(null)
  const allowlist = useQuery({ queryKey: ['ip-allowlist', keyId], queryFn: () => api.ipAllowlist(keyId) })
  const save = useMutation({
    mutationFn: (entries: string[]) => api.setIpAllowlist(keyId, entries),
    onSuccess: () => {
      setDraft(null)
      queryClient.invalidateQueries({ queryKey: ['ip-allowlist', keyId] })
      toast.success('IP allowlist saved')
    },
    onError: (error) => toast.error(`Failed to save IP allowlist: ${error.message}`),
  })
  const current = allowlist.data?.allowed_ips.join(', ') ?? ''
  const value = draft ?? current

  return (
    <section className="space-y-2">
      <h3 className="font-medium">IP allowlist</h3>
      <p className="text-sm text-muted-foreground">
        Addresses or CIDR blocks, separated by commas. Leave empty to allow every address.
      </p>
      {allowlist.isError && <p className="text-destructive">Failed to load: {(allowlist.error as Error).message}</p>}
      <div className="flex gap-2">
        <Input
          aria-label="Allowed IP addresses or CIDR blocks"
          placeholder="10.0.0.0/8, 203.0.113.9"
          value={value}
          onChange={(e) => setDraft(e.target.value)}
        />
        <Button disabled={draft === null || save.isPending} onClick={() => save.mutate(parseEntries(value))}>
          Save
        </Button>
      </div>
    </section>
  )
}

function SpendAnomalySection({ keyId }: { keyId: string }) {
  const api = useAdminApi()
  const queryClient = useQueryClient()
  const [action, setAction] = useState<AnomalyAction | 'off' | null>(null)
  const [multiplier, setMultiplier] = useState('')
  const [minSpend, setMinSpend] = useState('')
  const state = useQuery({
    queryKey: ['spend-anomaly', keyId],
    queryFn: () => api.spendAnomaly(keyId).catch((error: unknown) => (notWatched(error) ? null : Promise.reject(error))),
  })
  const refresh = () => queryClient.invalidateQueries({ queryKey: ['spend-anomaly', keyId] })
  const save = useMutation({
    mutationFn: (chosen: AnomalyAction | 'off') =>
      chosen === 'off'
        ? api.stopWatchingSpend(keyId).then(() => null)
        : api.watchSpend(keyId, {
            anomaly_action: chosen,
            multiplier: optionalNumber(multiplier),
            min_spend_usd: optionalNumber(minSpend),
          }),
    onSuccess: () => {
      setAction(null)
      refresh()
      toast.success('Spend anomaly settings saved')
    },
    onError: (error) => toast.error(`Failed to save spend anomaly settings: ${error.message}`),
  })
  const unpause = useMutation({
    mutationFn: () => api.unpauseKey(keyId),
    onSuccess: () => {
      refresh()
      toast.success('Key unpaused')
    },
    onError: (error) => toast.error(`Failed to unpause: ${error.message}`),
  })
  const current = state.data ?? null
  const chosen = action ?? current?.anomaly_action ?? 'off'

  return (
    <section className="space-y-2">
      <h3 className="font-medium">Spend anomalies</h3>
      <p className="text-sm text-muted-foreground">
        Alert when the key's spend over the detection window is above the floor and more than the multiplier times its
        baseline. Block also pauses the key until you unpause it.
      </p>
      {state.isError && <p className="text-destructive">Failed to load: {(state.error as Error).message}</p>}
      {current && (
        <div className="flex items-center gap-2 text-sm">
          <Badge variant={current.paused ? 'destructive' : 'default'}>{current.paused ? 'paused' : 'active'}</Badge>
          <span>{current.alert_count} alert(s)</span>
          {current.last_alert_at && <span className="text-muted-foreground">last {current.last_alert_at}</span>}
          {current.paused && (
            <Button size="sm" disabled={unpause.isPending} onClick={() => unpause.mutate()}>
              Unpause
            </Button>
          )}
        </div>
      )}
      <div className="flex gap-2">
        <select
          aria-label="Anomaly action"
          className="rounded-md border bg-background px-2 text-sm"
          value={chosen}
          onChange={(e) => setAction(toChoice(e.target.value))}
        >
          <option value="off">off</option>
          <option value="alert">alert</option>
          <option value="block">block</option>
        </select>
        <Input
          type="number"
          min={1}
          step="any"
          aria-label="Multiplier over baseline"
          placeholder={`Multiplier (${current?.multiplier ?? 5})`}
          value={multiplier}
          onChange={(e) => setMultiplier(e.target.value)}
        />
        <Input
          type="number"
          min={0}
          step="any"
          aria-label="Minimum spend in USD"
          placeholder={`Floor USD (${current?.min_spend_usd ?? 1})`}
          value={minSpend}
          onChange={(e) => setMinSpend(e.target.value)}
        />
        <Button disabled={save.isPending} onClick={() => save.mutate(chosen)}>
          Save
        </Button>
      </div>
    </section>
  )
}
