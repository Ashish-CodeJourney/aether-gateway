---
title: CLI (aether)
sidebar:
  order: 4
---

`aether` is a command-line client for the gateway's [admin API](/docs/usage/#admin-api). It manages API keys, inspects and reloads routing, reports cost, follows the request log, and configures Claude Code to send its traffic through the gateway.

It talks to the gateway over HTTP only and has no dependency on the server modules.

## Install

### From a release

Each release attaches `aether-cli-<version>.tar.gz` (the launcher in `bin/`, the jar in `lib/`) and a `.sha256` checksum file to its [GitHub release](https://github.com/Ashish-CodeJourney/aether-gateway/releases). It needs Java 25 on your `PATH` or in `JAVA_HOME`.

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

Build the self-contained jar and use the launcher script (Java 25 required):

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
| 78 | Configuration missing or unreadable (no admin key, no API key for `claude-code setup`) |

## Commands

### keys

```bash
aether keys list                                  # ID, NAME, PREFIX, STATUS, TAGS
aether keys create --name ci --tag team-a --rps-limit 10 --monthly-token-budget 5000000
aether keys revoke <id>
```

`keys create` prints the raw key on stdout, and only the raw key, so it can be captured directly:

```bash
KEY=$(aether keys create --name ci)
```

The gateway only shows the raw key once. It can never be retrieved again.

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
```

`--since` accepts a relative window (`30d`, `12h`, `45m`), a date (`2026-11-01`, read as midnight UTC) or an ISO instant. Rows are sorted by cost, highest first. The table view adds a `TOTAL` row, and `--json` includes `from`, `to`, `groupBy`, `rows` and `totals`.

`--key` asks the gateway for that key's usage only (`/admin/usage?apiKeyId=`), so it combines with any `--group-by`. Without `--group-by` it groups by key.

### tail

```bash
aether tail                            # last 10 requests, then follow
aether tail --model claude --key ci    # filter; --model matches the model or the route alias
aether tail --json | jq 'select(.status != "OK")'
```

There is no streaming endpoint, so `tail` polls `GET /admin/requests` every `--interval` (default `2s`) and prints only entries it has not printed before, oldest first. Each poll fetches up to `--limit` (default 100) entries. If a poll returns a full page with no overlap with the previous one, some requests may have been missed, and `tail` warns on stderr. If that happens, raise `--limit` or lower `--interval`. Temporary failures are reported on stderr and polling continues. A rejected admin key stops `tail` with exit code 77.

Plain columns are: createdAt, id, status, apiKeyId, routeAlias, provider, model, cacheOutcome, inputTokens, outputTokens, costUsd, totalMs.

### claude-code setup

Points [Claude Code](https://docs.claude.com/en/docs/claude-code) at the gateway by setting `ANTHROPIC_BASE_URL` and `ANTHROPIC_AUTH_TOKEN` in the `env` block of its `settings.json`. Claude Code then sends its Anthropic Messages API traffic (`POST /v1/messages`) to the gateway, using a gateway API key.

```bash
aether claude-code setup --key "$KEY" --dry-run     # show the diff, change nothing
aether claude-code setup --key "$KEY"               # ~/.claude/settings.json
aether claude-code setup --scope local              # ./.claude/settings.local.json (not committed), key from $AETHER_API_KEY
aether claude-code setup --scope project            # ./.claude/settings.json, key from $AETHER_API_KEY
aether claude-code setup --gateway-url https://gateway.internal:8080
```

- `--key` defaults to `AETHER_API_KEY`. `--gateway-url` defaults to the configured `aether` URL.
- The setting is merged into the existing file. Other settings and other `env` entries are kept, and only the two gateway variables are set. Re-running with the same values changes nothing.
- A settings file that isn't valid JSON, or whose `env` isn't an object, is left untouched, and the command exits 1 with `SETTINGS_INVALID`.
- `--dry-run` prints a diff with the token redacted. Combine it with `--json` to get the planned change as data.
- Project settings are usually committed to version control, so `--scope project` warns that the file now contains an API key. Prefer `--scope local` for a per-repository setup: Claude Code reads `.claude/settings.local.json` and it is not meant to be committed.

Restart Claude Code after running setup.
