---
title: Integrations
sidebar:
  hidden: true
---

Aether speaks the OpenAI and Anthropic wire formats, so most frameworks and agents only need three settings to send their traffic through it:

| Setting | Value |
|---|---|
| Base URL, OpenAI-compatible clients | `<gateway>/v1`, for example `http://localhost:8080/v1` |
| Base URL, Anthropic clients | `<gateway>` with no `/v1`, for example `http://localhost:8080` (the SDK appends `/v1/messages` itself) |
| API key | A gateway API key (`aeth_...`), never a provider key. The gateway holds the provider keys. |
| Model | A route alias from `routing.yaml`, such as `echo`, `gpt`, `gemini` or `claude` in the lite image |

Every provider behind a route behaves the same to the client: switching a route from OpenAI to Gemini, Bedrock or Ollama changes nothing in the snippets below. Where a provider cannot honour a request, the gateway answers with a clear 400 rather than silently dropping a field; see the [provider support matrix](/docs/guides/providers/#provider-support-matrix).

## Guides

| Client | Guide | Status |
|---|---|---|
| Vercel AI SDK | [Vercel AI SDK](/docs/integrations/vercel-ai-sdk/) | Runnable example, run in CI |
| LangChain (Python and JS) | [LangChain](/docs/integrations/langchain/) | Runnable examples, run in CI |
| LlamaIndex | [LlamaIndex](/docs/integrations/llamaindex/) | Runnable example, run in CI |
| Anthropic SDK (Python and TypeScript) | [Anthropic SDK](/docs/integrations/anthropic-sdk/) | Runnable examples, run in CI |
| n8n | [n8n](/docs/integrations/n8n/) | Unverified |
| Cursor and Windsurf | [Cursor and Windsurf](/docs/integrations/cursor-and-windsurf/) | Unverified |
| Any coding agent | [Setup prompt for coding agents](/docs/integrations/setup-prompt/) | Prompt text |

"Run in CI" means the snippet on the page is a file under [`examples/integrations/`](https://github.com/Ashish-CodeJourney/aether-gateway/tree/trunk/examples/integrations) that CI runs against the lite image's `echo` route on every change. "Unverified" means the client is a desktop or hosted application that CI cannot drive; the steps follow its official documentation at the time of writing.

Claude Code, Codex, Aider and the OpenAI SDK are configured by the CLI: see [`aether setup`](/docs/cli/#setup).

## Running the examples yourself

Start the lite gateway, then run the examples against it:

```bash
docker run -d -p 8080:8080 -e AETHER_LITE_BOOTSTRAP_API_KEY=aeth_lite_local_dev_key \
  ashishvaghelaa/aether-gateway-proxy:lite

export AETHER_BASE_URL=http://localhost:8080
export AETHER_API_KEY=aeth_lite_local_dev_key

(cd examples/integrations/node && npm ci && npm test)
pip install -r examples/integrations/python/requirements.txt
examples/integrations/python/run.sh
```

Set `AETHER_MODEL` to another route alias to try a real provider.

## Docs for assistants

The docs site publishes [`llms.txt`](/aether-gateway/llms.txt) and [`llms-full.txt`](/aether-gateway/llms-full.txt) (and a shorter `llms-small.txt`) so that coding assistants can read the whole documentation in one request.
