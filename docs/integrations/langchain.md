---
title: LangChain
description: "Use LangChain's ChatOpenAI with Aether Gateway in Python and JavaScript: the gateway's /v1 URL as the base URL and a route alias as the model."
---

LangChain's `ChatOpenAI` takes a custom base URL in both languages. Point it at the gateway's `/v1` URL and use a route alias as the model. It sends `POST /v1/chat/completions`.

## Python

`base_url` is the "Base URL for API requests ... if using a proxy or service emulator" ([LangChain reference: ChatOpenAI](https://reference.langchain.com/python/langchain-openai/chat_models/base/ChatOpenAI)).

```bash
pip install langchain-openai
```

```python
import os
from langchain_openai import ChatOpenAI

model = ChatOpenAI(
    model="echo",
    base_url=f"{os.environ['AETHER_BASE_URL']}/v1",
    api_key=os.environ["AETHER_API_KEY"],
)

reply = model.invoke("hello from LangChain")
```

Tested in CI: [`examples/integrations/python/langchain_example.py`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/examples/integrations/python/langchain_example.py) (`langchain-openai` 1.8.8).

## JavaScript

The base URL goes in `configuration.baseURL`, which is passed to the underlying OpenAI client ([LangChain docs: ChatOpenAI](https://docs.langchain.com/oss/javascript/integrations/chat/openai)).

```bash
npm install @langchain/openai @langchain/core
```

```js
import { ChatOpenAI } from '@langchain/openai';

const model = new ChatOpenAI({
  model: 'echo',
  apiKey: process.env.AETHER_API_KEY,
  configuration: { baseURL: `${process.env.AETHER_BASE_URL}/v1` },
});

const reply = await model.invoke('hello from LangChain.js');
```

Tested in CI: [`examples/integrations/node/langchain.mjs`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/examples/integrations/node/langchain.mjs) (`@langchain/openai` 1.8.7).
