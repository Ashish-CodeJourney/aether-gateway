import os

from langchain_openai import ChatOpenAI

from expect_reply import expect_reply

model = ChatOpenAI(
    model=os.environ.get("AETHER_MODEL", "echo"),
    base_url=f"{os.environ['AETHER_BASE_URL']}/v1",
    api_key=os.environ["AETHER_API_KEY"],
)

reply = model.invoke("hello from LangChain")

expect_reply("LangChain (Python)", reply.content)
