---
title: Usage Guide
sidebar:
  order: 3
---

To point Claude Code, the OpenAI SDKs, Codex CLI or Aider at the gateway without editing their configuration by hand, use [`aether setup <client>`](cli.md#setup).

For frameworks and other agents (Vercel AI SDK, LangChain, LlamaIndex, the Anthropic SDKs, n8n, Cursor, Windsurf), see [Integrations](/docs/integrations/), which also has a setup prompt to paste into a coding agent.

## Making a request

`POST /v1/chat/completions` - the standard OpenAI chat completions shape, non-streaming or streaming:

```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{
    "model": "mock",
    "messages": [{"role": "user", "content": "hello"}],
    "stream": false
  }'
```

Set `"stream": true` for a Server-Sent Events response, identical in shape to OpenAI's streaming format (`data: {...}` chunks, terminated by `data: [DONE]`). Cancelling the client connection (closing the tab, aborting the fetch) propagates upstream and stops paying for tokens - this is measured, not assumed (see [WebFlux for streaming](./adr/002-webflux-streaming-mvc-virtual-threads-elsewhere.md)). A stream fails over to the next provider in the chain just like a non-streaming request, as long as the failure happens before its first chunk; after that it is committed to the provider that started it (see [Routing policy](./design/routing-policy.md)).

A stream is billed at the token usage the provider reports when it finishes (Anthropic, Gemini, Ollama and OpenAI-compatible providers all report it; the gateway asks OpenAI-compatible ones with `stream_options.include_usage` itself), and that usage is what the request log, the cost metrics and the API key's monthly budget see. Its headers go out before that usage exists, so a streamed response carries no `X-Aether-Cost-USD`. A stream that is cancelled or fails before the provider reports usage, or from a provider that reports none, is recorded at the gateway's pre-request estimate instead.

`GET /v1/models` lists the models configured across every route in `routing.yaml`.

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

**Microsoft Entra ID.** `client-secret` runs the OAuth 2.0 client-credentials grant against `https://login.microsoftonline.com/{tenant}/oauth2/v2.0/token` (or `AZURE_AUTHORITY_HOST` for sovereign clouds) with the scope `https://cognitiveservices.azure.com/.default`. `managed-identity` asks the platform's `IDENTITY_ENDPOINT` (App Service, Functions, Container Apps, which also set `IDENTITY_HEADER`) or else the instance metadata service (VMs, AKS). Either way the token is cached and refreshed five minutes before it expires, and sent as `Authorization: Bearer`. The service principal or identity needs the *Cognitive Services OpenAI User* role on the resource. A key supplied by a stored credential or a [bring-your-own-key](#bring-your-own-provider-key) mapping is always sent as `api-key`, whatever `credentials` says.

**SSRF rules.** The resource URL is checked like every other provider's base URL. The token URL must be https, on a Microsoft authority host (`login.microsoftonline.com`, `.us`, `login.chinacloudapi.cn`, `login.partner.microsoftonline.cn`) or one listed in `AETHER_AZURE_TOKEN_HOSTS`, and must not resolve to a private address. The managed-identity endpoints are the platform's own local addresses and are not checked. If the Entra variables are missing or a token cannot be fetched, the request fails with a retryable `502 provider_auth_failed`, so the chain moves on to its next provider.

**Not supported.** The batch API (Azure's Global Batch needs a dedicated batch deployment and its own file flow; use an `openai` provider for `/v1/batches`), provider-side token counting (the gateway estimates), and Azure's content-filter annotations, which are dropped from the response.

## Tool calling

Send OpenAI-format `tools` and `tool_choice`, and replay assistant `tool_calls` and `role: "tool"` results in later turns, exactly as you would to OpenAI. Replies carry `tool_calls` with `finish_reason: "tool_calls"`, and streams carry `delta.tool_calls`. Requests that use tools are never cached. How each provider type handles them:

| Provider type | Tools | `tool_choice` |
|---|---|---|
| OpenAI-compatible (`openai`, `openai-compatible` and the named presets) | Sent unchanged | Sent unchanged |
| Anthropic | Translated to `tools` / `tool_use` / `tool_result` | `auto`, `none`, `required`, named function |
| Gemini | Translated to `functionDeclarations` / `functionCall` / `functionResponse` | `auto`→`AUTO`, `none`→`NONE`, `required`→`ANY`, named function→`ANY` restricted to that function |
| Bedrock Converse (`bedrock-converse`) | Translated to `toolConfig.tools[].toolSpec` / `toolUse` / `toolResult` | `auto`→`auto`, `required`→`any`, named function→`tool`; `none` returns `400 tool_choice_not_supported`, because Converse has no way to say it |
| Ollama (native `/api/chat`) | Sent as-is; arguments converted between Ollama's JSON object and OpenAI's JSON string | `auto` (or omitted) sends the tools; `none` leaves them out; `required` or a named function returns `400 tool_choice_not_supported`, because Ollama can't force a tool call |

Gemini specifics:

- **Schemas.** Gemini accepts only an OpenAPI subset of JSON Schema, so each tool's `parameters` is converted. A type list like `["integer", "null"]` becomes `type: "integer"` plus `nullable: true`, `oneOf` becomes `anyOf`, and `const` becomes a one-value `enum`. Keywords Gemini doesn't support are dropped, including `$schema`, `additionalProperties`, `$ref`/`$defs`, `examples`, `allOf` and `not`. A sub-schema reached through `$ref` therefore loses its structure, so inline it if the model needs it. A function with no properties is declared without `parameters`, which is how Gemini says "no arguments".
- **Call ids.** Gemini usually returns no id with a function call, so the gateway generates `call_<n>_<function name>`, numbered within the reply. Gemini also needs a function result's name, which an OpenAI `tool` message doesn't carry, so the gateway looks it up from the assistant tool call with the same `tool_call_id` earlier in the conversation. A `tool` message whose id matches no earlier call is rejected with `400 invalid_request`.
- **Tool results** that are a JSON object are sent as-is. Any other result is wrapped as `{"output": "<result>"}`.
- **Thought signatures.** Gemini 3 models attach a `thoughtSignature` to function calls and expect it back. The OpenAI format has nowhere to carry it, so a replayed call is sent with Google's documented `skip_thought_signature_validator` placeholder instead. Google warns this can make the model's reasoning worse on multi-step tool use.
- A streamed function call arrives whole, so it's emitted as a single `delta.tool_calls` entry that carries the id, the name and the complete arguments.

Ollama returns tool call ids itself (0.24 does), and the gateway generates `call_<n>_<function name>` for older versions that don't. A `tool` result goes to Ollama with the `tool_name` taken from the matching earlier call. Tool calling needs a model that supports it, such as `llama3.1` or `qwen3`.

## Images and documents

Messages can carry images and documents (PDFs) next to their text, in any of the three client formats:

| Endpoint | Image | Document |
|---|---|---|
| `/v1/chat/completions` | `{"type":"image_url","image_url":{"url":"data:image/png;base64,..."}}` or an `https://` URL | `{"type":"file","file":{"file_data":"data:application/pdf;base64,..."}}` |
| `/v1/messages` | `{"type":"image","source":{"type":"base64","media_type":"image/png","data":"..."}}` or `"source":{"type":"url","url":"..."}` | `{"type":"document","source":{...}}`, same source shapes |
| `/v1/responses` | `{"type":"input_image","image_url":"data:...;base64,..."}` or an URL | `{"type":"input_file","file_data":"data:application/pdf;base64,..."}` |

Each provider receives them in its own format, placed before the message's text: OpenAI-compatible `image_url`/`file` parts, Anthropic `image`/`document` blocks (also on Bedrock and Vertex), Gemini `inlineData`/`fileData` parts, Bedrock Converse `image`/`document` blocks, and Ollama's `images` list.

**What each provider accepts.** When the provider picked for a request cannot take an attachment, the gateway answers `400 content_not_supported` naming the provider, before calling it. It does not drop the attachment, and it does not fail over to the next provider in the chain: a 400 ends the chain walk, so route vision traffic to a model alias whose providers all accept it.

| Provider type | Inline images | Image URLs | Inline documents | Document URLs |
|---|---|---|---|---|
| `openai-compatible` | yes | yes | yes | no |
| `anthropic` | yes | yes | yes | yes |
| `bedrock`, `bedrock-converse`, `vertex` | yes | no | yes | no |
| `gemini` | yes | yes (`fileData`, e.g. `gs://` or Files API URIs) | yes | yes |
| `ollama` | yes | no | no | no |

Whether the *model* can see images is up to the model; a text-only model behind a supporting provider returns the provider's own error.

**Limits.** Inline attachments may total `aether.attachments.max-bytes` decoded bytes per request (default 10 MiB, env `AETHER_ATTACHMENTS_MAX_BYTES`). Over that, the gateway answers `413 attachments_too_large` before quota, cache or any provider call. The request body buffer (`spring.http.codecs.max-in-memory-size`, env `AETHER_MAX_REQUEST_BODY`, default 16MB) must stay above the base64 size of that limit (about 4/3 of it). URLs count as zero: the gateway never fetches them.

**Quota.** The pre-call token estimate reserves 1,600 tokens per image and 3,000 per started 100 KB of a document, deliberately above what providers charge, then reconciles against the provider's reported usage as usual. Providers with a token-counting API (Anthropic, Bedrock, Vertex, Gemini) are sent the attachments too, so their counts include them.

**Cache and PII.** Requests with attachments always bypass the cache (`X-Aether-Cache: BYPASS`; reasoning in [cache correctness](design/cache-correctness.md#why-attachments-bypass-rather-than-being-hashed)). PII redaction scans text only: images and documents are passed through unscanned.

Not yet supported: attachments inside tool results, images in assistant turns, and audio.

## Sampling and output length

Chat requests can set `temperature`, `max_tokens` (or OpenAI's newer `max_completion_tokens`, which wins if both are sent), `stop` (a string or a list), `top_p`, `top_k` and `seed`. Each provider receives them in its own form, so a request keeps its settings when it fails over:

| Setting | OpenAI-compatible | Gemini, Vertex `publisher: google` (`generationConfig`) | Anthropic, Bedrock, Vertex | Ollama (`options`) |
|---|---|---|---|---|
| `temperature` | `temperature` | `temperature` | `temperature` (left out when thinking is on) | `temperature` |
| `max_tokens` | `max_tokens`, or `max_completion_tokens` when reasoning is on | `maxOutputTokens` | `max_tokens`, plus the thinking budget when thinking is on | `num_predict` |
| `stop` | `stop` | `stopSequences` | `stop_sequences` | `stop` |
| `top_p` | `top_p` | `topP` | `top_p` | `top_p` |
| `top_k` | not sent (OpenAI has none) | `topK` | `top_k` (left out when thinking is on) | `top_k` |
| `seed` | `seed` | `seed` | not sent (Anthropic has none) | `seed` |

Settings the client leaves out are not sent, so each provider uses its own defaults. `max_tokens` also sets how many tokens the gateway reserves against the key's monthly budget before the call (otherwise it assumes a fixed worst case), plus the reasoning budget when reasoning is on. Requests that differ in any of these settings do not share an exact-match cache entry.

## Structured output

Ask for JSON the OpenAI way, whichever provider serves the request:

- `"response_format": {"type": "json_schema", "json_schema": {"name": "weather", "strict": true, "schema": {...}}}` for JSON matching a schema;
- `"response_format": {"type": "json_object"}` for any JSON object.

The JSON comes back as the message `content`, streamed or not. Each provider receives it in its own form:

| Provider type | How the format is requested |
|---|---|
| `openai` and OpenAI-compatible | `response_format`, unchanged |
| `gemini`, `vertex` with `publisher: google` | `generationConfig.responseMimeType: application/json`, plus `responseSchema` converted to Gemini's schema subset |
| `ollama` | `format`: the schema itself, or `"json"` |
| `anthropic`, `bedrock`, `vertex` (default `publisher: anthropic`) | A forced tool named `aether_json_output` whose input schema is the requested schema; its input is returned as the message text with `finish_reason: stop` |

`bedrock-converse` refuses a JSON `response_format` with `400 response_format_not_supported`: Converse has no model-neutral JSON mode, and the forced-tool workaround is not supported by every model it hosts.

Anthropic-family providers cannot force a tool while extended thinking is on, and a forced output tool would override the client's own tools. So a JSON format combined with thinking or with `tools` is refused there with `400 response_format_not_supported`, rather than answered with free text. Requests that differ in `response_format` do not share an exact-match cache entry.

## Provider prompt caching and reasoning

Reasoning (extended thinking) is sent to every provider that supports it, in that provider's own form:

| Provider type | What the gateway sends | Reasoning text returned | Reasoning tokens |
|---|---|---|---|
| `openai` and OpenAI-compatible | `reasoning_effort` (`low`, `medium` or `high`) | No (OpenAI does not return it) | Inside `completion_tokens` |
| `gemini`, `vertex` with `publisher: google` | `generationConfig.thinkingConfig` with the budget and `includeThoughts: true` | Yes, from Gemini's thought parts | `thoughtsTokenCount`, added to `completion_tokens` |
| `anthropic`, `bedrock`, `vertex` | `thinking` with the budget | Yes, with signatures | Inside `output_tokens` |
| `ollama` | Nothing yet | No | No |
| `bedrock-converse` | Nothing: `thinking` / `reasoning_effort` returns `400 unsupported_parameter` | No | No |

Prompt-cache markers (`cache_control`) currently reach the `anthropic`, `bedrock` and `vertex` (Anthropic publisher) provider types only; `bedrock-converse` ignores them but reads Converse's `cacheReadInputTokens` / `cacheWriteInputTokens` into usage. A `vertex` provider with `publisher: google` behaves like `gemini` in every table above. OpenAI and Gemini cache long prompts on their own; the gateway reads how many prompt tokens they served from cache (OpenAI `prompt_tokens_details.cached_tokens`, Gemini `cachedContentTokenCount`) and prices and reports them the same way. A request that fails over to a provider without a feature is still answered, without that feature.

### Prompt caching

Mark what Anthropic should cache with `cache_control`, the same way you would in Anthropic's own API. The gateway accepts it in three places on an OpenAI-format request:

- **On a message's content parts.** `content` may be an array of `{"type": "text", "text": ...}` parts. The text is joined, and the `cache_control` of the last part that has one marks the message.
- **On a message** directly, as a `cache_control` field. Works on `system`, `user`, `assistant` and `tool` messages. A marked system prompt is sent as a cached text block; a marked turn has the marker on its last content block.
- **On a tool definition**, as a top-level `cache_control` next to `type` and `function`.

```json
{
  "model": "claude",
  "messages": [
    {"role": "system", "content": "<a long style guide>", "cache_control": {"type": "ephemeral"}},
    {"role": "user", "content": [{"type": "text", "text": "<a long document>", "cache_control": {"type": "ephemeral", "ttl": "1h"}}]}
  ]
}
```

Anthropic's cache counts come back in `usage`: `prompt_tokens` counts every input token (cached or not, as OpenAI's does), `prompt_tokens_details.cached_tokens` and `cache_read_input_tokens` are the tokens read from the cache, and `cache_creation_input_tokens` the tokens written to it. A non-streamed response also carries `X-Aether-Provider-Cache-Read-Tokens` and `X-Aether-Provider-Cache-Write-Tokens`. Cache writes and reads are priced separately (see [cost model](design/cost-model.md)).

To cache long system prompts without changing clients, set `aether.providers.anthropic.auto-cache-system-min-chars` (env `AETHER_PROVIDERS_ANTHROPIC_AUTO_CACHE_SYSTEM_MIN_CHARS`) to a character count. A system prompt at least that long, with no marker of its own, gets an `ephemeral` breakpoint. It is `0` (off) by default.

### Reasoning

Ask for reasoning either way, whichever provider serves the request:

- `"thinking": {"type": "enabled", "budget_tokens": 4000}`, as in Anthropic's API. The minimum budget is 1024.
- `"reasoning_effort": "low" | "medium" | "high"`, as in OpenAI's API. It maps to a budget of 2048, 8192 or 16384 tokens. `"none"` turns reasoning off. An explicit `thinking` wins over `reasoning_effort`.

A budget sent to an OpenAI-compatible provider becomes the nearest effort at or above it: up to 2048 is `low`, up to 8192 is `medium`, anything larger is `high`. For Anthropic-family providers the gateway raises `max_tokens` by the budget, because Anthropic requires `max_tokens` to be larger than it. Reasoning text, when the provider returns it, comes back as:

- **Non-streamed:** `choices[0].message.reasoning_content` (the readable thinking text) and `choices[0].message.thinking_blocks` (each `thinking` block with its `signature`, and each `redacted_thinking` block with its `data`).
- **Streamed:** `delta.reasoning_content` for thinking text, and `delta.thinking_blocks` for a block's signature or a redacted block.

For multi-turn tool use with thinking, send the assistant turn back with its `thinking_blocks` unchanged. The gateway replays them ahead of the turn's `tool_use` blocks, as Anthropic requires. Blocks without a signature (Gemini's thoughts, for example) are not replayed to Anthropic-family providers, which would reject them. Thinking tokens are part of Anthropic's `output_tokens`, so they count toward `completion_tokens`, cost and the key's monthly token budget.

An API key can have a maximum reasoning budget, `max_reasoning_budget_tokens`, set when the key is created (`POST /admin/api-keys`) or later (`PATCH /admin/api-keys/{id}`), and returned in every key summary. It is provider-neutral: it bounds the budget of an explicit `thinking` block and the budget a `reasoning_effort` maps to (2048, 8192 or 16384), whichever provider then serves the request, so it caps Anthropic-family `thinking.budget_tokens`, Gemini's `thinkingBudget` and OpenAI's `reasoning_effort` alike. A request asking for more is rejected with `400 invalid_request`, saying the requested and allowed budgets, before any quota is reserved. A key with no maximum allows any budget; a maximum of `0` refuses any reasoning, since the smallest budget is 1024. A negative maximum is rejected with `400`. Omitting the field on `PATCH` leaves the current maximum unchanged; the field cannot yet be cleared back to "no maximum" through the API. The console's key screen and `aether keys create --max-reasoning-budget <tokens>` set it too.

The field was previously stored as the database column `max_thinking_budget_tokens`, which was never exposed through the admin API; migration `V11` renames it, so existing caps carry over. Only the new name is accepted on the API.

## OpenAI Responses API

The gateway also serves OpenAI's Responses API at `POST /v1/responses`, so the newer OpenAI SDKs (`client.responses.create(...)`), the Agents SDK and tools built on them work when pointed at the gateway:

```bash
curl http://localhost:8080/v1/responses \
  -H "Authorization: Bearer $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"model":"gpt","instructions":"Be brief.","input":"What is 2+2?"}'
```

- **Same pipeline as chat.** A Responses request is translated into the gateway's internal chat request, so routing, failover to any provider, quotas, caching, PII redaction, sessions (`X-Aether-Session-Id`) and every `X-Aether-*` header behave exactly as for `/v1/chat/completions`. `model` is a route alias from `routing.yaml`.
- **Request.** `input` (a string, or a list of messages, `function_call` and `function_call_output` items), `instructions`, function `tools`, `tool_choice`, `temperature`, `top_p`, `max_output_tokens`, `reasoning.effort` and `text.format` (structured output, translated for every provider as described in [Structured output](#structured-output)).
- **Response.** A `response` object with `message` and `function_call` items in `output`, `output_text`, `status` (`incomplete` when the token limit cut it off) and `usage` (with cached input tokens).
- **Streaming** sends the Responses events: `response.created`, `response.in_progress`, `response.output_item.added`, `response.content_part.added`, `response.output_text.delta`, `response.function_call_arguments.delta`, the matching `.done` events, and `response.completed` (or `response.incomplete`) with the full response. Each event has a `sequence_number`.
- **Not supported**, and refused with a `400 invalid_request_error`: stored and stateful responses (`store: true`, `previous_response_id`) and hosted tools (web search, file search, code interpreter). Send the whole conversation in `input` instead.
- **Errors** use OpenAI's shape, `{"error": {"message", "type", "code", "param"}}`.

## Anthropic Messages API

The gateway also speaks Anthropic's native Messages API, so the Anthropic SDKs and Claude Code work unchanged when pointed at it:

```bash
export ANTHROPIC_BASE_URL=http://localhost:8080
export ANTHROPIC_API_KEY=$AETHER_API_KEY
claude
```

```bash
curl -X POST http://localhost:8080/v1/messages \
  -H "Content-Type: application/json" \
  -H "x-api-key: $AETHER_API_KEY" \
  -H "anthropic-version: 2023-06-01" \
  -d '{"model": "mock", "max_tokens": 256, "messages": [{"role": "user", "content": "Hello"}]}'
```

- **Endpoints.** `POST /v1/messages` (streaming and non-streaming) and `POST /v1/messages/count_tokens`.
- **Authentication.** The Aether API key goes in `x-api-key` (what the Anthropic SDKs send) or `Authorization: Bearer`. When both are sent, `x-api-key` wins. The same anonymous-access rules apply as for chat.
- **Same pipeline as chat.** A Messages request is translated into the gateway's internal chat request, so routing, failover (including to non-Anthropic providers), quotas, caching, sessions (`X-Aether-Session-Id`) and every `X-Aether-*` response header behave exactly as for `/v1/chat/completions`. `model` is a route alias from `routing.yaml`.
- **Request translation.** `system` (string or text blocks) becomes a leading system message; text blocks are joined with newlines; assistant `tool_use` blocks become tool calls; `tool_result` blocks become tool results; `tools[].input_schema` becomes a function's parameters; `tool_choice` `auto`/`any`/`none`/`tool` map to `auto`/`required`/`none`/a named function.
- **Prompt caching and thinking.** `thinking` is passed through as the chat request's `thinking`; `cache_control` on a system block, a user text block, a `tool_result` block or a tool definition marks that message or tool, as described under prompt caching above.
- **Responses** are Anthropic `message` objects with `text` and `tool_use` content blocks, a `stop_reason` (`end_turn`, `max_tokens` or `tool_use`) and `usage.input_tokens`/`output_tokens`.
- **Streaming** sends Anthropic's events: `message_start`, `ping`, `content_block_start`, `content_block_delta` (`text_delta` or `input_json_delta`), `content_block_stop`, `message_delta` and `message_stop`. `message_delta` carries the provider's `input_tokens` and `output_tokens` once the provider reports them at the end of the stream; `message_start` shows `0`, because providers report usage only when they finish. A provider failure mid-stream ends the stream with an `error` event.
- **Errors**, including a request body that is not valid JSON, use Anthropic's shape, `{"type": "error", "error": {"type": "...", "message": "..."}}`, with the type taken from the status: `invalid_request_error` (400 and other 4xx), `authentication_error` (401), `permission_error` (403), `not_found_error` (404), `request_too_large` (413), `rate_limit_error` (429), `overloaded_error` (503, 529) and `api_error` (other 5xx).
- **`count_tokens`** returns `{"input_tokens": n}`. The gateway walks the route's chain in order, skips members whose circuit breaker is open, and asks the first provider that has a counting API for the real count:

  | Provider type | Counting endpoint used |
  | --- | --- |
  | `anthropic` | `POST /v1/messages/count_tokens` |
  | `gemini` | `models/{model}:countTokens` (the full request, system instruction and tools included) |
  | `vertex` with `publisher: google` | `publishers/google/models/{model}:countTokens` |
  | `bedrock`[^bedrock-models] | Bedrock `CountTokens` (`/model/{id}/count-tokens`) |

  The response header `X-Aether-Token-Count` says where the number came from: `provider` (with `X-Aether-Provider` naming the provider that counted) or `estimate`. You get the estimate (about four characters per token per message, system prompt included) when no provider in the chain can count (OpenAI-compatible, Ollama, `bedrock-converse`, Vertex with `publisher: anthropic`, `echo`, `mock`) or when every counting call fails. A failed count never trips a breaker or affects chat traffic. A known key's `count_tokens` call counts toward its request rate limit (a rejected call gets `429 rate_limit_error`) but consumes no token quota. It needs a valid key unless anonymous access is on.

`max_tokens`, `stop_sequences`, `temperature`, `top_p` and `top_k` are forwarded like the same fields on chat requests (see [Sampling and output length](#sampling-and-output-length)). Known limits: `metadata`, images and documents are accepted but not yet forwarded.

## Embeddings

`POST /v1/embeddings` is OpenAI's embeddings shape, so any OpenAI SDK's `embeddings.create(...)` works when pointed at the gateway:

```bash
curl -X POST http://localhost:8080/v1/embeddings \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $AETHER_API_KEY" \
  -d '{"model": "mock", "input": ["the cat sat", "on the mat"]}'
```

```json
{
  "object": "list",
  "data": [
    {"object": "embedding", "index": 0, "embedding": [0.12, -0.03, ...]},
    {"object": "embedding", "index": 1, "embedding": [0.08, 0.41, ...]}
  ],
  "model": "mock",
  "usage": {"prompt_tokens": 4, "total_tokens": 4}
}
```

- `model` is a route alias from `routing.yaml`, exactly as for chat; each chain member's own `model` is what gets sent upstream, so point an embeddings route at embedding models.
- `input` is a string or an array of strings (up to 2048). Token-id arrays are rejected with `400`: a route can span providers with different tokenizers, so token ids would only ever mean something to one of them.
- `encoding_format` is `float` (default) or `base64` (little-endian float32 bytes, as OpenAI returns). `dimensions` is passed through to providers that support shortened embeddings.

Embeddings go through the same authentication, quota (the reservation is the estimated input tokens) and failover chain as chat. A provider with no embeddings API (Anthropic) is skipped and the next chain member is tried; if no member of the route supports embeddings, the response is a `400 embeddings_not_supported`. Supported providers: OpenAI-compatible (`openai`, `openai-compatible`, and the `openrouter`, `mistral`, `together` and `cohere` presets), Ollama (`/api/embed`), Gemini (`batchEmbedContents`) and the mock provider (deterministic vectors, for tests). Ollama and Gemini don't always report token counts; usage then falls back to the gateway's own estimate.

Responses carry `X-Aether-Provider`, `X-Aether-Attempts` (every provider call made across the chain, retries included), `X-Aether-Cost-USD` and `X-Aether-Quota-Remaining`. Cost uses `cost-model.yaml` with an output price of `0`; an entry is matched by the upstream model first, then the route alias, and an unpriced model costs `0`. There is no `X-Aether-Cache`: embeddings are never cached, since an indexing job rarely asks for the same vector twice and the semantic cache is keyed on chat messages.

Errors keep the gateway's RFC 9457 fields and add OpenAI's `error` object (`message`, `type`, `param`, `code`), so SDKs surface a real message.

## Batch API

Offline work (evaluations, backfills, classification) can go through a provider's batch API at about half the normal price, with the same keys, budgets and request log. The gateway speaks OpenAI's batch API, so `client.files.create(purpose="batch")` and `client.batches.create(...)` in any OpenAI SDK work against it, and Anthropic's Message Batches API, so `client.messages.batches.create(...)` in an Anthropic SDK works too. Both run through the same pipeline, whichever provider the batch lands on.

```bash
# 1. Upload OpenAI batch input: one request per line, each body.model naming a route alias.
curl http://localhost:8080/v1/files -H "Authorization: Bearer $AETHER_API_KEY" \
  -F purpose=batch -F file=@input.jsonl
# 2. Start the batch.
curl http://localhost:8080/v1/batches \
  -H "Authorization: Bearer $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"input_file_id":"file-...","endpoint":"/v1/chat/completions","completion_window":"24h"}'
# 3. Check on it (or list them all with GET /v1/batches).
curl http://localhost:8080/v1/batches/batch_... -H "Authorization: Bearer $AETHER_API_KEY"
# 4. Download the results (OpenAI's batch output format, one JSON object per line).
curl http://localhost:8080/v1/files/file-batch_.../content -H "Authorization: Bearer $AETHER_API_KEY"
```

`POST /v1/batches/{id}/cancel` cancels a batch, and `GET /v1/batches?limit=&after=` lists the key's batches, newest first, in OpenAI's list shape.

The Anthropic-compatible endpoints take the key as `x-api-key` (or `Authorization: Bearer`):

```bash
curl http://localhost:8080/v1/messages/batches -H "x-api-key: $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"requests":[{"custom_id":"a","params":{"model":"chat","max_tokens":256,"messages":[{"role":"user","content":"hi"}]}}]}'
curl http://localhost:8080/v1/messages/batches/batch_... -H "x-api-key: $AETHER_API_KEY"          # processing_status, request_counts
curl http://localhost:8080/v1/messages/batches/batch_.../results -H "x-api-key: $AETHER_API_KEY"  # Anthropic results JSONL
```

`POST /v1/messages/batches/{id}/cancel` and `GET /v1/messages/batches` work as in Anthropic's API. Each request's `params` is translated as `/v1/messages` translates a request, so a Message Batch can run on any provider, not only Anthropic, and an OpenAI batch can run on Anthropic.

- **One provider per batch.** On upload the gateway picks the first provider in the route's chain that has a batch API and whose circuit breaker is not open, rewrites each line's `model` to that provider's model, and pins the batch there; there is no failover mid-batch. Batch objects report the route and provider in `metadata.aether_route` and `metadata.aether_provider`. If no provider in the route qualifies, the upload is refused with `400`. Which provider types have a batch API is in the *Batch API* column of the [provider support matrix](#provider-support-matrix):

  | Provider type | Provider batch API | Input | Needs |
  |---|---|---|---|
  | `openai`, `openai-compatible`, `groq` | OpenAI `/v1/files` and `/v1/batches` | the uploaded JSONL, passed through | nothing |
  | `anthropic` | Message Batches (`/v1/messages/batches`) | requests translated at creation | nothing |
  | `gemini` | Gemini API batch mode (`models/{model}:batchGenerateContent`, inline requests) | requests translated at creation | nothing |
  | `vertex` (both publishers) | Vertex AI batch prediction (`batchPredictionJobs`) | translated JSONL written to Cloud Storage | `batchBucket`, a bucket the service account can read and write |
  | `bedrock`, `bedrock-converse` | Bedrock batch inference (`CreateModelInvocationJob`) | translated JSONL written to S3 (`InvokeModel` bodies for `bedrock`, Converse for `bedrock-converse`) | `batchStorageUri` (`s3://bucket/prefix`) and `batchRoleArn`, an IAM service role Bedrock assumes to read and write it |

  Ollama and the other presets have no batch API. For providers without a file API of their own, the gateway keeps the uploaded input itself (in Postgres, or SQLite in durable lite mode, otherwise in memory) until the batch is created, and writes their results back out in OpenAI's batch output format (or Anthropic's, through `/v1/messages/batches/{id}/results`). Each provider's own limits still apply: Anthropic requires every `custom_id` to be 1-64 letters, digits, `_` or `-`; Bedrock requires a minimum number of records per job (100 for most models) and refuses smaller batches with `400`; the gateway does not delete Vertex and Bedrock input and output objects, so set a lifecycle rule on the bucket.

  ```yaml
  providers:
    vertex-main:
      type: vertex
      project: my-project
      region: us-central1
      publisher: google
      batchBucket: my-batch-bucket
    bedrock-main:
      type: bedrock
      region: us-east-1
      batchStorageUri: s3://my-batch-bucket/aether
      batchRoleArn: arn:aws:iam::123456789012:role/BedrockBatchRole
  ```
- **Ownership.** File and batch ids are the gateway's own (`file-...`, `batch_...`), never the provider's. Only the API key that made a file or batch can use it; to every other key it is a `404`. A provider's error file is relayed as `error_file_id`, under a gateway id, for the providers that keep one (OpenAI-compatible).
- **Budget.** When a batch is created, its estimated tokens (the same pessimistic estimate as chat, summed over its lines) are reserved against the key's monthly token budget. A batch that does not fit is refused with `429` and title `budget_exceeded`, before anything is sent to the provider. Customer budgets (`X-Aether-Customer-Id`) refuse a batch once the customer is at its budget.
- **Settlement and billing.** When a batch ends, its reservation is settled once against its real usage: the summed tokens replace the estimate in the key's budget, and one request-log entry is written for the batch (its `trace_id` is the batch id) with the tokens and the cost at batch prices. A batch that ends with no results (failed, expired, cancelled before any finished) gives its reservation back. Batch prices are the model's prices in `cost-model.yaml` less its `batchDiscount` (default `0.5`). Downloading results, now or later, never charges again.
- **Background poller.** Every minute (`aether.batches.poll-interval`) the gateway refreshes up to `aether.batches.poll-batch-size` unsettled batches, oldest first, so a batch is settled and billed even if nobody retrieves it or downloads its results. Retrieving a batch refreshes it too.
- **Operators.** `GET /admin/api-keys/{id}/batches?limit=` lists a key's batches with status, request counts, reserved tokens and, once settled, real tokens and cost. The console's **Batches** tab shows the same. Batch metrics are in the [metrics reference](#metrics-reference).

## Authentication

An `Authorization: Bearer <api-key>` header attaches the request to a real API key - its own rate limit, concurrency cap, and monthly token budget apply, and usage is attributed to it in the request log and cost dashboard.

Real API keys are created via the [admin API](#admin-api) and are stored as salted hashes, never plaintext.

A request with no `Authorization` header - or one that doesn't resolve to a real key - is **rejected with `401 unauthenticated` by default**. Such a request is unmetered, charged to no budget, and served using the operator's own provider credentials, so a gateway reachable beyond localhost would otherwise be an open proxy to whatever those credentials can buy. An unrecognised key is treated identically to no key at all, so the endpoint can't be used to probe which keys exist.

Setting `AETHER_SECURITY_ALLOW_ANONYMOUS=true` opts back in: anonymous requests are then served unmetered against any per-key budget, but rate-limited per source IP address so one anonymous client can't exhaust the gateway. The Docker Compose stack and the acceptance suite both enable it, since neither has real credentials to protect; the Kubernetes manifests deliberately leave it off.

## Response headers

Every response carries headers describing exactly what happened, useful for debugging and for building your own dashboards on top:

| Header | Meaning |
|---|---|
| `X-Aether-Cache` | `MISS`, `EXACT_HIT`, `SEMANTIC_HIT`, or `BYPASS` (the cache was not consulted: `X-Aether-No-Cache`, tools in the request, `temperature > 0.3`, or caching off for the route); on a route with [`cache.verify`](#verified-semantic-cache), `SEMANTIC_VERIFIED_HIT` (the judge confirmed the near-match) or `SEMANTIC_REJECTED` (it did not, so the provider answered) |
| `X-Aether-Cache-Verify-Ms`, `X-Aether-Cache-Verify-Cost-USD` | Only when a [cache judge](#verified-semantic-cache) was asked: how long it took and what its call cost |
| `X-Aether-Cost-USD` | Real cost for a miss, `0` for any cache hit; absent on a streamed miss, whose cost is only known once the stream ends (see [streamed cost](#cost-and-cache-usage-of-a-streamed-response)) |
| `X-Aether-Cost-Unpriced` | `true` when the serving provider's model has no price in `cost-model.yaml`, so the cost shown is `0` only because it is unknown (see [cost model](design/cost-model.md#built-in-catalogue-and-unpriced-models)). Absent otherwise. Non-streamed responses only |
| `X-Aether-Provider` | Which provider actually served this (useful for confirming failover happened) |
| `X-Aether-Attempts` | Tries made on the provider that answered (retries included) |
| `X-Aether-Failover-Chain` | Every provider tried, in order, e.g. `mock-primary,anthropic-main` |
| `X-Aether-Quota-Remaining` | Remaining monthly token budget for the attached API key |
| `X-Aether-Provider-Cache-Read-Tokens` | Input tokens the provider served from its prompt cache (Anthropic `cache_read_input_tokens`, OpenAI `cached_tokens`, Gemini `cachedContentTokenCount`); `0` when none. Non-streamed responses only; a stream carries it in its final chunk |
| `X-Aether-Provider-Cache-Write-Tokens` | Input tokens the provider wrote to its prompt cache (Anthropic `cache_creation_input_tokens`); `0` when none. Non-streamed responses only; a stream carries it in its final chunk |
| `X-Aether-Prompt-Version` | Present only when the request referenced a prompt (see below) - which version actually served it |
| `X-Aether-Tier` | Present only on a [tiered route](#cost-aware-tiered-routing): `cheap` or `strong`, the tier that served the request |
| `X-Aether-Tier-Classified` | Present only on a tiered route: the tier the classifier chose. Differs from `X-Aether-Tier` in shadow mode and when the client forced a tier |
| `X-Aether-Tier-Savings-USD` | Present only on a tiered route's non-streamed provider response: the estimated USD saved against always using the strong tier (`0` when the strong tier served it). A streamed response carries it in its final chunk as `aether.tier_savings_usd` |
| `X-Aether-AB-Arm` | Present only on an [A/B route](#ab-traffic-split-between-routes): the name of the arm that served the request |
| `X-Aether-Trimmed-Bytes` | Present only when the key's payload limits trimmed older tool results from this request (see [payload limits](#payload-limits-for-long-agent-conversations)) - how many bytes were removed |
| `X-Aether-Canary-Leak` | `true` when a non-streamed response revealed the route's [canary marker](#canary-tokens-system-prompt-leakage) |
| `X-Aether-Optimisations` | Present only when the route's [cost optimisations](#cost-optimisations-output-caps-and-prompt-cleanup) changed the request - the steps applied, comma-separated, e.g. `output_cap,whitespace` |
| `X-Aether-Receipt` | Present only when [receipts](#signed-cost-and-savings-receipts) are on for the key: the signed receipt, base64url-encoded JSON. Non-streamed successful responses on `/v1/chat/completions`, `/v1/responses` and `/v1/messages`; a stream carries it on its [final `aether` chunk or event](#receipts-on-streamed-responses) instead |
| `X-Aether-Session-Cost-USD` | Present only when the request carried `X-Aether-Session-Id` and an API key (see below) - the session's running cost including this turn; absent on a streamed turn, which carries it in its final chunk instead (see [streamed cost](#cost-and-cache-usage-of-a-streamed-response)) |
| `X-Aether-Run-Budget-Remaining-USD` · `X-Aether-Run-Steps-Remaining` | Present only when the run set `X-Aether-Run-Budget-USD` / `X-Aether-Run-Max-Steps` (see [per-run budget](#per-run-budget-and-step-ceiling)) - what the run has left after this turn |

### Cost and cache usage of a streamed response

A streamed response sends its headers before the provider has reported usage, so `X-Aether-Cost-USD`, `X-Aether-Session-Cost-USD` and the provider cache headers cannot be on it. Instead, a stream that completes normally ends with one extra chunk just before `data: [DONE]`:

```
data: {"id":"aether-...","object":"chat.completion.chunk","created":1765180000,"model":"claude-haiku-4-5",
       "choices":[],
       "usage":{"prompt_tokens":1200,"completion_tokens":85,"total_tokens":1285,"prompt_tokens_details":{"cached_tokens":1000},"cache_creation_input_tokens":0,"cache_read_input_tokens":1000},
       "aether":{"cost_usd":0.000611,"session_cost_usd":0.004120,"provider_cache_read_tokens":1000,"provider_cache_write_tokens":0}}

data: [DONE]
```

| Field | Meaning |
|---|---|
| `aether.cost_usd` | Cost of this request, computed from the usage the provider reported at the end of the stream (or the pre-request estimate if it reported none) - what `X-Aether-Cost-USD` carries on a non-streamed response |
| `aether.session_cost_usd` | The session's running cost including this turn; present only when the request carried `X-Aether-Session-Id` and an API key |
| `aether.provider_cache_read_tokens` / `aether.provider_cache_write_tokens` | Same as the `X-Aether-Provider-Cache-*-Tokens` headers |
| `aether.tier_savings_usd` | Present only on a tiered route: what `X-Aether-Tier-Savings-USD` carries on a non-streamed response |

The chunk has an empty `choices` array, as OpenAI's own usage chunk does, and repeats the provider's final `usage` when there was one. It is a plain `data:` event with no `event:` name, so the official OpenAI SDKs read it like any other chunk: the Python SDK's models accept unknown fields (`extra="allow"` in `openai/_models.py`) and expose it as `chunk.aether` (or `chunk.model_extra["aether"]`); the JS SDK passes the parsed JSON through, so it is `chunk.aether`. Repeating `usage` matters for the Python SDK's `client.chat.completions.stream()` helper, which copies each chunk's `usage` onto its accumulated completion (`openai/lib/streaming/chat/_completions.py`), so the final completion keeps the provider's usage. A stream that fails mid-way (it ends with an `error` event) or is cancelled by the client gets no summary chunk; its cost is still recorded in the request log and the session total.

On `/v1/responses` the same object is set on the `response` of the final `response.completed` (or `response.incomplete`) event as `response.aether`; on `/v1/messages` it is set on the `message_delta` event as `aether`. Both are vendor fields the OpenAI and Anthropic SDKs ignore.

## Signed cost and savings receipts

A receipt is one signed record of what a request cost, what it would have cost without the gateway, and why. It is off by default; turn it on for every key with `aether.receipts.enabled=true`, or for single keys with `aether.receipts.keys.<key-id>=true` (a key can also opt out with `false`). See [configuration](/docs/configuration/#receipts). Building a receipt adds no provider call: it uses the cost and usage the gateway already computed.

A successful non-streamed `/v1/chat/completions`, `/v1/responses` or `/v1/messages` response carries it in `X-Aether-Receipt` as base64url-encoded JSON. With `aether.receipts.in-body=true`, a non-streamed `/v1/chat/completions` body also carries the same signed JSON as `aether.receipt` (`/v1/responses` and `/v1/messages` keep their own body shapes and carry it in the header only). Decoded:

```json
{"ab_arm":null,"cache":"miss","cost_saved_usd":"0.018","cost_usd":"0.002","cost_without_gateway_usd":"0.020",
 "fallback_used":false,"optimizations_applied":["tier"],"receipt_id":"rcpt_6f1c...","requested_model":"smart",
 "route_alias":"smart","served_model":"small-model","tier":"cheap","tokens_saved":0,
 "signature":"m2Vh...","signing_key_id":"2026-06"}
```

| Field | Meaning |
|---|---|
| `cost_usd` | What the request cost: `X-Aether-Cost-USD`, so `0` for a cache hit |
| `cost_without_gateway_usd` | The same usage priced at the primary model of the route the client asked for, with no gateway cache and no tiering. Provider prompt-cache reads and writes are priced at that model's cache rates, exactly as `cost_usd` prices them: the provider's prompt cache is not a gateway saving. For a [tiered route](#cost-aware-tiered-routing) that is the strong tier; for an [A/B route](#ab-traffic-split-between-routes) the arm that served. Tokens payload trimming removed are added back as input tokens on that model. Never less than `cost_usd`; equal to it when the model has no price |
| `cost_saved_usd` | `cost_without_gateway_usd - cost_usd` |
| `tokens_saved` | Tokens no provider was billed for: the prompt and completion tokens of a cache hit, plus the input tokens [payload trimming](#payload-limits-for-long-agent-conversations) removed (`X-Aether-Trimmed-Bytes / 4`, the same 4-bytes-per-token estimate quota reservations use) |
| `requested_model` / `route_alias` / `served_model` | The `model` the client sent, the route that handled it, and the model named in the response |
| `tier` / `ab_arm` | The tier or A/B arm that served, or `null` |
| `cache` | `exact`, `semantic` or `miss` (a bypass counts as `miss`) |
| `fallback_used` | `true` when more than one provider was tried |
| `optimizations_applied` | Sorted names of what changed the cost: `cache`, `tier` (the cheap tier served), `payload_trim`, `pii_redaction`, and each applied [cost optimisation](#cost-optimisations-output-caps-and-prompt-cleanup) step (`output_cap`, `whitespace`, `dedupe_system`, `compact_tool_schemas`) |
| `receipt_id` | Unique id, `rcpt_<uuid>` |
| `signature` / `signing_key_id` | Ed25519 signature (base64url, no padding) and the id of the key that made it |

Money is a decimal string so no floating-point formatting enters the signature.

### Verifying a receipt

The signature covers the receipt's canonical form: every field except `signature` and `signing_key_id`, keys in sorted order, no whitespace, `null` for absent values, strings escaped as JSON. The decoded header is already in that form, so a verifier removes the trailing `,"signature":...,"signing_key_id":...` pair, checks the remaining bytes with the Ed25519 public key named by `signing_key_id`, and fails on any change to any field.

The public keys are at `GET /.well-known/aether-receipt-keys` (no authentication):

```json
{"keys":[{"key_id":"2026-01","algorithm":"Ed25519","public_key":"MCowBQYDK2VwAyEA...","active":false},
         {"key_id":"2026-06","algorithm":"Ed25519","public_key":"MCowBQYDK2VwAyEA...","active":true}]}
```

`public_key` is a base64 X.509 SubjectPublicKeyInfo, which `java.security.KeyFactory`, OpenSSL and most Ed25519 libraries read directly. To rotate, add a new key under `aether.receipts.signing-keys`, point `aether.receipts.active-key-id` at it and keep the old one configured: it stops signing but stays published, so receipts it signed still verify.

With the `aether` CLI, pass the header value (or the decoded JSON); it fetches the published keys from `--url` / `AETHER_URL` and needs no admin key:

```bash
aether receipt verify "$RECEIPT"            # exit 0: valid
aether receipt verify --json "$RECEIPT"     # {"ok":true,"data":{"valid":true,...}}
```

Exit codes: `0` the signature is valid; `1` the receipt was altered (`INVALID_SIGNATURE`) or the gateway does not publish its signing key (`UNKNOWN_SIGNING_KEY`); `2` the input is not a signed receipt (`MALFORMED_RECEIPT`); `75` the gateway is unreachable.

### Adding an optimisation to `optimizations_applied`

Inside `ChatCompletionController.complete`, each request has one `OptimizationsApplied` ledger (`com.aether.gateway.core.domain.receipt`). A step that changes what the request costs calls `optimizations.record("<snake_case_name>")` before the response is built; names are deduplicated and sorted, so recording order does not affect the signature. Document a new name in the table above.

### Receipts on streamed responses

A stream's headers are sent before its cost is known, so a streamed response has no `X-Aether-Receipt` header. Its receipt rides on the final `aether` chunk, the one sent just before `data: [DONE]`, as `aether.receipt`: the same signed JSON object, not base64-encoded:

```text
data: {"id":"aether-...","object":"chat.completion.chunk","created":1765280000,"model":"small-model","choices":[],
       "usage":{...},"aether":{"cost_usd":0.002,"provider_cache_read_tokens":0,"provider_cache_write_tokens":0,
       "receipt":{"ab_arm":null,"cache":"miss",...,"signature":"m2Vh...","signing_key_id":"2026-06"}}}

data: [DONE]
```

A streamed cache hit replays the stored answer and then sends the same final `aether` chunk (cost `0`), so it carries its receipt too. A stream that fails, is cancelled or is blocked mid-way never reaches that chunk and has no receipt; nothing was settled for it to attest to. `/v1/responses` streams carry it on the `response.completed` event as `response.aether.receipt`, and `/v1/messages` streams on the `message_delta` event as `aether.receipt`. Pass `aether.receipt` (as JSON) to `aether receipt verify`.

### Per-key savings totals

`GET /admin/costs` lists, under `keys`, each API key's totals over every receipt the gateway issued since it started: `receipts`, `costUsd`, `costWithoutGatewayUsd`, `costSavedUsd` and `tokensSaved`, exactly the sums of the receipts that key's holder can verify (`anonymous` for unauthenticated traffic). Requests without a receipt are not counted, so the list is empty while receipts are off. Like the `tiering` section it resets on restart.

## Agent sessions and runaway guards

An agent that makes many calls for one task can mark them all with the same session id:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Session-Id: support-ticket-4711" \
  -H "Content-Type: application/json" \
  -d '{"model": "mock", "messages": [{"role": "user", "content": "next step?"}]}'
```

The id is 1-128 characters of letters, digits, `.`, `_`, `:` or `-`; anything else is rejected with `400 invalid_session_id` before any quota is reserved. Each request is recorded in the request log with its session id and the names of the tool calls in its incoming messages, and the response carries `X-Aether-Session-Cost-USD`, the session's running total.

Per API key, an operator can cap a single session (`PUT /admin/api-keys/{id}/session-limits`, body `{"max_spend_usd": 2.5, "max_turns": 40, "max_tokens": 200000, "tool_loop_threshold": 4}`; omit a field, or send `null`, for no cap). A turn is refused once the session has already reached a cap, so the turn that crosses the spend or token cap still completes and the next one is refused:

| Rejection (HTTP 429, `title` in the body) | When |
|---|---|
| `session_budget_exceeded` | The session's spend has reached `max_spend_usd`, or its tokens have reached `max_tokens` |
| `session_turn_limit` | The session has already made `max_turns` turns |
| `tool_loop_detected` | The incoming messages contain the same tool call (same function name and the same arguments, compared with key order and whitespace ignored) `tool_loop_threshold` or more times. The default is `AETHER_SESSION_TOOL_LOOP_THRESHOLD` (5); `0` turns detection off |
| `session_store_unavailable` | The session store (Redis) cannot be reached. Like quotas, session guards fail closed (ADR-005) |

The running totals are checked and the turn counted in one atomic Redis script, so concurrent turns in one session cannot overshoot `max_turns`. Totals expire 24 hours after a session's last turn. A rejected turn is not counted, and neither is a turn that passed the session check but was then refused by the key's own quota (the turn is given back). Requests without an API key can carry a session id for tracing only: caps and loop detection are per key, and an anonymous request has no key to attach them to, so the per-IP anonymous rate limit is what bounds that traffic. Give agents their own API key if they need session caps. Every rejection increments `aether_gateway_session_rejections_total{reason=...}`.

### Per-run budget and step ceiling

A caller starting one agent run can limit that run itself, without an admin change, by sending these headers together with `X-Aether-Session-Id` and an API key:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Session-Id: support-ticket-4711" \
  -H "X-Aether-Run-Budget-USD: 0.50" \
  -H "X-Aether-Run-Max-Steps: 40" \
  ...
```

- The first request of a session fixes the run's limits. Later requests may omit the headers (the fixed limits still apply) or send lower values, which tighten them; a higher value is ignored. The limits are stored atomically with the session's totals and expire with them.
- Run limits only tighten the key's own session caps: the effective spend cap is the lower of `max_spend_usd` and the run budget, and the effective turn cap the lower of `max_turns` and the run's steps. A step is a turn.
- A turn is refused with `429` before any provider call once the run has spent its budget (`run_budget_exceeded`) or made its steps (`run_step_limit`). When a key cap is what was reached, the session error code is used instead. Like the session caps, the turn that crosses the budget completes and the next is refused; turns are counted atomically, so concurrent turns cannot overshoot the step ceiling.
- Admitted responses carry `X-Aether-Run-Budget-Remaining-USD` and `X-Aether-Run-Steps-Remaining` (never below zero; each only when that limit is set). On a streamed turn the budget figure is the remainder before the turn, because headers are sent before the provider reports usage.
- A malformed or non-positive value, or run headers without `X-Aether-Session-Id`, is `400 invalid_run_limits`. Requests without an API key carry no run limits, as they carry no session caps. Without the headers nothing changes. This applies identically to every provider and to `/v1/messages` and `/v1/responses`.

## Cost attribution per customer and feature

When one API key serves many end customers or product features, tag each request with who and what it is for:

```bash
curl http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_KEY" \
  -H "X-Aether-Customer-Id: acme-corp" \
  -H "X-Aether-Feature-Id: doc-summary" \
  -H "Content-Type: application/json" \
  -d '{"model": "chat", "messages": [{"role": "user", "content": "Summarise this"}]}'
```

- **Headers.** `X-Aether-Customer-Id` and `X-Aether-Feature-Id` are both optional and independent. A value is 1-128 characters of letters, digits and `. _ : @ -` (surrounding whitespace is trimmed). Anything else is refused with `400 invalid_attribution` before any provider is called. They apply to `/v1/chat/completions`, `/v1/responses`, `/v1/messages`, `/v1/embeddings`, `POST /v1/batches` and `POST /v1/messages/batches` (the batch's billed results carry the attribution it was created with) and MCP tool calls through `/mcp/{server}`, whichever provider serves the request.
- **Request log.** Each request records `customer_id` and `feature_id` (`customerId`/`featureId` in `GET /admin/requests`), or null when the header was not sent.
- **Reports.** `GET /admin/usage?groupBy=customer` or `groupBy=feature` (and `aether cost report --group-by customer|feature`) reports cost and tokens per customer or feature. Combine with `apiKeyId` (`--key`) to split one key's spend. Requests sent without the header are reported together as `unattributed`.
- **Metrics.** Feature ids are a bounded set you choose, so each feature-attributed request increments `aether_gateway_feature_requests_total{feature}` and `aether_gateway_feature_cost_usd_total{feature}`. Customer ids can number in the thousands, so they are kept out of metrics: use the request log and the admin API for them.
- **Without the headers** a request behaves exactly as before.

- **MCP tool calls** that carry either header are written to the request log with it (tool calls are free, so they count requests, not cost).

### Per-customer monthly budgets

Cap what each end customer may spend through a key each UTC month, with a default for every customer and overrides for some:

```bash
curl -X PUT http://localhost:8080/admin/api-keys/$KEY_ID/customer-budgets \
  -H "Authorization: Bearer $AETHER_ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"default_monthly_usd": 25, "overrides": {"acme-corp": 500, "trial-user-7": 0}}'
# or: aether keys customer-budgets $KEY_ID --default 25 --customer acme-corp=500 --customer trial-user-7=0
```

- **Enforcement.** A request whose `X-Aether-Customer-Id` is at or over its budget is refused with `429 customer_budget_exceeded` before any provider is called (and before the cache), after the key's own quota; the key's quota reservation is released. Other customers on the same key are unaffected.
- **Atomic reservation.** Like the key's token budget, a chat request reserves its estimated cost (the pessimistic token estimate priced at the route's primary model) while it is in flight, so concurrent requests cannot jointly overrun a budget; the reservation is replaced by the actual cost when the request finishes. Unpriced models reserve $0 and still stop at the budget. Embeddings reserve nothing up front and are admitted while the customer is under budget; a batch is refused at `POST /v1/batches` once the customer is at its budget, and its cost is counted when the batch ends and is settled.
- **Who is limited.** Only requests that send `X-Aether-Customer-Id` on a key with customer budgets. Customers without an override use the default; with no default they are unlimited. Requests without the header are never limited by customer budgets.
- **Where spend lives.** Full mode keeps each customer's monthly spend in Redis (shared by every replica); lite mode keeps it in process memory and, with a data directory (`AETHER_LITE_DATA_DIR`), rebuilds each customer's month-to-date spend from the request log at startup; without one it starts at $0 after a restart. Budgets themselves are stored in Postgres or SQLite.
- `GET /admin/api-keys/{id}/customer-budgets` returns the stored budgets; `PUT` replaces them (`{"overrides": {}}` removes every budget). Use `GET /admin/usage?groupBy=customer&apiKeyId=...` to see what each customer has spent.

## Cost-aware tiered routing

A tiered route sends easy prompts to a cheaper model and the rest to a more capable one. Each tier is an ordinary route in `routing.yaml`, with its own provider chain, weights and failover, so any provider can be on either side (a small Llama on Groq or Ollama against a frontier model on OpenAI, Anthropic, Gemini, Vertex or Bedrock):

```yaml
routes:
  - alias: smart-cheap
    chain:
      - { provider: groq-main, model: llama-3.1-8b-instant }
      - { provider: ollama-local, model: llama3.2 }
  - alias: smart-strong
    chain:
      - { provider: openai-main, model: gpt-4.1 }
      - { provider: gemini-main, model: gemini-2.5-pro }
  - alias: smart
    strategy: tiered
    mode: shadow            # or active (the default)
    tiers:
      cheap: smart-cheap
      strong: smart-strong
    classifier:             # optional; these are the defaults
      type: heuristic
      maxPromptChars: 2000
      maxMessages: 6
```

Clients call `"model": "smart"`. The heuristic classifier picks the strong tier when the request offers or uses tools, contains a code fence (```` ``` ````), has more than `maxPromptChars` characters of message content in total, or has more than `maxMessages` messages; anything else goes to the cheap tier. If the classifier fails, the strong tier is used.

**Model-based classifier.** Instead of the heuristic, a small model can judge each request. Point `classifier.route` at any chain route (a small Gemini, Llama or Haiku model, for example) and give it a latency budget:

```yaml
    classifier:
      type: model
      route: smart-cheap    # any chain route in this file
      timeoutMs: 300        # optional; default 500
```

The gateway sends the classifier route the latest user message (up to 4,000 characters) with an instruction to answer `cheap` or `strong`, through the normal routing path, so that route's chain and failover apply. If the answer does not arrive within `timeoutMs`, the call fails, or the answer names neither tier, the request goes to the strong tier. The classifier call adds up to `timeoutMs` to each request on the route, including in shadow mode, where recording its choice is the point. When `X-Aether-Tier` forces a tier, the model is not called and `X-Aether-Tier-Classified` reports the forced tier. The call is the caller's: it is reserved against and reconciled to the calling key's quota and the request's customer budget like any request (if either rejects it, the model is not called and the strong tier serves), and it is written to the request log as its own row under the caller's key and attribution, with the classifier route as `route_alias`, its own provider, model, tokens and cost, and counted in the cost metrics.

- **Shadow mode** (`mode: shadow`) is for rollout: every request is served by the strong tier, exactly as before, and the classifier's choice is only recorded. Watch `X-Aether-Tier-Classified`, the request log and the metric below, then switch to `mode: active`.
- **Forcing a tier:** `X-Aether-Tier: cheap` or `X-Aether-Tier: strong` overrides the classifier, in either mode. Any other value is `400 invalid_request`. The header is ignored on a route that is not tiered.
- **Failover** happens inside the chosen tier, following that tier's chain. A request is never moved to the other tier because its tier failed.
- **Visibility:** the response carries `X-Aether-Tier` and `X-Aether-Tier-Classified`. The request log records the tiered alias as `route_alias` with `tier` and `tier_classified` (`GET /admin/requests`), and every decision increments `aether_gateway_tier_decisions_total{route, classified, tier, source}`, where `source` is `classifier`, `shadow` or `override`. Cost per tier comes from the existing cost metrics, which are tagged with the serving provider and model.
- **Estimated savings:** for a request the cheap tier served, the gateway prices the same token usage at the strong tier's first chain member and reports the difference as the estimated savings (never negative; `0` when the strong tier served the request, when the strong tier's model has no price, or for a cache hit). It appears as `X-Aether-Tier-Savings-USD` on non-streamed responses, as `aether.tier_savings_usd` in a streamed response's final chunk, in the request log's `tier_savings_usd` column, in `aether_gateway_tier_savings_usd_total{route}`, and in `GET /admin/costs`, which totals cost and savings per tiered route. At startup `GET /admin/costs` reads its totals back from the request log, so they survive a restart; they cover the rows the request log still holds (in lite mode the in-memory and SQLite logs keep only the most recent `aether.lite.request-log.capacity` rows, and the in-memory log starts empty). To estimate the effect on your own traffic before switching a route to `active`, run shadow mode; for a corpus-based estimate, `TieredRoutingSimulationExperimentTest` in `gateway-bench` (`./gradlew :gateway-bench:integrationTest --tests '*TieredRoutingSimulation*'`) writes `experiment-9-tiered-routing.md` to `gateway-bench/build/bench-results/`.
- Caching follows the tier that serves the request (its `cache:` block). The tiered route itself has no chain and no cache of its own.
- A tier must name a chain route defined in the same file; a tiered route cannot be a tier of another one. Both are checked when `routing.yaml` is loaded or reloaded.

Tiering applies to `/v1/chat/completions`, `/v1/messages` and `/v1/responses`, streamed or not.

## A/B traffic split between routes

An A/B route splits real traffic between two or more ordinary routes so a candidate model (or provider, or chain) can be compared with the current one before switching. Each arm is a chain route in `routing.yaml`, so any provider can be on any arm:

```yaml
routes:
  - alias: chat-v1
    chain:
      - { provider: openai, model: gpt-4o-mini }
  - alias: chat-v2
    chain:
      - { provider: gemini, model: gemini-2.0-flash }
  - alias: chat
    strategy: ab
    sticky: key            # key (default) or session
    arms:
      - { name: control,   route: chat-v1, weight: 90 }
      - { name: candidate, route: chat-v2, weight: 10 }
```

Clients call `"model": "chat"`.

- **Split:** each caller lands on an arm with probability proportional to its `weight`. A weight of `0` takes an arm out of rotation without removing it.
- **Stickiness:** assignment is a hash of the A/B alias and a sticky value, not a random draw, so a caller keeps its arm on every request and across gateway restarts. With `sticky: key` the sticky value is the API key (the client IP for anonymous traffic). With `sticky: session` it is `X-Aether-Session-Id`, falling back to the key when the header is absent. Changing the weights moves only the callers whose bucket crosses an arm boundary.
- **Visibility:** the response carries `X-Aether-AB-Arm`. The request log records the A/B alias as `route_alias` with the arm in `ab_arm` (`GET /admin/requests`), and every assignment increments `aether_gateway_ab_assignments_total{route, arm}`. Cost, latency and errors per arm come from the request log, and from the existing request metrics, which are tagged with the serving provider and model.
- Quota, PII redaction, caching (the arm's `cache:` block), failover and pricing all follow the arm that serves the request, exactly as if the client had called that route. A request is never moved to another arm because its arm failed.
- An arm must name a chain route defined in the same file (not a tiered or A/B route); arm names must be unique and the weights must add up to more than zero. These are checked when `routing.yaml` is loaded or reloaded.

A/B routing applies to `/v1/chat/completions`, `/v1/messages` and `/v1/responses`, streamed or not.

### A/B between prompt versions

An arm can also name a version (or alias) of a [prompt registry](#the-prompt-registry) prompt with `prompt:`. A request that sends `X-Aether-Prompt: <name>@<anything>` then renders that version of the named prompt instead of the one in its header, so two arms on the same route compare prompt versions on real traffic:

```yaml
  - alias: support
    strategy: ab
    sticky: session
    arms:
      - { name: control,   route: chat-v1, weight: 50, prompt: 3 }
      - { name: candidate, route: chat-v1, weight: 50, prompt: 4 }   # or an alias, e.g. prompt: candidate
```

The arm is chosen with the same sticky hash as the route, so a caller keeps both its route and its prompt version. `X-Aether-Prompt-Version` reports the version rendered and `X-Aether-AB-Arm` the arm. An arm without `prompt:` leaves the client's reference alone, and requests without `X-Aether-Prompt` are unaffected. Prompt arms apply to `/v1/chat/completions`, where `X-Aether-Prompt` is read.

### Shadow traffic

A chain route can mirror a share of its requests to a candidate route with a `shadow:` block. The client only ever gets the primary route's response; the candidate is called afterwards on a background thread, so it adds no latency to the client and its failures are never seen by the client:

```yaml
  - alias: chat
    chain:
      - { provider: openai, model: gpt-4o-mini }
    shadow:
      route: chat-v2           # a chain route in the same file; any provider
      percent: 10              # share of requests mirrored, 0-100
      daily_budget_usd: 5.00   # shadow spend per UTC day; 0 or absent mirrors nothing
      judge: judge-route       # optional: a chain route that scores the candidate's answer
```

- **Off by default.** A route without `shadow:` is never mirrored.
- **Sampling:** each request is mirrored with probability `percent`/100, so at 10% about one request in ten produces a shadow record.
- **What is mirrored:** the request as it was dispatched to the primary, so [PII redaction](#pii-redaction), payload limits and the route's optimisations already apply; the shadow call is never streamed.
- **Separate budget:** shadow calls are not reserved against the caller's key quota, not charged to their [customer budget](#per-customer-monthly-budgets) or spend-anomaly baseline, and not written to the request log, so they never show up as the caller's spend. They are priced from `cost-model.yaml` like any other call, counted in the request metrics under the key tag `shadow`, and charged to the route's own `daily_budget_usd`: once that day's shadow spend (candidate plus judge, summed from the shadow records) reaches it, no further shadow calls are made until midnight UTC and `aether_gateway_shadow_requests_total{outcome="skipped_budget"}` counts the skipped ones.
- **Shadow records:** each mirrored request stores the candidate's status, latency, tokens, cost and answer next to the primary's latency and answer (`GET /admin/experiments/shadow/{route}/records`). The primary's answer is stored only when no PII was redacted from the request, so a record never holds restored PII. Lite mode keeps them in the SQLite data file (in memory without a data directory), full mode in Postgres. Records older than `aether.shadow.retention-days` (default 30, see [configuration](configuration.md)) are deleted at startup and once a day, in every mode.
- **Judge scoring:** with `judge:`, a successful shadow call is followed by a call to the judge route, which sees the user's latest message, the primary answer and the candidate answer and replies with a score from 1 (candidate much worse) to 10 (much better), 5 meaning as good. The judge may be any provider. Its cost counts toward the shadow budget; an answer that is not a number from 1 to 10 leaves the record unscored. Streamed primary requests are mirrored but not judged, because the gateway does not keep a streamed answer.
- `route` and `judge` must name chain routes in the same file and `percent` must be between 0 and 100; both are checked when `routing.yaml` is loaded or reloaded.

Shadowing applies to `/v1/chat/completions`, `/v1/messages` and `/v1/responses`, streamed or not. On an A/B or tiered route, the `shadow:` block of the chain route that served the request applies.

### Comparing arms and shadows

`GET /admin/experiments` (and the console's **Experiments** screen) compares, per A/B arm, requests, error rate, average latency, total and average cost from the request log; and per shadowed route, mirrored calls, the candidate's error rate and average latency next to the primary's average latency, shadow spend and the judge's average score.

## Payload limits for long agent conversations

Agent conversations grow with every tool result and screenshot they carry back. Per API key, an operator can bound them on `POST /v1/chat/completions`, `POST /v1/messages` and `POST /v1/responses`, which share one pipeline (`PUT /admin/api-keys/{id}/payload-limits`). `POST /v1/embeddings` carries no conversation and is not covered:

```json
{"max_tool_result_bytes": 65536, "max_image_bytes": 2000000, "max_messages": 60, "action": "trim", "keep_recent_turns": 3}
```

| Field | Meaning |
|---|---|
| `max_tool_result_bytes` | Largest single tool result (`role: "tool"` message content, in UTF-8 bytes). Omit or `null` for no limit |
| `max_image_bytes` | Most decoded bytes of inline images (base64 `image_url` data URLs) across the whole request. Images given by URL and PDF documents do not count. Omit or `null` for no limit |
| `max_messages` | Most messages one request may carry. May be above 100, up to the gateway-wide hard ceiling `aether.payload-limits.hard-max-messages` (default 1000). Omit or `null` for the standard ceiling of 100 |
| `action` | `reject` (default) or `trim` |
| `keep_recent_turns` | In `trim` mode, how many of the most recent user turns keep their tool results and images intact (default `0`: trim them all) |

In `reject` mode a request over any limit is refused with `413` before any quota is reserved: `title` is `tool_result_too_large`, `images_too_large` or `too_many_messages`. In `trim` mode every tool result older than the last `keep_recent_turns` user turns is replaced with `[trimmed by gateway: N bytes]` (only when that is shorter than the original) and, when the key sets `max_image_bytes`, every inline image in those older messages is removed and `[image trimmed by gateway: N bytes]` is appended to the message text, the request goes on, and the response carries `X-Aether-Trimmed-Bytes`; the total is also counted in `aether_gateway_payload_trimmed_bytes_total`. A limit still broken after trimming (a recent tool result that is too large, recent images over `max_image_bytes`, or too many messages) is refused with `413` as in reject mode. Trimming happens before the cache is consulted, so the cache key is computed on the trimmed request (see [cache correctness](design/cache-correctness.md#payload-trimming-and-the-cache-key)).

Limits a key has no stored value for come from the gateway-wide default, which also applies to anonymous traffic:

```yaml
aether:
  payload-limits:
    default:
      max-tool-result-bytes: 262144
      max-image-bytes: 5000000
      max-messages: 100
      action: reject       # or trim
      keep-recent-turns: 0
```

(or `AETHER_PAYLOAD_LIMITS_DEFAULT_MAX_TOOL_RESULT_BYTES` and so on). With nothing configured there are no per-key limits. A key or default with no `max_messages` (and anonymous traffic) is held to 100 messages. No key goes above `aether.payload-limits.hard-max-messages` (default `1000`), whatever is stored for it. A request over its message ceiling gets `413` `too_many_messages`. Lite mode keeps per-key payload limits in memory, as it does session caps, so set them again after a restart or use the gateway-wide default.

## Per-key IP allowlists

A key can be limited to the networks it was issued for, so a leaked key is useless anywhere else (`PUT /admin/api-keys/{id}/ip-allowlist`, or `aether keys allowlist <id> --ip 10.0.0.0/8 --ip 203.0.113.9`):

```json
{"allowed_ips": ["10.0.0.0/8", "2001:db8::/32", "203.0.113.9"]}
```

Entries are single IPv4 or IPv6 addresses or CIDR blocks; host names are rejected with 400. An empty list (or `aether keys allowlist <id> --clear`) removes the restriction, and a key with no list may be used from any address.

The check runs right after the key is looked up, before policies, quota and any provider call. A request from any other address is refused with `403` and `title` `ip_not_allowed` (on the MCP gateway, a JSON-RPC error with code `-32003`). It applies to every endpoint that takes an API key: `/v1/chat/completions`, `/v1/messages`, `/v1/responses`, `/v1/embeddings`, the batch and file endpoints,, `/v1/messages/count_tokens` and `/mcp/{server}`. Every provider is treated the same, since the check happens before routing.

Each refusal is counted in `aether_gateway_key_refusals_total{reason="ip_not_allowed"}` and written to the request log against the key, with status `IP_NOT_ALLOWED` and error code `ip_not_allowed`, so repeated attempts from a leaked key show up in `GET /admin/requests` and on dashboards.

**Client address.** By default the gateway uses the address of the connection itself and ignores `X-Forwarded-For` and `Forwarded`, which the caller controls. Behind a load balancer or reverse proxy, list the proxies in `aether.security.trusted-proxies` (`AETHER_SECURITY_TRUSTED_PROXIES`, comma-separated addresses or CIDR blocks). Only a connection from a trusted proxy has its forwarding header believed, and the client is the rightmost hop in it that is not itself a trusted proxy, so a value the caller prepends is ignored. The standard RFC 7239 `Forwarded` header (`Forwarded: for=203.0.113.9;proto=https, for="[2001:db8::1]:4711"`) is read the same way, using each element's `for=` node with quotes, ports and IPv6 brackets removed; when a proxy sends both headers, `Forwarded` wins. The same client address is used for the anonymous per-IP limit.

Allowlists are stored in Postgres in full mode and in the SQLite file in lite mode when `AETHER_LITE_DATA_DIR` is set (in memory otherwise). In the [admin console](/docs/getting-started/#the-admin-console), the **Protection** button on a key edits its allowlist and spend anomaly settings.

## Spend anomaly alerts

A budget catches runaway spend only when it is used up. Spend anomaly detection notices a spike as it happens: watch a key, and when its spend over the last few minutes jumps well above its normal rate the gateway fires an alert, and can pause the key.

```bash
curl -X PUT "$GATEWAY/admin/api-keys/$KEY_ID/spend-anomaly" -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"anomaly_action": "block", "multiplier": 5, "min_spend_usd": 2.00}'
# or: aether keys anomaly <id> --action block --multiplier 5 --min-spend-usd 2.00
```

| Field | Default | Meaning |
|---|---|---|
| `anomaly_action` | *(required)* | `alert` sends a notification only; `block` also pauses the key |
| `multiplier` | `5` | How many times the baseline the window spend must exceed; must be greater than 1 |
| `min_spend_usd` | `1.00` | Floor: window spend below this never alerts, so a quiet key's first few requests do not page anyone |

**Detection.** Every priced request's cost (chat, Messages, Responses, embeddings and batch results, from every provider alike) is added to the key's spend history. A watched key is anomalous when its spend over the detection window (`aether.spend-anomaly.window`, default 5 minutes) is at least `min_spend_usd` **and** more than `multiplier` times its baseline: the spend over the preceding baseline period (`aether.spend-anomaly.baseline`, default 24 hours, read in whole five-minute buckets ending before the window) scaled to one window. A key with no history has a baseline of zero, so the floor alone decides. Each key alerts at most once per window. In full mode the spend history is kept in Redis (ten-second buckets for the window and five-minute buckets for the baseline, expiring when no longer needed), so every replica shares one baseline and it survives restarts; in lite mode it is kept in memory and starts empty after a restart. Settings and pause state are stored in Postgres, or in SQLite in lite mode with `AETHER_LITE_DATA_DIR` set, so a pause applies on every replica.

**Alert.** The alert goes to the same webhooks as [budget alerts](#budget-forecasts-and-alerts) (`aether.budget-alerts.webhook-urls` and `slack-webhook-urls`, with the same retries), and is counted in `aether_gateway_spend_anomalies_total{action}`. The generic JSON payload:

```json
{"event": "aether.spend.anomaly", "key_id": "6a2f...", "anomaly_action": "block",
 "window_spend_usd": 12.50, "baseline_spend_usd": 0.40, "multiplier": 5,
 "window_seconds": 300, "detected_at": "2026-12-01T10:00:00Z"}
```

**Block.** In `block` mode the request that tipped the key over still completes, and every later request with that key is refused with `429` and `title` `key_paused_anomaly` before quota or any provider call, on every endpoint that takes an API key. Refusals are counted in `aether_gateway_key_refusals_total{reason="key_paused_anomaly"}` and request-logged with status `KEY_PAUSED_ANOMALY`. The key stays paused until an operator unpauses it (`POST /admin/api-keys/{id}/spend-anomaly/unpause`, `aether keys anomaly <id> --unpause`, or the console); spend from before the unpause is not counted again.

`GET /admin/api-keys/{id}/spend-anomaly` returns the settings plus `paused`, `paused_at`, `resumed_at`, `alert_count` and `last_alert_at`; `DELETE` stops watching the key. A key with no settings is not watched.

## Cost optimisations: output caps and prompt cleanup

A route can opt in to request rewrites that cut cost without changing what the request means. Every step is off by default; with no `optimise:` block a request is forwarded exactly as before.

```yaml
routes:
  - alias: chat
    chain:
      - { provider: openai-main, model: gpt-5-mini }
    optimise:
      output_cap: 1024            # max_tokens applied when the client sent none
      whitespace: true            # collapse whitespace runs in prose
      dedupe_system: true         # drop exact duplicate system messages
      compact_tool_schemas: 4096  # strip schema descriptions/examples from tools larger than 4096 bytes (true = 2048)
```

| Step | What it does | What it never touches |
|---|---|---|
| `output_cap` | Sets `max_tokens` when the request has none | A client-set `max_tokens`, even a higher one |
| `whitespace` | In system, user and assistant text, collapses runs of spaces and tabs to one, drops trailing spaces and keeps at most one blank line in a row | Anything inside a ```` ``` ```` code fence (an unclosed fence protects the rest of the message), each line's leading indentation, tool results (`role: "tool"`) and tool-call arguments |
| `dedupe_system` | Drops a system message identical to an earlier one, keeping the first | User and assistant messages, and system messages that differ in any way |
| `compact_tool_schemas` | For a tool definition above the threshold, removes `description` and `examples` from every node of its `parameters` schema | The tool's name, its own description, `strict`, and every structural keyword (`type`, `required`, `enum`, `anyOf`, ...), so tool calls validate the same; a parameter named `description` is kept |

An unknown key in the block fails routing.yaml validation, so a typo is not silently ignored. The steps run in the order above, after PII screening and payload limits and before the cache key is computed, so cached responses are keyed on the optimised request. Each step that changed the request is listed in the `X-Aether-Optimisations` response header and counted in `aether_gateway_optimisations_applied_total`, with an estimate of the prompt tokens it saved in `aether_gateway_optimisation_tokens_saved_total`. The rewrites are provider-neutral: they happen before the request reaches any adapter, so every provider sees the same optimised request. They apply to `POST /v1/chat/completions`, streamed or not, on chain routes (a tiered or A/B route uses the `optimise:` block of the route it picked).

## Controlling the cache per request

- `X-Aether-No-Cache: true` - bypass the cache entirely for this one request: it is never answered from the cache, and its response is not written back either. The header's presence is what counts, whatever its value.
- `X-Aether-Cache-Threshold: 0.97` - require a *stricter* similarity for a semantic hit on this one request, without touching `routing.yaml`. The value must be between the route's configured threshold (its `cache.threshold`, else the global `AETHER_CACHE_DEFAULT_THRESHOLD`, default `0.94`) and `1.0`; anything looser, or not a number, is rejected with `400 invalid_request`. Clients can never loosen matching, because anonymous callers share one cache namespace.

Whether a route caches at all, and whether it matches semantically or only exactly, is per-route configuration: `cache.semantic: false` in `routing.yaml` makes a route exact-only (identical requests only, no embeddings). See [Routing policy](./design/routing-policy.md).

### Caching a stable template with variable slots

When many requests share one long template and differ only in a few values, the cache keys on the template and the values instead of the full rendered text:

- A request with `X-Aether-Prompt` is cached on the prompt's id, its exact version and its `variables`. The same version with the same values (whitespace-normalised) is an exact hit. Publishing a new version is always a miss, so answers cached under the old version are never served.
- A route with `cache.template: true` in `routing.yaml` treats its system prompt as the template: the key is a hash of the normalised system prompt plus the other turns, and any edit to the system prompt is a miss.
- Semantic matching for these requests embeds only the variable part (the values, or the non-system turns). The template and version, and which value went into which variable, must match exactly for a semantic hit.
- If PII screening finds anything in the request, it is cached on its full redacted text instead.

This works the same for every provider. See [Semantic cache correctness](./design/cache-correctness.md#template-aware-keys-issue-112).

## Verified semantic cache

A semantic match only says two questions are close. "What is the capital of Austria?" and "What is the capital of Australia?" can score above the threshold and still need different answers. A route can name a judge route that must confirm each semantic near-match before it is served:

```yaml
routes:
  - alias: judge
    chain:
      - provider: openai
        model: gpt-4o-mini
  - alias: support
    chain:
      - provider: anthropic
        model: claude-sonnet-4-5
    cache:
      enabled: true
      verify:
        route: judge       # a chain route in the same file
        timeoutMs: 2000    # optional, default 2000
```

- **Only semantic near-matches are judged.** Exact hits are served as before, and a miss goes to the provider as before. `verify` on a route with `semantic: false` fails routing.yaml validation.
- **The judge is asked one question:** the request's latest user message and the cached answer, with an instruction to reply `yes` if the answer correctly answers the new question and `no` otherwise (at most 3 output tokens, temperature 0). The cached answer is served only on a plain `yes`; the response says `X-Aether-Cache: SEMANTIC_VERIFIED_HIT`.
- **It fails closed.** A `no`, any other reply, a judge error or no answer within `timeoutMs` treats the near-match as a miss: the provider answers, the response says `X-Aether-Cache: SEMANTIC_REJECTED`, and the provider's answer is stored in the cache. An unverified entry is never served.
- **The judge's call is the caller's**, like the [tier classifier's](#cost-aware-tiered-routing): it goes through normal routing (any provider), is reserved against and reconciled to the caller's key quota and customer budget, and counts towards the key's spend-anomaly window. If the key's quota or budget refuses it, the call is not made and the near-match is not served.
- **Visibility.** The judge's call is a separate request-log entry on the judge route whose `linkedRequestId` (`GET /admin/requests`) is the id of the request it judged; that request's own entry has `cache_outcome` `SEMANTIC_VERIFIED_HIT` or `SEMANTIC_REJECTED`. The response carries `X-Aether-Cache-Verify-Ms` and `X-Aether-Cache-Verify-Cost-USD`, and every verdict increments `aether_gateway_cache_verifications_total{route, outcome}` (`confirmed`, `rejected`, `timeout`, `error`) and is timed in `aether_gateway_cache_verification_duration`.
- **Receipts** include the judge in `cost_usd`. A verified hit's `cost_saved_usd` is what the cache saved minus the judge's cost; a rejected near-match is a `miss` whose `cost_saved_usd` is reduced by the judge's cost (it can be negative), so receipt totals never overstate what verification saved.

On a timeout the judge's call is abandoned but may still finish at its provider; when it does, it is logged and charged like any other judge call. Every provider behaves the same: the judge route may use any provider the gateway supports.

## The prompt registry

Create and version a named prompt via the [admin API](#admin-api), then reference it from a request instead of inlining the prompt text:

```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "X-Aether-Prompt: support-reply@production" \
  -d '{"model": "mock", "messages": [], "variables": {"customer_name": "Alex"}}'
```

`support-reply@production` resolves the `production` alias of the `support-reply` prompt to whichever version it currently points at - repointing that alias via the admin API takes effect on the *very next* request, no gateway restart. The response carries `X-Aether-Prompt-Version` confirming which version actually served it.

### Evaluating a prompt version before promoting it

Store a golden test set per prompt, run it against any version, and optionally block promotion until the version passes.

```bash
# 1. The test set: each case gives the template variables and one expected property of the reply.
curl -X PUT http://localhost:8080/admin/prompts/support-reply/evaluation \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H "Content-Type: application/json" \
  -d '{"gate_required": true, "cases": [
        {"name": "greets by name", "variables": {"customer_name": "Alex"}, "expect": {"type": "contains", "value": "Alex"}},
        {"name": "has a ticket id", "variables": {"customer_name": "Sam"}, "expect": {"type": "regex", "value": "#\\d{4,}"}}
      ]}'

# 2. Run it against version 3 through a route of your choice.
curl -X POST http://localhost:8080/admin/prompts/support-reply/versions/3/evaluate \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H "Content-Type: application/json" \
  -d '{"model": "fast", "min_score": 1.0, "judge_model": "grader"}'

# or from the CLI; exits 1 when the run fails, so it can gate a deploy script
aether eval run support-reply 3 --model fast --judge-model grader
```

- **Expectation types:**
  - `exact` (the whole reply equals `value`), `contains` (the reply includes `value`) and `regex` (`value` is found anywhere in the reply, Java regex syntax).
  - `json_schema`: `value` is a JSON Schema (as a string); the reply must be JSON, optionally inside a Markdown code fence, that satisfies it. The keywords checked are `type` (one or a list), `properties`, `required`, `additionalProperties: false`, `items` and `enum`; other keywords are ignored. A failure names the first violation with its path, for example `$.status: not one of the allowed values`.
  - `judge`: `value` is a rubric in plain language ("Apologises and offers a refund"). A judge model reads the rubric and the reply and answers PASS or FAIL with a one-sentence reason; a FAIL fails the case with `judge: <reason>`. The judge is any route alias, so any provider can grade: set `AETHER_EVALUATION_JUDGE_MODEL` for a default, or pass `judge_model` on a run. The judge call goes through the gateway like the case itself (same evaluation key, cache bypassed, `temperature` 0), and its cost and latency are added to the case's. A run over a set with judge cases and no judge model is rejected with 400.

  An invalid regex, an invalid schema, an empty rubric or an unknown type is rejected with 400 when the set is saved.
- **How cases run:** each case is sent to the gateway's own `/v1/chat/completions` with `X-Aether-Prompt: <name>@<version>` and the case's `variables`, so it goes through normal routing, failover, quotas, PII screening, cost accounting and the request log, with the cache bypassed. Set `AETHER_EVALUATION_API_KEY` to bill evaluation traffic to a dedicated API key (recommended); without it, cases are sent with no API key. Cases run one after another and the call returns when the last one finishes. The gateway reaches itself at `http://127.0.0.1:<server port>`; override that with `AETHER_EVALUATION_BASE_URL` if needed.
- **Result:** `201` with the stored run: `id`, `score` (the share of cases that passed), `min_score` (default `1.0`), `passed` (`score >= min_score`) and, per case, `passed`, `output`, `failure` (why it failed, including gateway errors such as `gateway returned 400: prompt_variable_validation_failed: ...`), `latency_ms`, `cost_usd` (left out when the model is not priced in `cost-model.yaml`), `input_tokens` and `output_tokens`. `404` for an unknown prompt version, `409 evaluation_cases_missing` when the prompt has no cases, `400` without a `model`.
- **Reviewing results:** the operator console's **Prompts** screen lists each version's runs and shows a run's failing cases side by side (case, expectation, actual output, reason, cost, latency); `aether eval show <run-id>` prints the same in a terminal.
- **Promotion gate:** with `"gate_required": true`, `PUT /admin/prompts/{name}/aliases/{alias}` only accepts a version whose *latest* run passed; otherwise it answers `409 evaluation_gate_failed` and the alias stays where it was. This applies to every alias and to rollbacks too: re-run the evaluation for the old version, or save the set with `"gate_required": false`, to roll back to a version that has no passing run.

## Admin API

Every `/admin/**` endpoint requires `X-Aether-Admin-Key: <key>` (fail-closed - a blank or missing configured key rejects every admin request). The key is set via `AETHER_ADMIN_API_KEY`; the operator console (`console/`) is the friendlier way to reach all of these.

| Endpoint | Purpose |
|---|---|
| `POST /admin/api-keys` · `GET /admin/api-keys` · `PATCH /admin/api-keys/{id}` · `DELETE /admin/api-keys/{id}` | Create, list, update, revoke API keys. Create and update take `name` (create only), `tags`, `rps_limit`, `concurrency_limit`, `monthly_token_budget`, `max_reasoning_budget_tokens` and (update only) `enabled`; a negative `max_reasoning_budget_tokens` is rejected with 400 |
| `GET /admin/api-keys/{id}/pii-policy` · `PUT /admin/api-keys/{id}/pii-policy` | Read or set a key's PII redaction policy (see below) |
| `POST /admin/prompts` · `POST /admin/prompts/{name}/versions` · `PUT /admin/prompts/{name}/aliases/{alias}` | Create a prompt, add a version, repoint an alias (409 `evaluation_gate_failed` when the prompt's evaluation gate is on and the version has no passing run) |
| `PUT /admin/prompts/{name}/evaluation` · `GET /admin/prompts/{name}/evaluation` | Save or read a prompt's evaluation cases and promotion gate (see [evaluating a prompt version](#evaluating-a-prompt-version-before-promoting-it)) |
| `POST /admin/prompts/{name}/versions/{v}/evaluate` · `GET /admin/prompts/{name}/versions/{v}/evaluations` · `GET /admin/evaluations/{id}` | Run the cases against a version; list that version's runs, newest first; fetch one run with every case's output, verdict, cost and latency |
| `GET /admin/routes` · `POST /admin/routes/reload` | Inspect the live routing policy; hot-reload `routing.yaml` |
| `POST /admin/cost-model/reload` | Hot-reload `cost-model.yaml` (an invalid file is rejected with 400 and the old prices stay in force) |
| `GET /admin/policies` · `POST /admin/policies/reload` · `GET /admin/policies/test?keyTags=&routeAlias=&temperature=&maxTokens=&topP=&providers=&models=` | List the rules in force; hot-reload `policies.yaml` (an invalid file is rejected with 400 and the old rules stay in force); evaluate a sample request against the rules in force (see [policy rules](#policy-rules)) |
| `GET /admin/providers/health` · `GET /admin/providers/{name}/breaker` | Provider health and circuit breaker state |
| `GET /admin/cache/stats` · `DELETE /admin/cache` | Cache hit-rate stats; invalidate the whole cache |
| `GET /admin/experiments` · `GET /admin/experiments/shadow/{route}/records?limit=50` | Per-arm requests, error rate, latency and cost of every A/B route, and per-route totals of shadow traffic (mirrored calls, candidate error rate and latency, primary latency, spend, average judge score); a shadowed route's most recent shadow records, newest first (`limit` 1-200, otherwise 400). See [shadow traffic](#shadow-traffic) |
| `GET /admin/costs` | Tiered routes' cost and estimated savings against always using the strong tier, over the request log plus requests since startup: totals and a per-route breakdown under `tiering`; per-key [receipt](#per-key-savings-totals) totals under `keys` |
| `GET /admin/usage` | Aggregated token/cost usage: `from`, `to`, `groupBy` (`key`, `provider`, `model`, `route`, `customer`, `feature`), optional `apiKeyId` to limit it to one key |
| `GET /admin/keys/{id}/forecast` · `GET /admin/budget/forecast` | Month-end token and spend forecast for one key, or every enabled key |
| `GET /admin/requests?limit=100&before=&beforeId=` | Request log explorer (provider, cache outcome, cost, latency per request), newest first, ordered by `createdAt` then `id`. Pass the `createdAt` and `id` of the last entry of a page as `before` (ISO instant) and `beforeId` to get the entries older than it; the two must be given together, otherwise 400 |
| `GET /admin/api-keys/{id}/sessions?limit=50` | A key's agent sessions, most recently active first: turns, input/output/total tokens, cost, start, last activity and duration |
| `GET /admin/api-keys/{id}/sessions/{sessionId}` | One session's timeline: every request in order with model, provider, status, tokens, cost, the tool call names it carried and the tool-result screening rules that fired (`toolResultFlags`) (404 for an unknown session) |
| `GET /admin/api-keys/{id}/session-limits` · `PUT /admin/api-keys/{id}/session-limits` | Read or replace a key's session caps (negative values are rejected with 400, an unknown key with 404) |
| `GET /admin/api-keys/{id}/payload-limits` · `PUT /admin/api-keys/{id}/payload-limits` | Read or replace a key's payload limits (see [payload limits](#payload-limits-for-long-agent-conversations)); a negative limit or unknown `action` is rejected with 400, an unknown key with 404, and `GET` on a key with no stored limits returns 404 |
| `GET` · `PUT` · `DELETE /admin/api-keys/{id}/spend-anomaly` · `POST /admin/api-keys/{id}/spend-anomaly/unpause` | Read, set or remove a key's [spend anomaly](#spend-anomaly-alerts) settings, `{"anomaly_action": "block", "multiplier": 5, "min_spend_usd": 1.00}`, and unpause a key paused in block mode; an invalid action or a multiplier not above 1 is rejected with 400, an unknown or unwatched key with 404 |
| `GET /admin/api-keys/{id}/customer-budgets` · `PUT /admin/api-keys/{id}/customer-budgets` | Read or replace a key's monthly dollar budgets per end customer, `{"default_monthly_usd": 25, "overrides": {"acme-corp": 500}}` (see [per-customer monthly budgets](#per-customer-monthly-budgets)); a negative amount or invalid customer id is rejected with 400, an unknown key with 404 |
| `GET /admin/api-keys/{id}/ip-allowlist` · `PUT /admin/api-keys/{id}/ip-allowlist` | Read or replace a key's IP allowlist, `{"allowed_ips": ["10.0.0.0/8"]}` (see [per-key IP allowlists](#per-key-ip-allowlists)); an entry that is not an address or CIDR block is rejected with 400, an unknown key with 404, and an empty list allows every address |
| `POST /admin/mcp/servers` · `GET /admin/mcp/servers` · `GET /admin/mcp/servers/{name}` · `DELETE /admin/mcp/servers/{name}` | Register, list, read and remove remote MCP servers: `name`, `url` (SSRF-checked, 400 if it resolves to a private address) and optional `credential_env` (see MCP gateway below) |
| `GET /admin/api-keys/{id}/mcp-access` · `PUT /admin/api-keys/{id}/mcp-access` | Read or replace a key's MCP grants and tool-call rate limit: `{"servers": {"github": ["get_issue"], "docs": ["*"]}, "tool_calls_per_minute": 60}` (omit or `null` for no limit) |
| `GET /admin/mcp/tool-calls?limit=50` | Most recent MCP tool calls, newest first (at most 500) |
| `GET /admin/api-keys/{id}/provider-credentials` · `PUT /admin/api-keys/{id}/provider-credentials` | Read or replace a key's "bring your own provider key" mapping: `{"providers": {"openai-main": "team-a-openai"}}` maps a `routing.yaml` provider to a stored credential name (400 if no such credential, 404 for an unknown key). `{"providers": {}}` clears it. Names only; no secret is accepted or returned. See [stored provider credentials](#stored-provider-credentials) |
| `POST /admin/provider-credentials` · `GET /admin/provider-credentials` · `PUT /admin/provider-credentials/{name}` · `DELETE /admin/provider-credentials/{name}` · `POST /admin/provider-credentials/re-encrypt` | Create (`{"name", "secret"}`, 201, 409 if the name exists), list, rotate (`{"secret"}`) and delete encrypted provider credentials, and re-encrypt every row under the current master key. Responses carry `name`, `keyId`, `createdAt` and `updatedAt` only; the secret is never returned. 503 when no master key is configured. See [stored provider credentials](#stored-provider-credentials) |

## Stored provider credentials

Provider API keys can live in the gateway's database instead of environment variables, so adding or rotating one needs no redeploy. Set `AETHER_CREDENTIALS_MASTER_KEY` (see [configuration](/docs/configuration/#provider-credentials)), store a key, and reference it from `routing.yaml` with `credentialsRef` in place of `apiKeyEnvVar`:

```bash
curl -X POST localhost:8080/admin/provider-credentials -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"name": "team-a-openai", "secret": "sk-..."}'
```

```yaml
providers:
  openai-team-a:
    type: openai
    credentialsRef: team-a-openai
```

- **Encryption**: AES-256-GCM with a random 96-bit nonce per write. The row stores the master key id, nonce and ciphertext only, and the credential name is bound in as associated data, so a ciphertext copied onto another row does not decrypt. Postgres (full mode) and SQLite (lite mode with `AETHER_LITE_DATA_DIR`) hold no plaintext; lite mode without a data directory keeps the ciphertext in memory.
- **Rotation**: `PUT /admin/provider-credentials/{name}` takes effect on the next request with no restart. The key is decrypted in memory when the upstream call is built and is never logged or returned. Decrypted keys are cached in memory for `AETHER_CREDENTIALS_CACHE_TTL` (30 s by default) so the database is not read on every call; a rotate or delete drops the entry at once on the instance that served it, and other replicas pick the change up within the TTL.
- **Providers**: every provider that authenticates with one API key can use `credentialsRef`: `openai`, `openai-compatible`, the OpenAI-compatible presets, `anthropic`, `gemini` and `ollama`. `bedrock`, `bedrock-converse` and `vertex` use [cloud credentials](#cloud-credentials-for-bedrock-and-vertex) and refuse `credentialsRef` at load, as does a provider that sets both `credentialsRef` and `apiKeyEnvVar`. A call through a provider whose referenced credential does not exist fails over like any other provider error.
- **Master-key rotation**: set the new key as `AETHER_CREDENTIALS_MASTER_KEY` with a new `AETHER_CREDENTIALS_MASTER_KEY_ID`, list the old one in `AETHER_CREDENTIALS_RETIRED_MASTER_KEYS` as `id:base64`, restart, then call `POST /admin/provider-credentials/re-encrypt`. Once it reports the rows moved, drop the retired key.
- **Master-key source**: `AETHER_CREDENTIALS_MASTER_KEY_SOURCE` picks where the current master key comes from. `env` (default) reads `AETHER_CREDENTIALS_MASTER_KEY`; `file` reads `AETHER_CREDENTIALS_MASTER_KEY_FILE`, for a mounted Kubernetes/Docker secret or a file a Vault agent renders; `aws-kms` keeps only a KMS-wrapped key in config (`AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY`, `AETHER_CREDENTIALS_KMS_REGION`) and unwraps it with one signed `kms:Decrypt` call at startup, using the standard AWS credential chain. Retired keys are always given as `id:base64` in `AETHER_CREDENTIALS_RETIRED_MASTER_KEYS`. Other KMSs plug in behind the same `MasterKeySource` port.

```bash
# aws-kms: wrap a fresh master key once, keep only the CiphertextBlob
aws kms generate-data-key --key-id alias/aether --key-spec AES_256 \
  --query CiphertextBlob --output text   # -> AETHER_CREDENTIALS_KMS_WRAPPED_MASTER_KEY
```

### Bring your own provider key

An API key can call a provider with its own stored credential instead of the provider's. Store the team's key, then map the gateway API key to it per provider:

```bash
curl -X PUT localhost:8080/admin/api-keys/$KEY_ID/provider-credentials -H "X-Aether-Admin-Key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"providers": {"openai-main": "team-a-openai"}}'
```

- Requests authenticated with that key go to `openai-main` with `team-a-openai`; every other provider in the route's chain, and every other key, keep the provider's own credential. Anonymous requests never use a mapping.
- It applies to chat completions (`/v1/chat/completions`, `/v1/responses` and `/v1/messages`, streaming or not), embeddings, Anthropic `count_tokens` and batches (`/v1/files`, `/v1/batches` and result downloads) the key makes. A batch whose mapped credential is missing is refused with 400 rather than submitted on the provider's own key.
- Every provider that authenticates with one API key honours a mapping: `openai`, `openai-compatible`, the OpenAI-compatible presets, `anthropic`, `gemini` and `ollama`. `bedrock`, `bedrock-converse` and `vertex` use cloud credentials and ignore mappings.
- A mapping to a credential that was later deleted fails that provider's attempt (it fails over like any provider error) rather than quietly falling back to the gateway's own key.
- Mapping changes apply at once on the instance that took them and within `AETHER_CREDENTIALS_CACHE_TTL` elsewhere.

### Secrets in logs

The gateway's log configuration (`logback-spring.xml`) passes every log message and stack trace through a scrubber that replaces common key shapes with `[REDACTED]`: `sk-…` (OpenAI, Anthropic, OpenRouter), `AIza…` and `ya29.…` (Google), `AKIA…`/`ASIA…` (AWS access key ids), `gsk_…` (Groq), `xai-…`, this gateway's own `aeth_…` keys, `Bearer …` tokens and `api_key=`/`x-api-key:` values. It is a safety net: nothing in the gateway logs a key on purpose. It covers the default console log pattern; if you replace the logging configuration with your own (for example structured JSON logs), keep the `ScrubbedMessageConverter`/`ScrubbedThrowableConverter` conversion rules.

See ADR-020 and ADR-023 for the design.


## MCP gateway

Register a remote MCP server once and point MCP clients at `/mcp/{server}` with their Aether key as `Authorization: Bearer <key>`. The gateway implements the Streamable HTTP transport (MCP specification 2025-06-18): `POST` JSON-RPC messages and receive JSON or an SSE stream, `DELETE` to end a session; `GET` answers 405. `Mcp-Session-Id` and `MCP-Protocol-Version` pass through unchanged.

- **Credentials** are referenced by environment variable name (`credential_env`); the gateway reads the variable at call time and sends it upstream as a bearer token. The secret is never stored, and a missing variable fails the call with 502.
- **Access** is deny by default. A key sees a server only if it has a grant for it (otherwise 404), `tools/list` shows only granted tools, and a `tools/call` for any other tool is refused with JSON-RPC error `-32602` without reaching the server.
- **Internal servers**: URLs that resolve to private addresses are rejected at registration. List trusted internal hosts in `aether.mcp.allowed-internal-hosts` (comma-separated host names, case-insensitive) to register them anyway; every other host is still SSRF-checked.
- **Rate limits**: `tool_calls_per_minute` on a key's MCP access caps its `tools/call` requests per calendar minute, across all servers. A call over the limit gets HTTP 429, a `Retry-After` header and JSON-RPC error `-32029`, is never forwarded, and is audited as `rate_limited`. Other methods (`tools/list`, `initialize`) are not counted. In full mode the count is kept in Redis, so the limit is shared by every replica; in lite mode it is kept in memory.
- **Response size**: `tools/call` and `tools/list` responses are read whole, up to `aether.mcp.max-response-bytes` (default 10 MiB), before being relayed. A larger response is replaced by HTTP 502 with JSON-RPC error `-32603` and audited as `response_too_large`. Progress events on an SSE tool-call stream therefore reach the client together with the result. Other methods stream through unchanged.
- **PII screening** (opt-in): with `aether.mcp.pii-screening=true`, each key's [PII policy](#pii-redaction) is applied to tool calls. In `redact` and `mask` modes, personal data in string values of the tool arguments is replaced with placeholders such as `[EMAIL_1]` before the call reaches the MCP server, and personal data in the tool result is replaced the same way before it reaches the client (placeholders are not restored). In `block` mode, a call whose arguments contain personal data is refused with JSON-RPC error `-32602` and a result containing personal data is replaced by JSON-RPC error `-32603`; both are audited as `pii_blocked`. Detections count in `aether_gateway_pii_detections_total`.
- **Console**: the MCP tab registers and removes servers, edits each key's grants and rate limit, and shows the recent tool-call audit.
- **Audit**: every `tools/call` is recorded with key, server, tool, a SHA-256 of its arguments, duration and outcome (`ok`, `tool_error`, `denied`, `upstream_error`, `rate_limited`, `response_too_large`, `pii_blocked`), readable at `GET /admin/mcp/tool-calls`. Calls sent with `X-Aether-Session-Id` also appear in that session's timeline. Metrics: `aether_gateway_mcp_tool_calls_total` and `aether_gateway_mcp_tool_call_duration`, tagged by server, tool and outcome.

See ADR-014 for the transport and security model.
## PII redaction

Each API key can strip personal data and secrets from requests before they reach any provider ([ADR-012](adr/012-reversible-pii-redaction.md)). Detected categories: `EMAIL`, `PHONE`, `CREDIT_CARD` (Luhn-checked), `IBAN` (mod-97-checked), `SSN`, `IP_ADDRESS` (IPv4 and IPv6) and `SECRET` (AWS access keys, GitHub tokens, OpenAI- and Anthropic-style keys, private key blocks, JWTs).

```bash
curl -X PUT localhost:8080/admin/api-keys/$KEY_ID/pii-policy \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" -H 'Content-Type: application/json' \
  -d '{"mode": "redact", "categories": ["EMAIL", "SECRET"]}'
```

| Mode | What the provider sees | What the client gets |
|---|---|---|
| `off` (default) | The request as sent | The provider's reply |
| `redact` | `[EMAIL_1]`, `[SECRET_1]`, ... | The reply with every placeholder swapped back for the original, streaming included |
| `mask` | Placeholders | The reply with placeholders left in place |
| `block` | Nothing | `400 pii_detected`, naming the categories found, never the values |

Omit `categories` to act on every category. Each distinct value gets one placeholder per request, reused across messages. The mapping exists only in memory for the life of the request. Chat messages of every role (tool-call arguments included) and embeddings inputs are scanned. Images and documents are not scanned: they reach the provider as sent. Cached responses are stored in placeholder form, so a cache hit never returns another caller's values ([cache correctness](design/cache-correctness.md#pii-redaction-and-the-cache)). `aether_gateway_pii_detections_total{category,action}` counts detections; values are never logged or exported.

## Tool-result screening (prompt injection)

Agents feed tool output (web pages, files, API responses) back to the model, and injected instructions in that content are a major risk. On `POST /v1/chat/completions` (and `/v1/messages` and `/v1/responses`, which are translated into the same pipeline, so Anthropic `tool_result` blocks and Responses `function_call_output` items are covered), the gateway can screen every `role: "tool"` message of a keyed request before it reaches any provider. Other roles are not screened; anonymous requests are not screened.

| Mode | Effect when a tool result looks like an injection |
|---|---|
| `off` (default) | Nothing is checked |
| `flag` | The request goes on unchanged; the response carries `X-Aether-Tool-Result-Flagged: <rules>` (comma-separated, e.g. `hidden_unicode,ignore_instructions`) |
| `strip` | The request goes on with each suspicious tool result neutralised: hidden Unicode is removed, chat-template tokens are replaced with `[removed control token]`, and the text is wrapped in `<untrusted_tool_output>` tags behind a note telling the model to treat it as data. The response carries `X-Aether-Tool-Result-Stripped: <rules>`. Clean tool results are forwarded untouched |
| `block` | `400 tool_result_rejected`, naming the rules that fired, never the content. No provider is called, the quota reservation is released, and the request log records status `TOOL_RESULT_BLOCKED` |

```yaml
aether:
  tool-screening:
    default-mode: flag          # every key (AETHER_TOOL_SCREENING_DEFAULT_MODE)
    keys:
      6a2f4c1e-...-000000000031: block   # one key's override
```

The default detector is rule-based. Rules: `ignore_instructions` (an imperative such as "ignore/disregard all previous instructions"), `role_override` ("you are now ..."), `new_instructions` ("new instructions:"), `reveal_system_prompt` ("reveal the system prompt"), `chat_template_token` (`<|im_start|>`, `[INST]`, `<<SYS>>` and similar) and `hidden_unicode` (zero-width spaces, bidirectional overrides, Unicode tag characters; the zero-width joiner used by emoji is allowed). Phrases must read as an instruction to the model, so code identifiers and documentation that merely mention "instructions" or "system prompt" pass. `aether_gateway_tool_result_injection_total{rule,action}` counts detections.

**Optional classifier.** Set `aether.tool-screening.classifier.model` to a route alias and tool results the rules find clean are also judged by that model, served by whichever provider the route points at (OpenAI-compatible, Anthropic, Gemini, Vertex, Bedrock, Bedrock Converse or Ollama) through the normal routing chain. The classifier call belongs to the caller: it is reserved against and reconciled to their key's quota, admitted against and charged to their customer budget, counted in the key's spend-anomaly window and the cost metrics, and written to the request log as its own row under their key and attribution, with the classifier route as `route_alias`. If the quota or the customer budget rejects it, the classifier is not called and the fail mode applies. A positive verdict is reported as rule `classifier`. Each call has a latency budget (`aether.tool-screening.classifier.timeout`, default `2s`). When the call overruns the budget or fails, `fail-mode: open` (the default) lets the text pass, and `fail-mode: closed` reports rule `classifier_unavailable`, so the key's mode (flag, strip or block) applies. `aether_gateway_tool_result_classifier_total{outcome}` counts each consultation as `injection`, `clean`, `fail_open` or `fail_closed`.

```yaml
aether:
  tool-screening:
    default-mode: block
    classifier:
      model: injection-judge    # a route alias from routing.yml
      timeout: 1500ms
      fail-mode: open           # or closed
```

**Logging.** The request log, and so the [session timeline](#agent-sessions-and-runaway-guards), records the rule names that fired as `toolResultFlags` for flagged, stripped and blocked requests. The tool output itself is never logged.

Where it runs: after prompt resolution, tier routing, [payload limits](#payload-limits-for-long-agent-conversations) (so a trimmed tool result is screened in its trimmed form), the attachment size cap and the quota reservation, and before [PII redaction](#pii-redaction), so the detector sees the text the client sent rather than PII placeholders. A blocked request never reaches the cache or a provider.

The per-key mode comes from configuration (`aether.tool-screening.keys`); it is not yet editable through the admin API.

## Canary tokens (system prompt leakage)

A leaked system prompt is a common injection outcome (OWASP LLM07). A route can set `canary:` so the gateway notices when a response reveals the system prompt:

```yaml
routes:
  - alias: support-bot
    chain:
      - { provider: openai, model: gpt-4o-mini }
    canary: block        # off (default), flag or block; a bare `on` means flag
```

With `canary: flag` or `block`, every request the gateway sends to a provider on that route carries a fresh random marker, an HTML comment such as `<!-- aether-canary-3f9c... -->`, at the end of the system prompt, so the original system text stays an unchanged prefix. A system message carrying a `cache_control` breakpoint is left byte-identical and the marker goes in its own system message right after it; a request with no system prompt gets a system message holding only the marker. The marker lives only in memory for that request. It is added after the cache key is computed and only to the copy of the request sent to the provider, so it is never part of a cache key, and it is stripped from a response before that response is cached. With `canary: off` (or no `canary:` key) the system prompt is forwarded unchanged.

Provider prompt caching (Anthropic `cache_control`, OpenAI automatic prefix caching, Gemini context caching) still hits on the system prompt. But the marker differs on every call, so everything after it, mainly the conversation messages, can no longer be reused from the provider's cache. Expect fewer provider prompt-cache hits on the message portion of requests on a route with canaries on.

The response text is scanned for the marker's random token, so a leak is caught even when the model drops the comment syntax. Streams are scanned incrementally with a small carry-over window, so a token split across chunks is still found.

| Mode | Non-streamed response that reveals the marker | Streamed response that reveals the marker |
|---|---|---|
| `flag` | Returned with the token stripped; `X-Aether-Canary-Leak: true` | Streamed on (headers are already sent, so there is no header) |
| `block` | Replaced by `502 canary_leak`, with `X-Aether-Canary-Leak: true`; nothing is cached | The chunk that completes the token is not sent; the stream ends with an `error` data event (`code: canary_leak`) and no `[DONE]`; nothing is cached |

Either way the leak is counted in `aether_gateway_canary_leaks_total{route,action}` and the request log records error code `canary_leak` (status `BLOCKED` in block mode). Provider tokens spent on a blocked response are still charged and logged. It is provider-neutral: the marker is added before the request reaches any adapter, so every provider sees the same system prompt.

Not yet available: a per-key setting (canaries are per route), scanning tool-call arguments and reasoning output (only response text is scanned), and stripping the token from a flagged stream as it is sent (pieces of it reach the client; the cached copy is stripped).

## Policy rules

Organisation-wide rules live in one file, `policies.yaml` (path from `POLICIES_CONFIG_PATH`, default `policies.yaml` in the working directory; a missing file means no rules). Edit it and `POST /admin/policies/reload`; no restart is needed. A file with an unknown field, action, mode or forced parameter, a duplicate rule `id`, a `deny` rule without a `reason`, or a `force` rule without a `set` is rejected with 400 and the previous rules stay in force.

```yaml
mode: enforce            # or dry-run
providerRegions:         # provider ID (as in routing.yaml) -> region; used by region / regionNotIn
  bedrock-eu: eu
  vertex-eu: eu
  openai: us
rules:
  - id: ops-exempt       # first matching rule wins, so exemptions go first
    match:
      keyTags: [team:ops]
    action: allow
  - id: research-routes
    match:
      keyTags: [team:research]                 # key has any of these tags
      routeAliasNotIn: [research-small, research-large]
    action: deny
    reason: research keys may only use the research routes
  - id: temperature-cap
    match:
      temperatureAbove: 1.2                    # strictly above
    action: deny
    reason: temperature above 1.2 is not allowed
  - id: eu-residency
    match:
      keyTags: [data:eu]
      regionNotIn: [eu]                        # the route can reach a provider outside the EU
    action: deny
    reason: EU keys must stay on EU providers
  - id: batch-defaults
    match:
      keyTags: [team:batch]
    action: force                              # overrides the request, then evaluation continues
    set:
      max_tokens: 1024
      temperature: 0.2
```

| Condition | Matches when |
|---|---|
| `keyTags` | the API key has at least one of these tags (set with `tags` on `POST`/`PATCH /admin/api-keys`); anonymous requests have no tags |
| `routeAlias` | the `model` the client asked for is one of these |
| `routeAliasNotIn` | the `model` the client asked for is none of these |
| `temperatureAbove` | the request sets `temperature` above this value |
| `maxTokensAbove` | the request sets `max_tokens` (or `max_completion_tokens`) above this value |
| `topPAbove` | the request sets `top_p` above this value |
| `model` | the route can send the request to one of these upstream models |
| `provider` | the route can send the request to one of these providers |
| `providerNotIn` | the route can send the request to a provider outside this list |
| `region` | the route can send the request to a provider in one of these regions |
| `regionNotIn` | the route can send the request to a provider outside these regions; a provider missing from `providerRegions` counts as outside every region |

Provider, model and region conditions look at the whole chain of the route the request will use (after a [tiered](#cost-aware-tiered-routing) or [A/B](#ab-traffic-split-between-routes) route has picked its target), fallbacks included, because any of them may serve the request. So a residency rule denies a route that could fail over to a provider outside the region, before anything is sent. Every provider type is treated the same: regions are whatever you declare in `providerRegions`.

Actions: `allow` and `deny` end evaluation (the first one that matches decides). `force` sets `temperature`, `max_tokens` and/or `top_p` (in `set`) and evaluation carries on, so a later `deny` can still refuse the request; when two force rules set the same parameter the earlier one wins. Conditions are always checked against the request as the client sent it. A forced request carries `X-Aether-Policy-Forced: <id>[,<id>...]`.

Every condition a rule sets must hold; a rule with an empty `match` matches every request. A request no rule matches is allowed. A denied request gets `403 policy_denied` with the rule ID and reason in `detail` and an `X-Aether-Policy-Rule: <id>` header, and the gateway logs the rule ID, key ID and route. With `mode: dry-run` no rule is enforced: the request goes ahead, the response carries `X-Aether-Policy-Dry-Run: <id>` naming the rule that would have denied it, and the match is logged; force rules change nothing in dry-run. Every match is counted in `aether_gateway_policy_matches_total{rule,outcome}` (`outcome` is `deny`, `would_deny` or `force`).

`GET /admin/policies` shows the mode, provider regions and rules in force, so you can confirm what a reload picked up. Check a rule before relying on it:

```bash
curl "localhost:8080/admin/policies/test?keyTags=team:research&routeAlias=frontier&temperature=0.7" \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY"
# {"decision":"deny","ruleId":"research-routes","reason":"research keys may only use the research routes"}
curl "localhost:8080/admin/policies/test?keyTags=data:eu&routeAlias=chat&providers=bedrock-eu,openai&models=claude&maxTokens=4000&topP=0.9" \
  -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY"
# {"decision":"deny","ruleId":"eu-residency","reason":"EU keys must stay on EU providers"}
```

The test endpoint does not look up routes: pass the providers and models of the route you want to check in `providers` and `models`. An allowed request that force rules changed reports `forced` and `forcedBy`.

Where it runs: on `POST /v1/chat/completions` (and `/v1/messages` and `/v1/responses`, which share that pipeline), right after the API key is resolved and before payload limits, the quota reservation, tool-result screening, PII redaction, the cache and routing. A denied request reserves no quota and reaches no provider. Rules see the alias the client asked for, before a [tiered route](#cost-aware-tiered-routing) picks a tier. Policies decide whether a request may run; the per-key controls (PII redaction, payload limits, tool-result screening, reasoning budget, session caps) still apply to every request a policy allows. On `POST /v1/embeddings` the same rules run once the key is admitted (parameter conditions never match there and force rules have nothing to set); a denied embeddings request releases its quota reservation, is refused with `403 policy_denied` and is recorded in the request log with status `POLICY_DENIED`. See [ADR-016](adr/016-policy-rules-as-configuration.md).

## Observability

Grafana (`http://localhost:3000` under Docker Compose) ships with a pre-provisioned dashboard: request rate by route, p50/p95/p99 latency by provider, cache hit rate over time, cumulative spend vs. spend avoided, circuit breaker state timeline, in-flight streams, top API keys by cost, and error rate by provider. A "GenAI" row adds token usage by model and p50/p95/p99 GenAI operation duration from the `gen_ai_*` histograms. Prometheus (`http://localhost:9090`) scrapes `/actuator/prometheus` directly if you'd rather query the raw metrics yourself.

### Health checks

`GET /healthz` answers `200` with the plain-text body `ok` whenever the HTTP server is up. It checks nothing else and needs no API key. The gateway image's Docker `HEALTHCHECK` calls it.

`GET /actuator/health` is Spring Boot's health endpoint. It reports `UP` or `DOWN` from the registered health indicators (in full mode these include the Postgres and Redis connections) with details hidden. Its `/actuator/health/liveness` and `/actuator/health/readiness` groups are what the Kubernetes manifests probe; readiness turns `DOWN` as soon as graceful shutdown starts, so a draining pod leaves the Service before it stops accepting connections. Use `/healthz` for a simple "is the process serving" check and the actuator endpoints when the answer should depend on the gateway's state.

### Metrics reference

Every metric the gateway registers, as Prometheus names them at `/actuator/prometheus`. Timers are exported in seconds as `_seconds_count`, `_seconds_sum` and `_seconds_max`, plus quantiles or buckets where noted. Spring Boot's own JVM, HTTP server and process metrics are exported too and are not listed here.

| Prometheus name | Type | Labels | Meaning |
|---|---|---|---|
| `aether_gateway_requests_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Completed chat requests |
| `aether_gateway_request_duration_seconds` | timer (p50, p95, p99 quantiles) | `provider`, `model`, `route`, `cache_outcome`, `status` | End-to-end request latency |
| `aether_gateway_input_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Input tokens billed |
| `aether_gateway_output_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Output tokens billed |
| `aether_gateway_cost_usd_total` | counter | `provider`, `model`, `api_key` | Spend in USD from `cost-model.yaml` |
| `aether_gateway_savings_usd_total` | counter | `provider`, `model`, `api_key` | Spend avoided by gateway cache hits |
| `aether_gateway_provider_cache_savings_usd_total` | counter | `provider`, `model`, `api_key` | Spend avoided by provider prompt caching |
| `aether_gateway_provider_cache_read_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Input tokens the provider read from its prompt cache |
| `aether_gateway_provider_cache_write_tokens_total` | counter | `provider`, `model`, `route`, `cache_outcome`, `status` | Input tokens the provider wrote to its prompt cache |
| `aether_gateway_unpriced_requests_total` | counter | `provider`, `model` | Requests served by a model with no price in `cost-model.yaml` |
| `aether_gateway_breaker_state` | gauge | `provider`, `model`, `state` (`CLOSED`, `OPEN`, `HALF_OPEN`) | `1` for the circuit breaker's current state, `0` for the others. Refreshed every 5 seconds |
| `aether_gateway_in_flight_streams` | gauge | none | Streaming responses currently open |
| `aether_gateway_pii_detections_total` | counter | `category`, `action` | PII values found, by category and the action taken |
| `aether_gateway_tool_result_injection_total` | counter | `rule`, `action` | Tool results that matched a prompt-injection rule |
| `aether_gateway_tool_result_classifier_total` | counter | `outcome` | Consultations of the optional tool-result classifier: `injection`, `clean`, `fail_open`, `fail_closed` |
| `aether_gateway_key_refusals_total` | counter | `reason` (`ip_not_allowed`, `key_paused_anomaly`) | Requests with a valid key refused before quota: outside the key's [IP allowlist](#per-key-ip-allowlists), or the key is paused after a [spend anomaly](#spend-anomaly-alerts) |
| `aether_gateway_spend_anomalies_total` | counter | `action` (`alert`, `block`) | [Spend anomalies](#spend-anomaly-alerts) detected |
| `aether_gateway_policy_matches_total` | counter | `rule`, `outcome` | Requests a policy rule denied (`deny`), would have denied in dry-run (`would_deny`) or changed (`force`) |
| `aether_gateway_canary_leaks_total` | counter | `route`, `action` (`flag`, `block`) | Responses that revealed the route's [canary marker](#canary-tokens-system-prompt-leakage) |
| `aether_gateway_mcp_tool_calls_total` | counter | `server`, `tool`, `outcome` | MCP `tools/call` requests (`ok`, `tool_error`, `denied`, `upstream_error`, `rate_limited`, `response_too_large`, `pii_blocked`) |
| `aether_gateway_mcp_tool_call_duration_seconds` | timer | `server`, `outcome` | MCP `tools/call` latency |
| `aether_gateway_payload_trimmed_bytes_total` | counter | none | Bytes of old tool results removed by payload limits in `trim` mode |
| `aether_gateway_optimisations_applied_total` | counter | `step` (`output_cap`, `whitespace`, `dedupe_system`, `compact_tool_schemas`) | Requests a cost-optimisation step changed |
| `aether_gateway_optimisation_tokens_saved_total` | counter | `step` | Estimated prompt tokens the step removed (characters / 4, before minus after; always 0 for `output_cap`, which bounds output instead) |
| `aether_gateway_session_rejections_total` | counter | `reason` (`session_budget_exceeded`, `session_turn_limit`, `run_budget_exceeded`, `run_step_limit`, `tool_loop_detected`, `session_store_unavailable`) | Agent-session turns refused |
| `aether_gateway_tier_decisions_total` | counter | `route`, `classified`, `tier`, `source` | Tiered-routing decisions |
| `aether_gateway_cache_verifications_total` | counter | `route`, `outcome` (`confirmed`, `rejected`, `timeout`, `error`) | [Cache judge](#verified-semantic-cache) verdicts on semantic near-matches |
| `aether_gateway_cache_verification_duration` | timer | `route` | Cache judge latency |
| `aether_gateway_tier_savings_usd_total` | counter | `route` | Estimated USD tiered routes saved against always using the strong tier |
| `aether_gateway_ab_assignments_total` | counter | `route`, `arm` | A/B route assignments |
| `aether_gateway_shadow_requests_total` | counter | `route`, `outcome` | Shadow mirrors of a route's requests: `ok`, `error`, `skipped_budget` (the route's daily shadow budget is spent) or `dropped` |
| `aether_gateway_shadow_cost_usd_total` | counter | `route` | Spend on a route's shadow and judge calls, charged to its shadow budget |
| `aether_gateway_feature_requests_total` | counter | `feature` | Requests sent with `X-Aether-Feature-Id` |
| `aether_gateway_feature_cost_usd_total` | counter | `feature` | Cost in USD of requests sent with `X-Aether-Feature-Id` |
| `aether_gateway_batches_created_total` | counter | `provider` | Batches submitted to a provider's batch API |
| `aether_gateway_batches_settled_total` | counter | `provider`, `status` | Batches that ended and were settled against their key's budget, by final status |
| `aether_gateway_batch_tokens_total` | counter | `provider`, `direction` (`input`, `output`) | Tokens used by settled batches |
| `aether_gateway_batch_cost_usd_total` | counter | `provider` | Cost in USD of settled batches at batch prices |
| `aether_audit_records_exported_total` | counter | none | Records written to the audit bucket |
| `aether_audit_records_failed_total` | counter | `reason` (`upload`, `buffer_full`) | Audit records dropped |
| `gen_ai_client_operation_duration_seconds` | timer (histogram buckets) | `gen_ai_operation_name`, `gen_ai_provider_name`, `gen_ai_request_model`, `gen_ai_response_model`, `error_type` | OpenTelemetry GenAI operation duration |
| `gen_ai_client_token_usage__token_` | distribution summary (histogram buckets) | `gen_ai_operation_name`, `gen_ai_provider_name`, `gen_ai_request_model`, `gen_ai_response_model`, `gen_ai_token_type` | OpenTelemetry GenAI token usage per operation (`input`, and `output` for chat) |

The audit counters exist only when audit export is enabled.

### OpenTelemetry GenAI traces

Every chat request produces a client span named `chat {model}` that follows the [OpenTelemetry GenAI semantic conventions](https://opentelemetry.io/docs/specs/semconv/gen-ai/): `gen_ai.operation.name`, `gen_ai.provider.name` (and the older `gen_ai.system`), `gen_ai.request.model`, `gen_ai.response.model`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`, `gen_ai.response.finish_reasons` and `gen_ai.request.temperature`. Aether adds `aether.cost_usd`, `aether.cache.status`, `aether.failover.attempt_count`, `aether.failover.chain` and `aether.status`. Each provider call the request made gets a child span, `attempt {provider}`, that starts when the call starts and ends when it ends, with `aether.failover.attempt` (1-based, counted across retries and failovers), `aether.upstream.model`, `aether.attempt.outcome` (`served`, `failed_over` or `failed`) and, for a failed attempt, `error.type`. Streamed responses take `gen_ai.response.finish_reasons` from the final chunk. `POST /v1/embeddings` produces an `embeddings {model}` span and input token usage.

The gateway also records the two GenAI client histograms, `gen_ai.client.token.usage` (tagged `gen_ai.token.type=input|output`) and `gen_ai.client.operation.duration`. Prometheus exposes them as `gen_ai_client_token_usage__token__*` (Micrometer appends the `{token}` unit) and `gen_ai_client_operation_duration_seconds_*`.

Spans are exported over OTLP only when you configure an endpoint. Spring Boot reads the standard variables, so no Aether-specific setting is needed:

```bash
OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector:4318   # /v1/traces is appended
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf                # or grpc
OTEL_EXPORTER_OTLP_HEADERS=x-api-key=secret
OTEL_TRACES_SAMPLER_ARG=0.1                              # sample 10%
OTEL_SDK_DISABLED=true                                   # switch tracing off entirely
```

With no endpoint set, no exporter is created and nothing leaves the process.

Prompt and completion text is **not** recorded by default. Set `AETHER_TELEMETRY_GENAI_CAPTURE_CONTENT=true` to add `gen_ai.input.messages` and `gen_ai.output.messages` to the span. Prompts often contain personal data, so only turn this on when your trace backend is cleared to hold it.

### Budget forecasts and alerts

For each API key the gateway projects month-end usage from the month-to-date rate: `projected = to_date × (seconds in the month ÷ seconds elapsed)`, in UTC. It does this for tokens and for spend, and compares the projection against the key's `monthly_token_budget` and `monthly_usd_budget`, whichever are set.

```bash
curl -H "X-Aether-Admin-Key: $AETHER_ADMIN_API_KEY" http://localhost:8080/admin/keys/$KEY_ID/forecast
```

```json
{"key_id": "…", "month": "2026-11", "as_of": "2026-11-16T00:00:00Z", "elapsed_fraction": 0.5,
 "tokens_to_date": 6000, "projected_tokens": 12000, "token_budget": 10000,
 "token_utilization": 0.6, "projected_token_utilization": 1.2,
 "cost_to_date_usd": 3.0, "projected_cost_usd": 6.0, "projected_to_exceed_budget": true}
```

Alerts fire when usage crosses a threshold percentage of either budget, and when the projection exceeds a budget. Each alert fires at most once per key per calendar month. In full mode Redis holds that record; in lite mode it is kept in memory, so a restart can repeat an alert. If every delivery attempt fails, the record is released and the next pass tries again. Alerting runs on a background schedule and never touches the request path.

| Variable | Default | Meaning |
|---|---|---|
| `AETHER_BUDGET_ALERTS_WEBHOOK_URLS` | *(none)* | Comma-separated URLs that receive a JSON payload (`event`, `alert`, `kind`, `threshold_percent`, `key_id`, `month`, usage and budget figures) |
| `AETHER_BUDGET_ALERTS_SLACK_WEBHOOK_URLS` | *(none)* | Comma-separated Slack-compatible incoming-webhook URLs (`{"text": …}`) |
| `AETHER_BUDGET_ALERTS_THRESHOLDS` | `50,80,100` | Percentages of budget that trigger an alert |
| `AETHER_BUDGET_ALERTS_FORECAST_ALERT` | `true` | Also alert when the month-end projection exceeds a budget |
| `AETHER_BUDGET_ALERTS_INTERVAL` | `PT5M` | How often thresholds are evaluated |
| `AETHER_BUDGET_ALERTS_MAX_ATTEMPTS` / `_BACKOFF` | `4` / `PT1S` | Delivery retries per webhook. The backoff doubles each retry |

Alerting is off until at least one webhook URL is configured. Webhook URLs go through the same SSRF check as provider base URLs: only `http`/`https` are accepted, a host that resolves to a private, loopback or link-local address stops the gateway at startup, and redirects are never followed.

### Audit export to object storage or OTLP

The gateway can copy every logged chat and embeddings request to object storage as a tamper-evident audit trail, or send it as OTLP log records. `AETHER_AUDIT_SINK` picks one destination: `s3` (any S3-compatible store: AWS S3, MinIO, Ceph, R2 and similar; the default), `gcs` (Google Cloud Storage), `azure-blob` (Azure Blob Storage) or `otlp` (an OpenTelemetry Collector or any OTLP/HTTP logs endpoint). It works the same in full and lite mode and is off by default. See ADR-013 and ADR-029 for the design.

Each record carries request metadata only: API key id, route, provider, upstream model, input and output tokens, cost and savings, latency, attempt count, failover chain, status and error code (including quota, session and PII-block refusals), session id and cache status. Raw API keys and provider credentials are never exported.

Records are written as JSON Lines, one file per hour (or sooner once a file reaches the record limit), under `<prefix>/<instance>/<process start>/yyyy/MM/dd/HH/<sequence>.jsonl`. The first line of a file is a header naming the previous file's SHA-256; the last line is a trailer with the record count and the SHA-256 of every byte above it. The same two hashes are set as object metadata: `x-amz-meta-sha256` and `x-amz-meta-previous-sha256` on S3, `sha256` and `previous-sha256` on GCS, `sha256` and `previous_sha256` on Azure Blob. The first file of a chain links to 64 zeros. To verify a chain, list one process-start prefix in key order, recompute each file's hash, compare it with the trailer, and check that each header names the previous file's hash. A missing, edited or reordered file breaks the chain.

Prompt and response bodies are left out unless a key is listed in `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS`. For those keys the bodies are always passed through PII redaction with every category enabled before they are written, whatever the key's own PII policy is, so the export holds placeholders such as `[EMAIL_1]` and never the original values. Streamed responses and embeddings inputs are not captured.

Export runs on a background thread with a bounded buffer and never delays or fails a request. Uploads are retried with exponential backoff. If the buffer is full or every attempt fails, the records are dropped and counted: watch `aether_audit_records_failed_total` (`reason="buffer_full"` or `"upload"`) next to `aether_audit_records_exported_total`.

| Variable | Default | Meaning |
|---|---|---|
| `AETHER_AUDIT_ENABLED` | `false` | Turns audit export on |
| `AETHER_AUDIT_S3_ENDPOINT` | *(required)* | `http`/`https` endpoint, for example `https://s3.eu-west-1.amazonaws.com` or `http://minio:9000`. Requests are path-style |
| `AETHER_AUDIT_S3_REGION` | `us-east-1` | SigV4 signing region |
| `AETHER_AUDIT_S3_BUCKET` | *(required)* | Destination bucket. It must already exist |
| `AETHER_AUDIT_S3_ACCESS_KEY_ID` / `_SECRET_ACCESS_KEY` | *(required)* | Credentials with `s3:PutObject` on the bucket |
| `AETHER_AUDIT_S3_SESSION_TOKEN` | *(none)* | For temporary credentials |
| `AETHER_AUDIT_SINK` | `s3` | `s3`, `gcs`, `azure-blob` or `otlp` |
| `AETHER_AUDIT_GCS_BUCKET` | *(required for gcs)* | Destination bucket. It must already exist. Needs `storage.objects.create` |
| `AETHER_AUDIT_GCS_AUTH` / `_ENDPOINT` | `adc` / `https://storage.googleapis.com` | `adc` uses the Google credential chain below; `none` sends no token, for emulators such as fake-gcs-server |
| `AETHER_AUDIT_AZURE_ACCOUNT` / `_CONTAINER` / `_ACCOUNT_KEY` | *(required for azure-blob)* | Storage account, existing container and base64 account key (Shared Key) |
| `AETHER_AUDIT_AZURE_ENDPOINT` | `https://<account>.blob.core.windows.net` | Override for Azurite or sovereign clouds |
| `AETHER_AUDIT_OTLP_ENDPOINT` | *(required for otlp)* | Full logs URL, for example `http://otel-collector:4318/v1/logs` |
| `AETHER_AUDIT_OTLP_HEADERS` | *(none)* | Comma-separated `name=value` request headers, for example `authorization=Bearer ...`. Values are never logged |
| `AETHER_AUDIT_OTLP_MAX_BATCH` | `512` | Records per OTLP request |
| `AETHER_AUDIT_PREFIX` | `audit` | Key prefix |
| `AETHER_AUDIT_INSTANCE_ID` | host name | Separates the chains of different replicas |
| `AETHER_AUDIT_MAX_RECORDS_PER_FILE` | `10000` | Seals a file early once it holds this many records |
| `AETHER_AUDIT_BUFFER_CAPACITY` | `10000` | Records held in memory waiting to be written |
| `AETHER_AUDIT_MAX_ATTEMPTS` / `_BACKOFF` | `4` / `PT1S` | Upload retries per file. The backoff doubles each retry |
| `AETHER_AUDIT_CAPTURE_BODIES_FOR_KEYS` | *(none)* | Comma-separated API key ids whose redacted prompt and response bodies are exported |

The gateway starts a new chain each time it starts and never deletes exported objects. Set retention with bucket lifecycle rules, and use S3 Object Lock, GCS bucket retention policies or Azure immutable storage if the files must be write-once. Records still in the buffer when the process is killed without a graceful shutdown are lost.

With `AETHER_AUDIT_SINK=otlp`, records are batched (up to `AETHER_AUDIT_OTLP_MAX_BATCH`, or whatever has arrived after a second) and posted as OTLP/HTTP JSON. Each record is one log record with resource attributes `service.name=aether-gateway` and `service.instance.id`, attributes `event.name=aether.audit.request`, `aether.audit.id`, `aether.audit.route`, `aether.audit.provider`, `aether.audit.model` and `aether.audit.status`, and the same JSON line as the object-storage files as its body. OTLP has no files, so there is no checksum chain; retention and tamper evidence are the job of the log store behind the collector. Retries, dropping and the metrics above work the same as for object storage.

## Cloud credentials for Bedrock and Vertex

By default `bedrock`, `bedrock-converse` and `vertex` providers read static credentials from the environment variables named in `routing.yaml` (see [routing policy](/docs/design/routing-policy)). Set `credentials: default` on a provider to use the cloud's default credential chain instead, as most production deployments do:

```yaml
providers:
  bedrock-us-east:
    type: bedrock
    region: us-east-1
    credentials: default
  vertex-us-east5:
    type: vertex
    region: us-east5
    project: your-gcp-project
    credentials: default
```

**AWS** sources are tried in this order; the first that yields credentials is used:

| Source | Read from |
|---|---|
| Environment | `AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN` |
| Shared profile | `AWS_PROFILE` (default `default`) in `AWS_SHARED_CREDENTIALS_FILE` (default `~/.aws/credentials`), then `AWS_CONFIG_FILE` (default `~/.aws/config`); static keys only |
| Web identity (EKS IRSA) | `AWS_WEB_IDENTITY_TOKEN_FILE` + `AWS_ROLE_ARN` (+ optional `AWS_ROLE_SESSION_NAME`), exchanged with STS `AssumeRoleWithWebIdentity` at the regional endpoint for `AWS_REGION` |
| Container (ECS task role, EKS Pod Identity) | `AWS_CONTAINER_CREDENTIALS_RELATIVE_URI` (against `169.254.170.2`) or `AWS_CONTAINER_CREDENTIALS_FULL_URI` (https, loopback or the ECS/EKS credential address only), with `AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE` or `AWS_CONTAINER_AUTHORIZATION_TOKEN` |
| EC2 instance role | IMDSv2 at `169.254.169.254`, 1-second timeouts; skipped when `AWS_EC2_METADATA_DISABLED=true` |

**Google** sources are tried in this order:

| Source | Read from |
|---|---|
| `GOOGLE_APPLICATION_CREDENTIALS` | A file holding a service-account key, gcloud user credentials (`authorized_user`), or an `external_account` (workload identity federation) with a `file` or `url` subject token, optionally impersonating a service account |
| gcloud ADC file | `$CLOUDSDK_CONFIG/application_default_credentials.json` (default `~/.config/gcloud/`) |
| Metadata server (GCE, GKE Workload Identity, Cloud Run) | `http://metadata.google.internal` (or `GCE_METADATA_HOST`), 1-second timeouts |

Every Google token URL read from a credentials file must use `https` and a trusted host: `oauth2.googleapis.com`, `sts.googleapis.com`, `iamcredentials.googleapis.com`, or one listed in `AETHER_VERTEX_TOKEN_HOSTS`.

Credentials are fetched on the first request, not at startup. Temporary credentials and access tokens are cached, refreshed in the background from 5 minutes before they expire, and refreshed in-line if less than 1 minute remains. If no source yields credentials, calls fail with `401 provider_credentials_missing` and the chain is retried a few minutes later; if a source fails (STS down, unreadable token file), calls fail with a retryable `502 provider_auth_unavailable` so the router fails over. The metadata addresses are called only to fetch credentials: a provider `baseUrl` pointing at them is still rejected by the SSRF check.

Not supported yet: AWS SSO and `role_arn`/`source_profile`/`credential_process` profiles, and Google external accounts sourced from AWS or an executable.

## Deploying

Docker Compose (above) is a complete, legitimate deployment target for a single host. For Kubernetes specifically - graceful rolling updates that don't break in-flight streams, autoscaling on the right signal, and the manifests themselves - see [Kubernetes deployment](/docs/design/kubernetes-deployment).

## Embedding the gateway in a Spring Boot application

To use routing, failover and resilience in-process instead of over HTTP, add `aether-spring-boot-starter`. See [Spring Boot starter](/docs/spring-boot-starter/). The starter supports the same provider types as the gateway, including `bedrock-converse` and Vertex with `publisher: google`.
