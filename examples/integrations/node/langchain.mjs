import { ChatOpenAI } from '@langchain/openai';
import { expectReply } from './expect-reply.mjs';

const model = new ChatOpenAI({
  model: process.env.AETHER_MODEL ?? 'echo',
  apiKey: process.env.AETHER_API_KEY,
  configuration: { baseURL: `${process.env.AETHER_BASE_URL}/v1` },
});

const reply = await model.invoke('hello from LangChain.js');

expectReply('LangChain.js', reply.content);
