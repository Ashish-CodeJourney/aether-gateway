---
title: n8n
description: "Reach Aether Gateway from n8n with the Custom Endpoint Chat Model node. Unverified: follows n8n's documentation and is not run in CI."
---

> **Unverified:** n8n is a hosted or self-hosted workflow application that CI does not run. These steps follow n8n's documentation at the time of writing.

n8n's documentation says that to reach "an OpenAI-compatible gateway or proxy rather than OpenAI itself, use the Custom Endpoint Chat Model node" ([n8n docs: OpenAI Chat Model](https://docs.n8n.io/integrations/builtin/cluster-nodes/sub-nodes/n8n-nodes-langchain.lmchatopenai/), [Custom Endpoint Chat Model](https://docs.n8n.io/integrations/builtin/cluster-nodes/sub-nodes/n8n-nodes-langchain.lmchatcustomendpoint/)).

1. In your AI Agent or chain, add the **Custom Endpoint Chat Model** node.
2. Create a **Custom Model Endpoint** credential:
   - **Base URL**: the gateway's `/v1` URL, for example `https://gateway.example.com/v1`. It must be reachable from the n8n server, so `localhost` only works when n8n runs on the same host (or use the Docker host name).
   - **Authentication**: Bearer token, with a gateway API key (`aeth_...`).
3. In the node, set **Model** to a route alias such as `gpt` or `claude`. **From List** also works, because the gateway serves `GET /v1/models`.

The node then sends `POST /v1/chat/completions` through the gateway.
