import os

from anthropic import Anthropic

from expect_reply import expect_reply

client = Anthropic(
    base_url=os.environ["AETHER_BASE_URL"],
    api_key=os.environ["AETHER_API_KEY"],
)

message = client.messages.create(
    model=os.environ.get("AETHER_MODEL", "echo"),
    max_tokens=256,
    messages=[{"role": "user", "content": "hello from the Anthropic Python SDK"}],
)

expect_reply("Anthropic Python SDK", message.content[0].text)
