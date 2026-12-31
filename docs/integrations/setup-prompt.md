---
title: Setup prompt for coding agents
description: "A prompt to paste into a coding agent that routes a project's LLM calls through Aether Gateway without putting a key in the chat."
---

Paste the prompt below into a coding agent (Claude Code, Codex, Cursor, Aider or any other) from the root of your project. It wires the project's LLM calls through Aether, without ever asking you to paste a key into the chat: keys stay in environment variables that you set yourself.

> **Unverified:** what an agent does with a prompt varies between agents and models, so review the diff it proposes like any other change. The snippets it is pointed at are the tested ones in these guides.

Replace `https://gateway.example.com` with your gateway's URL first.

```text
Route this project's LLM calls through our Aether gateway, an OpenAI- and
Anthropic-compatible proxy.

Facts:
- Gateway URL: https://gateway.example.com
- OpenAI-compatible clients use base URL <gateway>/v1.
- Anthropic SDK clients use base URL <gateway> with no /v1.
- The API key is a gateway key read from the AETHER_API_KEY environment
  variable. Never ask me for a key, never print one, and never write a key
  value into any file. Reference the environment variable instead.
- The model name is a route alias defined in the gateway's routing.yaml
  (ask me which alias to use if the project hard-codes a model name).
- Per-framework instructions: https://ashish-codejourney.github.io/aether-gateway/docs/integrations/
- Full docs as plain text: https://ashish-codejourney.github.io/aether-gateway/llms-full.txt

Steps:
1. Find every place the project creates an LLM client (OpenAI SDK, Anthropic
   SDK, Vercel AI SDK, LangChain, LlamaIndex, or raw HTTP calls) and list them.
2. Change each one to read the base URL from AETHER_BASE_URL and the key from
   AETHER_API_KEY, following the matching guide above. Do not add new
   dependencies unless the guide requires one.
3. Add AETHER_BASE_URL and AETHER_API_KEY (with placeholder values only) to
   .env.example or the project's equivalent, and to its setup docs.
4. Show me the diff and tell me how to set the two variables. Do not run
   anything that sends a request until I confirm they are set.
```

If the agent is Claude Code or Codex itself, rather than code it is editing, configure it with [`aether setup`](/docs/cli/#setup) instead.
