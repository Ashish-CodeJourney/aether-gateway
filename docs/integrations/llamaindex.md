---
title: LlamaIndex
description: "Use LlamaIndex's OpenAILike class with Aether Gateway: the gateway's /v1 URL, a gateway API key and a route alias as the model."
---

Use `OpenAILike` from `llama-index-llms-openai-like`, LlamaIndex's LLM class for OpenAI-compatible servers ([LlamaIndex reference: OpenAILike](https://developers.llamaindex.ai/python/framework-api-reference/llms/openai_like/)). Set `is_chat_model=True` so it calls `POST /v1/chat/completions`; the gateway does not serve the legacy completions endpoint.

```bash
pip install llama-index-llms-openai-like
```

```python
import os
from llama_index.llms.openai_like import OpenAILike

llm = OpenAILike(
    model="echo",
    api_base=f"{os.environ['AETHER_BASE_URL']}/v1",
    api_key=os.environ["AETHER_API_KEY"],
    is_chat_model=True,
)

reply = llm.complete("hello from LlamaIndex")
```

Tested in CI: [`examples/integrations/python/llamaindex_example.py`](https://github.com/Ashish-CodeJourney/aether-gateway/blob/trunk/examples/integrations/python/llamaindex_example.py) (`llama-index-llms-openai-like` 0.9.0).
