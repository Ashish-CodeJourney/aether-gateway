---
title: Cursor and Windsurf
description: "What is known about sending Cursor's and Windsurf's model traffic through Aether Gateway, and the limits of each. Unverified: neither can be tested in CI."
---

> **Unverified:** both are desktop applications that CI cannot drive, and neither vendor documents a gateway setup we could test against. Read the limits below before relying on either.

## Cursor

Cursor has an **Override OpenAI Base URL** setting under **Cursor Settings → Models → API Keys**: turn on the OpenAI API key, paste a gateway API key (`aeth_...`), enable the override and enter the gateway's `/v1` URL. Then add a custom model whose name is a route alias.

Limits reported by Cursor's staff and users on the [Cursor forum](https://forum.cursor.com/t/how-to-use-a-custom-openai-compatible-api-in-cursor-setup-limits-and-tips/171497):

- The override applies globally to every non-Claude, non-Gemini model, including Cursor's own, so you may need to switch it off to use Cursor's models.
- Gateway vendors commonly report that Cursor sends these requests from its own servers, not your machine, so expect the gateway to need a public HTTPS URL; a `localhost` gateway is unlikely to work.
- Tab completion always uses Cursor's own model.

Cursor's former API key documentation page (`docs.cursor.com/settings/api-keys`) no longer resolves to Cursor documentation, so we could not check these steps against an official page.

## Windsurf

Windsurf's official documentation describes bring-your-own-key only for specific models, labelled `BYOK` in the model picker, with the key entered on the provider API keys page ([Windsurf docs: Cascade models](https://docs.windsurf.com/plugins/cascade/models)). It does not document a custom base URL, so Windsurf's built-in agent cannot be pointed at the gateway.

To route Windsurf work through Aether, use an editor extension that accepts an OpenAI-compatible base URL (for example Cline, Roo Code or Continue) with the gateway's `/v1` URL, a gateway API key and a route alias as the model.
