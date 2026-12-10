---
title: Providers
description: "Which provider types the gateway supports, what each one does with every feature, OpenAI-compatible presets and Azure OpenAI."
sidebar:
  order: 1
---

Every provider in `routing.yaml` has a `type:`. This page shows what each type supports and how to configure the ones that need more than a base URL and a key. Cloud credentials for Bedrock and Vertex are covered in [Security](security.md#cloud-credentials-for-bedrock-and-vertex).

## Provider support matrix

What each provider type (the `type:` of a provider in `routing.yaml`) does with each gateway feature today. `yes` means the gateway translates the feature to that provider. `400` means the gateway refuses the request with that status before calling the provider (and does not fail over, since a 400 ends the chain walk). `no` means the feature is not available there, and the request is answered without it.

<!-- provider-support-matrix -->
| Provider type | Chat | Streaming | Tool calling | Forced tool choice | Structured output | Reasoning | Inline images | Image URLs | Inline documents | Document URLs | Embeddings | Batch API | Token counting | Prompt-cache accounting | Built-in pricing | Credentials | Verified against |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `openai-compatible`[^aliases] | yes | yes | yes | yes | yes | yes (`reasoning_effort`)[^effort] | yes | yes | yes | 400 | yes | yes | no (gateway estimate) | reads `cached_tokens` | yes[^pricing] | API key env var | stub server; opt-in live test |
| `openrouter` | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | yes | no | no (gateway estimate) | reads `cached_tokens` | no[^per-route-pricing] | API key env var | stub server only |
| `mistral` | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | yes | no | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server only |
| `deepseek` | yes | yes | yes | yes[^preset-quirks] | 400[^preset-quirks] | yes (`reasoning_effort`) | yes | yes | yes | 400 | no | no | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server only |
| `xai` | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | no | no | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server only |
| `together` | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | yes (dedicated endpoints) | no | no (gateway estimate) | reads `cached_tokens` | no[^per-route-pricing] | API key env var | stub server only |
| `groq` | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | no | yes | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server; opt-in live test |
| `cohere` | yes | yes | yes | yes | yes | 400 unless `high`[^preset-quirks] | yes | yes | yes | 400 | yes | no | no (gateway estimate) | reads `cached_tokens` | no[^per-route-pricing] | API key env var | stub server only |
| `gemini` | yes | yes | yes | yes | yes[^gemini-schema] | yes (thinking budget) | yes | yes (`fileData`) | yes | yes | yes | yes (inline requests) | yes | reads `cachedContentTokenCount` | yes | API key env var | stub server; opt-in live test |
| `vertex` (publisher `google`) | yes | yes | yes | yes | yes[^gemini-schema] | yes (thinking budget) | yes | 400 | yes | 400 | no | no; yes with `batchBucket` | yes | reads `cachedContentTokenCount` | no[^platform-ids] | service account or ADC | stub server only |
| `anthropic` | yes | yes | yes | yes | yes[^anthropic-json] | yes (`thinking`) | yes | yes | yes | yes | no | yes (Message Batches) | yes | `cache_control` markers; reads and writes | yes | API key env var | stub server only |
| `vertex` (publisher `anthropic`)[^vertex-default] | yes | yes | yes | yes | yes[^anthropic-json] | yes (`thinking`) | yes | 400 | yes | 400 | no | no; yes with `batchBucket` | no (gateway estimate) | `cache_control` markers; reads and writes | no[^platform-ids] | service account or ADC | stub server only |
| `bedrock`[^bedrock-models] | yes | yes | yes | yes | yes[^anthropic-json] | yes (`thinking`) | yes | 400 | yes | 400 | no | no; yes with `batchStorageUri` and `batchRoleArn` | yes | `cache_control` markers; reads and writes | no[^platform-ids] | static keys or AWS default chain | stub server only |
| `bedrock-converse` | yes | yes | yes | yes[^converse-none] | 400 | 400 | yes | 400 | yes | 400 | no | no; yes with `batchStorageUri` and `batchRoleArn` | no (gateway estimate) | reads and writes (markers ignored) | no[^platform-ids] | static keys or AWS default chain | stub server only |
| `ollama` | yes | yes | yes | 400[^ollama-tools] | yes (`format`) | ignored | yes | 400 | 400 | 400 | yes | no | no (gateway estimate) | no | no (local) | optional API key | stub server; opt-in live test |
| `echo`, `mock` | yes | yes | no | no | no | no | no | no | no | no | `mock` only | `mock` only | no | no | test models | none | in-process / test fixture |
| `azure-openai` | yes | yes | yes | yes | yes | yes (`reasoning_effort`)[^effort] | yes | yes | yes | 400 | yes | no[^azure-batch] | no (gateway estimate) | reads `cached_tokens` | yes[^azure-pricing] | API key, Entra ID client secret or managed identity | stub server only |

[^aliases]: `openai` is the same adapter under another name; OpenAI, LiteLLM, vLLM, TGI and any other OpenAI-compatible host can use it. The named presets below it (`openrouter`, `mistral`, `deepseek`, `xai`, `together`, `groq`, `cohere`) are the same adapter with the provider's base URL, API key variable and known limits filled in; see [OpenAI-compatible presets](#openai-compatible-presets).
[^preset-quirks]: A preset refuses only what the provider's docs explicitly rule out: DeepSeek documents `response_format` as `text` or `json_object` only, so `json_schema` is refused (use `json_object`), and Cohere documents only `reasoning_effort` `none` and `high`. Everything else (for example `seed`, documents, image URLs) is sent and left to the provider. DeepSeek itself refuses a forced tool choice in thinking mode.
[^per-route-pricing]: OpenRouter, Together and Cohere publish no per-model price list the catalogue can cite (OpenRouter prices vary by upstream). Add your models to `cost-model.yaml`.
[^vertex-default]: `anthropic` is the default publisher when `cloud.publisher` is not set.
[^bedrock-models]: `bedrock` speaks Anthropic's Messages format through InvokeModel, so it serves Anthropic models; `bedrock-converse` serves any model through the Converse API.
[^effort]: A `thinking` budget is sent as the nearest `reasoning_effort` at or above it. OpenAI does not return reasoning text.
[^pricing]: The built-in catalogue in [`cost-model.yaml`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/aether-gateway/cost-model.yaml) prices models by their vendor model ID (OpenAI, xAI, DeepSeek, open-weight models on OpenAI-compatible hosts, Gemini, Claude). Anything else needs an entry of your own.
[^gemini-schema]: The JSON Schema is converted to Gemini's schema subset.
[^anthropic-json]: Sent as a forced output tool. Combined with `tools` or with thinking it is refused with `400 response_format_not_supported`.
[^platform-ids]: Bedrock and Vertex model IDs (for example `claude-sonnet-4-5@20250929`) are not in the built-in catalogue. Add them to `cost-model.yaml`.
[^converse-none]: `tool_choice: "none"` is refused with `400 tool_choice_not_supported`; omit the tools instead. Converse also refuses `top_k` and `seed` with `400 unsupported_parameter`.
[^azure-batch]: Azure's Global Batch API needs a dedicated batch deployment and its own file upload flow; the gateway does not offer it for `azure-openai` yet. Use an `openai` provider for `/v1/batches`.
[^azure-pricing]: Name the chain member's `model` by its OpenAI model ID and map it to your deployment with `deployments`; the built-in catalogue then prices it. `cost-model.yaml` also carries Azure entries for a provider named `azure-openai`.
[^ollama-tools]: Ollama cannot force a tool call, so `tool_choice: "required"` or a named function is refused with `400 tool_choice_not_supported`. `auto` and `none` work.

Notes:

- **Chat, streaming and tool calling** are covered by every adapter's contract test (`gateway-providers/src/test/.../*AdapterContractTest.java`), run against a stub server that replays the provider's wire format.
- **Token counting** is the provider's own count, used by `/v1/messages/count_tokens` and the quota estimate. Where it says "gateway estimate", the gateway's own estimate is used.
- **Embeddings:** providers without an embeddings API are skipped in the chain rather than failing the request.
- **Verified against:** "opt-in live test" means a test that calls the real API runs when its key or local server is available; nothing else is tested against a live provider in CI.
- **Azure OpenAI** is configured as described in [Azure OpenAI](#azure-openai).

**Keeping it true.** `ProviderSupportMatrixTest` in `gateway-providers` reads this table and the one in the README, and probes each adapter against a stub server: every `400` cell must be refused before any upstream call, every refused feature must say `400`, and the embeddings and token-counting cells must match whether the adapter reaches the provider. A PR that changes what a provider supports must update both tables (see [CONTRIBUTING](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CONTRIBUTING.md)).

## OpenAI-compatible presets

Seven providers that speak (close to) the OpenAI chat-completions format have a named `type`. A preset fills in the provider's base URL and the conventional API key variable, and refuses with a `400` before calling the provider only what its API docs explicitly say it does not support. Anything the docs are silent on is sent, and the provider's own answer is returned. (Document URLs are refused on every OpenAI-compatible type, presets included, because the OpenAI wire format has no way to send them.) `baseUrl` and `apiKeyEnvVar` can still be set to override the defaults.

```yaml
providers:
  mistral-main:
    type: mistral          # reads MISTRAL_API_KEY, calls https://api.mistral.ai/v1
routes:
  - alias: chat
    chain:
      - { provider: mistral-main, model: mistral-small-latest }
```

| `type` | Default base URL | Default API key variable | Refused with 400 | Embeddings | Batch API |
|---|---|---|---|---|---|
| `openrouter` | `https://openrouter.ai/api/v1` | `OPENROUTER_API_KEY` | document URLs | yes | no |
| `mistral` | `https://api.mistral.ai/v1` | `MISTRAL_API_KEY` | document URLs | yes | no |
| `deepseek` | `https://api.deepseek.com` | `DEEPSEEK_API_KEY` | document URLs, `json_schema` | no | no |
| `xai` | `https://api.x.ai/v1` | `XAI_API_KEY` | document URLs | no | no |
| `together` | `https://api.together.ai/v1` | `TOGETHER_API_KEY` | document URLs | yes (dedicated endpoints only) | no |
| `groq` | `https://api.groq.com/openai/v1` | `GROQ_API_KEY` | document URLs | no | yes |
| `cohere` | `https://api.cohere.ai/compatibility/v1` | `COHERE_API_KEY` | document URLs, `reasoning_effort` other than `high` | yes | no |

**Upgrade note for existing `groq` providers.** `groq` used to be a plain alias of `openai-compatible`. It is now a preset, which changes two things:

- A `groq` provider with no `apiKeyEnvVar` now reads `GROQ_API_KEY`; before, it sent no key. A provider with no `baseUrl` now calls `https://api.groq.com/openai/v1`.
- Embeddings are no longer sent to Groq, which has no embeddings endpoint. A route that embeds through Groq now skips it in the chain, or answers `400 embeddings_not_supported` if Groq is its only provider.

Documents, image URLs, the batch API and every other parameter behave as before.

Where a provider takes `json_object` but not `json_schema`, send `response_format: {"type": "json_object"}`. Reasoning text comes back in each provider's own field (`reasoning` on OpenRouter and Groq, `reasoning_content` on DeepSeek) and is not translated yet. Limits that depend on the model (for example, xAI reasoning models refuse `stop`, and DeepSeek refuses a forced tool choice in thinking mode) are left to the provider, whose error is returned as is.

Sources: [OpenRouter](https://openrouter.ai/docs/api-reference/overview), [Mistral](https://docs.mistral.ai/api/endpoint/chat), [DeepSeek](https://api-docs.deepseek.com/api/create-chat-completion/), [xAI](https://docs.x.ai/docs/api-reference), [Together](https://docs.together.ai/docs/openai-api-compatibility), [Groq](https://console.groq.com/docs/openai), [Cohere](https://docs.cohere.com/docs/compatibility-api).

## Azure OpenAI

`type: azure-openai` calls an Azure OpenAI (or Azure AI Foundry) resource. The request and response bodies are OpenAI's, translated by the same code as `openai`, so chat, streaming, tool calling, structured output, `reasoning_effort` (o-series deployments), images, embeddings and `cached_tokens` reporting all behave as they do for `openai`. Only the URL and the authentication differ.

```yaml
providers:
  azure-openai:
    type: azure-openai
    resource: contoso-ai            # https://contoso-ai.openai.azure.com; or endpoint: https://...
    apiVersion: "2024-10-21"        # omit to call the /openai/v1/ endpoint instead
    deployments:                    # chain model -> deployment name; unmapped models are used as-is
      gpt-4.1: prod-gpt-41
      text-embedding-3-small: embed-small
    # credentials: api-key (default), client-secret or managed-identity
  openai:
    type: openai
    baseUrl: https://api.openai.com/v1
    apiKeyEnvVar: OPENAI_API_KEY
routes:
  - alias: chat
    chain:
      - { provider: azure-openai, model: gpt-4.1 }
      - { provider: openai, model: gpt-4.1 }      # fails over between Azure and OpenAI
```

| Setting | Default | Meaning |
|---|---|---|
| `resource` / `endpoint` | *(one is required)* | The resource name, or the full endpoint URL (for example a custom subdomain or `https://<name>.cognitiveservices.azure.com`) |
| `apiVersion` | none | With a version, requests go to `/openai/deployments/{deployment}/chat/completions?api-version=...` (and `/embeddings`). Without one, to `/openai/v1/chat/completions` with the deployment as `model` |
| `deployments` | none | Maps a chain member's `model` to a deployment name. Keep `model` as the OpenAI model ID so the built-in price catalogue applies |
| `credentials` | `api-key` | `api-key`, `client-secret` or `managed-identity` |
| `apiKeyEnvVar` | `AZURE_OPENAI_API_KEY` | Read for `api-key`; sent in the `api-key` header. `credentialsRef` (a stored credential) also works |
| `tenantIdEnvVar` / `clientIdEnvVar` / `clientSecretEnvVar` | `AZURE_TENANT_ID` / `AZURE_CLIENT_ID` / `AZURE_CLIENT_SECRET` | Read for `client-secret`. `clientIdEnvVar` also selects a user-assigned managed identity |

**Microsoft Entra ID.** `client-secret` runs the OAuth 2.0 client-credentials grant against `https://login.microsoftonline.com/{tenant}/oauth2/v2.0/token` (or `AZURE_AUTHORITY_HOST` for sovereign clouds) with the scope `https://cognitiveservices.azure.com/.default`. `managed-identity` asks the platform's `IDENTITY_ENDPOINT` (App Service, Functions, Container Apps, which also set `IDENTITY_HEADER`) or else the instance metadata service (VMs, AKS). Either way the token is cached and refreshed five minutes before it expires, and sent as `Authorization: Bearer`. The service principal or identity needs the *Cognitive Services OpenAI User* role on the resource. A key supplied by a stored credential or a [bring-your-own-key](security.md#bring-your-own-provider-key) mapping is always sent as `api-key`, whatever `credentials` says.

**SSRF rules.** The resource URL is checked like every other provider's base URL. The token URL must be https, on a Microsoft authority host (`login.microsoftonline.com`, `.us`, `login.chinacloudapi.cn`, `login.partner.microsoftonline.cn`) or one listed in `AETHER_AZURE_TOKEN_HOSTS`, and must not resolve to a private address. The managed-identity endpoints are the platform's own local addresses and are not checked. If the Entra variables are missing or a token cannot be fetched, the request fails with a retryable `502 provider_auth_failed`, so the chain moves on to its next provider.

**Not supported.** The batch API (Azure's Global Batch needs a dedicated batch deployment and its own file flow; use an `openai` provider for `/v1/batches`), provider-side token counting (the gateway estimates), and Azure's content-filter annotations, which are dropped from the response.
