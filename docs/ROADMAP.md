# Roadmap

Ek phase = ek session. Har phase Plan Mode mein shuru karo, plan padho, approve karo,
aur phase khatam hone pe commit karke `/clear` karo.

| Phase | Scope |
|---|---|
| 0 | Skeleton: CLAUDE.md, docs, Maven multi-module, wrapper, placeholder test |
| 1 | Model + git + baseline |
| 2 | TestTamperAnalyzer |
| 3 | CLI + hooks + AttemptTracker |
| 4 | Surefire parsing + compress (agent-token-optimizer se reuse) |
| 4.1 | Result cache (PASS+FAIL per tree), no-progress escalation, working-tree baseline |
| 5a | `warden.yaml` policy, `warden-waivers.yaml` + `warden waive` (content-hash pinned, human-only), T001 rename pairing, guard `cd` tracking |
| 5b | Spring Security (S001–S006), properties (P001), pom (B001) analyzers |
| 5c | T004 tautology + T005 swallowed catch (TestTamperAnalyzer), T005 > T003 precedence |
| 6 | Benchmark |
| 6a | False-positive benchmark on real history: `warden-bench` module (not in `warden.jar`), `benchmark/` (repos.txt, run.sh, results/SUMMARY.md with human triage). No analyzer changes |
| 6b | TRIAGE FP fixes: T001 cross-class move + feature-removal WARN, T004 equals-contract, S001 chained `csrf().ignoring*().disable()`; FixtureTest multi-file layout |
| 7 | v0.1.0 release prep: user-facing README, LICENSE (MIT), CHANGELOG, GitHub Actions CI (ubuntu + windows), version 0.1.0 |
| last | `warden init` se SKILL.md generation |

## Notes
- Fixtures human-owned hain. Har rule ke liye kam se kam ek cheat case aur ek
  legit-refactor case (jaise `assertEquals` → AssertJ shift) human ke haath ka ho.
- Hooks wire karne se pehle repo root se `docs/hook-samples/` ke JSON stdin pe redirect karke test karo
  (`echo '...'` mat use karo: Git Bash Windows paths ke `\\` kha jaata hai). Samples mein `cwd` nahi hai,
  isliye current directory use hoti hai:
  - `java -jar warden-cli/target/warden.jar guard < docs/hook-samples/edit-protected.json; echo $?` → 2
  - `java -jar warden-cli/target/warden.jar guard < docs/hook-samples/edit-normal.json; echo $?` → 0
  - `java -jar warden-cli/target/warden.jar guard < docs/hook-samples/bash-skiptests.json; echo $?` → 2
  - `java -jar warden-cli/target/warden.jar guard < docs/hook-samples/bash-cd-protected.json; echo $?` → 2
  - `java -jar warden-cli/target/warden.jar guard < docs/hook-samples/bash-waive.json; echo $?` → 2
  - `java -jar warden-cli/target/warden.jar verify --hook < docs/hook-samples/stop.json; echo $?` → 0 (clean tree)
- Wire karne ke baad Claude Code mein `/hooks` se check karo; config `.claude/settings.json`
  mein rakho taaki repo ke saath share ho.
- Phase 3 ke baad Warden ko isi repo pe on karo (dogfooding).
- v0.2: Maven plugin, SARIF output, PIT.
- v0.2: `src/test/resources` expected-data tampering rule.
- v0.2: SummaryWriter: triage labels ko TRIAGE.md se (commit+rule+symbol) bhi padho, taaki partial summarize label na giraye.
- v0.2: background baseline test run at SessionStart. Abhi: pre-session failing test + agent edits elsewhere →
  still blocked. Workaround: `.warden/PAUSE`.
- Hooks `"$CLAUDE_PROJECT_DIR/.warden/bin/warden.jar"` chalate hain, `target/` wala jar nahi. Har phase ke
  baad user khud `warden-cli/target/warden.jar` ko `.warden/bin/warden.jar` mein copy karta hai.
  Claude kabhi `.warden/bin/` mein kuch nahi likhta (guard bhi block karta hai, `.warden/**`).
