---
title: Providers
description: "Which provider types the gateway supports, what each one does with every feature, the settings each type requires, OpenAI-compatible presets, self-hosted models and Azure OpenAI."
sidebar:
  order: 1
---

Every provider in `routing.yaml` has a `type:`. This page shows what each type supports, [which settings each one requires](#required-settings-per-provider-type), and how to configure the ones that need more than a base URL and key. Bedrock and Vertex credentials are in [Security](security.md#cloud-credentials-for-bedrock-and-vertex).

## Provider support matrix

`yes`: the gateway translates the feature for that provider. `400`: refused before calling the provider (no failover; a 400 ends the chain walk). `no`: not available there; the request is answered without it. **Maturity** is how well the adapter itself is proven, defined in [Feature status](feature-status.md#provider-types).

<!-- provider-support-matrix -->
| Provider type | Maturity | Chat | Streaming | Tool calling | Forced tool choice | Structured output | Reasoning | Inline images | Image URLs | Inline documents | Document URLs | Embeddings | Batch API | Token counting | Prompt-cache accounting | Built-in pricing | Credentials | Verified against |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `openai-compatible`[^aliases] | [Stable](feature-status.md#stable) | yes | yes | yes | yes | yes | yes (`reasoning_effort`)[^effort] | yes | yes | yes | 400 | yes | yes | no (gateway estimate) | reads `cached_tokens` | yes[^pricing] | API key env var | stub server; opt-in live test |
| `openrouter` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | yes | no | no (gateway estimate) | reads `cached_tokens` | no[^per-route-pricing] | API key env var | stub server only |
| `mistral` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | yes | no | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server only |
| `deepseek` | [Beta](feature-status.md#beta) | yes | yes | yes | yes[^preset-quirks] | 400[^preset-quirks] | yes (`reasoning_effort`) | yes | yes | yes | 400 | no | no | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server only |
| `xai` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | no | no | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server only |
| `together` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | yes (dedicated endpoints) | no | no (gateway estimate) | reads `cached_tokens` | no[^per-route-pricing] | API key env var | stub server only |
| `groq` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | yes (`reasoning_effort`) | yes | yes | yes | 400 | no | yes | no (gateway estimate) | reads `cached_tokens` | yes | API key env var | stub server; opt-in live test |
| `cohere` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | 400 unless `high`[^preset-quirks] | yes | yes | yes | 400 | yes | no | no (gateway estimate) | reads `cached_tokens` | no[^per-route-pricing] | API key env var | stub server only |
| `gemini` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes[^gemini-schema] | yes (thinking budget) | yes | yes (`fileData`) | yes | yes | yes | yes (inline requests) | yes | reads `cachedContentTokenCount` | yes | API key env var | stub server; opt-in live test |
| `vertex` (publisher `google`) | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes[^gemini-schema] | yes (thinking budget) | yes | 400 | yes | 400 | no | no; yes with `batchBucket` | yes | reads `cachedContentTokenCount` | no[^platform-ids] | service account or ADC | stub server only |
| `anthropic` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes[^anthropic-json] | yes (`thinking`) | yes | yes | yes | yes | no | yes (Message Batches) | yes | `cache_control` markers; reads and writes | yes | API key env var | stub server only |
| `vertex` (publisher `anthropic`)[^vertex-default] | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes[^anthropic-json] | yes (`thinking`) | yes | 400 | yes | 400 | no | no; yes with `batchBucket` | no (gateway estimate) | `cache_control` markers; reads and writes | no[^platform-ids] | service account or ADC | stub server only |
| `bedrock`[^bedrock-models] | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes[^anthropic-json] | yes (`thinking`) | yes | 400 | yes | 400 | no | no; yes with `batchStorageUri` and `batchRoleArn` | yes | `cache_control` markers; reads and writes | no[^platform-ids] | static keys or AWS default chain | stub server only |
| `bedrock-converse` | [Beta](feature-status.md#beta) | yes | yes | yes | yes[^converse-none] | 400 | 400 | yes | 400 | yes | 400 | no | no; yes with `batchStorageUri` and `batchRoleArn` | no (gateway estimate) | reads and writes (markers ignored) | no[^platform-ids] | static keys or AWS default chain | stub server only |
| `ollama` | [Stable](feature-status.md#stable) | yes | yes | yes | 400[^ollama-tools] | yes (`format`) | ignored | yes | 400 | 400 | 400 | yes | no | no (gateway estimate) | no | no (local) | optional API key | stub server; nightly live suite against a real Ollama |
| `echo`, `mock` | [Stable](feature-status.md#stable) | yes | yes | no | no | no | no | no | no | no | no | `mock` only | `mock` only | no | no | test models | none | `echo` answers in-process; `mock` calls the `mock-provider` test server |
| `azure-openai` | [Beta](feature-status.md#beta) | yes | yes | yes | yes | yes | yes (`reasoning_effort`)[^effort] | yes | yes | yes | 400 | yes | no[^azure-batch] | no (gateway estimate) | reads `cached_tokens` | yes[^azure-pricing] | API key, Entra ID client secret or managed identity | stub server only |

[^aliases]: `openai` is the same adapter with the rules of OpenAI's own models for [sampling parameters](api.md#sampling-and-output-length). To call OpenAI itself, use `type: openai`; `openai-compatible` is for LiteLLM, vLLM, TGI and any other OpenAI-compatible host, and applies no model rules. The named presets below it (`openrouter`, `mistral`, `deepseek`, `xai`, `together`, `groq`, `cohere`) are the same adapter with the provider's base URL, API key variable and known limits filled in; see [OpenAI-compatible presets](#openai-compatible-presets).
[^preset-quirks]: A preset refuses only what the provider's docs explicitly rule out: DeepSeek documents `response_format` as `text` or `json_object` only, so `json_schema` is refused (use `json_object`), and Cohere documents only `reasoning_effort` `none` and `high`. Sampling parameters a provider does not document are left out and [reported](api.md#sampling-and-output-length). Everything else (for example documents and image URLs) is sent and left to the provider. DeepSeek itself refuses a forced tool choice in thinking mode.
[^per-route-pricing]: OpenRouter, Together and Cohere publish no per-model price list the catalogue can cite (OpenRouter prices vary by upstream). Add your models to `cost-model.yaml`.
[^vertex-default]: `anthropic` is the default publisher when `cloud.publisher` is not set.
[^bedrock-models]: `bedrock` speaks Anthropic's Messages format through InvokeModel, so it serves Anthropic models; `bedrock-converse` serves any model through the Converse API.
[^effort]: A `thinking` budget is sent as the nearest `reasoning_effort` at or above it. OpenAI does not return reasoning text.
[^pricing]: The built-in catalogue in [`cost-model.yaml`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/aether-gateway/cost-model.yaml) prices models by their vendor model ID (OpenAI, xAI, DeepSeek, open-weight models on OpenAI-compatible hosts, Gemini, Claude). Anything else needs an entry of your own.
[^gemini-schema]: The JSON Schema is converted to Gemini's schema subset.
[^anthropic-json]: Sent as a forced output tool. Combined with `tools` or with thinking it is refused with `400 response_format_not_supported`.
[^platform-ids]: Bedrock and Vertex model IDs (for example `claude-sonnet-4-5@20250929`) are not in the built-in catalogue. Add them to `cost-model.yaml`.
[^converse-none]: `tool_choice: "none"` is refused with `400 tool_choice_not_supported`; omit the tools instead.
[^azure-batch]: Azure's Global Batch API needs a dedicated batch deployment and its own file upload flow; the gateway does not offer it for `azure-openai` yet. Use an `openai` provider for `/v1/batches`.
[^azure-pricing]: Name the chain member's `model` by its OpenAI model ID and map it to your deployment with `deployments`; the built-in catalogue then prices it. `cost-model.yaml` also carries Azure entries for a provider named `azure-openai`.
[^ollama-tools]: Ollama cannot force a tool call, so `tool_choice: "required"` or a named function is refused with `400 tool_choice_not_supported`. `auto` and `none` work.

- **Token counting** is the provider's own count, used by `/v1/messages/count_tokens` and the quota estimate; otherwise the gateway estimates.
- **Embeddings:** providers without an embeddings API are skipped in the chain.
- **Sampling parameters** (`seed`, penalties, `top_k` and the like) have [their own table](api.md#sampling-and-output-length): what each provider type is sent, and what is reported as ignored.
- **Maturity:** a type is Stable only when a live test against the real API covers plain chat, streaming, errors and tool calling. A type tested against a stub server, or with a live test for one feature only, is Beta. [Feature status](feature-status.md#provider-types) lists the evidence and what is not yet verified for each type.
- **Verified against:** every adapter has a contract test against a stub server replaying the provider's wire format. "opt-in live test" means a real-API test runs when its key or local server is available; nothing else hits a live provider in CI.
- **Keeping it true:** `ProviderSupportMatrixTest` checks this table and the README's against the adapters (every `400` refused before any upstream call, embeddings and token counting reachable as stated), and that the maturity labels here, in the README and on the feature status page agree. A PR changing provider support must update both (see [CONTRIBUTING](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/CONTRIBUTING.md)).
- **Verified live:** a nightly workflow runs every provider type against the real thing. `ollama` is verified on every run, because the workflow starts it itself and needs no secret. A hosted type is verified once its secrets are added, and none has that today; see [Live verification](live-verification.md).

## Required settings per provider type

What a provider of each type must have in `routing.yaml` before the gateway loads it. A type whose vendor has one public endpoint needs no `baseUrl`; a type with no endpoint to assume (a server you run) must name one.

<!-- provider-required-settings -->
| Provider type | `baseUrl` | Base URL when `baseUrl` is omitted | Also required | Default key variable |
|---|---|---|---|---|
| `anthropic` | optional | `https://api.anthropic.com/v1` | nothing | `ANTHROPIC_API_KEY` |
| `azure-openai` | optional | `https://{resource}.openai.azure.com` | `resource` or `endpoint` | `AZURE_OPENAI_API_KEY` |
| `bedrock` | optional | `https://bedrock-runtime.{region}.amazonaws.com` | `region` | none |
| `bedrock-converse` | optional | `https://bedrock-runtime.{region}.amazonaws.com` | `region` | none |
| `cohere` | optional | `https://api.cohere.ai/compatibility/v1` | nothing | `COHERE_API_KEY` |
| `deepseek` | optional | `https://api.deepseek.com` | nothing | `DEEPSEEK_API_KEY` |
| `echo` | not used | none: answers in-process | nothing | none |
| `gemini` | optional | `https://generativelanguage.googleapis.com` | nothing | `GEMINI_API_KEY` |
| `groq` | optional | `https://api.groq.com/openai/v1` | nothing | `GROQ_API_KEY` |
| `mistral` | optional | `https://api.mistral.ai/v1` | nothing | `MISTRAL_API_KEY` |
| `mock` | required | none: the provider is refused | nothing | none |
| `ollama` | required | none: the provider is refused | nothing | none |
| `openai` | optional | `https://api.openai.com/v1` | nothing | `OPENAI_API_KEY` |
| `openai-compatible` | required | none: the provider is refused | nothing | none |
| `openrouter` | optional | `https://openrouter.ai/api/v1` | nothing | `OPENROUTER_API_KEY` |
| `together` | optional | `https://api.together.ai/v1` | nothing | `TOGETHER_API_KEY` |
| `vertex` | optional | `https://{region}-aiplatform.googleapis.com` | `region`, `project` | none |
| `xai` | optional | `https://api.x.ai/v1` | nothing | `XAI_API_KEY` |

`azure-openai` reads its default key variable whenever key authentication is used, at any `resource` or `endpoint`, because its address is always named by the operator.

```yaml
providers:
  claude:
    type: anthropic               # calls https://api.anthropic.com/v1
    apiKeyEnvVar: ANTHROPIC_API_KEY
  local:
    type: ollama
    baseUrl: http://localhost:11434   # required: there is no Ollama endpoint to assume
```

- **A missing required setting is a configuration error at load.** The gateway (or an application on the starter) does not start, and `POST /admin/routes/reload` answers `400` and keeps the previous routing. The message names the provider, its type and the setting: `Provider 'local' of type 'ollama' requires 'baseUrl': the address of your Ollama server, for example http://localhost:11434`. A blank value counts as missing.
- **An explicit `baseUrl` always wins** over the default or derived one, for example to send `openai` traffic through a proxy. `vertex` with `region: global` uses `https://aiplatform.googleapis.com`.
- **`mock` is a client, not a stand-in.** It calls the repository's `mock-provider` test server, so it needs that server's `baseUrl`. A provider with no `type` is a `mock` provider and needs one too. For a provider that answers in-process with no server, use `type: echo`.
- **The default key variable goes with the default base URL.** `openai`, `anthropic`, `gemini` and the [presets](#openai-compatible-presets) read the variable in the last column when `apiKeyEnvVar` is left out and `baseUrl` is left out too, or is the type's default address: the same scheme, host, port and path, where the host's case, a trailing slash and an explicit default port make no difference. With any other `baseUrl` nothing is assumed: name the variable in `apiKeyEnvVar`, or use `credentialsRef`, or the provider is called without a key, and the load logs a `WARN` saying so. A key that happens to be in the environment is never sent to another address you typed. `bedrock` and `vertex` authenticate with cloud credentials, not an API key. A variable that is named but not set is [missing credentials](#missing-credentials), not a missing setting.
- **Routes are checked the same way.** A route needs an `alias`, and every chain member a `model` and a `provider` that is declared under `providers`. A member naming an undeclared provider is refused: `Route 'chat' chain member 2 names provider 'opnai', which is not declared under 'providers'. Declared providers: claude, openai`.
- **A custom type** (one a `ProviderAdapterFactory` builds) is not in this table; its factory decides what it needs, and it may leave `baseUrl` out.
- **Keeping it true:** this table is printed from the one the loader validates against (`BuiltInProviderTypes.settings()`), and `ProviderRequiredSettingsDocsTest` fails the build if a row here differs.

## Missing credentials

A provider can be complete in `routing.yaml` and still have nothing to authenticate with, because the key lives in an environment variable or a stored credential that is not there. The gateway checks this when it loads the file, on startup and on every reload, and again on each request.

| Provider type | Has no credentials when |
|---|---|
| `openai`, `anthropic`, `gemini` and the [presets](#openai-compatible-presets) | The variable named by `apiKeyEnvVar` is unset or blank; without `apiKeyEnvVar`, at the default base URL, the type's [default variable](#required-settings-per-provider-type). With another `baseUrl` and no `apiKeyEnvVar` nothing is checked and no key is sent |
| `ollama`, `openai-compatible`, [custom types](#custom-provider-types) | The variable named by `apiKeyEnvVar` is unset or blank. With no `apiKeyEnvVar` nothing is checked and the provider is called without a key, which is what a local model server expects |
| `azure-openai` | `credentials: api-key` (the default): `apiKeyEnvVar`, by default `AZURE_OPENAI_API_KEY`. `client-secret`: any of the tenant, client id and client secret variables. `managed-identity`: not checked |
| `bedrock`, `bedrock-converse` | `credentials: static` (the default): the access key id or the secret access key variable, by default `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`; the session token is optional. `credentials: default`: not checked at load |
| `vertex` | `credentials: static` (the default): no `serviceAccountEnvVar`, or the variable it names. `credentials: default`: not checked at load |
| Any type with `credentialsRef` | The [stored credential](security.md#stored-provider-credentials) does not exist, or cannot be read because no master key is set |
| `mock`, `echo` | Never; they send no credentials |

An ambient source (`credentials: default` on Bedrock and Vertex, an Azure managed identity) cannot be asked without a network call, so it is not checked at load. If it finds nothing at request time, the provider is passed over in the same way.

**At load.** The gateway starts, and logs one `WARN` per provider naming the provider and the variable or stored credential, never a value:

```text
WARN ... RoutingPolicyRepository : Provider 'openai' has no credentials: environment variable OPENAI_API_KEY (apiKeyEnvVar) is not set. Requests routed to it are passed to the next provider in the chain with provider_credentials_missing. Set aether.routing.fail-on-missing-credentials=true to refuse to start instead.
```

With [`AETHER_ROUTING_FAIL_ON_MISSING_CREDENTIALS=true`](/docs/configuration/) it does not start, and `POST /admin/routes/reload` answers 400 and keeps the previous routing. Use that in production; the default suits a development machine that holds only some of the keys a shared `routing.yaml` names.

**At request time.** The provider is not called. The attempt is recorded as `provider_credentials_missing` and the next provider in the chain is tried at once, without a retry and without counting against the [circuit breaker](routing.md#which-failures-fail-over). If it was the last provider, the client gets `401 provider_credentials_missing` naming the provider. A caller whose API key is mapped to its [own provider key](security.md#bring-your-own-provider-key) is still served with that key.

**Where to see it.** `GET /admin/providers/health` shows `"credentials": "missing"` and a `credentials_detail` for the provider; the gauge `aether_gateway_provider_credentials_missing{provider}` is `1`; attempt spans carry `error.type=provider_credentials_missing`; and `X-Aether-Failover-Chain` lists the provider that was passed over.

A stored credential is looked up on every call, so creating it brings the provider back without a reload. An environment variable needs a restart.

### Since 1.6.0

- **A named key variable that is unset is no longer sent as "no key".** `openai`, `anthropic`, `gemini`, `ollama`, `openai-compatible`, the presets and custom types used to call the provider without a key, and the provider's own `401` ended the chain. Now the provider is not called and the chain moves on. If a provider really takes no key, remove its `apiKeyEnvVar`.
- **The presets' default key variable is no longer sent to a `baseUrl` you set.** A preset with a `baseUrl` other than its default address and no `apiKeyEnvVar` used to send, for example, `GROQ_API_KEY` to that address. Name the variable in `apiKeyEnvVar` to keep sending it.
- **`openai`, `anthropic` and `gemini` have a default key variable.** At their default base URL and with no `apiKeyEnvVar` they now send `OPENAI_API_KEY`, `ANTHROPIC_API_KEY` or `GEMINI_API_KEY`, and when it is unset the provider is passed over as having no credentials.
- **A chain member naming an undeclared provider is refused at load.** It used to be skipped silently on every request.
- **A variable that is set but blank** counts as unset, in the gateway as well as in the starter.
- **Bedrock and Vertex without static credentials** used to end the chain with `401 provider_credentials_missing`. Now the next provider is tried.
- **A provider's `credentialsRef` that does not resolve** used to fail the request with an internal error. Now it is `provider_credentials_missing` and the next provider is tried. A caller's own mapped credential that has gone still fails the call, so it is never billed to another key.

## When a provider host does not resolve

The gateway checks where each provider's `baseUrl` points before it sends anything there: every address the host resolves to must be public, or allowed by [`aether.security.allowed-provider-hosts`](#self-hosted-models-ollama-vllm-and-others). What happens when the host cannot be resolved at all depends on when.

| When | A host that does not resolve | A host that resolves to a private or reserved address |
|---|---|---|
| The gateway (or an application on the starter) starts | Starts. One `WARN` names the provider and the host, and the provider is *unverified* | Does not start |
| `POST /admin/routes/reload` | `400`, the previous routing stays | `400`, the previous routing stays |
| While running | A provider that was verified stays callable; one that never was stays unverified | The provider is *refused*, with one `WARN` |

- **An unverified or refused provider is not called.** A request routed to it gets `502 provider_unreachable` from the gateway itself and moves to the next provider in the chain, like any other [unreachable provider](routing.md#which-failures-fail-over). Nothing is sent to a host whose addresses have not passed the check.
- **The check repeats.** An unverified host is looked up again every 5 seconds, a verified one every 30 seconds, when a request needs the provider or provider status is read. A host that starts to resolve is checked then and, if its addresses pass, called from the next request on; no reload is needed.
- **A reload stays strict on purpose.** Starting must not depend on DNS, because a restart during a DNS outage, or while one vendor's name is gone, should still bring up the providers that work. A reload is something you do deliberately, so a host that does not resolve is treated as the typo it usually is.
- **Token endpoints.** A provider whose Azure or Vertex token endpoint does not resolve at startup is treated the same way: kept, not called, and built once the endpoint resolves and passes its check. The first request that needs it then builds it; requests that come meanwhile wait for that, each within its own time limit.
- **Where to see it.** `GET /admin/providers/health` shows `"address": "unverified"` or `"refused"` with an `address_detail`; the gauge `aether_gateway_provider_address_unverified{provider}` is `1`. A mistyped host no longer stops the gateway from starting, so alert on the gauge.
- **What the check cannot promise.** The gateway's check and its HTTP client look the host up separately, so someone who controls a provider host's DNS can still answer the two differently. Use host names whose DNS you trust, and for self-hosted models prefer an address range on the allow-list. [ADR-032](../adr/032-provider-host-allow-list.md) has the details.

## OpenAI-compatible presets

[Beta](feature-status.md#beta): each preset is tested against a stub server, not the provider's real API.

A preset is the OpenAI-compatible adapter with the provider's base URL and API key variable filled in. The variable is assumed only at that base URL: with a `baseUrl` of your own, name `apiKeyEnvVar` too. It refuses (400) only what the provider's docs explicitly rule out; anything else is sent and the provider's answer returned. Override with `baseUrl` / `apiKeyEnvVar`.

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

- Document URLs are refused on every OpenAI-compatible type: the wire format cannot carry them.
- Where only `json_object` is supported, send `response_format: {"type": "json_object"}`.
- Reasoning text stays in the provider's own field (`reasoning` on OpenRouter and Groq, `reasoning_content` on DeepSeek); it is not translated yet.
- Model-specific limits (xAI reasoning models refuse `stop`, DeepSeek refuses a forced tool choice in thinking mode) are left to the provider, whose error is returned.
- **Upgrading `groq`:** it used to be a plain alias of `openai-compatible`. Now, with no `apiKeyEnvVar` and no other `baseUrl` it reads `GROQ_API_KEY` (before: no key) and calls `https://api.groq.com/openai/v1`, and embeddings skip Groq (or answer `400 embeddings_not_supported` if it is the only provider). Everything else is unchanged.

Sources: [OpenRouter](https://openrouter.ai/docs/api-reference/overview), [Mistral](https://docs.mistral.ai/api/endpoint/chat), [DeepSeek](https://api-docs.deepseek.com/api/create-chat-completion/), [xAI](https://docs.x.ai/docs/api-reference), [Together](https://docs.together.ai/docs/openai-api-compatibility), [Groq](https://console.groq.com/docs/openai), [Cohere](https://docs.cohere.com/docs/compatibility-api).

## Self-hosted models (Ollama, vLLM and others)

Use `type: ollama` for Ollama's own API and `type: openai-compatible` for vLLM, TGI, LiteLLM or anything else that serves `/v1/chat/completions`. To call OpenAI itself, use `type: openai`, which knows which [sampling parameters](api.md#sampling-and-output-length) its models take; `openai-compatible` applies no model rules.

A self-hosted model usually sits on a private address: `localhost`, `host.docker.internal`, a Compose or Kubernetes service name. The gateway refuses those by default, at startup and on reload, so that a change to `routing.yaml` cannot point it at your internal network (SSRF). To use one, list its host in `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS` (property `aether.security.allowed-provider-hosts`), comma-separated:

| Entry | Example | What it allows |
|---|---|---|
| Host name | `ollama`, `host.docker.internal` | A `baseUrl` with exactly that host (case-insensitive), whatever private address it resolves to |
| IP address | `10.0.0.5`, `::1` | A `baseUrl` whose host is, or resolves to, that address |
| CIDR range | `10.20.0.0/16` | A `baseUrl` whose private addresses all fall inside the range |

- **Hosts only:** no scheme, port, path or wildcard. A malformed entry stops the gateway at startup with a message naming it.
- **Everything else is still refused.** The default is empty, and a host that is not listed is rejected exactly as before, with a message naming the provider and this setting.
- **Metadata addresses are never allowed.** Link-local addresses (`169.254.0.0/16`, `fe80::/10`) and the AWS IPv6 metadata addresses (`fd00:ec2::254`, `fd00:ec2::23`) are refused whatever the list says: `0.0.0.0/0` or `169.254.0.0/16` does not open them, and a listed host name that resolves to one is rejected.
- **Set at startup.** The list comes from the environment, not from `routing.yaml`, and a reload does not change it. Restart to change it.
- **Provider base URLs only.** MCP servers have [their own list](agents.md#mcp-gateway); Azure and Vertex token endpoints and alert webhooks are checked as before.
- **Version.** The setting was added after 1.6.0. Until the next release, use the `:edge-lite` or `:edge` image.

### Ollama on the same machine as a Docker gateway

```yaml
providers:
  ollama-local:
    baseUrl: http://host.docker.internal:11434
    type: ollama                  # no apiKeyEnvVar: Ollama has no auth by default

routes:
  - alias: local
    chain:
      - provider: ollama-local
        model: llama3.2
```

```bash
docker run -p 8080:8080 \
  --add-host=host.docker.internal:host-gateway \
  -e AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS=host.docker.internal \
  -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_try_me \
  -v "$PWD/routing.yaml:/app/config/routing.yaml:ro" \
  ashishvaghelaa/aether-gateway-proxy:lite
```

This exact setup, a gateway container in front of Ollama on its Docker host, is [run every night against a real Ollama](live-verification.md#the-gateway-in-front-of-ollama), with and without the setting.

`--add-host` is needed on Linux; Docker Desktop already provides the name. Ollama listens on `127.0.0.1` only by default, which a container cannot reach: start it with `OLLAMA_HOST=0.0.0.0` (and keep port 11434 closed to other machines).

Running the gateway outside Docker, use `baseUrl: http://localhost:11434` and `AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS=localhost`. The entry must match the host as written in `baseUrl`: `localhost` does not allow `127.0.0.1`.

### Docker Compose

Service names are host names on the Compose network, so list them:

```yaml
services:
  gateway:
    image: ashishvaghelaa/aether-gateway-proxy:lite
    ports: ["8080:8080"]
    environment:
      AETHER_SECURITY_ALLOWED_PROVIDER_HOSTS: ollama
      AETHER_LITE_BOOTSTRAP_API_KEY: aeth_try_me
    volumes:
      - ./routing.yaml:/app/config/routing.yaml:ro
  ollama:
    image: ollama/ollama
    volumes: ["ollama:/root/.ollama"]

volumes:
  ollama:
```

```yaml
providers:
  ollama:
    baseUrl: http://ollama:11434
    type: ollama

routes:
  - alias: local
    chain:
      - { provider: ollama, model: llama3.2 }
```

A vLLM (or other OpenAI-compatible) service works the same way: list its service name, and give the provider `type: openai-compatible` and a `baseUrl` that includes the version segment, such as `http://vllm:8000/v1`.

In Kubernetes, list the service host exactly as `baseUrl` spells it, for example `vllm.models.svc.cluster.local`.

### Host name or range?

A host name entry trusts the name: whichever private address it resolves to is accepted, so whoever controls that name's DNS answer controls where requests go. That is fine for names your own Docker network or cluster DNS serves. The name does not have to resolve when the gateway starts, so the gateway can come up before the model container; when it does resolve, the only check is that none of its addresses is a link-local or metadata address. When you want a guarantee about the addresses instead, list an address or a range: the host is then resolved when the routing policy loads, and it is refused if any private address it resolves to is outside the list. List the narrowest thing that works. The reasoning is in [ADR-032](../adr/032-provider-host-allow-list.md).

## Azure OpenAI

[Beta](feature-status.md#beta): tested against stub servers, Entra ID token flows included; it has not called a real Azure resource.

`type: azure-openai` calls an Azure OpenAI (or Azure AI Foundry) resource. Bodies are OpenAI's, so every feature behaves as for `openai`; only the URL and authentication differ.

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

- **Entra ID.** `client-secret` uses the client-credentials grant at `https://login.microsoftonline.com/{tenant}/oauth2/v2.0/token` (or `AZURE_AUTHORITY_HOST`), scope `https://cognitiveservices.azure.com/.default`. `managed-identity` uses `IDENTITY_ENDPOINT`/`IDENTITY_HEADER` (App Service, Functions, Container Apps) or the instance metadata service (VMs, AKS). Tokens are cached, refreshed five minutes before expiry, and sent as `Authorization: Bearer`. The identity needs the *Cognitive Services OpenAI User* role.
- A key from a stored credential or a [bring-your-own-key](security.md#bring-your-own-provider-key) mapping is always sent as `api-key`.
- **SSRF.** The resource URL is checked like any base URL. The token URL must be https on a Microsoft authority host (`login.microsoftonline.com`, `.us`, `login.chinacloudapi.cn`, `login.partner.microsoftonline.cn`) or one in `AETHER_AZURE_TOKEN_HOSTS`, not resolving to a private address. Managed-identity endpoints are not checked.
- **Auth failure.** Missing Entra variables are `502 provider_auth_failed`, a refused token request is `401 provider_auth_failed`, and a token endpoint that cannot be reached is `502 provider_auth_unavailable`. The chain moves on in every case.
- **Not supported:** the batch API (use an `openai` provider for `/v1/batches`), provider-side token counting, and Azure content-filter annotations on answers that were not blocked (dropped). [Blocked ones](routing.md#when-a-provider-blocks-content) are `content_filtered`.

## Custom provider types

A `type` that is not in the matrix above belongs to a `ProviderAdapterFactory` you register as a Spring bean. The [Spring Boot starter](../spring-boot-starter.md#custom-provider-types) page shows how; the gateway consults factory beans the same way, before its built-in types.

The published gateway image does not load plug-in jars, so in the gateway this is for builds that add their own configuration class to the application.

A `type` that neither a factory nor the gateway recognises is refused: the gateway does not start on that routing file, and `POST /admin/routes/reload` answers `400` and keeps the previous routing. The error names the provider and lists the built-in types. Up to 1.6.0 such a provider was silently treated as `mock`, so check for typos in `type` before upgrading. A provider with no `type` at all is still `mock`.
