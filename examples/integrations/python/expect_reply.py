import sys


def expect_reply(client: str, text: object) -> None:
    if not isinstance(text, str) or not text.startswith("Echo: "):
        sys.exit(f"{client}: unexpected reply {text!r}")
    print(f"{client}: {text}")
