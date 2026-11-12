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
│   ├── git/        GitClient, BaselineStore      # session start ka base SHA + working-tree snapshot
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
│   ├── loop/       AttemptTracker, TestResultCache, StateFileWriter   # .warden/state/, .warden/STATE.md
│   └── report/     FixPackRenderer (markdown + token budget, truncation header), JsonReporter
├── warden-core/src/test/resources/fixtures/   # before/after Java pairs: cheat + legit
├── warden-cli/     WardenCli: init | baseline | guard | verify | waive | expand
└── benchmark/      tasks.yaml, run scripts, results/
```

Maven plugin, SARIF output aur PIT v0.2 mein aayenge. CI ke liye fat jar hi kaafi hai: `java -jar warden.jar verify --ci --base origin/main`.

## Hook flow

| Hook | Command | Kaam |
|---|---|---|
| SessionStart | `warden baseline` | session_id ke saath `baseSha` (HEAD, ya zero-commit repo mein empty tree) aur `baseTree` (working-tree snapshot: temp-index `add -A` + `write-tree`, `.warden/` aur har `target/` excluded) save karo. Pehle se save hai toh overwrite mat karo. Purani SHA-only entries (sirf `baseSha`) waise hi padhi jaati hain. |
| PreToolUse (Edit\|Write\|MultiEdit\|Bash) | `warden guard` | `.claude/**`, `.warden/**`, `warden.yaml` ki edits block karo. Bash mein `-DskipTests`, `-Dmaven.test.skip`, `--no-verify`, aur protected files pe `git checkout/reset/stash` block karo. |
| Stop | `warden verify --hook` | Neeche wali pipeline. |

### verify pipeline

verify pipeline is order mein chalegi:

1. Stdin JSON padho.
1.5. `.warden/PAUSE` file exist kare toh turant exit 0 + stdout `{"systemMessage":"Warden paused (.warden/PAUSE)"}`
   (git/analysis se pehle). User ka escape hatch: `touch .warden/PAUSE`, hatane pe Warden wapas on.
   `verify --ci` PAUSE ignore karta hai (CI authority hai).
2. AttemptTracker check karo, attempts session_id se keyed. Sirf `stop_hook_active` pe bharosa mat karo, kyunki ek open issue mein ye flag har fire pe false aa raha tha, jisse loop toot hi nahi raha tha. Apni counter file hi asli safety hai. Limit cross ho toh exit 0 karo aur user ko escalation message do.
3. Diff base = baseline ka `baseTree` (SessionStart working tree), warna `baseSha` (purani entry / HEAD
   fallback). `baseTree` object gc ho chuka ho toh `baseSha` + stderr note. Is base se ChangeSet aur current
   tree hash (`git write-tree`, `.warden/` aur `**/target/**` excluded, gitignore ho ya na ho) ek hi temp index se.
   Static rules isliye sirf agent ke changes dekhte hain, user ke pre-session uncommitted edits nahi.
3.5. No-progress: current tree == is session ke last BLOCK ka tree (`attempts.json` → `lastBlockTree`) → attempt
   count nahi badhta, tests nahi chalte, turant exit 0 + systemMessage
   `"Warden: agent made no changes since last block, needs human. ..."`, STATE.md `ESCALATED (no progress)`.
4. Static analyzers chalao (milliseconds lagte hain). Koi BLOCK finding aaye toh fix-pack stderr pe likho, exit 2 karo, aur tests mat chalao, time bachega.
5. Result cache (`.warden/state/test-results.json`, per session, tree hash → result, max 16 trees): same tree ka
   PASS **ya FAIL** pehle se hai → tests dobara nahi, cached result use hota hai (failures scrub karke store).
   Sirf verified results cache hote hain (PASSED/FAILED/no pom), timeout/runner-missing kabhi nahi. Naya FAIL
   session ke cached PASS hata deta hai.
6. Tests chalao (`MavenTestRunner`): Windows pe `mvnw.cmd`, warna `./mvnw`; wrapper na ho ya start na ho
   (non-zero exit, koi Maven output nahi, koi report nahi) toh `mvn` fallback. Args `-q -B test`, timeout 100s
   (hook ka 120s). Run se pehle saari `**/target/surefire-reports` delete; sirf run ke baad wali `TEST-*.xml`
   (saare modules) padhi jaati hain. Compile error pe XML nahi banti, toh Maven output ke
   `[ERROR] File.java:[l,c] msg` se COMPILE findings. Failures → TEST findings (`TEST|Class#method` fingerprint
   mein), compress + scrub → fix-pack (600 cl100k tokens) stderr pe, exit 2. BLOCK pe tree hash `lastBlockTree` mein.
