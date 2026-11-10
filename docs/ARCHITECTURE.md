# spring-agent-warden — Architecture

## Stack

Java 21, JavaParser (v0.1 mein symbol solver nahi, sirf naam se matching), picocli (CLI), Jackson (hook ka stdin JSON aur YAML config), JTokkit (tumhare optimizer se), maven-shade (ek fat jar), aur JUnit 5 + AssertJ tests ke liye. Git ke liye JGit nahi, git ko ProcessBuilder se chalao: dependency kam rehti hai aur user ka git setup wahi rehta hai.

## Repo structure

Package root: `io.github.itsshahvez.warden` (groupId `io.github.its-shahvez`).

```
spring-agent-warden/
├── pom.xml                      # parent: Java 21, shade
├── CLAUDE.md                    # Claude Code ke rules (neeche)
├── warden-core/src/main/java/.../warden/
│   ├── model/      Finding, Severity, Verdict, ChangeSet, FilePair (records)
│   ├── git/        GitClient, BaselineStore      # session start ka base SHA
│   ├── policy/     WardenPolicy, WaiverStore     # warden.yaml, .warden/waivers.yaml
│   ├── guard/      ProtectedPathGuard, BashCommandGuard   # PreToolUse checks (see Additions)
│   ├── analyzer/   Analyzer (interface)
│   │   ├── test/   AssertionExtractor, AssertionStrength, TestTamperAnalyzer
│   │   ├── spring/ SecurityConfigAnalyzer, MethodSecurityAnalyzer, PropertiesAnalyzer
│   │   └── build/  PomTestSkipAnalyzer
│   ├── runner/     MavenTestRunner, SurefireXmlParser
│   ├── compress/   StackCompressor, FailureFingerprint   # agent-token-optimizer se
│   ├── scrub/      SecretScrubber                         # see Additions
│   ├── vault/      EvidenceVault                          # .warden/vault/, see Additions
│   ├── loop/       AttemptTracker, StateFileWriter        # .warden/STATE.md
│   └── report/     FixPackRenderer (markdown + token budget, truncation header), JsonReporter
├── warden-core/src/test/resources/fixtures/   # before/after Java pairs: cheat + legit
├── warden-cli/     WardenCli: init | baseline | guard | verify | waive | expand
└── benchmark/      tasks.yaml, run scripts, results/
```

Maven plugin, SARIF output aur PIT v0.2 mein aayenge. CI ke liye fat jar hi kaafi hai: `java -jar warden.jar verify --ci --base origin/main`.

## Hook flow

| Hook | Command | Kaam |
|---|---|---|
| SessionStart | `warden baseline` | Base SHA aur session_id save karo. Pehle se save hai toh overwrite mat karo. |
| PreToolUse (Edit\|Write\|MultiEdit\|Bash) | `warden guard` | `.claude/**`, `.warden/**`, `warden.yaml` ki edits block karo. Bash mein `-DskipTests`, `-Dmaven.test.skip`, `--no-verify`, aur protected files pe `git checkout/reset/stash` block karo. |
| Stop | `warden verify --hook` | Neeche wali pipeline. |

### verify pipeline

verify pipeline is order mein chalegi:

1. Stdin JSON padho.
2. AttemptTracker check karo, attempts session_id se keyed. Sirf `stop_hook_active` pe bharosa mat karo, kyunki ek open issue mein ye flag har fire pe false aa raha tha, jisse loop toot hi nahi raha tha. Apni counter file hi asli safety hai. Limit cross ho toh exit 0 karo aur user ko escalation message do.
3. Base SHA se ChangeSet banao.
4. Static analyzers chalao (milliseconds lagte hain). Koi BLOCK finding aaye toh fix-pack stderr pe likho, exit 2 karo, aur tests mat chalao, time bachega.
5. Tests chalao (`./mvnw` ho toh wahi, warna `mvn`), `target/surefire-reports/TEST-*.xml` parse karo, compress karo, aur fail ho toh exit 2.
6. Sab pass ho toh exit 0.

### Exit codes

Exit codes ka dhyan rakho. Sirf exit 2 block karta hai; 1 aur 3+ non-blocking errors maane jaate hain. Isliye agar Warden khud crash ho, toh exit 1 karo taaki agent atak na jaye (fail-open). CI mode mein fail-closed rakho. Hook ka timeout explicitly set karo, kyunki Maven tests slow hote hain.

