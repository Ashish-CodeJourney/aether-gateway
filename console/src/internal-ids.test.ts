import { describe, expect, it } from 'vitest'

const sources = import.meta.glob<string>(['./**/*.{ts,tsx}', '!./**/*.test.{ts,tsx}'], {
  query: '?raw',
  import: 'default',
  eager: true,
})

const INTERNAL_ID =
  /\bF\d{1,2}(?:\.\d{1,2})*\b|\bM\d{1,2}\b|\bAC\d{1,2}\b|\bADR-\d+\b|\bPRD\b|\bPhase \d+\b|\b[Ii]ssue #\d+|(?<![\w&#/])#\d{2,5}\b/g

const withoutComments = (source: string): string =>
  source.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/[^\n]*/g, '')

const internalIdsIn = (source: string): string[] => withoutComments(source).match(INTERNAL_ID) ?? []

describe('console text', () => {
  it('names no internal requirement, milestone, decision or issue id outside comments', () => {
    const found = Object.entries(sources).flatMap(([file, source]) =>
      internalIdsIn(source).map((id) => `${file}: ${id}`),
    )
    expect(Object.keys(sources).length).toBeGreaterThan(10)
    expect(found).toEqual([])
  })

  it('recognises the ids and ignores comments', () => {
    expect(internalIdsIn('<p>provisioned in Phase 08 (F6.6)</p>')).toEqual(['Phase 08', 'F6.6'])
    expect(internalIdsIn('/** Issue #30: golden cases */ const a = 1 // ADR-009')).toEqual([])
    expect(internalIdsIn("const title = 'HTTP 503 from gpt-4o, item #1, colour #0f172a'")).toEqual([])
  })
})
