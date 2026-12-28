---
title: "Semantic cache correctness"
---

How the semantic cache stays a cost optimisation rather than a
correctness liability: a cached answer to a *different* question is a
wrong answer, not a saving. See `benchmark/results/m4-threshold-sweep.md`
and `BENCHMARKS.md` for the raw numbers this document explains.

## The tradeoff, and why a threshold alone is not enough

Embedding similarity alone cannot distinguish "what is 2+2" from "what
is 2+3" - both embed extremely close together, since the *shape* of the
sentence dominates a general-purpose sentence encoder's representation
far more than the one token that actually changes its answer. Any
similarity threshold high enough to reject this pair also rejects a
meaningful fraction of genuine paraphrases, and any threshold low enough
to keep hit rate useful lets a meaningful fraction of factually-wrong
pairs through. The mitigation is to not rely on the threshold
alone: pair it with a hard, threshold-independent guard.

## The entity/numeric guard

`EntityNumericGuard` (`gateway-core`) reduces a prompt to a
"fingerprint": the set of fact-bearing tokens it contains. A semantic
hit is rejected outright, regardless of similarity score, if the
candidate's fingerprint doesn't exactly match the stored entry's. This
runs in `CacheAdapter.lookup` after the threshold gate, for every
candidate the threshold gate would otherwise accept. The stored side is
computed once at write time and persisted with the entry.

Extraction is a deliberate, in-process, no-network heuristic, not a
trained NER or NLI model:

- **Numbers**: digit sequences (`-?\d+(?:\.\d+)?`), after spelled-out
  cardinals are rewritten to digits ("two" -> 2, "twenty-one" -> 21,
  "one hundred and five" -> 105, "3 million" -> 3000000) and
  digit-grouping commas are dropped ("4,200" -> 4200). A lone "one" is
  not converted because it is usually a pronoun or determiner ("which
  one", or "in one paragraph" meaning "a single"). Ordinal words
  ("first", "second") are not converted either: "second" is also a time
  unit, and "first" is usually a discourse marker.
- **Dates**: ISO (`2024-01-01`), slash (`1/5/2024`), and named-month
  (`January 5, 2024`) patterns, normalised so that "March 3rd" equals
  "March 3" and "December 1, 2026" equals "December 1 2026".
- **What a number measures**: the unit directly after a number ("60
  minutes" vs "60 seconds", "2 kg" vs "2 pounds", "12%" vs "12
  points"), the currency before or after it ("$4,200" vs "€4,200"), and
  the time of day ("6:45pm" vs "6:45am"; "3 PM" and "3 p.m." are equal).
- **Negation**: whether the prompt contains a negator at all: "not",
  "no", "never", "none", "nobody", "nothing", "neither", "nor",
  "without", "cannot", or any "n't" contraction (straight or curly
  apostrophe). The check is presence-based, not scope-aware. Negation
  in one prompt but not the other is a mismatch, and two negated prompts
  can still match.
- **Oppositions**: which side of a short, generic lexicon of opposites
  the prompt takes: open/closed, increase/decrease (rose/fell),
  higher/lower (maximum/minimum, at least), before/after,
  weekday/weekend, parts of the day, safe/unsafe, true/false,
  enabled/disabled, allowed/denied, accepted/rejected, passed/failed,
  buy/sell, ascending/descending, public/private, online/offline,
  excluded, and compass directions. Words too common to carry polarity
  reliably ("more", "close", "drop", "pass", "include") are left out so
  that paraphrases using them aren't rejected. For those pairs, the
  rarer side alone ("failed", "excluded") is enough to make the
  fingerprints differ.
- **Named entities**: capitalized-word runs, minus sentence-initial
  function words, imperatives and contraction stems ("What", "In",
  "Our", "Write", "Recommend", "Isn"). As a result, "Write a Python
  function" and "Give me a Python function" both fingerprint to
  `entity:python`, while "Paris is the capital of France" still yields
  `entity:paris`.

The rule is plain set equality. A pairwise rule that rejects only when
both prompts take *different* sides would be more lenient on
paraphrases. But `CacheAdapter` compares a persisted fingerprint string,
so every check the guard makes has to survive that round trip. Set
equality also keeps the semantics uniform: a fact-bearing token present
in only one prompt is a mismatch, exactly as an added number always
was. Fingerprint tokens never contain a comma, which is the persistence
delimiter. Named-month date tokens used to contain one, which made every
entry carrying such a date unmatchable on read.

ADR-007 scopes Spring AI usage to the embedding model only. A real NER
model is out of scope for this project, and the guard is explicitly a
heuristic safety net layered on top of the threshold, not a substitute
for one.

### Cost

The guard runs once per semantic lookup, on the incoming prompt.
Experiment 2 now measures it on every run. On the committed run it
averaged 61.3 µs per short corpus prompt and 13.7 ms per long-context
prompt (~18 KB, 4-5k tokens). The run was single-threaded on a shared,
heavily loaded host (load average ~17 on 8 cores). In a side-by-side
run in the same JVM on that host, long-context prompts cost about the
same as with the previous guard (33.6 ms vs 32.2 ms). Short prompts
cost roughly 1.5-3x more, which is still tens of microseconds. The
embedding call remains the dominant per-lookup cost.

Two implementation choices keep the guard's cost down:

- The date pattern rejects most positions with a one-character
  lookahead before it tries the case-insensitive month alternation.
- Spelled-out numbers are found with a single letter-run scan and map
  lookups. A regex alternation over every number word measured several
  times slower on long prompts.

### Measured effect, and its limits

These are the experiment 2 numbers
(`benchmark/results/experiment-2-guard-ablation.md`) at the 0.94
default, on the full corpus (76 near-duplicate pairs, 50 adversarial
pairs):

| Guard | Hit rate | False-hit rate |
|---|---|---|
| None | 14.47% (11/76) | 28.0% (14/50) |
| Numbers, dates, entities only (before) | 13.16% (10/76) | 8.0% (4/50) |
| Current | 14.47% (11/76) | **0.0% (0/50)** |

The old guard let four false hits through at 0.94:

- `pair-103`: aspirin "safe" vs "not safe" (negation)
- `pair-108`: "6:45pm" vs "6:45am" (time of day)
- `pair-118`: "60 minutes" vs "60 seconds" (unit)
- `pair-129`: "weekdays" vs "weekends" (opposition)

None of the four was a spelled-out number. "Two doses" vs "three doses"
(`pair-143`, similarity 0.91) sits below 0.94. The one recall loss at
0.94 (`pair-002`, "Write a Python function..." vs "Give me a Python
function...") was caused by a phantom `entity:write`, and that pair is
now a hit.

Across the whole sweep, the guarded false-hit rate is 0% from 0.81
upward. At 0.80, one pair still gets through: `pair-117` ("Room 204 is
reserved for the finance team" vs "...the legal team", similarity
0.80). The new tokens also reject three genuine paraphrases, all below
0.88 similarity. The old guard allowed the first two and already
rejected the third:

- `pair-012`: "causes of inflation" vs "causes inflation to rise"
- `pair-029`: "a higher salary" vs "a better salary"
- `pair-026`: "two-week" vs "14-day" (already a number mismatch)

**These corpus numbers are in-sample.** The new heuristics were written
after reading exactly which adversarial pairs got through, so 0 of 50
shows that the guard fits this corpus, not that it generalises.

For an out-of-sample signal, 20 new adversarial pairs and 10 new
paraphrase pairs were written after the guard was frozen. They were
checked against the guard alone, without embeddings, so this measures
what the guard can see rather than a false-hit rate:

| | Previous guard | Current guard |
|---|---|---|
| New adversarial pairs rejected | 1 of 20 | 6 of 20 |
| New paraphrase pairs allowed | 9 of 10 | 8 of 10 |

- **Caught**: "store the key" vs "never store the key", "requires" vs
  "doesn't require authentication", "five" vs "fifteen minutes", "2
  business days" vs "2 weeks", "before" vs "after boiling", "3.2 and
  later" vs "3.2 and earlier".
- **Missed**: faster/slower, read-only/writable, extended/shortened,
  penicillin/amoxicillin, left/right, cancelled/confirmed,
  mutex/semaphore, fixed/variable, tenant/landlord, under/over 12,
  adults/children, globally/locally, third/fourth floor,
  monthly/annually.
- **Paraphrases newly rejected**: "rendering twice" vs "render two
  times" (`num:2` on one side only), and "Why does my bread not rise?"
  vs "What stops bread dough from rising?" (negation on one side only).
  The previous guard rejected "Translate 'good morning' into Spanish"
  because of a phantom `entity:translate`.

These pairs were deliberately not used to tune the guard. Adding
"faster/slower" and "left/right" now would only move them in-sample.

### Known, accepted limitations

1. **Antonyms outside the lexicon pass.** The opposition list is short
   and generic on purpose. Domain opposites (fixed/variable rate,
   tenant/landlord, mutex/semaphore, read-only/writable) and
   comparatives other than higher/lower (such as faster/slower) are
   invisible to it, as the out-of-sample pairs above show.
2. **Common nouns that carry the fact pass.** "Finance team" vs "legal
   team", "penicillin" vs "amoxicillin", and "adults" vs "children"
   pass because none of these words is capitalized, numeric, or in the
   lexicon.
3. **Negation is presence-based.** "Not only fast but cheap" counts as
   negated, and so does a paraphrase that moves the negation into a
   verb ("not rise" vs "stops rising"). Both are false rejections, which
   is the safe direction.
4. **Ordinals are not numbers.** "Third floor" vs "fourth floor"
   passes. Converting "first" and "second" would collide with "60
   seconds" and "first, install...".
5. **A token on only one side is a mismatch.** A paraphrase that drops
   "higher", "rise", or a spelled-out number is rejected. On this corpus
   that costs recall below roughly 0.88 similarity, and nothing at 0.94.
6. **Entries written before this change keep their old fingerprint**
   until their TTL expires. The new tokens can only add mismatches, so
   an old entry is at worst as permissive as the old guard was.

Closing gaps 1 and 2 properly needs a model rather than a longer word
list: a small NER model, or a cross-encoder or NLI re-ranker over the
top candidate. ADR-007 currently rules out both.

## Bypass rules (F4.5)

`CacheBypassRule` skips cache lookup entirely, before any embedding or
guard work happens, when:

- `temperature > 0.3` - a request asking for creative/non-deterministic
  output has no business being served a memoised answer.
- Tools are present in the request - tool-calling responses are
  request-specific by nature.
- Any message carries an image or document attachment
  (`attachments_present`). See below.
- The `X-Aether-No-Cache` header is present - an explicit per-request
  opt-out, honoured unconditionally and checked first (it wins even if
  temperature or tools would also have triggered a bypass).

A bypass is recorded as its own `CacheDecision` (`BYPASS`), distinct
from `MISS`, so F4.9's per-request decision log can tell "the cache was
never consulted" apart from "it was consulted and found nothing."

### Why attachments bypass rather than being hashed

Hashing the attachment bytes into the exact-match key was considered and
rejected for this first version:

- The semantic tier embeds text only. Two requests asking "what is in
  this picture?" about different pictures embed identically, so a
  semantic hit would hand one caller an answer about another caller's
  image. Hashing would have to disable the semantic tier for these
  requests anyway, leaving only exact repeats of the same bytes.
- Attachments given by URL are never fetched by the gateway, so their
  content (and whether it changed) is unknown; the URL is not a safe key.
- Exact repeats of the same multimodal request are rare in practice, and
  vision calls are where a wrong cached answer is hardest to notice.

So requests with attachments are never looked up and never stored. If
measured traffic shows real exact repeats, an exact-match-only key that
includes a SHA-256 of each inline attachment can be added later without
touching the semantic tier.

## Extended thinking and the exact-match key

`CacheKey.exactHash` includes the extended thinking budget
(`thinking.budget_tokens`, or the budget `reasoning_effort` maps to).
A thinking reply carries `reasoning_content` and signed thinking blocks
that a plain reply does not, so a request with thinking on must never
be answered with an entry stored for the same prompt with thinking off,
and two different budgets are different requests.

Requests without thinking hash exactly as they did before this field
existed, so entries cached before the upgrade keep hitting.
`CacheKeyTest` pins that hash.

Semantic matching is turned off for any request with thinking enabled
(`SemanticMatchingRule`): such a request is looked up and stored as
exact-only, even on a route with `cache.semantic: true`. A semantic hit
is matched on the prompt embedding and model, which say nothing about
thinking, so this keeps both directions safe: a thinking request never
receives a semantic hit stored without thinking, and a thinking reply is
stored without an embedding, so plain requests never find it. Exact
hits for identical thinking requests still work.

## Penalties, biases and what the provider ignored

`frequency_penalty`, `presence_penalty`, `logit_bias` and
`parallel_tool_calls` change the answer, so they are part of the
exact-match key. A request that sets none of them hashes exactly as it
did before they existed; `ParameterCacheKeyTest` pins those hashes. So
does one that sets them to the API's defaults (a penalty of 0, biases of
0, `parallel_tool_calls: true`). They
are also a `params:` token in the semantic fingerprint, so a paraphrase
asked with another penalty is a miss.

A parameter counts as asked, whether or not the provider applied it: the
key is computed before a provider is chosen. The parameters the provider
ignored are stored with the answer (`aether_ignored_parameters` in the
cached JSON, never sent to a client), and a hit names those the new
request sets too in `X-Aether-Ignored-Parameters`. Entries written
before this was stored name none.

A [strict](../guides/api.md#sampling-and-output-length) request that sets
parameters has a key of its own, so it is never answered from an entry
whose provider may have ignored one. Its `params:` token covers every
parameter, `temperature`, `max_tokens`, `stop`, `top_p`, `top_k`, `seed`
and the reasoning budget included, so a paraphrase is a semantic hit only
if it is strict and asks for the same values. For other requests those
older parameters are not in the fingerprint: a semantic hit may have been
generated with other values, and the header does not say so.

## Namespace isolation (F4.4)

Every cache entry (both the Redis exact-match hot cache and the
Postgres/pgvector row) is scoped by a `namespace` string equal to the
requesting API key's id, or the fixed string `"anonymous"` for
unauthenticated requests (mirroring the M3 quota subsystem's same
choice for consistency). Every read and write path threads this
namespace through explicitly - there is no code path that queries or
stores without it - so cross-tenant leakage would require a namespace
value collision, not a missing check. Proven directly by
`CacheAdapterIntegrationTest.cacheEntriesNeverCrossNamespaces` and the
`@m4 @F4.4` Cucumber scenario, both against real Postgres.

## PII redaction and the cache

When a key's PII policy is `redact` or `mask` ([ADR-012](../adr/012-reversible-pii-redaction.md)),
the request is redacted *before* the cache is consulted, and the cache
only ever sees the redacted form. Concretely:

1. **The key is computed on placeholders.** `CacheKey.exactHash`, the
   semantic embedding and the entity/numeric guard all run on the
   redacted messages ("Email [EMAIL_1] about ..."), never on the
   originals. No original value contributes to a hash, an embedding or
   a stored prompt.
2. **The stored body is the placeholder form.** On the non-streaming
   path the provider's response is stored before restoration; on the
   streaming path the accumulated content is captured before the
   restoring transform. A stored entry therefore contains no original
   from the request that produced it.
3. **Restoration uses only the current request's vault.** A hit is
   restored with the mapping built from *this* request. Two requests
   that differ only in their PII ("reach me at a@x.io" / "reach me at
   b@y.io") redact to the same text, share one entry, and each caller
   gets their own value back. The first caller's value cannot reach the
   second because it was never stored. Proven by the `@m11 @pii` cache
   scenario and `ChatCompletionControllerPiiTest`.
4. **Placeholders the vault does not know stay as placeholders.** A
   semantic hit whose stored response mentions `[EMAIL_2]` when the
   current request had only one email returns `[EMAIL_2]` verbatim
   rather than guessing.
5. **Literal placeholders are not confusable.** The redactor skips any
   placeholder number the caller already wrote, so user-typed
   `[EMAIL_1]` and a redacted email can never share a token.
6. **Mode changes do not need a flush.** `redact` and `mask` store the
   same placeholder form, so switching between them is safe. An `off`
   entry is keyed on the raw text; a redacting request with PII hashes
   differently (it contains placeholders), and one with no PII is
   byte-identical to the `off` request, so sharing its entry exposes
   nothing. `block` never reaches the cache.

Namespace isolation (above) still applies on top of this, so these rules
matter mostly within one key, and for the shared `anonymous` namespace.
Anonymous traffic has no key and so no policy; it runs with redaction
off. What this cannot protect: PII the provider generates on its own
(not taken from the request) is cached like any other response text, and
values the detectors miss are hashed and stored as before.

## Payload trimming and the cache key

When a key's payload limits are in `trim` mode (issue #35), older tool
results are replaced with a placeholder of the form
`[trimmed by gateway: N bytes]` (and older inline images, when the key
sets `max_image_bytes`, with `[image trimmed by gateway: N bytes]`) *before* the cache is consulted, in the
same place PII redaction runs. The cache key, the semantic embedding,
the entity/numeric guard and the stored prompt are all computed on the
trimmed request, because:

1. **The key must describe what the provider saw.** The provider answers
   the trimmed conversation. Keying on the untrimmed one would let a hit
   serve an answer to content the provider never read, or miss for a
   request the provider would answer identically.
2. **Trimming is deterministic.** The same conversation under the same
   limits always trims to the same bytes (the placeholder carries only
   the original length), so repeated requests still hit.
3. **Two conversations that differ only in trimmed content share an
   entry.** That is intended: the provider could not have told them
   apart either. It never crosses keys, because namespace isolation
   applies on top, and a key's limits are its own.
4. **Changing a key's limits needs no flush.** Different limits trim to
   different text, which hashes differently; untrimmed requests hash as
   before.

Requests refused with 413 never reach the cache. Tool-calling requests
are bypassed by the existing rules anyway, so in practice this matters
for a final, tool-free turn of an agent conversation whose history
carries tool results.

## Template-aware keys (issue #112)

A request that names a registered prompt (`X-Aether-Prompt`), or that
goes to a route with `cache.template: true`, is cached on (template,
variable part) instead of its full rendered text. See ADR-031.

- **Registered prompt**: the exact key is the prompt's immutable id, its
  exact version, and its variable values (sorted by name,
  whitespace-normalised). The request parameters (model, temperature,
  options, tools, response format, thinking) stay in the key as before.
  Two requests with the same version and values hit even if their
  rendered text differs in whitespace. A new version is always a miss,
  even if its text is the same, and so is a different value for any
  variable.
- **`cache.template: true` route**: the system (and developer) messages
  are the template, identified by a hash of their whitespace-normalised
  text. The key is that hash plus every other turn. Any edit to the
  system prompt is a miss.
- **Semantic matching embeds only the variable part**: the variable
  values (`name. value` per variable) for a registered prompt, and the
  non-system turns for a template route. The template text therefore no
  longer dominates the embedding.
- **Extra guard tokens**: the fingerprint of a templated request
  also holds a `template:` token naming the template and its version, and
  one `slot:` token per variable that binds that variable's numbers,
  dates and entities to its name. Fingerprints must be equal for a
  semantic hit, so:
  - no semantic hit crosses templates or template versions,
  - an untemplated request never matches a templated entry (or the
    reverse),
  - moving a fact between slots (`from=Paris, to=London` vs
    `from=London, to=Paris`) is never a hit,
  - a paraphrased value with the same facts can still hit, which is the
    point of semantic matching.
- **PII**: if PII screening detected anything, the request loses its
  template and falls back to the full-text key on the redacted text. Raw
  variable values are therefore never hashed or stored as semantic text
  for a request that carried PII.
- **Prompt optimisation** (issue #113) keeps the template. It changes
  only whitespace and caps, which the key either normalises or already
  contains.

Different variable values never share an exact entry. A semantic hit
between different values still needs the similarity threshold and an
identical fingerprint, exactly as for untemplated requests.

## Chosen threshold: 0.94

Experiment 2 (`benchmark/results/experiment-2-guard-ablation.md`) has
the full 0.80-0.99 sweep with and without the guard. At 0.94 with the
guard active, the measured rates are **14.47% hit rate (11 of 76
near-duplicate pairs) and 0.0% false-hit rate (0 of 50 adversarial
pairs)**. Before the guard learned negation, spelled-out numbers, units
and oppositions, they were 13.16% and 8.0%.

An earlier revision of this document quoted a 14.5% guarded hit rate.
That figure came from `m4-threshold-sweep.md`, whose hit-rate column
was the *unguarded* rate even though its summary line said "with the
entity guard active". The guarded rate at the time was 13.16% (10 of
76), as BENCHMARKS.md said. `ThresholdSweepTest` now reports both
columns and uses the guarded rate for its operating point.

0.94 still does not reach the 35% hit-rate target. On this corpus the
guarded false-hit rate is now 0% at every threshold from 0.81 up, so
the sweep alone would favour a much lower threshold: 0.90 measures a
43.4% hit rate and 0.88 measures 59.2%, both with 0 of 50 false hits.
The default is deliberately **not** lowered on that basis, for two
reasons:

- The 0% is in-sample.
- The out-of-sample check above shows the guard missing 14 of 20 new
  adversarial pairs, and at a lower threshold more of those would clear
  the similarity gate.

Lowering the default should wait for a held-out adversarial set
measured with embeddings, not just with the guard. For the same reason,
`m4-threshold-sweep.md`'s automatically chosen operating point (now
0.85: 73.7% hit rate, 0 of 50 false hits) is reported as the sweep's
in-sample optimum, not adopted as the default.

0.94 is also the global default (`aether.cache.default-threshold`). A
route can set its own `cache.threshold` in routing.yaml. A request can
ask for a stricter point on the same measured curve with the
`X-Aether-Cache-Threshold` header, but never a looser
one, because anonymous callers share a cache namespace (see [Routing
policy](./routing-policy.md)). The shipped example configs
(`routing.yaml`, `routing.docker.yaml`) set `cache.semantic: false`, so
their routes cache exact matches only, and semantic matching is an
explicit per-route opt-in. Given the out-of-sample result above, exact
matching remains the right default.

## Fail-open (ADR-005)

Unlike quota (fail-closed), a cache subsystem outage
(Redis unreachable, Postgres unreachable, or the embedding model
throwing) degrades to `CacheDecision.Miss` - the request still gets
served by the provider, just without a cache hit. `CacheAdapter` wraps
every lookup and store in a catch that swallows the exception rather
than propagating it; this is a deliberate asymmetry (a cache should never be able to turn an outage of its own
into a user-visible error).
