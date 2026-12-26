---
title: Live verification
description: "What 'verified live' means for a provider, which providers have it today, what the nightly workflow checks and costs, and the secrets each provider needs."
---

Every provider adapter is tested against a stub server that replays the provider's wire format. That proves the adapter parses the format; it cannot prove the provider still sends it. The live suite closes that gap: a small set of real requests through each adapter against the provider's real API, run every night by the [`live-providers` workflow](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/.github/workflows/live-providers.yml).

A provider is **verified live** when that workflow has its credentials and its last nightly run passed.

## Status

**No provider is verified live today.** The suite and the workflow exist, but the repository has no provider secrets yet, so every nightly run skips every provider and succeeds. Each provider below turns on by itself as soon as its secrets are added; nothing else needs to change.

| Provider type | Verified live |
|---|---|
| `openai` | no (secrets not configured) |
| `anthropic` | no (secrets not configured) |
| `gemini` | no (secrets not configured) |
| `vertex` (publisher `anthropic`) | no (secrets not configured) |
| `vertex-google` (publisher `google`) | no (secrets not configured) |
| `bedrock` | no (secrets not configured) |
| `bedrock-converse` | no (secrets not configured) |
| `azure-openai` | no (secrets not configured) |
| `groq` | no (secrets not configured) |
| `mistral` | no (secrets not configured) |
| `openrouter` | no (secrets not configured) |
| `deepseek` | no (secrets not configured) |
| `xai` | no (secrets not configured) |
| `together` | no (secrets not configured) |
| `cohere` | no (secrets not configured) |

`ollama` runs on your own machine and `echo` and `mock` run in-process, so there is no hosted API to verify. The result of the latest run, provider by check, is the summary of the newest run under **Actions > Live provider verification**. Update this table when a provider's secrets are added.

## What is checked

One request per check, through the same adapter class the gateway uses:

