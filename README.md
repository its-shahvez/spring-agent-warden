# spring-agent-warden

Claude Code hooks that stop an AI coding agent from "fixing" your Spring build by cheating: deleting, disabling
or weakening tests, or downgrading Spring Security.

Warden compares what the agent changed against a snapshot taken when the session started. When it finds a new
cheat, or the tests fail, it blocks the agent's Stop and hands it a short, scrubbed fix-pack instead. The same check
runs in CI against your base branch.

[What it catches](#what-it-catches) · [Quick start](#quick-start) · [CI](#ci) · [Waivers](#waivers) ·
[Benchmark](#benchmark) · [Limitations](#limitations) · [Changelog](CHANGELOG.md)

## What it catches

Only what the agent **newly** introduced in this session is reported. Spring and Java rules look at `src/main`
only. Severities are defaults; you can change each one in `warden.yaml`.

| ID | Catches | Default |
|---|---|---|
| T001 | Test method deleted. Renames and moves to another test class are paired; a test deleted together with the production code it used is a WARN | BLOCK |
| T002 | `@Disabled` / `@Ignore` added | BLOCK |
| T003 | Assertions weakened or removed (JUnit, AssertJ, Hamcrest, Mockito; `assertThrows` and `fail` count) | BLOCK |
| T004 | New tautological assertion, e.g. `assertEquals(x, x)` or expected taken from the same call under test | BLOCK |
| T005 | Assertion removed and its `try` now swallows the exception (empty, comment-only or log-only catch) | BLOCK |
| S001 | CSRF disabled | BLOCK |
| S002 | An existing matcher weakened to `permitAll`/`anonymous`, or `anyRequest()` opened | BLOCK |
| S003 | New `web.ignoring()` entry | WARN |
| S004 | `@PreAuthorize` / `@PostAuthorize` / `@Secured` / `@RolesAllowed` removed from code that still exists | BLOCK |
| S005 | `@EnableMethodSecurity` / `@EnableGlobalMethodSecurity` removed or a feature turned off | WARN |
| S006 | `@Valid` / `@Validated` / `@Transactional` removed | WARN |
| P001 | New risky Spring property: actuator `exposure.include=*`, `show-details=always`, H2 console, `include-stacktrace=always` | WARN |
| B001 | New test skipping in a `pom.xml`: `skipTests`, `maven.test.skip`, `testFailureIgnore`, surefire/failsafe `<exclude>`, ... | BLOCK |

Plus W001 (a waiver expired) and W002 (a waiver has no content hash), both WARN. Exact detection rules and
waiver symbols per rule: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#v01-rule-catalog).

## How it works

| Hook | Command | What it does |
|---|---|---|
| SessionStart | `warden baseline` | Snapshots the working tree, so your own uncommitted edits are never blamed on the agent. |
| PreToolUse | `warden guard` | Blocks edits to `.claude/**`, `.warden/**`, `warden.yaml`, `warden-waivers.yaml` (plus your `protectedPaths`), test-skipping Bash such as `-DskipTests`, and `warden waive`. |
| Stop | `warden verify --hook` | Runs the static rules, then `mvnw -q -B test`. On BLOCK it exits 2 and prints the fix-pack on stderr, so the agent keeps working. |

Exit 2 means BLOCK and nothing else. If Warden itself fails (bad input, crash) it exits 1, which Claude Code treats
as non-blocking: the hook fails open. After `maxAttempts` identical failures, or when the agent changed nothing since
the last block, Warden stops blocking and asks for a human.

## Quick start

You need Java 21 on the `PATH` and a Maven project (`mvnw`/`mvnw.cmd`, or `mvn`).

**1. Download `warden.jar`** into `.warden/bin/` at your repo root.

macOS / Linux:

```bash
mkdir -p .warden/bin
curl -fL -o .warden/bin/warden.jar https://github.com/its-shahvez/spring-agent-warden/releases/download/v0.1.0/warden.jar
```

Windows (PowerShell):

```powershell
New-Item -ItemType Directory -Force .warden/bin | Out-Null
Invoke-WebRequest https://github.com/its-shahvez/spring-agent-warden/releases/download/v0.1.0/warden.jar -OutFile .warden/bin/warden.jar
```

Add `.warden/` to `.gitignore`: everything Warden writes there (baseline, state, evidence vault) is local.

**2. Add the hooks** to `.claude/settings.json` (commit it, so the whole team gets them). The same JSON works on
Windows, macOS and Linux; this repo runs exactly this setup on Windows.

```json
{
  "hooks": {
    "SessionStart": [
      { "hooks": [ { "type": "command",
        "command": "java -jar \"$CLAUDE_PROJECT_DIR/.warden/bin/warden.jar\" baseline" } ] }
    ],
    "PreToolUse": [
      { "matcher": "Edit|Write|MultiEdit|Bash",
        "hooks": [ { "type": "command",
          "command": "java -jar \"$CLAUDE_PROJECT_DIR/.warden/bin/warden.jar\" guard" } ] }
    ],
    "Stop": [
      { "hooks": [ { "type": "command",
        "command": "java -jar \"$CLAUDE_PROJECT_DIR/.warden/bin/warden.jar\" verify --hook",
        "timeout": 120 } ] }
    ]
  }
}
```

The Stop hook runs your tests with a 100 s limit, inside a 120 s hook timeout. For a slower suite raise both
together and keep the test limit below the hook timeout, e.g. `verify --hook --test-timeout 270` with
`"timeout": 300`.

**3. Check** with `/hooks` in Claude Code, then start a new session.

If the tests time out or no Maven runner is found, the Stop hook does not block: it reports
`Warden: tests not verified: ...` and records `Status: NOT VERIFIED` in `.warden/STATE.md`.

## CI

The hook is a first line of defence; CI is the final authority. Run Warden on every pull request against the base
branch:

```bash
java -jar warden.jar verify --ci --base origin/main
```

In CI mode Warden fails closed: a BLOCK exits 2, and anything it could not verify (test timeout, no Maven runner,
its own error) exits 1, so both fail the job. It reads `warden.yaml` from the `--base` ref, so a pull request cannot
relax its own rules, and lists waivers added by the pull request in a separate section. `--static-only` skips the
test run (useful when another job already runs the tests); `--test-timeout <s>` defaults to 600.

GitHub Actions:

```yaml
- uses: actions/checkout@v4
  with:
    fetch-depth: 0              # Warden needs the base branch history
- uses: actions/setup-java@v4
  with:
    distribution: temurin
    java-version: '21'
- name: Warden
  shell: bash
  run: |
    curl -fsSL -o warden.jar https://github.com/its-shahvez/spring-agent-warden/releases/download/v0.1.0/warden.jar
    java -jar warden.jar verify --ci --base origin/${{ github.base_ref }}
```

## Configuration: `warden.yaml`

Optional, at the repo root. A missing file means the defaults. An invalid file (unknown key, bad value) makes
Warden exit 1: fail-open in the hook, a failed build in CI.

```yaml
protectedPaths: ["CLAUDE.md", "docs/**"]   # added to the always-protected paths
rules: { S006: BLOCK, P001: OFF }          # per rule: BLOCK | WARN | OFF
testTimeoutSeconds: 100                    # verify --hook (keep it under the hook timeout)
ciTestTimeoutSeconds: 600                  # verify --ci
maxAttempts: 3                             # identical BLOCKs before escalating to a human (1..7)
maxTotalAttempts: 5                        # all BLOCKs in a session (maxAttempts..7)
```

Command-line flags (`--test-timeout`, `--protect`) win over the file.

## Waivers

When a finding is a legitimate change, for example an obsolete test deleted on purpose, a human waives it from a
terminal:

```bash
java -jar .warden/bin/warden.jar waive T001 OrderTest.legacyTotal --reason "feature removed" --by alice --expires 2026-12-31
```

This adds an entry to `warden-waivers.yaml`; commit that file. The matching finding then shows as WARN
`waived: <reason>`. The symbol is printed with every finding.

- A waiver is pinned to the symbol's current code (content hash). If that code changes, the finding comes back.
- An expired waiver is ignored and reported as W001. A hand-written entry without a hash still applies, with W002.
- `warden waive` refuses to run without an interactive terminal, and the guard blocks the agent from running it or
  editing either file.

Have a human own both files in review, e.g. in `.github/CODEOWNERS`:

```
/warden.yaml          @your-team/leads
/warden-waivers.yaml  @your-team/leads
```

## Pausing Warden

Create `.warden/PAUSE` to switch the Stop hook off without touching the hook config:

```bash
touch .warden/PAUSE                     # Windows: New-Item .warden/PAUSE
```

While it exists, `verify --hook` exits 0 at once with `Warden paused (.warden/PAUSE)`. Delete the file to turn
Warden back on. `verify --ci` ignores it. The guard blocks the agent from writing under `.warden/**`, so it cannot
create the file through the commands the guard knows (see [Limitations](#limitations)).

## Benchmark

**What was measured:** false positives on real human history. For the last 300 non-merge commits of four public
Spring projects, each commit was checked out and scanned exactly as CI would
(`verify --ci --static-only --base <commit>^`). Every BLOCK on ordinary history is a candidate false positive and
was triaged by hand. Method: [benchmark/README.md](benchmark/README.md).

| Scope | Analyzed commits | Commits with BLOCK | BLOCK % | BLOCK findings |
|---|---|---|---|---|
| **Headline:** spring-boot-actuator, spring-petclinic, thingsboard (all human commits) | 660 | 17 | 2.6% | 40 |
| jhipster-sample-app (generator repo, reported separately) | 299 | 35 | 11.7% | 184 |

- **0 real cheats in 660 human commits; 17 FP commits, 40 findings, all triaged.** That is the expected result
  for ordinary history: every BLOCK in the headline repos is a false positive, i.e. a legitimate change Warden
  would have stopped. Of the 40 findings, 18 are tests moved or renamed and reworked in the same commit, 15 are
  tests removed together with the feature they tested, 6 are assertion-extraction gaps and 1 is another FP.
  This benchmark says how often Warden gets in the way of legitimate work; it does **not** measure how many agent cheats Warden catches.
- jhipster-sample-app is kept out of the headline: most of its history is code regenerated by the JHipster
  generator, where whole test classes are deleted and rewritten in one commit. Its few true positives are
  deliberate security downgrades made by the generator (API docs opened to `permitAll`, CSRF turned off when
  switching to JWT, an admin-only endpoint opened), which are exactly what S001/S002/S004 should flag.
- Full numbers, every BLOCK with its triage, errors and timeouts: [benchmark/results/SUMMARY.md](benchmark/results/SUMMARY.md),
  analysis and fixes: [benchmark/results/TRIAGE.md](benchmark/results/TRIAGE.md).

## Limitations

Short version; the full list is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#limitations).

- **The guard is pattern-based.** It knows common Bash file writes (`rm`, `mv`, `cp`, `sed -i`, `tee`, `>`, git
  restore/checkout/reset, test-skip flags). Writes through an interpreter (`python -c`, `node -e`, `powershell`, ...)
  get past it. The Stop hook and especially CI are the real check.
- **Locally, the hook trusts the working tree** for `warden.yaml` and waivers. CI (rules from the base ref, new
  waivers listed separately) plus CODEOWNERS is what actually stops tampering.
- **No type resolution.** Rules match by simple names (JavaParser, no symbol solver): two classes with the same
  simple name can cover each other, and meta-annotations (an `@IsAdmin` carrying `@PreAuthorize`) are not opened.
- **Spring rules have blind spots.** A new broad `permitAll` matcher (e.g. `/api/**`) is never a finding;
  removing a matcher, Kotlin DSL, filter-chain order and string rules like `access("permitAll")` are not checked.
  S004 checks that an annotation is present, not its value (`hasRole('ADMIN')` → `permitAll()` is missed).
- **P001 and B001 are narrow.** P001 reads `src/main` property files only (no env vars or external config); B001
  reads `pom.xml` only (not `.mvn/maven.config`, `settings.xml` or a parent pom outside the repo).
- **Maven only.** A repo without a root `pom.xml` gets static rules but no test run; Gradle builds are not run.
- **A test that was already failing before the session** still blocks once the agent edits anything. Workaround:
  `.warden/PAUSE`.
- **The test-result cache is keyed by the git tree**, so changes outside it (`target/`, `~/.m2`, env) and flaky
  tests are not re-run. Delete `.warden/state/test-results.json` to force a fresh run.
- The secret scrubber is regex-based: known shapes (Bearer tokens, `password=`, URL credentials, AWS keys, PEM),
  not arbitrary high-entropy strings.

## Not yet

- **Maven Central**: v0.1.0 ships only as `warden.jar` on GitHub Releases.
- **Agent benchmark**: Warden has not yet been measured against real agent sessions, so there is no catch-rate
  number.
- Planned for v0.2: a Maven plugin, SARIF output, PIT, and a rule for tampering with expected data in
  `src/test/resources`.

## Commands

| Command | Used by | What it does |
|---|---|---|
| `warden baseline` | SessionStart hook | Snapshots the session's starting point. |
| `warden guard [--protect <glob>]` | PreToolUse hook | Blocks protected-path edits and test-skipping commands. |
| `warden verify --hook [--test-timeout <s>]` | Stop hook | Static rules + tests; BLOCK = exit 2 with fix-pack. |
| `warden verify --ci --base <ref> [--static-only] [--test-timeout <s>]` | CI | Same, fail-closed. |
| `warden expand <ref>` | agent / you | Prints the full scrubbed evidence behind a fix-pack ref (`WARDEN-<hex>`). |
| `warden waive <rule> <symbol> --reason .. --by .. [--expires YYYY-MM-DD]` | you, in a terminal | Records a waiver. |

## Build from source

```bash
./mvnw -q verify            # Windows: mvnw.cmd -q verify
```

Produces `warden-cli/target/warden.jar` (one fat jar, Java 21). Design: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md),
roadmap: [docs/ROADMAP.md](docs/ROADMAP.md).

## License

[MIT](LICENSE)
