import Anthropic from '@anthropic-ai/sdk';
import { expectReply } from './expect-reply.mjs';

const client = new Anthropic({
  baseURL: process.env.AETHER_BASE_URL,
  apiKey: process.env.AETHER_API_KEY,
});

const message = await client.messages.create({
  model: process.env.AETHER_MODEL ?? 'echo',
  max_tokens: 256,
  messages: [{ role: 'user', content: 'hello from the Anthropic TypeScript SDK' }],
});

expectReply('Anthropic TypeScript SDK', message.content[0].text);
