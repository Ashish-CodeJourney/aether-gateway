import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { toast } from 'sonner'
import { useAdminApi } from '@/lib/useAdminApi'
import type { EvaluationCaseResult, EvaluationExpectation, EvaluationRun, EvaluationSuite } from '@/lib/api'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'

type FailureRow = EvaluationCaseResult & { expect: EvaluationExpectation | undefined }

const failureRows = (run: EvaluationRun, suite: EvaluationSuite | undefined): FailureRow[] =>
  run.cases
    .filter((result) => !result.passed)
    .map((result) => ({ ...result, expect: suite?.cases.find((c) => c.name === result.name)?.expect }))

const totalCost = (run: EvaluationRun): string =>
  run.cases.reduce((sum, result) => sum + Number(result.cost_usd ?? 0), 0).toFixed(6)

const totalLatency = (run: EvaluationRun): number => run.cases.reduce((sum, result) => sum + result.latency_ms, 0)

/** Issue #30: run a version's golden cases and review the failures side by side with what was expected. */
export function PromptEvaluationCard({ promptName }: { promptName: string }) {
  const api = useAdminApi()
  const queryClient = useQueryClient()
  const [version, setVersion] = useState('1')
  const [model, setModel] = useState('')
  const [judgeModel, setJudgeModel] = useState('')
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null)

  const suiteQuery = useQuery({
    queryKey: ['evaluation-suite', promptName],
    queryFn: () => api.evaluationSuite(promptName),
    enabled: promptName !== '',
    retry: false,
  })

  const runsQuery = useQuery({
    queryKey: ['evaluation-runs', promptName, version],
    queryFn: () => api.evaluationRuns(promptName, Number(version)),
    enabled: promptName !== '' && Number(version) > 0,
  })

  const evaluateMutation = useMutation({
    mutationFn: () =>
      api.evaluatePromptVersion(promptName, Number(version), {
        model,
        ...(judgeModel === '' ? {} : { judge_model: judgeModel }),
      }),
    onSuccess: (run) => {
      setSelectedRunId(run.id)
      queryClient.invalidateQueries({ queryKey: ['evaluation-runs', promptName, version] })
      const outcome = `${promptName}@${run.version}: score ${run.score} (min ${run.min_score})`
      if (run.passed) {
        toast.success(`Passed - ${outcome}`)
      } else {
        toast.error(`Failed - ${outcome}`)
      }
    },
    onError: (error) => toast.error(`Failed: ${error.message}`),
  })

  const runs = runsQuery.data ?? []
  const selectedRun = runs.find((run) => run.id === selectedRunId) ?? runs[0]

  return (
    <Card>
      <CardHeader>
        <CardTitle>4. Evaluate a version before promoting it</CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        <div className="flex items-end gap-2">
          <div>
            <label className="mb-1 block text-sm text-muted-foreground">Version</label>
            <Input value={version} onChange={(e) => setVersion(e.target.value)} className="w-24" type="number" min={1} />
          </div>
          <div className="flex-1">
            <label className="mb-1 block text-sm text-muted-foreground">Route alias</label>
            <Input value={model} onChange={(e) => setModel(e.target.value)} placeholder="fast" />
          </div>
          <div className="flex-1">
            <label className="mb-1 block text-sm text-muted-foreground">Judge model (optional)</label>
            <Input value={judgeModel} onChange={(e) => setJudgeModel(e.target.value)} placeholder="gateway default" />
          </div>
          <Button disabled={!promptName || !model || evaluateMutation.isPending} onClick={() => evaluateMutation.mutate()}>
            {evaluateMutation.isPending ? 'Running...' : 'Run evaluation'}
          </Button>
        </div>

        {suiteQuery.isError && promptName !== '' && (
          <p className="text-sm text-muted-foreground">This prompt has no evaluation cases yet; save them with PUT /admin/prompts/{promptName}/evaluation.</p>
        )}

        {runs.length > 0 && (
          <div className="flex flex-wrap gap-2">
            {runs.map((run) => (
              <Button
                key={run.id}
                size="sm"
                variant={run.id === selectedRun?.id ? 'default' : 'outline'}
                onClick={() => setSelectedRunId(run.id)}
              >
                {new Date(run.created_at).toLocaleString()} - {run.passed ? 'passed' : 'failed'} ({Math.round(run.score * 100)}%)
              </Button>
            ))}
          </div>
        )}

        {selectedRun && <RunDetails run={selectedRun} suite={suiteQuery.data} />}
      </CardContent>
    </Card>
  )
}

function RunDetails({ run, suite }: { run: EvaluationRun; suite: EvaluationSuite | undefined }) {
  const failures = failureRows(run, suite)
  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center gap-3 text-sm">
        <Badge variant={run.passed ? 'default' : 'destructive'}>{run.passed ? 'Passed' : 'Failed'}</Badge>
        <span>
          {run.cases.length - failures.length}/{run.cases.length} cases passed via <code>{run.model}</code>
        </span>
        <span className="text-muted-foreground">
          ${totalCost(run)} - {totalLatency(run)} ms in total
        </span>
      </div>
      {failures.length === 0 ? (
        <p className="text-sm text-muted-foreground">Every case passed.</p>
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Case</TableHead>
              <TableHead>Expected</TableHead>
              <TableHead>Actual output</TableHead>
              <TableHead>Why it failed</TableHead>
              <TableHead className="text-right">Cost (USD)</TableHead>
              <TableHead className="text-right">Latency (ms)</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {failures.map((failure) => (
              <TableRow key={failure.name} className="align-top">
                <TableCell className="font-medium">{failure.name}</TableCell>
                <TableCell className="max-w-xs whitespace-pre-wrap break-words">
                  {failure.expect ? (
                    <>
                      <span className="text-muted-foreground">{failure.expect.type}: </span>
                      {failure.expect.value}
                    </>
                  ) : (
                    <span className="text-muted-foreground">case no longer in the set</span>
                  )}
                </TableCell>
                <TableCell className="max-w-xs whitespace-pre-wrap break-words font-mono text-xs">{failure.output ?? '(no output)'}</TableCell>
                <TableCell className="max-w-xs whitespace-pre-wrap break-words">{failure.failure}</TableCell>
                <TableCell className="text-right">{failure.cost_usd ?? '-'}</TableCell>
                <TableCell className="text-right">{failure.latency_ms}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
    </div>
  )
}
