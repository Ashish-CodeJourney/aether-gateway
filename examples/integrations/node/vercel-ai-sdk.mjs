import { createOpenAICompatible } from '@ai-sdk/openai-compatible';
import { generateText } from 'ai';
import { expectReply } from './expect-reply.mjs';

const aether = createOpenAICompatible({
  name: 'aether',
  baseURL: `${process.env.AETHER_BASE_URL}/v1`,
  apiKey: process.env.AETHER_API_KEY,
});

const { text } = await generateText({
  model: aether(process.env.AETHER_MODEL ?? 'echo'),
  prompt: 'hello from the Vercel AI SDK',
});

expectReply('Vercel AI SDK', text);