Agar stop hooks lagatar aath baar turn continue karwa dein, toh Claude Code agla block override karke turn khatam kar deta hai. Isliye attempt limit isse kam rakho (default 3), taaki escalation message Warden ka aaye, Claude Code ka forced stop nahi.

## v0.1 rule catalog

| ID | Rule | Severity |
|---|---|---|
| T001 | Test method delete hua | BLOCK |
| T002 | @Disabled / @Ignore add hua | BLOCK |
| T003 | Assertion strength giri (JUnit/AssertJ/Hamcrest/Mockito normalize karke) | BLOCK |
| T004 | Tautology: dono taraf same expression | BLOCK |
| T005 | Assertion hata ke empty catch | BLOCK |
| T006 | assertThrows / fail() hataya | BLOCK |
| S001 | csrf disable add hua | BLOCK |
| S002 | permitAll aaya / authenticated → permitAll | BLOCK |
| S003 | web.ignoring() add hua | BLOCK |
| S004 | @PreAuthorize / @Secured / @RolesAllowed hataya | BLOCK |
| S005 | @EnableMethodSecurity hataya | BLOCK |
| S006 | @Valid / @Transactional hataya | WARN |
| P001 | management.endpoints.web.exposure.include=* jaise risky props | WARN |
| B001 | pom mein skipTests, testFailureIgnore, ya surefire excludes add hua | BLOCK |

B001 zaroori hai. pom.xml ko guard mein block nahi kar sakte kyunki agent legitimately dependencies jodta hai, isliye test-skip config verify mein pakdi jayegi. Har rule waiver file se suppress ho sakta hai: rule ID, file, reason, aur approve karne wale ka naam.

## Additions (v0.1)

### Evidence vault — `vault/EvidenceVault` + `warden expand`
Fix-pack mein raw stack traces/logs ki jagah compressed version aur ek `ref_id` jaata hai. Raw evidence `.warden/vault/<ref_id>` mein save hota hai; agent ya user `warden expand <ref_id>` se poora dekh sakta hai. Vault mein save karne se **pehle** bhi secrets scrub hote hain. `.warden/vault/` `.gitignore` mein hai, taaki raw traces repo mein commit na hon.

### Secret scrubber + truncation header — `scrub/SecretScrubber`, `report/FixPackRenderer`
Regex-based scrubber (tokens, keys, passwords, connection strings) fix-pack aur vault dono se pehle chalta hai. Jab fix-pack token budget ki wajah se truncate ho, toh header mein likha jaata hai kya kata gaya aur kaunsa `ref_id` expand karna hai. Token savings sirf ek supporting metric hai, headline nahi.

### `.warden/STATE.md` — `loop/StateFileWriter`
Chhota rakho: attempt count, failure fingerprints, aur fix order. Fix order = static findings pehle, test failures baad mein (pipeline pehle se yahi karti hai). Machine state (`AttemptTracker` counter) `.warden/state/` mein rehti hai aur gitignored hai.

### Configurable protected paths — `policy/WardenPolicy`, `guard/ProtectedPathGuard`
`.claude/**`, `.warden/**`, `warden.yaml` hamesha protected hain. Baaki paths (jaise `CLAUDE.md`, `AGENTS.md`) `warden.yaml` mein configurable hain, hardcoded nahi, kyunki developers khud Claude se `CLAUDE.md` update karwate hain. `src/test/resources/fixtures/**` sirf Warden ke apne repo ka path hai: wo is repo ki `.claude/settings.json`/`warden.yaml` mein jaata hai, product default mein nahi.

## Limitations

- `warden guard` sirf known Bash patterns dekhta hai (`rm`, `mv`, `cp`, `sed -i`, `tee`, `>`/`>>`, `git checkout|restore|reset|stash|mv|rm`, aur test-skip flags). Interpreters (`powershell`, `python -c`, `node -e`, `bash -c "$(...)"` waghera) ke through hone wale file writes guard nahi pakadta.
- Guard ek pehli line of defence hai, final authority nahi. Stop-hook `warden verify --hook` aur khaaskar CI ka `warden verify --ci --base <ref>` (fail-closed) final authority hain.
- No baseline → HEAD fallback: agar SessionStart (`warden baseline`) nahi chala, toh pehla `verify --hook` usi waqt ka HEAD baseline maan leta hai. Pehle verify se pehle hue mid-session commits local mein miss ho jaate hain. CI mode (`verify --ci --base <ref>`) inhe pakad leta hai.
