---
title: API
description: "The request surface: chat completions, the Responses and Messages APIs, embeddings, batches, tools, images, structured output, reasoning and response headers."
sidebar:
  order: 2
---

To point Claude Code, the OpenAI SDKs, Codex CLI or Aider at the gateway without editing their configuration by hand, use [`aether setup <client>`](../cli.md#setup). For frameworks and other agents (Vercel AI SDK, LangChain, LlamaIndex, the Anthropic SDKs, n8n, Cursor, Windsurf), see [Integrations](/docs/integrations/), which also has a setup prompt to paste into a coding agent.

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

Set `"stream": true` for a Server-Sent Events response, identical in shape to OpenAI's streaming format (`data: {...}` chunks, terminated by `data: [DONE]`). Cancelling the client connection (closing the tab, aborting the fetch) propagates upstream and stops paying for tokens - this is measured, not assumed (see [WebFlux for streaming](../adr/002-webflux-streaming-mvc-virtual-threads-elsewhere.md)). A stream fails over to the next provider in the chain just like a non-streaming request, as long as the failure happens before its first chunk; after that it is committed to the provider that started it (see [Routing policy](../design/routing-policy.md)).

A stream is billed at the token usage the provider reports when it finishes (Anthropic, Gemini, Ollama and OpenAI-compatible providers all report it; the gateway asks OpenAI-compatible ones with `stream_options.include_usage` itself), and that usage is what the request log, the cost metrics and the API key's monthly budget see. Its headers go out before that usage exists, so a streamed response carries no `X-Aether-Cost-USD`. A stream that is cancelled or fails before the provider reports usage, or from a provider that reports none, is recorded at the gateway's pre-request estimate instead.

`GET /v1/models` lists the models configured across every route in `routing.yaml`.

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

**Cache and PII.** Requests with attachments always bypass the cache (`X-Aether-Cache: BYPASS`; reasoning in [cache correctness](../design/cache-correctness.md#why-attachments-bypass-rather-than-being-hashed)). PII redaction scans text only: images and documents are passed through unscanned.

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

## Reasoning

Reasoning (extended thinking) is sent to every provider that supports it, in that provider's own form:

| Provider type | What the gateway sends | Reasoning text returned | Reasoning tokens |
|---|---|---|---|
| `openai` and OpenAI-compatible | `reasoning_effort` (`low`, `medium` or `high`) | No (OpenAI does not return it) | Inside `completion_tokens` |
| `gemini`, `vertex` with `publisher: google` | `generationConfig.thinkingConfig` with the budget and `includeThoughts: true` | Yes, from Gemini's thought parts | `thoughtsTokenCount`, added to `completion_tokens` |
| `anthropic`, `bedrock`, `vertex` | `thinking` with the budget | Yes, with signatures | Inside `output_tokens` |
| `ollama` | Nothing yet | No | No |
| `bedrock-converse` | Nothing: `thinking` / `reasoning_effort` returns `400 unsupported_parameter` | No | No |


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

- **One provider per batch.** On upload the gateway picks the first provider in the route's chain that has a batch API and whose circuit breaker is not open, rewrites each line's `model` to that provider's model, and pins the batch there; there is no failover mid-batch. Batch objects report the route and provider in `metadata.aether_route` and `metadata.aether_provider`. If no provider in the route qualifies, the upload is refused with `400`. Which provider types have a batch API is in the *Batch API* column of the [provider support matrix](providers.md#provider-support-matrix):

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
- **Operators.** `GET /admin/api-keys/{id}/batches?limit=` lists a key's batches with status, request counts, reserved tokens and, once settled, real tokens and cost. The console's **Batches** tab shows the same. Batch metrics are in the [metrics reference](observability.md#metrics-reference).

## Response headers

Every response carries headers describing exactly what happened, useful for debugging and for building your own dashboards on top:

| Header | Meaning |
|---|---|
| `X-Aether-Cache` | `MISS`, `EXACT_HIT`, `SEMANTIC_HIT`, or `BYPASS` (the cache was not consulted: `X-Aether-No-Cache`, tools in the request, `temperature > 0.3`, or caching off for the route); on a route with [`cache.verify`](caching.md#verified-semantic-cache), `SEMANTIC_VERIFIED_HIT` (the judge confirmed the near-match) or `SEMANTIC_REJECTED` (it did not, so the provider answered) |
| `X-Aether-Cache-Verify-Ms`, `X-Aether-Cache-Verify-Cost-USD` | Only when a [cache judge](caching.md#verified-semantic-cache) was asked: how long it took and what its call cost |
| `X-Aether-Cost-USD` | Real cost for a miss, `0` for any cache hit; absent on a streamed miss, whose cost is only known once the stream ends (see [streamed cost](#cost-and-cache-usage-of-a-streamed-response)) |
| `X-Aether-Cost-Unpriced` | `true` when the serving provider's model has no price in `cost-model.yaml`, so the cost shown is `0` only because it is unknown (see [cost model](../design/cost-model.md#built-in-catalogue-and-unpriced-models)). Absent otherwise. Non-streamed responses only |
| `X-Aether-Provider` | Which provider actually served this (useful for confirming failover happened) |
| `X-Aether-Attempts` | Tries made on the provider that answered (retries included) |
| `X-Aether-Failover-Chain` | Every provider tried, in order, e.g. `mock-primary,anthropic-main` |
| `X-Aether-Quota-Remaining` | Remaining monthly token budget for the attached API key |
| `X-Aether-Provider-Cache-Read-Tokens` | Input tokens the provider served from its prompt cache (Anthropic `cache_read_input_tokens`, OpenAI `cached_tokens`, Gemini `cachedContentTokenCount`); `0` when none. Non-streamed responses only; a stream carries it in its final chunk |
| `X-Aether-Provider-Cache-Write-Tokens` | Input tokens the provider wrote to its prompt cache (Anthropic `cache_creation_input_tokens`); `0` when none. Non-streamed responses only; a stream carries it in its final chunk |
| `X-Aether-Prompt-Version` | Present only when the request referenced a prompt (see [Prompts](prompts.md#the-prompt-registry)) - which version actually served it |
| `X-Aether-Tier` | Present only on a [tiered route](routing.md#cost-aware-tiered-routing): `cheap` or `strong`, the tier that served the request |
| `X-Aether-Tier-Classified` | Present only on a tiered route: the tier the classifier chose. Differs from `X-Aether-Tier` in shadow mode and when the client forced a tier |
| `X-Aether-Tier-Savings-USD` | Present only on a tiered route's non-streamed provider response: the estimated USD saved against always using the strong tier (`0` when the strong tier served it). A streamed response carries it in its final chunk as `aether.tier_savings_usd` |
| `X-Aether-AB-Arm` | Present only on an [A/B route](routing.md#ab-traffic-split-between-routes): the name of the arm that served the request |
| `X-Aether-Trimmed-Bytes` | Present only when the key's payload limits trimmed older tool results from this request (see [payload limits](cost.md#payload-limits-for-long-agent-conversations)) - how many bytes were removed |
| `X-Aether-Canary-Leak` | `true` when a non-streamed response revealed the route's [canary marker](security.md#canary-tokens-system-prompt-leakage) |
| `X-Aether-Optimisations` | Present only when the route's [cost optimisations](cost.md#cost-optimisations-output-caps-and-prompt-cleanup) changed the request - the steps applied, comma-separated, e.g. `output_cap,whitespace` |
| `X-Aether-Receipt` | Present only when [receipts](cost.md#signed-cost-and-savings-receipts) are on for the key: the signed receipt, base64url-encoded JSON. Non-streamed successful responses on `/v1/chat/completions`, `/v1/responses` and `/v1/messages`; a stream carries it on its [final `aether` chunk or event](cost.md#receipts-on-streamed-responses) instead |
| `X-Aether-Session-Cost-USD` | Present only when the request carried `X-Aether-Session-Id` and an API key (see [Agent sessions](agents.md#agent-sessions-and-runaway-guards)) - the session's running cost including this turn; absent on a streamed turn, which carries it in its final chunk instead (see [streamed cost](#cost-and-cache-usage-of-a-streamed-response)) |
| `X-Aether-Run-Budget-Remaining-USD` · `X-Aether-Run-Steps-Remaining` | Present only when the run set `X-Aether-Run-Budget-USD` / `X-Aether-Run-Max-Steps` (see [per-run budget](agents.md#per-run-budget-and-step-ceiling)) - what the run has left after this turn |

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
