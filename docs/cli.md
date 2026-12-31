---
title: CLI (aether)
description: "The aether command-line client for the gateway's admin API: manage API keys, inspect and reload routing, report cost, follow the request log and set up clients."
sidebar:
  order: 4
---

`aether` is a command-line client for the gateway's [admin API](/docs/guides/admin-api/). It manages API keys, inspects and reloads routing, reports cost, follows the request log, and configures Claude Code to send its traffic through the gateway.

It talks to the gateway over HTTP only and has no dependency on the server modules.

[Beta](guides/feature-status.md#beta) · Unit-tested against a stub admin API; it is not run against a gateway in CI.

## Install

### From a release

Each release attaches `aether-cli-<version>.tar.gz` (the launcher in `bin/`, the jar in `lib/`) and a `.sha256` checksum file to its [GitHub release](https://github.com/Ashish-CodeJourney/aether-gateway/releases). It needs Java 25 (25.0.3 or newer) on your `PATH` or in `JAVA_HOME`.

```bash
VERSION=X.Y.Z
BASE=https://github.com/Ashish-CodeJourney/aether-gateway/releases/download/v$VERSION
curl -LO "$BASE/aether-cli-$VERSION.tar.gz" -LO "$BASE/aether-cli-$VERSION.tar.gz.sha256"
sha256sum -c "aether-cli-$VERSION.tar.gz.sha256"   # macOS: shasum -a 256 -c
tar xzf "aether-cli-$VERSION.tar.gz" -C ~/.local/share
ln -s ~/.local/share/aether-cli-$VERSION/bin/aether ~/.local/bin/aether
aether --version
```

### Inside the gateway container

The gateway images (full and lite) ship the CLI at `/usr/local/bin/aether`:

```bash
docker exec -e AETHER_ADMIN_TOKEN=<admin key> <container> aether keys list
```

### From source

Build the self-contained jar and use the launcher script (Java 25.0.3 or newer required):

```bash
cd aether-gateway
./gradlew :gateway-cli:fatJar
./gateway-cli/bin/aether --help
# optional: put it on your PATH
ln -s "$PWD/gateway-cli/bin/aether" ~/.local/bin/aether
```

The launcher looks for the jar in `AETHER_CLI_JAR`, then `../lib/aether-cli.jar`, then `../build/libs/aether-cli.jar` (relative to the script), and runs it with `$JAVA_HOME/bin/java` when `JAVA_HOME` is set. Extra JVM flags go in `AETHER_JAVA_OPTS`.

The CLI uses only `java.base` and `java.net.http` from the JDK, so a small private runtime works:

```bash
jlink --add-modules java.base,java.net.http --strip-debug --no-header-files --no-man-pages \
  --output build/aether-runtime
JAVA_HOME=build/aether-runtime ./gateway-cli/bin/aether --version
```

## Configuration

Settings are resolved in this order: flags, then environment, then config file, then defaults.

| Setting | Flag | Environment | Config file key | Default |
|---|---|---|---|---|
| Gateway URL | `--url` | `AETHER_URL` | `url` | `http://localhost:8080` |
| Admin key | n/a (secrets are never taken as flags) | `AETHER_ADMIN_TOKEN`, falling back to `AETHER_ADMIN_API_KEY` | `admin_token` | none |

The config file is `$XDG_CONFIG_HOME/aether/config`, which defaults to `~/.config/aether/config`. It uses `key=value` lines:

```properties
url=https://gateway.internal:8080
admin_token=your-admin-key
```

The admin key is sent as `X-Aether-Admin-Key`. It must match the gateway's `AETHER_ADMIN_API_KEY`.

## Output

- Data goes to **stdout**. Confirmations, warnings and errors go to **stderr**.
- On a terminal the default output is an aligned table with a header.
- When stdout is piped, or with `--plain`, the output is tab-separated with one record per line and no header. This format is stable, so scripts can rely on it.
- `--json` prints `{"ok":true,"data":...}`. A failure prints `{"ok":false,"error":{"code","message","fix","transient"}}` on stdout, plus a readable error on stderr.
- `aether tail --json` prints one JSON object per line (NDJSON) with no envelope.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | Success |
| 1 | The gateway refused the operation (`NOT_FOUND`, `BAD_REQUEST`), or a settings file could not be changed safely |
| 2 | Invalid usage (unknown command, bad or missing flag) |
| 75 | Temporary failure: the gateway is unreachable or returned a 5xx. A retry may help. |
| 77 | The admin key was rejected (401/403) |
| 78 | Configuration missing or unreadable (no admin key, no API key for `setup`) |

## Commands

### keys

```bash
aether keys list                                  # ID, NAME, PREFIX, STATUS, TAGS
aether keys create --name ci --tag team-a --rps-limit 10 --monthly-token-budget 5000000 --max-reasoning-budget 8192
aether keys revoke <id>
aether keys allowlist <id>                        # show the key's IP allowlist
aether keys allowlist <id> --ip 10.0.0.0/8 --ip 203.0.113.9   # replace it
aether keys allowlist <id> --clear                # allow every address again
aether keys customer-budgets <id>                 # show the key's per-customer monthly budgets (* = default)
aether keys customer-budgets <id> --default 25 --customer acme-corp=500   # replace them
aether keys customer-budgets <id> --clear         # remove every customer budget
aether keys provider-credentials <id>             # which stored credential the key brings, per provider
aether keys provider-credentials <id> --set openai-main=team-a-openai   # replace the mapping
aether keys provider-credentials <id> --clear     # use every provider's own credential again
aether keys anomaly <id>                          # show spend anomaly settings and pause state
aether keys anomaly <id> --action block --multiplier 5 --min-spend-usd 2.00   # watch the key
aether keys anomaly <id> --unpause                # let a key paused by a spend spike serve again
aether keys anomaly <id> --off                    # stop watching the key
```

`keys create` prints the raw key on stdout, and only the raw key, so it can be captured directly:

```bash
KEY=$(aether keys create --name ci)
```

The gateway only shows the raw key once. It can never be retrieved again.

### credentials

Encrypted provider credentials (see [stored provider credentials](/docs/guides/security/#stored-provider-credentials)). The secret is read from a file or, with `--secret-file -`, from stdin. There is no option to pass it as an argument, so it never lands in shell history or the process list, and no command prints it.

```bash
aether credentials list                                            # NAME, MASTER KEY, UPDATED
aether credentials create team-a-openai --secret-file ./openai.key
pass show openai | aether credentials rotate team-a-openai --secret-file -
aether credentials delete team-a-openai
```

### routes

```bash
aether routes show      # one line per chain member: ALIAS, position, PROVIDER, MODEL, WEIGHT
aether routes reload    # hot-reload routing.yaml; a rejected file exits 1 with the gateway's reason
```

### cost report

```bash
aether cost report                                   # last 30 days, grouped by model
aether cost report --since 7d --group-by provider
aether cost report --since 2026-11-01 --group-by key
aether cost report --key ci                          # one key's totals (id or name)
aether cost report --key ci --group-by model         # one key's spend per model
aether cost report --key ci --group-by customer      # one key's spend per end customer (X-Aether-Customer-Id)
aether cost report --since 7d --group-by feature     # spend per product feature (X-Aether-Feature-Id)
```

`--since` accepts a relative window (`30d`, `12h`, `45m`), a date (`2026-11-01`, read as midnight UTC) or an ISO instant. Rows are sorted by cost, highest first. The table view adds a `TOTAL` row, and `--json` includes `from`, `to`, `groupBy`, `rows` and `totals`.

`--key` asks the gateway for that key's usage only (`/admin/usage?apiKeyId=`), so it combines with any `--group-by`. Without `--group-by` it groups by key.

### eval

```bash
aether eval run support-reply 3 --model fast                      # run version 3's golden cases through route "fast"
aether eval run support-reply 3 --model fast --min-score 0.9 --judge-model grader
aether eval show 6f1c...                                          # a stored run
```

Prints one line per case: name, `pass`/`fail`, latency in ms, cost in USD and the failure reason. The summary line (`support-reply@3 failed: score 0.5 (min 1.0), run <id>`) goes to stderr. Exits `1` when the run fails, so `aether eval run ... && deploy` only promotes a passing version. `--json` returns the stored run. See [evaluating a prompt version](guides/prompts.md#evaluating-a-prompt-version-before-promoting-it).

### receipt verify

```bash
RECEIPT=$(curl -si "$AETHER_URL/v1/chat/completions" ... | awk -F': ' 'tolower($1)=="x-aether-receipt"{print $2}' | tr -d '\r')
aether receipt verify "$RECEIPT"           # the header value, or the decoded receipt JSON
```

Checks a [signed receipt](guides/cost.md#signed-cost-and-savings-receipts) against the public keys the gateway publishes at `/.well-known/aether-receipt-keys`. No admin key is needed. Exit `0` when the signature is valid; `1` when any field was altered (`INVALID_SIGNATURE`) or the gateway does not publish the signing key (`UNKNOWN_SIGNING_KEY`); `2` when the input is not a signed receipt (`MALFORMED_RECEIPT`); `75` when the gateway is unreachable. `--json` prints `{"valid":true,"receipt_id":...,"signing_key_id":...}` under `data`.

### tail

```bash
aether tail                            # last 10 requests, then follow
aether tail --model claude --key ci    # filter; --model matches the model or the route alias
aether tail --json | jq 'select(.status != "OK")'
```

There is no streaming endpoint, so `tail` polls `GET /admin/requests` every `--interval` (default `2s`) and prints only entries it has not printed before, oldest first. Each poll fetches up to `--limit` (default 100) entries. If that page is full and holds nothing `tail` has already seen, it pages further back (`before`/`beforeId`) until it reaches an entry it has seen or a short page, so a burst of traffic between polls is not skipped. Paging stops after `--max-pages` pages per poll (default 10); only then may requests have been missed, and `tail` warns on stderr. If that happens, raise `--limit` or `--max-pages`, or lower `--interval`. Temporary failures are reported on stderr and polling continues. A rejected admin key stops `tail` with exit code 77.

Plain columns are: createdAt, id, status, apiKeyId, routeAlias, provider, model, cacheOutcome, inputTokens, outputTokens, costUsd, totalMs.

### setup

`aether setup <client>` points an AI client at the gateway, configured the way that client's own documentation says to point it at a custom endpoint. Clients that read a config file get a non-destructive merge into that file. Clients that are configured only through environment variables get shell export lines on stdout, and no file is touched.

| Client | How it is configured | Gateway endpoint it calls |
|---|---|---|
| `claude-code` | `env` block of `settings.json` (merged) | `POST /v1/messages` |
| `openai-sdk` | `OPENAI_BASE_URL`, `OPENAI_API_KEY` (exports) | `POST /v1/chat/completions` |
| `codex` | `~/.codex/config.toml` (merged) | `POST /v1/responses` |
| `aider` | `OPENAI_API_BASE`, `OPENAI_API_KEY` (exports) | `POST /v1/chat/completions` |

Common flags:

- `--gateway-url` defaults to the configured `aether` URL. A trailing `/` is dropped.
- `--key` defaults to `AETHER_API_KEY`. Without either, the command exits 78 with `CONFIG_MISSING` (Codex is the exception, see below).
- `--dry-run` prints the exact change: a diff for file-based clients, the export lines for environment-based ones. Nothing is written.
- `--shell bash|zsh|fish|powershell` (environment-based clients only) picks the export syntax. The default comes from the basename of `$SHELL`, falling back to `bash`. Values are single-quoted and escaped for the chosen shell, so the output can be passed to `eval` (or `Invoke-Expression` in PowerShell).
- `--json` returns the change as data: `path`, `changed`, `written` and `diff` for file-based clients, `shell` and `variables` for environment-based ones.

Frameworks and IDE agents (Vercel AI SDK, LangChain, LlamaIndex, n8n, Cursor, Windsurf) have no config file of their own for `aether setup` to merge into: they take the base URL in code or in their settings UI. See [Integrations](/docs/integrations/) for each.

Gemini CLI is not supported. It can be pointed at another host (through the Google GenAI SDK's `GOOGLE_GEMINI_BASE_URL`), but it then speaks the Gemini API (`/v1beta/models/{model}:generateContent`), which the gateway does not serve. Use it with the gateway once a Gemini-shaped endpoint exists.

#### setup claude-code

Points [Claude Code](https://docs.claude.com/en/docs/claude-code) at the gateway by setting `ANTHROPIC_BASE_URL` and `ANTHROPIC_AUTH_TOKEN` in the `env` block of its `settings.json` ([settings](https://docs.claude.com/en/docs/claude-code/settings), [LLM gateway configuration](https://docs.claude.com/en/docs/claude-code/llm-gateway)). Claude Code then sends its Anthropic Messages API traffic (`POST /v1/messages`) to the gateway, using a gateway API key. `aether claude-code setup` is an alias and takes the same flags.

```bash
aether setup claude-code --key "$KEY" --dry-run     # show the diff, change nothing
aether setup claude-code --key "$KEY"               # ~/.claude/settings.json
aether setup claude-code --scope local              # ./.claude/settings.local.json (not committed), key from $AETHER_API_KEY
aether setup claude-code --scope project            # ./.claude/settings.json, key from $AETHER_API_KEY
aether setup claude-code --gateway-url https://gateway.internal:8080
```

- The setting is merged into the existing file. Other settings and other `env` entries are kept, and only the two gateway variables are set. Re-running with the same values changes nothing.
- A settings file that isn't valid JSON, or whose `env` isn't an object, is left untouched, and the command exits 1 with `SETTINGS_INVALID`.
- `--dry-run` prints a diff with the token redacted.
- Project settings are usually committed to version control, so `--scope project` warns that the file now contains an API key. Prefer `--scope local` for a per-repository setup: Claude Code reads `.claude/settings.local.json` and it is not meant to be committed.

Restart Claude Code after running setup.

#### setup openai-sdk

The official OpenAI SDKs read their base URL from `OPENAI_BASE_URL` and their key from `OPENAI_API_KEY` ([Python](https://github.com/openai/openai-python), [Node](https://github.com/openai/openai-node)), and so do the many tools built on them. There is no config file, so the command prints exports. The base URL is the gateway URL plus `/v1`, and the SDK's chat calls then go to `POST /v1/chat/completions`. Use a route alias from `routing.yaml` as the model.

```bash
eval "$(aether setup openai-sdk --shell bash)"                 # key from $AETHER_API_KEY
aether setup openai-sdk --key "$KEY" --shell fish | source
aether setup openai-sdk --key $KEY --shell powershell | Invoke-Expression
```

The output for `--shell bash` looks like this:

```bash
export OPENAI_BASE_URL='http://localhost:8080/v1'
export OPENAI_API_KEY='aeth_...'
```

The key is printed in clear, because the lines are meant to be evaluated. Don't paste them into shared logs.

#### setup codex

[Codex CLI](https://developers.openai.com/codex) is configured in `config.toml` under `$CODEX_HOME` (default `~/.codex`). Custom endpoints are declared as a `[model_providers.<id>]` table and selected with the top-level `model_provider` key ([advanced configuration](https://developers.openai.com/codex/config-advanced)). Codex only speaks the OpenAI Responses API to custom providers (`wire_api = "responses"`; the older `"chat"` value has been removed, see [openai/codex#7782](https://github.com/openai/codex/discussions/7782)), so Codex traffic goes to `POST /v1/responses`.

```bash
aether setup codex --dry-run                                  # show the diff, change nothing
aether setup codex --gateway-url https://gateway.internal:8080
export AETHER_API_KEY=aeth_...                                # Codex reads the key from here
```

The command sets `model_provider = "aether"` and writes this table:

```toml
[model_providers.aether]
name = "Aether Gateway"
base_url = "http://localhost:8080/v1"
env_key = "AETHER_API_KEY"
wire_api = "responses"
```

- The key is never written to the file. Codex reads it from the variable named by `env_key`, so `--key` is not taken and no key is needed to run the command.
- Everything else in `config.toml` is kept. An existing `model_provider` line is replaced, an existing `[model_providers.aether]` table is replaced, and other tables (profiles, MCP servers, other providers) are left as they are. Re-running with the same URL changes nothing.
- Codex ignores provider settings in project-level `.codex/config.toml`, so there is no `--scope`.
- The edit is line-based. A file with a malformed table header, or with multi-line strings (`"""` or `'''`), is left untouched and the command exits 1 with `SETTINGS_INVALID`.
- Set the model in Codex to a route alias from `routing.yaml`.

#### setup aider

[Aider](https://aider.chat/docs/llms/openai-compat.html) talks to OpenAI-compatible endpoints through `OPENAI_API_BASE` and `OPENAI_API_KEY`, so the command prints exports. Aider then sends `POST /v1/chat/completions` to the gateway. Run Aider with `--model openai/<route-alias>`, where the `openai/` prefix tells it to use the OpenAI-compatible endpoint.

```bash
eval "$(aether setup aider)"
aider --model openai/default
```
