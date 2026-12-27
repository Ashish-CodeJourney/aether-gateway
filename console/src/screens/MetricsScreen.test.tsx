import { afterEach, describe, expect, it, vi } from 'vitest'
import { render, screen } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { SettingsProvider } from '@/lib/settings'
import { MetricsScreen } from './MetricsScreen'

const renderScreen = () =>
  render(
    <SettingsProvider>
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <MetricsScreen />
      </QueryClientProvider>
    </SettingsProvider>,
  )

afterEach(() => vi.unstubAllGlobals())

describe('Metrics screen', () => {
  it('describes the embedded dashboard by what it shows, not by where it sits in the project plan', () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response('[]')))
    renderScreen()
    const description = screen.getByText(/Grafana dashboard/)
    expect(description).toHaveTextContent(
      'The Grafana dashboard that ships with the gateway: RPS, latency percentiles, cache hit rate, spend vs. spend avoided, breaker state timeline, in-flight streams, top keys by cost, error rate.',
    )
    expect(description).not.toHaveTextContent(/Phase \d+|F\d+\.\d+/)
  })
})
