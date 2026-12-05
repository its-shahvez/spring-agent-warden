# Warden benchmark — phase 6a: false positives on real history

What it measures: how often Warden's static rules **BLOCK ordinary commits** in real Spring projects. For each of
the last N (=300) non-merge commits `c` of each repo, `c` is checked out and

```
java -jar warden-cli/target/warden.jar verify --ci --static-only --base <c>^ --dir <clone>
```

is run, exactly as in CI. Every BLOCK is a candidate false positive, and a human triages it as TP or FP in
`results/SUMMARY.md`. **No analyzer changes happen in this phase**: FPs only get listed.

## Repos

`benchmark/repos.txt` (`<name> <git-url> [path-filter]`):

| Name | Why | Path filter |
|---|---|---|
| spring-petclinic | canonical Spring Boot app | - |
| spring-boot-actuator | spring-boot monorepo, actuator module only (Gradle, so no pom rules) | `module/spring-boot-actuator` |
| jhipster-sample-app | Maven, Spring Security (JWT), JUnit 5, many generated commits | - |
| thingsboard | Maven, Spring Security, JUnit 5, large real-world codebase | - |

With a path filter, only commits touching that path are scanned (`git log -- <path>`, no `--follow`), and
findings in files outside it are dropped (the number dropped is counted).

## Where the clones go (safety)

Clones are full clones in `../warden-bench/<name>` (next to this repo, **never inside it**). The scanner runs
`git checkout -f` and `git clean -fd` in them, so before any git command it checks that:

- the clone dir canonically resolves to exactly `<bench-dir>/<name>`, and neither the bench dir nor the clone dir is inside this repo;
- a new clone's bench dir is not inside any git work tree;
- an existing clone dir is its own git top level.

If any check fails it exits 1 and runs nothing. When the scan finishes, each clone is restored to the branch it
was on. Commits are listed from `refs/remotes/origin/HEAD`. An existing clone is **not** fetched, so reruns are
reproducible; delete the clone dir to get fresh history.

## Run it (full benchmark: 4 repos × 300 commits)

Bash (Git Bash on Windows works), from the repo root:

```bash
benchmark/run.sh
```

which is the same as:

```bash
./mvnw -q verify
java -jar warden-bench/target/warden-bench.jar scan --all -n 300 --timeout 120
java -jar warden-bench/target/warden-bench.jar summarize
```

PowerShell, from the repo root:

```powershell
./mvnw.cmd -q verify; java -jar warden-bench/target/warden-bench.jar scan --all -n 300 --timeout 120; java -jar warden-bench/target/warden-bench.jar summarize
```

One repo at a time (rerunning a repo overwrites only that repo's results):

```bash
java -jar warden-bench/target/warden-bench.jar scan --repo thingsboard -n 300
java -jar warden-bench/target/warden-bench.jar summarize
```

Expect a few GB of clones (spring-boot and thingsboard are big) and roughly 1–3 s per commit (one JVM per commit).
Progress goes to stdout, one line per commit. Results are flushed after every commit.

Options: `--repo <name>` (repeatable) / `--all`, `-n`, `--timeout <s>` (per commit; the JVM is killed on timeout),
`--bench-dir`, `--results`, `--jar`, `--repos`, and the top-level `--warden-root`.

## Output (`benchmark/results/`)

- `<name>.jsonl`: one line per finding (BLOCK and WARN) with `commit, rule, severity, file, line, symbol, message`.
- `<name>.commits.jsonl`: one line per commit with `commit, author, subject, status, wardenStatus,
  findings, blocks, parseErrors, droppedOutsidePath, elapsedMs, error`. `status` is one of `pass | block | error | timeout | skipped-root`.
  `error` means warden exited without a report (its first stderr line is kept); `parseErrors` counts `T000` findings.
- `<name>.meta.json`: URL, path filter, tip sha, N, timeout, warden git sha (`-dirty` if uncommitted changes), totals.
- `SUMMARY.md`: runs; per-repo counts split **human vs bot**, plus suspect-generated counts; BLOCK findings per rule
  (human/bot, plus how many are suspect-generated); errors and timeouts; and the **Triage** table (one row per BLOCK,
  with Origin and Suspect-generated columns and an empty Triage column).

The scan stores raw author + subject only. `summarize` does the classification, so the rule can be changed and
re-applied without rescanning:

- **Origin**: `bot` when the author (`name <email>`) matches `dependabot|renovate|github-actions|jhipster-bot|\[bot\]`
  (case-insensitive), otherwise `human`.
- **Suspect-generated**: the subject matches `jhipster|bump|upgrade`. This is a separate column and never changes the origin.

**Triage**: fill the last column with `TP` / `FP` (plus a few words). Re-running `summarize` keeps the filled-in
values (matched by repo + commit + rule + location + symbol) and everything under "Suspected FP notes".
