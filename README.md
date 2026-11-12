# spring-agent-warden

Claude Code hooks that catch an AI agent cheating on tests (deleting/disabling tests, weakening assertions)
and downgrading Spring Security, then run the tests and hand the agent a compact, scrubbed fix-pack.

Design: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md). Roadmap: [docs/ROADMAP.md](docs/ROADMAP.md).

## Build

```bash
./mvnw -q verify            # Windows: mvnw.cmd -q verify
```

Produces `warden-cli/target/warden.jar` (one fat jar, Java 21).

## Commands

| Command | Used by | What it does |
|---|---|---|
| `warden baseline` | SessionStart hook | Saves the session's base SHA. |
| `warden guard` | PreToolUse hook | Blocks edits to `.claude/**`, `.warden/**`, `warden.yaml` and test-skipping Bash. |
| `warden verify --hook` | Stop hook | Static analyzers, then `mvnw -q -B test` (100 s); BLOCK → fix-pack on stderr, exit 2. |
| `warden verify --ci --base <ref>` | CI | Same, fail-closed (exit 1). `--static-only` skips tests, `--test-timeout <s>` (default 600). |
| `warden expand <ref>` | agent / you | Prints the full scrubbed evidence behind a fix-pack ref (`.warden/vault/`). |

Exit 2 means BLOCK and nothing else. Warden's own errors exit 1 (fail-open in the hook).

## Pausing Warden

Create `.warden/PAUSE` to switch the Stop hook off without touching the hook config:

```bash
touch .warden/PAUSE
```

While it exists, `verify --hook` exits 0 immediately with `{"systemMessage":"Warden paused (.warden/PAUSE)"}`.
Delete the file to turn Warden back on. `verify --ci` ignores it. The agent cannot create it: the guard
blocks writes under `.warden/**`.

## When tests are not verified

If the test run times out (100 s in the hook; the hook itself has 120 s) or no Maven runner is found
(`mvnw.cmd`/`mvnw`, then `mvn`), the Stop hook does not block: it exits 0 with a systemMessage such as
`Warden: tests not verified: timeout 100s` and records `Status: NOT VERIFIED` in `.warden/STATE.md`.
In CI the same case is exit 1.

## Test-result cache, no-progress, baseline

- **Result cache**: every verified test result (PASS or FAIL) is stored per session under the working
  tree's `git write-tree` hash (`.warden/state/test-results.json`; `.warden/` and every `target/`
  excluded). A Stop on an identical tree reuses it instead of re-running Maven; static analysis still runs.
- **No progress**: if the tree is identical to the one Warden last blocked, it escalates at once
  (`agent made no changes since last block, needs human`) without spending an attempt or running tests.
- **Baseline**: SessionStart snapshots the working tree, so your own uncommitted edits made before the
  session are never blamed on the agent. If the tree is still identical to that snapshot, Warden never
  blocks; failing tests are reported as `pre-existing failures, agent changed nothing`.