| Check | Request | Passes when |
|---|---|---|
| `chat` | a one-line prompt | a completion comes back with text (or the model stopped at the token cap) |
| `streaming` | the same prompt, streamed | chunks arrive, carry text, and the stream ends with a final chunk |
| `tool-call` | one tool, `tool_choice: "required"` | the reply calls that tool with arguments that are a JSON object |
| `error` | the one-line prompt for a model that does not exist (`aether-live-no-such-model`) | the adapter returns a provider error with the provider's 4xx status, not marked retryable. An exception, an answer, a 5xx, or a `401`/`403` (the credentials were refused before the model was looked at) fails |
| `embeddings` | one short input | one non-empty vector comes back. Only where the [support matrix](providers.md#provider-support-matrix) says embeddings are supported |
| `usage` | the one-line prompt again | prompt and completion tokens are positive, completion tokens are within the cap, the total adds up, and prompt-cache read and write counts are not negative and not larger than the prompt |
| `batch` | a one-line batch: submit, read back, cancel | the provider accepts the batch and reports it. Opt-in, and only where the adapter has a batch API without extra storage settings (`openai`, `anthropic`, `gemini`, `groq`) |

A check that does not apply to a provider is reported as skipped, with the reason. Thinking, attachments, structured output and failover are not covered; a prompt-cache hit is not forced (it needs a prompt of a thousand tokens or more), so only the consistency of the cache counts is checked.

## What it costs

The suite is built to cost almost nothing:

- every generation request is capped at 64 output tokens and sends a prompt of a few dozen tokens;
- a provider's full run is at most 6 requests, or 10 with the batch smoke, and the batch is cancelled as soon as the provider has accepted it;
- the suite refuses to send more than `AETHER_LIVE_MAX_REQUESTS` requests in one run (100 requests by default; the workflow sets 12 for each provider's job). The limit is enforced on the HTTP client the adapters are given, so it also covers token exchanges and anything an adapter does internally. A check that hits it fails; it is never silently skipped;
- the default models are the cheapest ones expected to answer a prompt and call a tool.

That is under a thousand tokens per provider per night: a fraction of a US cent at the list prices in `cost-model.yaml`, and well under a dollar a month for all fifteen providers. Your provider may bill differently (minimum charges, provisioned deployments), so check its pricing before adding a key.

The workflow never runs for a pull request or a push, only on its nightly schedule or when someone with write access starts it. Each provider's job receives only that provider's secrets.

## Secrets and variables

Add secrets under **Settings > Secrets and variables > Actions > Secrets**, and the optional overrides under **Variables**. The names are the environment variables the suite reads, so the same names work locally.

| Provider | Required secrets | Model variable (default) | Embedding model variable (default) |
|---|---|---|---|
| `openai` | `AETHER_LIVE_OPENAI_API_KEY` | `AETHER_LIVE_OPENAI_MODEL` (`gpt-4.1-mini`) | `AETHER_LIVE_OPENAI_EMBEDDING_MODEL` (`text-embedding-3-small`) |
| `anthropic` | `AETHER_LIVE_ANTHROPIC_API_KEY` | `AETHER_LIVE_ANTHROPIC_MODEL` (`claude-haiku-5-5`) | n/a |
| `gemini` | `AETHER_LIVE_GEMINI_API_KEY` | `AETHER_LIVE_GEMINI_MODEL` (`gemini-3.5-flash-lite`) | `AETHER_LIVE_GEMINI_EMBEDDING_MODEL` (`gemini-embedding-001`) |
| `vertex` | `AETHER_LIVE_VERTEX_SERVICE_ACCOUNT`, `AETHER_LIVE_VERTEX_PROJECT` | `AETHER_LIVE_VERTEX_MODEL` (`claude-haiku-4-5@20251001`) | n/a |
| `vertex-google` | the same two as `vertex` | `AETHER_LIVE_VERTEX_GOOGLE_MODEL` (`gemini-3.5-flash-lite`) | n/a |
| `bedrock` | `AETHER_LIVE_AWS_ACCESS_KEY_ID`, `AETHER_LIVE_AWS_SECRET_ACCESS_KEY` | `AETHER_LIVE_BEDROCK_MODEL` (`us.anthropic.claude-haiku-4-5-20251001-v1:0`) | n/a |
| `bedrock-converse` | the same two as `bedrock` | `AETHER_LIVE_BEDROCK_CONVERSE_MODEL` (`us.amazon.nova-micro-v1:0`) | n/a |
| `azure-openai` | `AETHER_LIVE_AZURE_OPENAI_ENDPOINT`, `AETHER_LIVE_AZURE_OPENAI_API_KEY` | `AETHER_LIVE_AZURE_OPENAI_MODEL` (`gpt-4.1-mini`) | `AETHER_LIVE_AZURE_OPENAI_EMBEDDING_MODEL` (`text-embedding-3-small`) |
| `groq` | `AETHER_LIVE_GROQ_API_KEY` | `AETHER_LIVE_GROQ_MODEL` (`openai/gpt-oss-20b`) | n/a |
| `mistral` | `AETHER_LIVE_MISTRAL_API_KEY` | `AETHER_LIVE_MISTRAL_MODEL` (`mistral-small-latest`) | `AETHER_LIVE_MISTRAL_EMBEDDING_MODEL` (`mistral-embed`) |
| `openrouter` | `AETHER_LIVE_OPENROUTER_API_KEY` | `AETHER_LIVE_OPENROUTER_MODEL` (`openai/gpt-4.1-mini`) | `AETHER_LIVE_OPENROUTER_EMBEDDING_MODEL` (`openai/text-embedding-3-small`) |
| `deepseek` | `AETHER_LIVE_DEEPSEEK_API_KEY` | `AETHER_LIVE_DEEPSEEK_MODEL` (`deepseek-flash`) | n/a |
| `xai` | `AETHER_LIVE_XAI_API_KEY` | `AETHER_LIVE_XAI_MODEL` (`grok-4.3`) | n/a |
| `together` | `AETHER_LIVE_TOGETHER_API_KEY` | `AETHER_LIVE_TOGETHER_MODEL` (`openai/gpt-oss-20b`) | `AETHER_LIVE_TOGETHER_EMBEDDING_MODEL` (no default) |
| `cohere` | `AETHER_LIVE_COHERE_API_KEY` | `AETHER_LIVE_COHERE_MODEL` (`command-r7b-12-2024`) | `AETHER_LIVE_COHERE_EMBEDDING_MODEL` (`embed-v4.0`) |

Notes on the less obvious ones:

- **Use a key made for this.** Create a separate key or service account for the suite, with the smallest scope the provider offers and a spending limit, so a leak or a bug cannot cost more than that limit.
- **Vertex:** `AETHER_LIVE_VERTEX_SERVICE_ACCOUNT` is the service account's JSON key (the whole file as the secret's value) and `AETHER_LIVE_VERTEX_PROJECT` the project ID. The account needs the Vertex AI User role. The region is `us-east5` unless the `AETHER_LIVE_VERTEX_REGION` variable says otherwise. `vertex` checks Claude on Vertex and `vertex-google` checks Gemini on Vertex, with the same credentials.
- **Bedrock:** static IAM user keys with `bedrock:InvokeModel` and `bedrock:InvokeModelWithResponseStream` on the two default models. `AETHER_LIVE_AWS_SESSION_TOKEN` is an optional third secret for temporary credentials. The region is `us-east-1` unless the `AETHER_LIVE_AWS_REGION` variable says otherwise; the default model IDs are US inference profiles, so change them with the region.
- **Azure OpenAI:** `AETHER_LIVE_AZURE_OPENAI_ENDPOINT` is the resource endpoint (`https://<resource>.openai.azure.com`). The model variables are your **deployment names**, which default to the model IDs above. Set the `AETHER_LIVE_AZURE_OPENAI_API_VERSION` variable to use the classic deployment URLs instead of the `/openai/v1` endpoint.
- **Together:** embeddings there need a dedicated endpoint, so the embeddings check is skipped until `AETHER_LIVE_TOGETHER_EMBEDDING_MODEL` names yours.
- **Default models go stale.** Providers retire models. When a check fails with a model-not-found error, set the provider's model variable; no code change is needed. A reasoning model spends its 64 output tokens thinking and may return no text, which the checks accept only when the provider reports it stopped at the token cap.

## Running it

**Nightly:** the workflow runs at 02:23 UTC. Its summary is a provider by check table of `pass`, `FAIL` and `skipped`, with the reason for each failure and skip. A run with a failing check opens the issue "Live provider verification is failing", later failing runs rewrite that issue instead of adding comments, and the next full run with no failures closes it.

**By hand:** **Actions > Live provider verification > Run workflow**. The `providers` input takes a comma-separated list of provider ids (`all` by default) and `batch` adds the batch smoke. Set the repository variable `AETHER_LIVE_BATCH` to `1` to include the batch smoke in the nightly run as well.

**Locally:** the suite is a Gradle task, left out of `build` and `check`, driven by the same variables:

```bash
cd aether-gateway
export AETHER_LIVE_ANTHROPIC_API_KEY=...
./gradlew :gateway-live-tests:liveTest
```

Providers without credentials in the environment are skipped, so with nothing exported the task passes having sent nothing. The results are printed and written to `build/live-results/results.tsv`.

**Dry run, no credentials:** `AETHER_LIVE_DRY_RUN=1` starts the repository's mock provider and points every OpenAI-compatible provider type at it, ignoring any real key or endpoint in the environment:

```bash
AETHER_LIVE_DRY_RUN=1 ./gradlew :gateway-live-tests:liveTest
```

The same dry run is part of `./gradlew test`, so the suite itself is exercised on every pull request even though it never touches a real provider there.

## Settings

| Variable | Effect |
|---|---|
| `AETHER_LIVE_PROVIDERS` | Comma-separated provider ids to run. Unset or `all` runs every provider. An unknown id is an error. |
| `AETHER_LIVE_MAX_REQUESTS` | The most HTTP requests one run may send. Default 100. |
| `AETHER_LIVE_BATCH` | `1` adds the batch smoke check. |
| `AETHER_LIVE_DRY_RUN` | `1` runs against the mock provider instead of real providers. |
| `AETHER_LIVE_RESULTS_FILE` | Where the results file is written. Default `build/live-results/results.tsv`. |
| `AETHER_LIVE_<PROVIDER>_BASE_URL` | Sends a keyed provider's requests to another endpoint, for example a regional one. Not set by the workflow. |

## Secrets in the output

No key is printed or stored. Every failure message passes through a scrubber before it is recorded: the configured secrets (also URL-encoded, and the values inside a service account key), any bearer token and any `key=` query parameter are replaced with `***`. This matters because a provider can echo a key in an error body and Gemini's key travels in the request URL. The workflow uploads only the suite's scrubbed results file, not Gradle's raw test reports.
