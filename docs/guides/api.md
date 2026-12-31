---
title: API
description: "The request surface: chat completions, the Responses and Messages APIs, embeddings, batches, tools, images, structured output, reasoning and response headers."
sidebar:
  order: 2
---

The gateway speaks the OpenAI chat, Responses, embeddings and batch APIs and Anthropic's Messages API, and translates each request for whichever provider serves it. This page covers the request and response shapes; to point a client at the gateway, use [`aether setup <client>`](../cli.md#setup) or see [Integrations](/docs/integrations/).

## Making a request

[Stable](feature-status.md#stable)

`POST /v1/chat/completions` takes the standard OpenAI chat completions shape:

```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model": "mock", "messages": [{"role": "user", "content": "hello"}]}'
```

`GET /v1/models` lists the models configured across every route in `routing.yaml`.

**Streaming.** `"stream": true` returns Server-Sent Events in OpenAI's format (`data: {...}` chunks, then `data: [DONE]`).

- Closing the client connection cancels the upstream call, so you stop paying for tokens.
- A stream fails over to the next provider only if the failure happens before its first chunk ([Routing policy](../design/routing-policy.md)).
- A stream is billed at the usage the provider reports when it finishes (the gateway requests it from OpenAI-compatible providers with `stream_options.include_usage`). That usage feeds the request log, cost metrics and the key's monthly budget. A stream cancelled or failed after its first chunk but before usage arrives, or from a provider that reports none, is recorded at the pre-request estimate. See [what a request that ends early costs](#requests-that-end-early).
- Headers go out before usage exists, so a streamed response has no `X-Aether-Cost-USD`; the cost arrives in a [final chunk](#cost-and-cache-usage-of-a-streamed-response).

#### Requests that end early

What a request reserved on its key (tokens, a concurrency slot) and against its customer's budget is given back once, as soon as the request ends, however it ends. This holds for chat, Messages, Responses and embeddings, streamed or not:

| The request ended | Charged |
|---|---|
| With usage reported by the provider, even if the client had already gone | That usage |
| After part of a stream, with no usage reported | The pre-request estimate |
| Before anything was received: the client left, a time limit, a failure, a refusal, a cache hit | Nothing |

A request whose client went away is [in the request log](observability.md#abandoned-requests) as `CANCELLED`. If the quota store does not respond when a request ends, its answer is not affected: the failure is logged with its cause, each kind of failure in at most one line every ten seconds, and counted in [`aether_gateway_quota_settle_failures_total`](observability.md#metrics-reference).

**How long a request takes makes no difference.** It is charged by the table above after a second or after hours, to the UTC month in which it began; its cost counts against its customer's budget in the month it is written to the request log. While a request runs, the gateway keeps renewing its concurrency slot and its customer-budget hold.

**What a request that was never settled leaves behind**, because its gateway was killed or the quota store failed when it ended:

| Held | Until |
|---|---|
| Its concurrency slot | Its own deadline, one lease (`AETHER_QUOTA_LEASE`, five minutes) after it was taken or last renewed, however busy the key is |
| Its share of the customer's budget | The same deadline |
| Its tokens | The key's monthly budget starts over: the pre-request estimate stays counted |

A request that is refused with `quota_store_unavailable` because the quota store did not answer in time should hold nothing: whatever the store had taken for it is given back in the background. The gateway tries that five times over about 80 seconds, longer if the store accepts connections but does not answer. If the store is still away then, or more than 10,000 such steps are waiting already, the gateway gives up and counts a [settle failure](observability.md#metrics-reference): the slot goes at its deadline, and the estimate stays charged as in the table above.

**Errors** are [problem details](../design/api-contract.md#error-envelope): `type`, `title` (a short code such as `invalid_request`), `status`, `detail` and `instance`. There is no OpenAI-style `error` object next to them on this endpoint; [embeddings](#embeddings) have both, and the [Responses](#openai-responses-api) and [Messages](#anthropic-messages-api) APIs use the shape of the API they serve.

## Tool calling

[Stable](feature-status.md#stable) · Translation for a provider is as mature as that [provider type](feature-status.md#provider-types).

Send OpenAI-format `tools` and `tool_choice` and replay `tool_calls` / `role: "tool"` results as you would to OpenAI. Replies carry `tool_calls` with `finish_reason: "tool_calls"`; streams carry `delta.tool_calls`. Requests with tools are never cached.

| Provider type | Tools | `tool_choice` |
|---|---|---|
| OpenAI-compatible (`openai`, `openai-compatible`, presets) | Sent unchanged | Sent unchanged |
| Anthropic | Translated to `tools` / `tool_use` / `tool_result` | `auto`, `none`, `required`, named function |
| Gemini | Translated to `functionDeclarations` / `functionCall` / `functionResponse` | `auto`→`AUTO`, `none`→`NONE`, `required`→`ANY`, named→`ANY` restricted to that function |
| `bedrock-converse` | Translated to `toolConfig.tools[].toolSpec` / `toolUse` / `toolResult` | `auto`→`auto`, `required`→`any`, named→`tool`; `none` → `400 tool_choice_not_supported` |
| Ollama (`/api/chat`) | Sent as-is; arguments converted between JSON object and string | `auto`/omitted sends tools, `none` omits them; `required` or named → `400 tool_choice_not_supported` |

**Gemini notes**

- Tool `parameters` are converted to Gemini's OpenAPI subset: `["integer","null"]` → `type: integer, nullable: true`, `oneOf` → `anyOf`, `const` → one-value `enum`. Unsupported keywords (`$schema`, `additionalProperties`, `$ref`/`$defs`, `examples`, `allOf`, `not`) are dropped, so inline any `$ref` sub-schema the model needs. A function with no properties is declared without `parameters`.
- Calls without an id get `call_<n>_<function name>`. A `tool` message whose `tool_call_id` matches no earlier call is rejected with `400 invalid_request`.
- Object tool results are sent as-is; anything else is wrapped as `{"output": "<result>"}`.
- Gemini 3 `thoughtSignature`s can't be carried in OpenAI format, so replayed calls use Google's `skip_thought_signature_validator` placeholder; Google warns this can degrade multi-step reasoning.
- A streamed function call is emitted as one complete `delta.tool_calls` entry.

**Ollama notes.** Older versions that return no call id get `call_<n>_<function name>`. Tool calling needs a model that supports it, such as `llama3.1` or `qwen3`.

## Images and documents

[Beta](feature-status.md#beta) · Per-provider translation is tested against stub servers only.

Messages can carry images and PDFs next to their text:

| Endpoint | Image | Document |
|---|---|---|
| `/v1/chat/completions` | `{"type":"image_url","image_url":{"url":"data:image/png;base64,..."}}` or an `https://` URL | `{"type":"file","file":{"file_data":"data:application/pdf;base64,..."}}` |
| `/v1/messages` | `{"type":"image","source":{"type":"base64","media_type":"image/png","data":"..."}}` or `"source":{"type":"url","url":"..."}` | `{"type":"document","source":{...}}` |
| `/v1/responses` | `{"type":"input_image","image_url":"data:...;base64,..."}` or a URL | `{"type":"input_file","file_data":"data:application/pdf;base64,..."}` |

What each provider accepts:

| Provider type | Inline images | Image URLs | Inline documents | Document URLs |
|---|---|---|---|---|
| `openai-compatible` | yes | yes | yes | no |
| `anthropic` | yes | yes | yes | yes |
| `bedrock`, `bedrock-converse`, `vertex` | yes | no | yes | no |
| `gemini` | yes | yes (`fileData`, e.g. `gs://` or Files API URIs) | yes | yes |
| `ollama` | yes | no | no | no |

- **Unsupported attachment:** `400 content_not_supported`, before calling the provider. A 400 ends the chain walk (no failover), so route vision traffic to an alias whose providers all accept it. Whether the *model* can see images is up to the model.
- **Size limit:** inline attachments may total `aether.attachments.max-bytes` decoded bytes (default 10 MiB, `AETHER_ATTACHMENTS_MAX_BYTES`); over that is `413 attachments_too_large`. Keep `AETHER_MAX_REQUEST_BODY` (default 16MB) above ~4/3 of it. URLs count as zero; the gateway never fetches them.
- **Quota:** the pre-call estimate reserves 1,600 tokens per image and 3,000 per started 100 KB of document, then reconciles with reported usage.
- **Cache and PII:** requests with attachments bypass the cache (`X-Aether-Cache: BYPASS`, see [cache correctness](../design/cache-correctness.md#why-attachments-bypass-rather-than-being-hashed)). PII redaction scans text only.
- **Not supported yet:** attachments in tool results, images in assistant turns, audio.

## Sampling and output length

[Beta](feature-status.md#beta) · Per-provider translation is tested against stub servers only.

Every parameter of a request is sent to the provider, named in a response header as ignored, or refused. None is dropped without a word.

```bash
curl -i http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"model":"claude","temperature":0.2,"seed":7,"user":"u-1","messages":[{"role":"user","content":"Hello"}]}'
```

```
X-Aether-Provider: anthropic-main
X-Aether-Ignored-Parameters: seed,user
```

The header is about the provider that answered, so it can differ after a failover. A value that is the API's default, such as a penalty of `0` or `parallel_tool_calls: true`, is sent to a hosted provider's model that is documented to take the parameter. Everywhere else, including `openai-compatible`, `ollama` and `mock`, it is left out without a report[^param-any-server]. What no header means depends on [`X-Aether-Cache`](../design/api-contract.md#response-headers):

- **A provider's answer, streamed or not:** every parameter you set was sent to it. A value outside the provider's range may have been changed to fit, as the footnotes below say; a strict request rules that out.
- **`EXACT_HIT`:** the same, for the provider that generated the cached answer, which was asked with the same parameters.
- **`SEMANTIC_HIT`:** only that none of the parameters you set was ignored for the *cached* request. That request had the same penalties, `logit_bias` and `parallel_tool_calls` as yours, but it may have had another `temperature`, `top_p`, `top_k`, `max_tokens`, `stop` or `seed`, or none, and the header does not say so. A strict request is only served an answer to a strict request with the same values for all of them.

Fields that are not carried are reported on every answer, cached or not.

| Class | Parameters | What happens |
|---|---|---|
| Carried | `temperature`, `top_p`, `top_k`, `max_tokens` (or `max_completion_tokens`, which wins), `stop`, `seed`, `frequency_penalty`, `presence_penalty`, `logit_bias`, `parallel_tool_calls`, `reasoning_effort` / `thinking` | Sent under the provider's own name where it has an equivalent, otherwise left out and reported. The table below says which |
| Not carried | `user`, `metadata`, `store`, `service_tier`, `prediction`, `verbosity`, `prompt_cache_key`, `safety_identifier`, `web_search_options` and every field the gateway does not know | Sent to no provider and always reported |
| Refused | `n` above 1, `logprobs`, `top_logprobs`, `functions`, `function_call`, `audio`, `modalities` other than text | `400 unsupported_parameter`, naming the parameter and the route's providers. An answer without them would not be the one asked for |

**Strict requests.** Send `X-Aether-Strict-Parameters: true` to have a parameter applied or the request refused. Providers in the chain that would ignore one of its parameters, or change its value to fit their range, are passed over; if none supports them all, or the request has a field that is not carried, the answer is `400 unsupported_parameter` with the names. A header value other than `true` or `false` is `400 invalid_request`.

What each provider type is sent for a carried parameter:

<!-- request-parameters -->
| Provider type | `temperature` | `top_p` | `top_k` | `max_tokens` | `stop` | `seed` | `frequency_penalty` | `presence_penalty` | `logit_bias` | `parallel_tool_calls` | `reasoning_effort` |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `openai` | `temperature`[^param-openai-models] | `top_p` | ignored | `max_tokens`[^param-openai-max-tokens] | `stop` | `seed` | `frequency_penalty`[^param-openai-penalties] | `presence_penalty`[^param-openai-penalties] | `logit_bias`[^param-openai-penalties] | `parallel_tool_calls`[^param-openai-parallel] | `reasoning_effort` |
| `openai-compatible` | `temperature`[^param-any-server] | `top_p` | ignored | `max_tokens`[^param-openai-max-tokens] | `stop` | `seed` | `frequency_penalty` | `presence_penalty` | `logit_bias` | `parallel_tool_calls` | `reasoning_effort` |
| `azure-openai` | `temperature`[^param-openai-models] | `top_p` | ignored | `max_tokens`[^param-openai-max-tokens] | `stop` | `seed` | `frequency_penalty`[^param-openai-penalties] | `presence_penalty`[^param-openai-penalties] | `logit_bias`[^param-openai-penalties] | `parallel_tool_calls`[^param-openai-parallel] | `reasoning_effort` |
| `openrouter` | `temperature`[^param-openrouter] | `top_p` | `top_k` | `max_tokens` | `stop` | `seed` | `frequency_penalty` | `presence_penalty` | `logit_bias` | `parallel_tool_calls` | `reasoning_effort` |
| `mistral` | `temperature` | `top_p` | `top_k` | `max_tokens` | `stop` | `random_seed` | `frequency_penalty` | `presence_penalty` | ignored | `parallel_tool_calls` | `reasoning_effort` |
| `deepseek` | `temperature` | `top_p` | ignored | `max_tokens` | `stop` | ignored | ignored | ignored | ignored | ignored | `reasoning_effort` |
| `xai` | `temperature` | `top_p` | ignored | `max_tokens` | `stop`[^param-grok] | `seed` | ignored | ignored | ignored | `parallel_tool_calls`[^param-grok] | `reasoning_effort` |
| `together` | `temperature`[^param-cap1] | `top_p` | `top_k` | `max_tokens` | `stop` | `seed` | `frequency_penalty` | `presence_penalty` | `logit_bias` | ignored | `reasoning_effort` |
| `groq` | `temperature` | `top_p` | ignored | `max_tokens` | `stop` | `seed` | ignored | ignored | ignored | `parallel_tool_calls`[^param-groq] | `reasoning_effort` |
| `cohere` | `temperature` | `top_p`[^param-cohere] | ignored | `max_tokens` | `stop` | `seed` | `frequency_penalty`[^param-cohere] | `presence_penalty`[^param-cohere] | ignored | ignored | `reasoning_effort`[^param-cohere-effort] |
| `ollama` | `options.temperature` | `options.top_p` | `options.top_k` | `options.num_predict` | `options.stop` | `options.seed` | `options.frequency_penalty` | `options.presence_penalty` | ignored | ignored | ignored |
| `gemini` | `generationConfig.temperature`[^param-gemini-models] | `generationConfig.topP` | `generationConfig.topK` | `generationConfig.maxOutputTokens` | `generationConfig.stopSequences` | `generationConfig.seed` | ignored | ignored | ignored | ignored | `generationConfig.thinkingConfig.thinkingBudget` |
| `vertex` (publisher `google`) | `generationConfig.temperature`[^param-gemini-models] | `generationConfig.topP` | `generationConfig.topK`[^param-vertex-top-k] | `generationConfig.maxOutputTokens` | `generationConfig.stopSequences` | `generationConfig.seed` | ignored[^param-vertex-penalties] | ignored[^param-vertex-penalties] | ignored | ignored | `generationConfig.thinkingConfig.thinkingBudget` |
| `anthropic` | `temperature`[^param-claude] | `top_p` | `top_k` | `max_tokens` | `stop_sequences` | ignored | ignored | ignored | ignored | `tool_choice.disable_parallel_tool_use`[^param-claude-parallel] | `thinking.budget_tokens` |
| `vertex` (publisher `anthropic`) | `temperature`[^param-claude] | `top_p` | `top_k` | `max_tokens` | `stop_sequences` | ignored | ignored | ignored | ignored | `tool_choice.disable_parallel_tool_use`[^param-claude-parallel] | `thinking.budget_tokens` |
| `bedrock` | `temperature`[^param-claude] | `top_p` | `top_k` | `max_tokens` | `stop_sequences` | ignored | ignored | ignored | ignored | `tool_choice.disable_parallel_tool_use`[^param-claude-parallel] | `thinking.budget_tokens` |
| `bedrock-converse` | `inferenceConfig.temperature`[^param-claude] | `inferenceConfig.topP` | ignored | `inferenceConfig.maxTokens` | `inferenceConfig.stopSequences` | ignored | ignored | ignored | ignored | ignored | refused |
| `mock` | `temperature` | `top_p` | ignored | `max_tokens` | `stop` | `seed` | `frequency_penalty` | `presence_penalty` | `logit_bias` | `parallel_tool_calls` | `reasoning_effort` |
| `echo` | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored | ignored |

[^param-any-server]: You chose the server, so it is sent every parameter whatever the model is called. A model behind it that rejects one, such as an OpenAI reasoning model behind a proxy, answers with an error: leave the parameter out. To call OpenAI itself, use `type: openai`, which knows its models; `openai-compatible` applies no model rules. The API's defaults for the penalties, `logit_bias` and `parallel_tool_calls` are not sent to `openai-compatible`, `ollama` or `mock`, because some SDKs write `parallel_tool_calls: true` on every request with tools and a strict server would refuse it. So a server whose own default is another one, such as llama.cpp for parallel calls or an Ollama model with a penalty in its Modelfile, keeps that default even if you send the API's; there is no option to change this yet.
[^param-openai-models]: OpenAI's reasoning models reject sampling parameters. `temperature` and `top_p` are ignored for `o1`, `o3`, `o4-mini`, `codex-mini` and `gpt-5` with their variants, and from `gpt-5.1` on only when the request asks for reasoning. Not for the `chat` models or `gpt-6-astra`. On Azure the name is the deployment's.
[^param-openai-penalties]: Only sent to `gpt-4o`, `gpt-4o-mini`, `gpt-4.1` (also `-mini` and `-nano`), `gpt-4`, `gpt-4-turbo` and `gpt-3.5-turbo`, their dated versions and, on `openai`, models fine-tuned from them. Reasoning models reject the penalties and `logit_bias`.
[^param-openai-parallel]: Only sent to `gpt-4o`, `gpt-4o-mini`, `gpt-5` (also `-mini` and `-nano`), `gpt-5.1`, `gpt-5.2`, `gpt-5.4`, `gpt-5.4-nano`, `gpt-5.5` and `gpt-5.6`, and on `openai` to `gpt-4.1`, with their dated versions.
[^param-openai-max-tokens]: Sent as `max_completion_tokens` when the request asks for reasoning, and as `max_tokens` otherwise, whatever the model. Azure's documentation says reasoning models reject `max_tokens`, so a request to one that sets a limit without `reasoning_effort` may be answered with a `400` from the provider. Set `reasoning_effort` too to avoid it.
[^param-openrouter]: OpenRouter passes each parameter on to the provider it picks, lists them on its [parameters](https://openrouter.ai/docs/api/reference/parameters) page, and [documents](https://openrouter.ai/docs/guides/routing/provider-selection) that one without support for a parameter may ignore it. The gateway cannot see that, so it is not reported and strict does not rule it out.
[^param-groq]: Only sent to the models Groq [lists](https://console.groq.com/docs/tool-use/overview) with parallel tool use: `qwen/qwen3.8-27b`, `minimaxai/minimax-m2.7`, `meta-models/muse-spark-open`, `llama-3.3-70b-versatile` and `llama-3.1-8b-instant`.
[^param-vertex-top-k]: Vertex AI documents `topK` as fixed for Gemini 2.5 Flash, 3.1 and 3.5, so it is ignored there.
[^param-vertex-penalties]: Vertex AI [documents](https://docs.cloud.google.com/vertex-ai/generative-ai/docs/model-reference/inference) a range for the penalties and that Gemini 3.6 Flash and later answer one with an error, but names no model that takes them.
[^param-grok]: `stop` is ignored for `grok-4.3`, `4.5`, `4.6`, `4.7` and `grok-4.20-0309-reasoning`, which reject it. `parallel_tool_calls` is only sent to those and `grok-4.20-0309-non-reasoning`. The names are from xAI's [model list](https://docs.grok.com/docs/models).
[^param-cap1]: Together documents 0 to 1; a higher value is sent as `1`.
[^param-cohere]: Cohere documents penalties from 0 to 1 and `top_p` from 0.01 to 0.99. A higher penalty is sent as `1`, a negative one is ignored, and `top_p` is moved to the nearest allowed value.
[^param-cohere-effort]: Only `high` is accepted; anything else is refused with `400`.
[^param-gemini-models]: `temperature`, `top_p` and `top_k` have no effect on `gemini-3.5-flash-lite`, `gemini-3.6-flash` and later Flash models, Gemini 4 and the speech models, so they are ignored. The Gemini API answers some names with another model ([deprecations](https://aistudio.google.com/docs/deprecations)), whose rule applies: `gemini-2.5-pro`, `gemini-2.5-flash`, `gemini-3.5-flash` and `gemini-3.7-flash` ignore them too. Vertex AI does not redirect.
[^param-claude]: Claude's range ends at 1; a higher `temperature` is sent as `1`. Claude 4.7 and later reject `temperature`, `top_p` and `top_k`, so they are ignored. For Claude 4.5 and 4.6, `top_p` is ignored when `temperature` is set too. With thinking on, `temperature` and `top_k` are ignored, and for 4.5 and 4.6 so is a `top_p` below 0.95.
[^param-claude-parallel]: Only sent to the models Anthropic [lists](https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use): Claude 5 and later releases of it, Opus 4.5 to 4.8, Sonnet 4.6 and Haiku 4.5.

**What is only sent to models documented to take it.** This is the whole list the gateway goes by:

<!-- documented-parameters -->
| Provider type | Parameters | Models | Source |
|---|---|---|---|
| `openai` | `frequency_penalty`, `presence_penalty`, `logit_bias` | `gpt-4o`, `gpt-4o-mini`, `gpt-4.1`, `gpt-4.1-mini`, `gpt-4.1-nano`, `gpt-4-turbo`; with or without a date, and models fine-tuned from them | [create](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) |
| `openai` | `frequency_penalty`, `presence_penalty`, `logit_bias` | `gpt-4`, `gpt-3.5-turbo`; with or without a snapshot number, and models fine-tuned from them | [create](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create) |
| `openai` | `parallel_tool_calls` | `gpt-4o`, `gpt-4o-mini`, `gpt-4.1`, `gpt-4.1-mini`, `gpt-4.1-nano`; with or without a date, and models fine-tuned from them | [function calling](https://developers.openai.com/api/docs/guides/function-calling), [GPT-4.1](https://developers.openai.com/cookbook/examples/gpt4-1_prompting_guide) |
| `openai` | `parallel_tool_calls` | `gpt-5`, `gpt-5-mini`, `gpt-5-nano`, `gpt-5.1`, `gpt-5.2`, `gpt-5.4`, `gpt-5.4-nano`, `gpt-5.5`, `gpt-5.6-sol`, `gpt-5.6-terra`, `gpt-5.6-luna`; with or without a date | [function calling](https://developers.openai.com/api/docs/guides/function-calling), [reasoning](https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning) |
| `azure-openai` | `frequency_penalty`, `presence_penalty`, `logit_bias` | `gpt-4o`, `gpt-4o-mini`, `gpt-4.1`, `gpt-4.1-mini`, `gpt-4.1-nano`, `gpt-4-turbo`; with or without a date | [chat](https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat), [reasoning](https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning) |
| `azure-openai` | `frequency_penalty`, `presence_penalty`, `logit_bias` | `gpt-4`, `gpt-35-turbo`; with or without a snapshot number | [chat](https://learn.microsoft.com/en-us/rest/api/microsoft-foundry/azureopenai/chat), [reasoning](https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning) |
| `azure-openai` | `parallel_tool_calls` | `gpt-4o`, `gpt-4o-mini`; with or without a date | [models](https://learn.microsoft.com/en-us/azure/foundry/foundry-models/concepts/models-sold-directly-by-azure) |
| `azure-openai` | `parallel_tool_calls` | `gpt-5`, `gpt-5-mini`, `gpt-5-nano`, `gpt-5.1`, `gpt-5.2`, `gpt-5.4`, `gpt-5.4-nano`, `gpt-5.5`, `gpt-5.6-sol`, `gpt-5.6-terra`, `gpt-5.6-luna`; with or without a date | [reasoning](https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/reasoning) |
| `anthropic`, `bedrock`, `vertex` | `parallel_tool_calls` | `claude-fable-5`, `claude-fable-5-1`, `claude-fable-5-2`, `claude-mythos-5`, `claude-mythos-5-1`, `claude-mythos-5-2`, `claude-mythos-preview`, `claude-opus-4-5`, `claude-opus-4-6`, `claude-opus-4-7`, `claude-opus-4-8`, `claude-opus-5`, `claude-opus-5-5`, `claude-opus-5-6`, `claude-sonnet-4-6`, `claude-sonnet-5`, `claude-sonnet-5-5`, `claude-sonnet-5-6`, `claude-haiku-4-5`, `claude-haiku-5-5`; as each platform spells them | [parallel tool use](https://platform.claude.com/docs/en/agents-and-tools/tool-use/parallel-tool-use) |
| `xai` | `parallel_tool_calls` | `grok-4.3`, `grok-4.5`, `grok-4.6`, `grok-4.7`; also with the suffix -latest | [function calling](https://docs.grok.com/docs/guides/function-calling), [models](https://docs.grok.com/docs/models) |
| `xai` | `parallel_tool_calls` | `grok-4.20-0309-reasoning`, `grok-4.20-0309-non-reasoning` | [function calling](https://docs.grok.com/docs/guides/function-calling), [models](https://docs.grok.com/docs/models) |
| `groq` | `parallel_tool_calls` | `qwen/qwen3.8-27b`, `minimaxai/minimax-m2.7`, `meta-models/muse-spark-open`, `llama-3.3-70b-versatile`, `llama-3.1-8b-instant` | [tool use](https://console.groq.com/docs/tool-use/overview) |
| `openrouter` | `top_k`, `frequency_penalty`, `presence_penalty`, `logit_bias`, `parallel_tool_calls` | every model; one that does not support a parameter ignores it | [parameters](https://openrouter.ai/docs/api/reference/parameters), [overview](https://openrouter.ai/docs/api/reference/overview) |
| `mistral` | `top_k`, `frequency_penalty`, `presence_penalty`, `parallel_tool_calls` | every model; documented for the endpoint | [chat](https://docs.mistral.ai/api/endpoint/chat) |
| `together` | `top_k`, `frequency_penalty`, `presence_penalty`, `logit_bias` | every model; documented for the endpoint | [chat completions](https://docs.together.ai/reference/chat-completions-1) |
| `cohere` | `frequency_penalty`, `presence_penalty` | every model; documented for the endpoint | [chat](https://docs.cohere.com/reference/chat) |

**Models the gateway does not know.** On a hosted provider the rules above go by the full model name. An alias such as `chat-latest`, a model newer than this release or an Azure deployment called `prod-chat` is sent `temperature`, `top_p`, `max_tokens`, `stop`, `seed` and reasoning as the table says; `top_k` on Gemini and Claude too. The penalties, `logit_bias` and `parallel_tool_calls` are ignored and reported, because a model that rejects one fails the whole request. `openrouter`, `mistral`, `together` and `cohere` document them for every model, so there they are always sent as the table says.

`max_tokens` is raised by the thinking budget on Anthropic-family providers, and sent as `max_completion_tokens` to OpenAI-compatible ones when the request asks for reasoning. `parallel_tool_calls` is only sent with `tools`. Values outside the API's own range (a penalty beyond -2 to 2, a bias beyond -100 to 100) are `400 invalid_request` for every provider. So is a value of the wrong type, such as `"logit_bias": []`, with the name of the field. On this endpoint a fraction in `max_tokens`, `max_completion_tokens`, `top_k` or `seed` is cut off (`100.7` is `100`); the Messages and Responses APIs answer it with `400`, and read `5.0` as `5`. `refused` in the table is a `400` from the gateway, before the provider is called.

`max_tokens` (plus any reasoning budget) is also what the gateway reserves against the key's monthly budget; without it, a fixed worst case is reserved. Requests that differ in any carried parameter don't share an exact-match cache entry; those that differ in a penalty, `logit_bias` or `parallel_tool_calls` don't share a semantic one either (an explicit default counts as leaving it out), and a strict request shares one only with a strict request that sets the same parameters.

The [Messages](#anthropic-messages-api) and [Responses](#openai-responses-api) APIs follow the same rules and use the same names: `stop_sequences` is reported as `stop`, and `tool_choice.disable_parallel_tool_use` as `parallel_tool_calls`. The reasons are in [ADR-041](../adr/041-request-parameters-forwarded-or-reported.md).

## Structured output

[Beta](feature-status.md#beta) · Per-provider translation is tested against stub servers only.

Ask for JSON the OpenAI way, on any provider:

```json
"response_format": {"type": "json_schema", "json_schema": {"name": "weather", "strict": true, "schema": {...}}}
"response_format": {"type": "json_object"}
```

The JSON comes back as the message `content`, streamed or not.

| Provider type | How it is requested |
|---|---|
| `openai`, OpenAI-compatible | `response_format`, unchanged |
| `gemini`, `vertex` with `publisher: google` | `responseMimeType: application/json` plus `responseSchema` |
| `ollama` | `format`: the schema, or `"json"` |
| `anthropic`, `bedrock`, `vertex` (`publisher: anthropic`) | A forced tool `aether_json_output`; its input is returned as message text with `finish_reason: stop`, or `length` when the token limit cut it |
| `bedrock-converse` | Refused: `400 response_format_not_supported` |

On Anthropic-family providers, a JSON format combined with thinking or with `tools` is refused with `400 response_format_not_supported`. Requests that differ in `response_format` don't share an exact-match cache entry.

## Reasoning

[Beta](feature-status.md#beta) · Per-provider translation is tested against stub servers only.

Ask for reasoning either way, on any provider:

- `"thinking": {"type": "enabled", "budget_tokens": 4000}` (Anthropic style, minimum 1024), or
- `"reasoning_effort": "low" | "medium" | "high"` (OpenAI style; maps to 2048 / 8192 / 16384 tokens; `"none"` turns it off). `thinking` wins if both are sent.

| Provider type | Sent as | Reasoning text returned | Reasoning tokens |
|---|---|---|---|
| `openai`, OpenAI-compatible | `reasoning_effort` (budget ≤2048 → `low`, ≤8192 → `medium`, else `high`) | No | Inside `completion_tokens` |
| `gemini`, `vertex` with `publisher: google` | `thinkingConfig` with the budget, `includeThoughts: true` | Yes | `thoughtsTokenCount`, added to `completion_tokens` |
| `anthropic`, `bedrock`, `vertex` | `thinking`; `max_tokens` is raised by the budget | Yes, with signatures | Inside `output_tokens` |
| `ollama` | Nothing yet; [reported as ignored](#sampling-and-output-length) | No | No |
| `bedrock-converse` | Refused: `400 unsupported_parameter` | No | No |

Reasoning text comes back as `message.reasoning_content` and `message.thinking_blocks` (each `thinking` block with its `signature`, each `redacted_thinking` with its `data`); streamed, as `delta.reasoning_content` and `delta.thinking_blocks`. For multi-turn tool use with thinking, send the assistant turn back with its `thinking_blocks` unchanged; blocks without a signature (e.g. Gemini's) are not replayed to Anthropic-family providers. Thinking tokens count toward `completion_tokens`, cost and the key's budget.

**Per-key cap.** `max_reasoning_budget_tokens` on an API key (`POST`/`PATCH /admin/api-keys`, the console, or `aether keys create --max-reasoning-budget <tokens>`) bounds the budget of any request, whichever provider serves it. A request over it gets `400 invalid_request` before quota is reserved. No value means no cap; `0` refuses all reasoning; negative values are rejected. Omitting the field on `PATCH` keeps the current cap, and it cannot yet be cleared through the API.

## OpenAI Responses API

[Beta](feature-status.md#beta) · Since 1.4.0; three acceptance scenarios, no SDK run in CI.

`POST /v1/responses` serves OpenAI's Responses API, so `client.responses.create(...)` and the Agents SDK work against the gateway:

```bash
curl http://localhost:8080/v1/responses \
  -H "Authorization: Bearer $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"model":"gpt","instructions":"Be brief.","input":"What is 2+2?"}'
```

- **Same pipeline as chat:** routing, failover, quotas, caching, PII redaction, sessions and every `X-Aether-*` header behave as for `/v1/chat/completions`. `model` is a route alias.
- **Request:** `input` (string, or messages plus `function_call` / `function_call_output` items), `instructions`, function `tools`, `tool_choice`, `temperature`, `top_p`, `max_output_tokens`, `parallel_tool_calls`, `reasoning.effort`, `text.format` (see [Structured output](#structured-output)). Any other field, such as `truncation` or `reasoning.summary`, is [reported as ignored](#sampling-and-output-length).
- **Response:** `output` with `message` and `function_call` items, `output_text`, `status` (`incomplete` when cut off by the token limit), `usage` with cached input tokens.
- **Streaming:** `response.created`, `response.in_progress`, `response.output_item.added`, `response.content_part.added`, `response.output_text.delta`, `response.function_call_arguments.delta`, matching `.done` events, then `response.completed` or `response.incomplete`. Each event has a `sequence_number`.
- **Not supported** (`400 invalid_request_error`): `store: true`, `previous_response_id`, hosted tools (web search, file search, code interpreter). Send the whole conversation in `input`.
- **Errors** use OpenAI's `{"error": {"message", "type", "code", "param"}}` shape.

## Anthropic Messages API

[Stable](feature-status.md#stable) · Provider-native token counting is [Beta](feature-status.md#beta): tested against stub servers only.

`POST /v1/messages` (streaming and not) and `POST /v1/messages/count_tokens` speak Anthropic's API, so the Anthropic SDKs and Claude Code work unchanged:

```bash
export ANTHROPIC_BASE_URL=http://localhost:8080
export ANTHROPIC_API_KEY=$AETHER_API_KEY
claude
```

```bash
curl -X POST http://localhost:8080/v1/messages \
  -H "Content-Type: application/json" -H "x-api-key: $AETHER_API_KEY" \
  -H "anthropic-version: 2023-06-01" \
  -d '{"model": "mock", "max_tokens": 256, "messages": [{"role": "user", "content": "Hello"}]}'
```

- **Auth:** the key goes in `x-api-key` or `Authorization: Bearer`; `x-api-key` wins if both are sent.
- **Same pipeline as chat**, including failover to non-Anthropic providers. `model` is a route alias.
- **Translation:** `system` becomes a leading system message; `tool_use` / `tool_result` blocks become tool calls / results; `tools[].input_schema` becomes function parameters; `tool_choice` `auto`/`any`/`none`/`tool` → `auto`/`required`/`none`/named. `thinking` passes through; `cache_control` on a system block, user text block, `tool_result` or tool definition marks it for [provider prompt caching](caching.md). `max_tokens`, `stop_sequences`, `temperature`, `top_p`, `top_k` work as in [Sampling](#sampling-and-output-length). `metadata` and other fields the gateway does not carry are [reported as ignored](#sampling-and-output-length).
- **Responses:** `message` objects with `text` and `tool_use` blocks, `stop_reason` (`end_turn`, `max_tokens`, `tool_use`) and `usage`.
- **Streaming:** `message_start`, `ping`, `content_block_start`, `content_block_delta` (`text_delta` / `input_json_delta`), `content_block_stop`, `message_delta`, `message_stop`. Token usage arrives on `message_delta` (`message_start` shows `0`). A mid-stream provider failure ends with an `error` event.
- **Errors** use `{"type": "error", "error": {"type", "message"}}`: `invalid_request_error` (400, other 4xx), `authentication_error` (401), `permission_error` (403), `not_found_error` (404), `request_too_large` (413), `rate_limit_error` (429), `overloaded_error` (503, 529), `api_error` (other 5xx).

**`count_tokens`** returns `{"input_tokens": n}` from the first provider in the chain (circuit not open) that can count: `anthropic` (`/v1/messages/count_tokens`), `gemini` and `vertex` with `publisher: google` (`countTokens`), `bedrock`[^bedrock-models] (`CountTokens`). `X-Aether-Token-Count` says `provider` (with `X-Aether-Provider`) or `estimate` (about four characters per token) when no member can count or every count fails. Counting never trips a breaker, counts toward the key's request rate limit, and consumes no token quota.

## Embeddings

[Stable](feature-status.md#stable)

`POST /v1/embeddings` is OpenAI's embeddings shape:

```bash
curl -X POST http://localhost:8080/v1/embeddings \
  -H "Content-Type: application/json" -H "Authorization: Bearer $AETHER_API_KEY" \
  -d '{"model": "mock", "input": ["the cat sat", "on the mat"]}'
```

- `model` is a route alias; point the route's chain at embedding models.
- `input` is a string or up to 2048 strings. Token-id arrays are rejected with `400`.
- `encoding_format` is `float` (default) or `base64`; `dimensions` is passed to providers that support it.
- Supported: OpenAI-compatible (`openai`, `openai-compatible`, `openrouter`, `mistral`, `together`, `cohere`), Ollama, Gemini and `mock`. Providers without embeddings (Anthropic) are skipped; if none in the route qualifies, `400 embeddings_not_supported`.
- Same auth, quota and failover as chat. Cost uses the input price in `cost-model.yaml` of the model that served, or else of the route alias ([which entry applies](../design/cost-model.md#which-entry-prices-a-request)); an output price is not needed. Without a usable price the cost is `0` and the response carries `X-Aether-Cost-Unpriced: true`. Embeddings are never cached, so there is no `X-Aether-Cache`.
- Errors carry RFC 9457 fields plus OpenAI's `error` object.

## Batch API

[Beta](feature-status.md#beta) · No batch has run on a real provider. On Vertex and Bedrock, where it needs a bucket, it is [Experimental](feature-status.md#experimental).

Offline work can go through a provider's batch API at about half price, with the same keys, budgets and request log. Both OpenAI's batch API (`client.batches.create`) and Anthropic's Message Batches (`client.messages.batches.create`) are served, and either can run on any provider with a batch API.

```bash
# OpenAI style: upload JSONL (each body.model is a route alias), start, poll, download.
curl http://localhost:8080/v1/files -H "Authorization: Bearer $AETHER_API_KEY" -F purpose=batch -F file=@input.jsonl
curl http://localhost:8080/v1/batches -H "Authorization: Bearer $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"input_file_id":"file-...","endpoint":"/v1/chat/completions","completion_window":"24h"}'
curl http://localhost:8080/v1/batches/batch_... -H "Authorization: Bearer $AETHER_API_KEY"
curl http://localhost:8080/v1/files/file-batch_.../content -H "Authorization: Bearer $AETHER_API_KEY"

# Anthropic style
curl http://localhost:8080/v1/messages/batches -H "x-api-key: $AETHER_API_KEY" -H "Content-Type: application/json" \
  -d '{"requests":[{"custom_id":"a","params":{"model":"chat","max_tokens":256,"messages":[{"role":"user","content":"hi"}]}}]}'
curl http://localhost:8080/v1/messages/batches/batch_.../results -H "x-api-key: $AETHER_API_KEY"
```

Cancel with `POST .../{id}/cancel`; list with `GET /v1/batches?limit=&after=` or `GET /v1/messages/batches`.

| Provider type | Provider batch API | Needs |
|---|---|---|
| `openai`, `openai-compatible`, `groq` | `/v1/files` and `/v1/batches` | nothing |
| `anthropic` | Message Batches | nothing |
| `gemini` | `batchGenerateContent` (inline) | nothing |
| `vertex` | `batchPredictionJobs` via Cloud Storage | `batchBucket` the service account can read/write |
| `bedrock`, `bedrock-converse` | `CreateModelInvocationJob` via S3 | `batchStorageUri` (`s3://bucket/prefix`) and `batchRoleArn` |

```yaml
providers:
  vertex-main: {type: vertex, project: my-project, region: us-central1, publisher: google, batchBucket: my-batch-bucket}
  bedrock-main: {type: bedrock, region: us-east-1, batchStorageUri: s3://my-batch-bucket/aether, batchRoleArn: arn:aws:iam::123456789012:role/BedrockBatchRole}
```

- **One provider per batch:** the first provider in the chain with a batch API and a closed circuit; no failover mid-batch. `metadata.aether_route` / `aether_provider` say which. No qualifying provider → `400`. See the [support matrix](providers.md#provider-support-matrix).
- **Provider limits apply:** Anthropic `custom_id` is 1-64 of letters, digits, `_`, `-`; Bedrock needs a minimum record count (100 for most models). Vertex and Bedrock objects are not deleted, so set a bucket lifecycle rule.
- **Parameters:** a provider that reads the file itself (`openai`, `openai-compatible`, `groq`) gets every field of a line as you wrote it. For the others the upload, or the creation of a message batch, follows the rules of [chat requests](#sampling-and-output-length): `X-Aether-Ignored-Parameters` names what any line loses, `X-Aether-Strict-Parameters: true` refuses the batch instead, and a line with `n` above 1 or `logprobs` is `400 unsupported_parameter`.
- **Ownership:** file and batch ids are the gateway's; other keys get `404`.
- **Budget:** the estimated tokens are reserved at creation; a batch that doesn't fit gets `429 budget_exceeded` before anything is sent. Customer budgets apply too. A batch its provider refuses returns the estimate. If the provider accepts it and the gateway then cannot store it, the gateway asks the provider to cancel it and answers with an error. The estimate is returned if the provider accepts the cancellation within 10 seconds and reports no finished line at that moment. Otherwise it stays charged, because the provider may bill for the batch. Some providers report finished lines only once the whole batch has ended, so lines finished before or after an accepted cancellation can still be billed to you, the operator, without being charged to the key.
- **Billing:** when a batch ends it is settled once against real usage at the model's price less `batchDiscount` (default `0.5`), as one request-log entry whose `trace_id` is the batch id. A batch with no results returns its reservation. Downloading results never charges again.
- **Poller:** every `aether.batches.poll-interval` (1 minute) the gateway refreshes up to `aether.batches.poll-batch-size` unsettled batches, so batches settle even if nobody checks them.
- **Operators:** `GET /admin/api-keys/{id}/batches` and the console's **Batches** tab; metrics in the [metrics reference](observability.md#metrics-reference).

## Response headers

[Stable](feature-status.md#stable)

| Header | Meaning |
|---|---|
| `X-Aether-Cache` | `MISS`, `EXACT_HIT`, `SEMANTIC_HIT`, or `BYPASS` (`X-Aether-No-Cache`, tools, `temperature > 0.3`, or caching off); with [`cache.verify`](caching.md#verified-semantic-cache), `SEMANTIC_VERIFIED_HIT` or `SEMANTIC_REJECTED` |
| `X-Aether-Cache-Verify-Ms`, `X-Aether-Cache-Verify-Cost-USD` | Only when a [cache judge](caching.md#verified-semantic-cache) ran: its latency and cost |
| `X-Aether-Cost-USD` | Real cost of a miss, `0` for a hit; absent on streams ([streamed cost](#cost-and-cache-usage-of-a-streamed-response)) |
| `X-Aether-Cost-Unpriced` | `true` when the model has no usable price in `cost-model.yaml`, so cost `0` means unknown ([cost model](../design/cost-model.md#built-in-catalogue-and-unpriced-models)). Non-streamed chat, and embeddings |
| `X-Aether-Provider` | Provider that served the request |
| `X-Aether-Attempts` | Calls made to providers for the request, retries and failovers included; `0` when none was, as on a cache hit ([attempt counts](routing.md#attempt-counts)) |
| `X-Aether-Failover-Chain` | Every provider tried, in the order they were tried, e.g. `mock-primary,anthropic-main` |
| `X-Aether-Ignored-Parameters` | Request parameters that did not reach the provider that answered, comma-separated: [which and why](#sampling-and-output-length). Absent when there are none |
| `X-Aether-Quota-Remaining` | Remaining monthly token budget of the key |
| `Retry-After` | Only on `502 no_healthy_provider`: seconds to [wait](routing.md#when-a-provider-says-how-long-to-wait) before trying again, when the providers of the route said so |
| `X-Aether-Provider-Cache-Read-Tokens` | Input tokens served from the provider's prompt cache; `0` when none. Non-streamed only |
| `X-Aether-Provider-Cache-Write-Tokens` | Input tokens written to the provider's prompt cache; `0` when none. Non-streamed only |
| `X-Aether-Prompt-Version` | Prompt version that served the request ([Prompts](prompts.md#the-prompt-registry)) |
| `X-Aether-Tier` | [Tiered route](routing.md#cost-aware-tiered-routing) only: `cheap` or `strong`, the tier that served it |
| `X-Aether-Tier-Classified` | Tiered route only: the classifier's choice (differs in shadow mode or when the client forced a tier) |
| `X-Aether-Tier-Savings-USD` | Tiered route, non-streamed: estimated saving vs. always using strong |
| `X-Aether-AB-Arm` | [A/B route](routing.md#ab-traffic-split-between-routes) only: the arm that served it |
| `X-Aether-Trimmed-Bytes` | Bytes trimmed by [payload limits](cost.md#payload-limits-for-long-agent-conversations) |
| `X-Aether-Canary-Leak` | `true` when a non-streamed response revealed the [canary marker](security.md#canary-tokens-system-prompt-leakage) |
| `X-Aether-Optimisations` | [Cost optimisations](cost.md#cost-optimisations-output-caps-and-prompt-cleanup) applied, e.g. `output_cap,whitespace` |
| `X-Aether-Receipt` | Signed [receipt](cost.md#signed-cost-and-savings-receipts) (base64url JSON), when receipts are on for the key. Non-streamed successes on chat, Responses and Messages; streams carry it on the [final event](cost.md#receipts-on-streamed-responses) |
| `X-Aether-Session-Cost-USD` | With `X-Aether-Session-Id` and a key: the [session's](agents.md#agent-sessions-and-runaway-guards) running cost. Absent on streams |
| `X-Aether-Run-Budget-Remaining-USD` · `X-Aether-Run-Steps-Remaining` | What the [run](agents.md#per-run-budget-and-step-ceiling) has left, when it set `X-Aether-Run-Budget-USD` / `X-Aether-Run-Max-Steps` |

### Cost and cache usage of a streamed response

A stream that completes normally ends with one extra chunk before `data: [DONE]`:

```
data: {"id":"aether-...","object":"chat.completion.chunk","model":"claude-haiku-4-5","choices":[],
       "usage":{"prompt_tokens":1200,"completion_tokens":85,"total_tokens":1285,"prompt_tokens_details":{"cached_tokens":1000}},
       "aether":{"cost_usd":0.000611,"session_cost_usd":0.004120,"provider_cache_read_tokens":1000,"provider_cache_write_tokens":0}}
```

| Field | Meaning |
|---|---|
| `aether.cost_usd` | This request's cost (the pre-request estimate if the provider reported no usage) |
| `aether.session_cost_usd` | Session running cost, when the request carried `X-Aether-Session-Id` and a key |
| `aether.provider_cache_read_tokens` / `_write_tokens` | Same as the `X-Aether-Provider-Cache-*-Tokens` headers |
| `aether.tier_savings_usd` | Tiered routes only |

The chunk has empty `choices` and repeats the provider's final `usage`, so the OpenAI SDKs read it as a normal chunk (`chunk.aether` in Python and JS). Failed or cancelled streams get no summary chunk; their cost is still recorded. On `/v1/responses` the object is `response.aether` on the final `response.completed`/`response.incomplete` event; on `/v1/messages` it is `aether` on `message_delta`.
