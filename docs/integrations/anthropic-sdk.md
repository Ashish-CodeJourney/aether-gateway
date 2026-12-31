---
title: Anthropic SDK
description: "Point the Anthropic Python and TypeScript SDKs at Aether Gateway: the base URL without /v1, a gateway API key, and a route alias as the model."
---

The Anthropic SDKs send `POST /v1/messages`, which the gateway serves for every provider behind a route (see [Anthropic Messages API](/docs/guides/api/#anthropic-messages-api)). Set the base URL to the gateway **without** `/v1`, since the SDK appends `/v1/messages` itself, and pass a gateway API key as the API key. The Python SDK documents `base_url` and the `ANTHROPIC_BASE_URL` environment variable ([Anthropic docs: Python SDK](https://platform.claude.com/docs/en/cli-sdks-libraries/sdks/python)); the TypeScript SDK's equivalent option is `baseURL` ([TypeScript SDK](https://platform.claude.com/docs/en/cli-sdks-libraries/sdks/typescript), confirmed by the CI example below).

## Python

```bash
pip install anthropic
```

```python
import os
from anthropic import Anthropic

client = Anthropic(
    base_url=os.environ["AETHER_BASE_URL"],
    api_key=os.environ["AETHER_API_KEY"],
)

message = client.messages.create(
    model="echo",
    max_tokens=256,
    messages=[{"role": "user", "content": "hello from the Anthropic Python SDK"}],
)
```

Tested in CI: [`examples/integrations/python/anthropic_sdk_example.py`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/examples/integrations/python/anthropic_sdk_example.py) (`anthropic` 2.18.0).

## TypeScript

```bash
npm install @anthropic-ai/sdk
```

```js
import Anthropic from '@anthropic-ai/sdk';

const client = new Anthropic({
  baseURL: process.env.AETHER_BASE_URL,
  apiKey: process.env.AETHER_API_KEY,
});

const message = await client.messages.create({
  model: 'echo',
  max_tokens: 256,
  messages: [{ role: 'user', content: 'hello from the Anthropic TypeScript SDK' }],
});
```

Tested in CI: [`examples/integrations/node/anthropic-sdk.mjs`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/examples/integrations/node/anthropic-sdk.mjs) (`@anthropic-ai/sdk` 1.18.0).

The SDK sends the key as `x-api-key`; the gateway also accepts `Authorization: Bearer`, which is what Claude Code uses (`aether setup claude-code`).
