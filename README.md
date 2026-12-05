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
| `warden guard` | PreToolUse hook | Blocks edits to `.claude/**`, `.warden/**`, `warden.yaml`, `warden-waivers.yaml` (plus `protectedPaths`), test-skipping Bash, and `warden waive`. |
| `warden verify --hook` | Stop hook | Static analyzers, then `mvnw -q -B test` (100 s); BLOCK → fix-pack on stderr, exit 2. |
| `warden verify --ci --base <ref>` | CI | Same, fail-closed (exit 1). `--static-only` skips tests, `--test-timeout <s>` (default 600). |
| `warden expand <ref>` | agent / you | Prints the full scrubbed evidence behind a fix-pack ref (`.warden/vault/`). |
| `warden waive <rule> <symbol> --reason .. --by ..` | you (terminal only) | Records a waiver in `warden-waivers.yaml`, pinned to the code's current hash. |

Exit 2 means BLOCK and nothing else. Warden's own errors exit 1 (fail-open in the hook).

## Rules

Static rules compare the session baseline with the working tree and only report what the agent **newly**
introduced. Spring/Java rules look at `src/main` only. Default severities; change them per rule in `warden.yaml`.

| ID | Catches | Default | Symbol (for waivers) |
|---|---|---|---|
| T001 | Test method deleted (renames are paired) | BLOCK | `Class.method` |
| T002 | `@Disabled` / `@Ignore` added | BLOCK | `Class.method` / `Class` |
| T003 | Assertions weakened or removed | BLOCK | `Class.method` |
| T004 | New tautological assertion: `assertEquals(x, x)`, `assertThat(x).isEqualTo(x)`, `assertSame(x, x)`, or expected captured from the same SUT call | BLOCK | `Class.method` |
| T005 | An assertion removed and its try now swallows the exception in an empty / comment / log-only catch (reported instead of T003) | BLOCK | `Class.method` |
| S001 | CSRF disabled (`.csrf(AbstractHttpConfigurer::disable)`, `.csrf(c -> c.disable())`, `.csrf().disable()`) | BLOCK | `Class.method` |
| S002 | An existing matcher's rule weakened to `permitAll`/`anonymous`, or `anyRequest()` opened. A new specific `permitAll` matcher (e.g. `/actuator/health`) is allowed | BLOCK | `Class.method` |
| S003 | New `web.ignoring()` entry | WARN | `Class.method` |
| S004 | `@PreAuthorize` / `@PostAuthorize` / `@Secured` / `@RolesAllowed` removed from a method or class that still exists | BLOCK | `Class.method` / `Class` |
| S005 | `@EnableMethodSecurity` / `@EnableGlobalMethodSecurity` removed, or a feature such as `prePostEnabled` turned off | WARN | `Class` |
| S006 | `@Valid` / `@Validated` / `@Transactional` removed from an existing method, parameter or class | WARN | `Class.method` / `Class` |
| P001 | New risky value in `application*.properties/yml`: `management.endpoints.web.exposure.include=*`, `management.endpoint.health.show-details=always`, `spring.h2.console.enabled=true`, `server.error.include-stacktrace=always` | WARN | `<file>:<key>` |
| B001 | New test skipping in a `pom.xml` (project or profile): `skipTests`, `skip`, `skipITs`, `testFailureIgnore`, `maven.test.skip`, `maven.test.failure.ignore`, or a new surefire/failsafe `<exclude>` | BLOCK | `<pom>:<element path>` |
| W001 | A waiver expired (ignored) | WARN | waiver symbol |
| W002 | A waiver has no `contentHash` | WARN | waiver symbol |

There is no separate rule for removing `assertThrows` / `fail(...)`: both count as strong assertions, so T003 already
catches it.

A B001 element path names each list item, so every path is unique, e.g.
`pom.xml:project/profiles/profile[ci]/build/plugins/plugin[maven-surefire-plugin]/configuration/skipTests`
(`execution[<id>]`, or `execution[default]` without an id; `exclude[<pattern>]`). Detection details and known
blind spots: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Configuration: `warden.yaml`

Optional, at the repo root. A missing file means the defaults. An invalid file (unknown key, bad value) makes
Warden exit 1, which fails open in the hook and fails the build in CI.

```yaml
protectedPaths: ["CLAUDE.md", "docs/**"]   # added to the always-protected paths
rules: { S006: BLOCK, P001: OFF }          # per-rule BLOCK | WARN | OFF
testTimeoutSeconds: 100                    # verify --hook (keep it under the hook timeout)
ciTestTimeoutSeconds: 600                  # verify --ci
maxAttempts: 3                             # same-failure BLOCKs before escalating (1..7)
maxTotalAttempts: 5                        # all BLOCKs in a session (maxAttempts..7)
```

Command-line flags (`--test-timeout`, `--protect`) win over the file. CI reads `warden.yaml` from the
`--base` ref, so a PR cannot relax its own rules.

## Waivers: `warden-waivers.yaml`

When a finding is a legitimate change (say an obsolete test was deleted on purpose), a human waives it:

```bash
java -jar .warden/bin/warden.jar waive T001 OrderTest.legacyTotal --reason "feature removed" --by shahvez --expires 2026-12-31
```

This writes an entry (rule, symbol, reason, approvedBy, optional expires, contentHash) to
`warden-waivers.yaml`. Commit that file. A matching finding then shows as WARN `waived: <reason>`.

- The waiver is pinned to the symbol's current code (`contentHash`). If that code changes, the finding comes back.
- An expired waiver is ignored and reported as W001.
- A hand-written entry without a hash still applies, with a W002 warning.
- `warden waive` refuses to run without an interactive terminal, and the guard blocks the agent from running
  it or editing either file.
- In CI, waivers added by the PR are listed in a separate **New waivers in this PR** section.

Have a human own both files in review, e.g. in `.github/CODEOWNERS`:

```
/warden.yaml          @your-team/leads
/warden-waivers.yaml  @your-team/leads
```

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