6.5. Current tree == baseline tree (agent ne kuch nahi badla) → kabhi BLOCK nahi: tests fail hon toh exit 0 +
   systemMessage `"Warden: pre-existing failures, agent changed nothing ..."`, STATE.md `PRE-EXISTING FAILURES`,
   attempts untouched.
7. Timeout / runner missing → exit 0 + stdout systemMessage `"Warden: tests not verified: timeout 100s"`,
   STATE.md mein `Status: NOT VERIFIED`. (CI mein exit 1.)
8. Sab pass ho toh exit 0, attempts (aur `lastBlockTree`) reset, result cache mein PASS.

`verify --ci`: tests by default (timeout 600s), `--static-only` se skip, `--test-timeout <s>` override.

### Fix-pack format

```
Warden BLOCK (attempt 1/3, attempts left: 2)
Raw: X tokens -> Fix-pack: Y tokens | stripped N frames | full: warden expand WARDEN-<hex>
Runner: mvnw.cmd            (ya: mvn (fallback: mvnw.cmd failed to start: ...))
...
BLOCK findings → Compile errors → Test failures → Build failure → WARN findings
+K more omitted (token budget): warden expand WARDEN-a, WARDEN-b; everything: warden expand WARDEN-<run>
```

Har item ~45% budget tak capped (beech se kaata jaata hai: pehli line aur root cause rehte hain); budget cross ho
toh neeche ke items kaate jaate hain aur unke refs diye jaate hain. Same failure (same root cause + top app frame)
kai tests mein ho toh ek item ("same failure in N tests"). StackCompressor `org.springframework.*`, `jdk.internal.*`,
`java.lang.reflect.*`, `sun.*`, `org.junit.*`, Surefire, Tomcat, aur JDK stream plumbing frames strip karta hai;
Caused-by chain mein beech ke causes ek line, root cause apne app frames ke saath.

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
- No baseline → HEAD fallback: agar SessionStart (`warden baseline`) nahi chala, toh pehla `verify --hook` usi waqt ka HEAD baseline maan leta hai (working-tree snapshot nahi, warna agent ke edits baseline mein aa jaate). Pehle verify se pehle hue mid-session commits local mein miss ho jaate hain, aur user ke pre-session uncommitted edits agent ke maane jaate hain. CI mode (`verify --ci --base <ref>`) commits pakad leta hai.
- Baseline tree aur result-cache trees `write-tree`/`add -A` se bane **unreferenced** objects hain. `git gc`
  inhe `gc.pruneExpire` (default ~2 hafte) ke baad prune kar sakta hai. Usse lambi session mein baseline tree
  gayab ho sakta hai → Warden session-start HEAD pe fall back karta hai (stderr note), aur tab pre-session
  uncommitted edits agent ke maane jaate hain. Cached result sirf ek tree hash key hai, isliye uska gc se koi nuksaan nahi.
- Pre-session failing test + agent edits elsewhere → still blocked (tree baseline se alag hai, aur Warden ko
  pata nahi ki failure pehle se thi). v0.2: background baseline test run at SessionStart. Workaround: `.warden/PAUSE`.
- Result cache tree hash pe bharosa karta hai: tree ke bahar ke changes (gitignored files, `target/`, `~/.m2`,
  env) nahi dikhte, aur flaky test us tree ke liye apna pehla result rakhta hai. Fresh run chahiye toh
  `.warden/state/test-results.json` delete karo (user; guard agent ko `.warden/**` se rokta hai).
- `.warden/PAUSE` hook ko poori tarah band karta hai. Guard `.warden/**` writes block karta hai, isliye agent
  khud PAUSE nahi bana sakta (known Bash patterns ke through); CI PAUSE ignore karta hai.
- Pom-less repo (koi `pom.xml` root pe nahi) → tests "skipped (no pom.xml)", PASS. Gradle v0.1 mein nahi.
- `SecretScrubber` regex-based hai: known shapes (Bearer, `password=`/`secret=`/`api_key=`, URL creds, AKIA, PEM)
  pakadta hai, arbitrary high-entropy strings nahi.
- Maven wrapper: repo ka `mvnw.cmd` wrapper 3.3.4 + ek patch hai (`.Target[0]` null-index bug, fresh
  `MAVEN_USER_HOME` pe). Wrapper upgrade karte waqt woh patch dobara check karo; `MavenTestRunnerTest`
  (Windows) space wale paths ke saath asli `mvnw.cmd` chala ke ise pakadta hai.
