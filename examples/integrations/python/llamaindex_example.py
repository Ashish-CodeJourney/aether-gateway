import os

from llama_index.llms.openai_like import OpenAILike

from expect_reply import expect_reply

llm = OpenAILike(
    model=os.environ.get("AETHER_MODEL", "echo"),
    api_base=f"{os.environ['AETHER_BASE_URL']}/v1",
    api_key=os.environ["AETHER_API_KEY"],
    is_chat_model=True,
)

reply = llm.complete("hello from LlamaIndex")

expect_reply("LlamaIndex", reply.text)
