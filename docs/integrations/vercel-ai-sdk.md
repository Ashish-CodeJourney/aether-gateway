---
title: Vercel AI SDK
description: "Use the Vercel AI SDK's OpenAI-compatible provider with Aether Gateway: the gateway's /v1 URL, a gateway API key and a route alias as the model."
---

Use the AI SDK's OpenAI-compatible provider, `@ai-sdk/openai-compatible`, with the gateway's `/v1` URL ([AI SDK docs: OpenAI Compatible Providers](https://ai-sdk.dev/providers/openai-compatible-providers)). It sends `POST /v1/chat/completions`.

```bash
npm install ai @ai-sdk/openai-compatible
```

```js
import { createOpenAICompatible } from '@ai-sdk/openai-compatible';
import { generateText } from 'ai';

const aether = createOpenAICompatible({
  name: 'aether',
  baseURL: `${process.env.AETHER_BASE_URL}/v1`,
  apiKey: process.env.AETHER_API_KEY,
});

const { text } = await generateText({
  model: aether('echo'),
  prompt: 'hello from the Vercel AI SDK',
});
```

`aether('<alias>')` takes a route alias. `streamText` works the same way; the gateway streams the response as server-sent events.

Tested in CI: [`examples/integrations/node/vercel-ai-sdk.mjs`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/examples/integrations/node/vercel-ai-sdk.mjs) (`ai` 7.1.3, `@ai-sdk/openai-compatible` 3.0.102).
