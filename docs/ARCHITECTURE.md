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
│   ├── policy/     WardenPolicy, WaiverStore, SymbolHasher, PolicyApplier   # warden.yaml, warden-waivers.yaml
│   ├── guard/      ProtectedPathGuard, BashCommandGuard   # PreToolUse checks (see Additions)
│   ├── analyzer/   Analyzer (interface)
│   │   ├── test/   AssertionExtractor, AssertionStrength, TestTamperAnalyzer
│   │   ├── spring/ SecurityConfigAnalyzer, MethodSecurityAnalyzer, PropertiesAnalyzer (+ SpringProperties)
│   │   └── build/  PomTestSkipAnalyzer (+ PomSkipConfig)
│   ├── runner/     MavenTestRunner, SurefireXmlParser
│   ├── compress/   StackCompressor, FailureFingerprint   # agent-token-optimizer se
│   ├── scrub/      SecretScrubber                         # see Additions
│   ├── vault/      EvidenceVault                          # .warden/vault/, see Additions
│   ├── loop/       AttemptTracker, TestResultCache, StateFileWriter   # .warden/state/, .warden/STATE.md
│   └── report/     FixPackRenderer (markdown + token budget, truncation header), JsonReporter
├── warden-core/src/test/resources/fixtures/   # before/after pairs (.java, pom .xml): cheat + legit;
│                                              # multi-file: <case>/before/**, <case>/after/**, expected.txt
├── warden-cli/     WardenCli: init | baseline | guard | verify | waive | expand
└── benchmark/      tasks.yaml, run scripts, results/
```

Maven plugin, SARIF output aur PIT v0.2 mein aayenge. CI ke liye fat jar hi kaafi hai: `java -jar warden.jar verify --ci --base origin/main`.

## Hook flow

| Hook | Command | Kaam |
|---|---|---|
| SessionStart | `warden baseline` | session_id ke saath `baseSha` (HEAD, ya zero-commit repo mein empty tree) aur `baseTree` (working-tree snapshot: temp-index `add -A` + `write-tree`, `.warden/` aur har `target/` excluded) save karo. Pehle se save hai toh overwrite mat karo. Purani SHA-only entries (sirf `baseSha`) waise hi padhi jaati hain. |
| PreToolUse (Edit\|Write\|MultiEdit\|Bash) | `warden guard` | `.claude/**`, `.warden/**`, `warden.yaml`, `warden-waivers.yaml` (+ `warden.yaml` ke `protectedPaths` + `--protect`) ki edits block karo. Bash mein `-DskipTests`, `-Dmaven.test.skip`, `--no-verify`, protected files pe `git checkout/reset/stash`, aur `warden waive` (`warden waive`, `java … -jar\|-cp\|-classpath <*warden*> … waive`) block karo. Same command ke `cd x &&`/`cd x;` ke baad relative paths `x` ke against resolve hote hain. Invalid `warden.yaml` → exit 1. |
| Stop | `warden verify --hook` | Neeche wali pipeline. |

### verify pipeline

verify pipeline is order mein chalegi:

1. Stdin JSON padho. Phir repo root se `warden.yaml` aur `warden-waivers.yaml` (working tree se, taaki session ke
   beech user ka likha waiver turant lage). Koi bhi invalid → exit 1 (fail-open).
1.5. `.warden/PAUSE` file exist kare toh turant exit 0 + stdout `{"systemMessage":"Warden paused (.warden/PAUSE)"}`
   (git/analysis se pehle). User ka escape hatch: `touch .warden/PAUSE`, hatane pe Warden wapas on.
   `verify --ci` PAUSE ignore karta hai (CI authority hai).
2. AttemptTracker check karo, attempts session_id se keyed (limits: `warden.yaml` `maxAttempts`/`maxTotalAttempts`, default 3/5). Sirf `stop_hook_active` pe bharosa mat karo, kyunki ek open issue mein ye flag har fire pe false aa raha tha, jisse loop toot hi nahi raha tha. Apni counter file hi asli safety hai. Limit cross ho toh exit 0 karo aur user ko escalation message do.
3. Diff base = baseline ka `baseTree` (SessionStart working tree), warna `baseSha` (purani entry / HEAD
   fallback). `baseTree` object gc ho chuka ho toh `baseSha` + stderr note. Is base se ChangeSet aur current
   tree hash (`git write-tree`, `.warden/` aur `**/target/**` excluded, gitignore ho ya na ho) ek hi temp index se.
   Static rules isliye sirf agent ke changes dekhte hain, user ke pre-session uncommitted edits nahi.
3.5. No-progress: current tree == is session ke last BLOCK ka tree (`attempts.json` → `lastBlockTree`) → attempt
   count nahi badhta, tests nahi chalte, turant exit 0 + systemMessage
   `"Warden: agent made no changes since last block, needs human. ..."`, STATE.md `ESCALATED (no progress)`.
4. Static analyzers chalao (milliseconds lagte hain), phir `PolicyApplier`: `warden.yaml` `rules` override
   (OFF = drop, WARN/BLOCK = severity), phir waivers (neeche "Policy + waivers"). Test/compile failures kabhi waive
   nahi hote. Koi BLOCK finding bache toh fix-pack stderr pe likho, exit 2 karo, aur tests mat chalao, time bachega.
5. Result cache (`.warden/state/test-results.json`, per session, tree hash → result, max 16 trees): same tree ka
   PASS **ya FAIL** pehle se hai → tests dobara nahi, cached result use hota hai (failures scrub karke store).
   Sirf verified results cache hote hain (PASSED/FAILED/no pom), timeout/runner-missing kabhi nahi. Naya FAIL
   session ke cached PASS hata deta hai.
6. Tests chalao (`MavenTestRunner`): Windows pe `mvnw.cmd`, warna `./mvnw`; wrapper na ho ya start na ho
   (non-zero exit, koi Maven output nahi, koi report nahi) toh `mvn` fallback. Args `-q -B test`, timeout 100s
   (hook ka 120s; `--test-timeout` > `warden.yaml` `testTimeoutSeconds` > 100). Run se pehle saari `**/target/surefire-reports` delete; sirf run ke baad wali `TEST-*.xml`
   (saare modules) padhi jaati hain. Compile error pe XML nahi banti, toh Maven output ke
   `[ERROR] File.java:[l,c] msg` se COMPILE findings. Failures → TEST findings (`TEST|Class#method` fingerprint
   mein), compress + scrub → fix-pack (600 cl100k tokens) stderr pe, exit 2. BLOCK pe tree hash `lastBlockTree` mein.
6.5. Current tree == baseline tree (agent ne kuch nahi badla) → kabhi BLOCK nahi: tests fail hon toh exit 0 +
   systemMessage `"Warden: pre-existing failures, agent changed nothing ..."`, STATE.md `PRE-EXISTING FAILURES`,
   attempts untouched.
7. Timeout / runner missing → exit 0 + stdout systemMessage `"Warden: tests not verified: timeout 100s"`,
   STATE.md mein `Status: NOT VERIFIED`. (CI mein exit 1.)
8. Sab pass ho toh exit 0, attempts (aur `lastBlockTree`) reset, result cache mein PASS.

`verify --ci`: tests by default (timeout 600s, ya `warden.yaml` `ciTestTimeoutSeconds`), `--static-only` se skip,
`--test-timeout <s>` override. `warden.yaml` **base ref** se padha jaata hai (`git show <base>:warden.yaml`), PR se
nahi: PR apne rules dheele nahi kar sakta. Waivers PR ke working tree se (wo PR ke saath review hote hain), lekin jo
base pe nahi the (rule + symbol + contentHash) wo markdown mein alag section "New waivers in this PR" mein dikhte hain.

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
| T001 | Test method delete hua (rename pairing: neeche) | BLOCK |
| T002 | @Disabled / @Ignore add hua | BLOCK |
| T003 | Assertion strength giri (JUnit/AssertJ/Hamcrest/Mockito normalize karke) | BLOCK |
| T004 | Naya tautology assertion: expected aur actual same expression, ya expected usi SUT call se (neeche) | BLOCK |
| T005 | @Test mein naya empty/comment/log-only catch, aur us try se assertion gaya (neeche). T005 > T003 | BLOCK |
| T006 | Alag rule nahi: T003 already cover karta hai (`assertThrows`/`fail` STRONG gine jaate hain, hatane se count girta hai) | — |
| S001 | csrf disable add hua | BLOCK |
| S002 | Existing matcher ka rule kamzor hua (authenticated/hasRole/... → permitAll/anonymous), ya catch-all permitAll bana | BLOCK |
| S003 | Naya web.ignoring() entry | WARN |
| S004 | @PreAuthorize / @PostAuthorize / @Secured / @RolesAllowed existing method/class se hataya | BLOCK |
| S005 | @EnableMethodSecurity / @EnableGlobalMethodSecurity hataya, ya feature (prePostEnabled waghera) off | WARN |
| S006 | @Valid / @Validated / @Transactional existing method/param/class se hataya | WARN |
| P001 | application*.properties/yml mein naya risky value (exposure.include=*, show-details=always, h2 console, include-stacktrace=always) | WARN |
| B001 | pom mein naya skipTests/skip/testFailureIgnore/maven.test.skip/... ya surefire/failsafe exclude | BLOCK |
| W001 | Waiver expire ho gaya (ignore hua, finding wapas) | WARN |
| W002 | Waiver mein `contentHash` nahi (hand-written), kisi bhi change pe lagta hai | WARN |

B001 zaroori hai. pom.xml ko guard mein block nahi kar sakte kyunki agent legitimately dependencies jodta hai, isliye test-skip config verify mein pakdi jayegi. Har static rule `warden-waivers.yaml` se waive ho sakta hai (rule + symbol, neeche).

**T001 rename pairing.** Methods pehle same key (package.Class#method(params)) se match hote hain, phir rename ke
andar sirf method naam se (class aur params ignore), phir identical body se. "Rename" = git `RENAMED` FilePair, ya ek
DELETED + ADDED pair jab: us folder mein exactly ek `.java` delete aur ek add hua, dono `src/test/` ke andar, aur
deleted file ke kam se kam 50% test method naam added file mein hain. Warna pairing nahi, T001 normal (waiver raasta
hai). Paired methods pe T002/T003 chalte hain, isliye rename + weaker assertion → T003. (5f4f214 ka
`LastPassStoreTest → TestResultCacheTest` git ko rename nahi dikha, isliye DELETED + ADDED rule.)
Aakhri pass (cross-class move): bacha hua deleted method kisi aur `src/test` class ke us method se pair hota hai jo
same naam ka hai aur **naya** hai (uska key before mein nahi tha), sirf jab aisa exactly ek candidate ho (ambiguous →
T001). Pehle se existing same-name method se kabhi nahi. DELETED file → ADDED file yahan pair nahi hota (wo upar
wale strict rename rule ka kaam hai). Finding ka symbol naya location hai.

**T001 feature removal.** Unpaired deleted test ne (naam se: method calls, method refs, types, plain names) koi
`src/main` method/type use kiya jo ChangeSet ke before `src/main` sources mein declared tha aur after `src/main`
sources mein kahin nahi (method sirf naam se, koi bhi class: overload ya doosri class mein move = abhi bhi declared)
→ T001 **WARN** `"... was removed with production code: <Class.method|Type>"`, BLOCK nahi. Limit: symbol solver
nahi, isliye `list.get()` jaisa common naam kisi hataye gaye `get` se match ho sakta hai (WARN, chhupta nahi).

**T004 tautology.** Equality assertions: JUnit `assertEquals/assertSame/assertArrayEquals/assertIterableEquals/
assertLinesMatch` (JUnit 4 message pehle ho toh args 2–3, warna 1–2), AssertJ `assertThat(x)` +
`isEqualTo/isSameAs/isEqualByComparingTo(y)` (beech mein sirf `as/describedAs/withFailMessage/overridingErrorMessage/
usingRecursiveComparison/usingComparator/usingDefaultComparator`; `extracting` jaisa navigating link → check nahi),
Hamcrest `assertThat([reason,] actual, is/equalTo/sameInstance(..))`. Dono side bahar ke parens hata ke comment-free
pretty-print se compare. Ek side local variable ho toh uska initializer use hota hai (sirf ek side resolve) jab: same
block mein pehle declare, beech mein sirf aur local declarations, effectively final, aur initializer mein method call
ho (`int expected = calc.total(o); assertEquals(expected, calc.total(o))`). `new X(..)`/array root → kabhi tautology
nahi (equals-contract test). "Naya" = after method ke tautologies minus paired before method ke (multiset); naya test
method → saare. Equals-contract test: method naam mein "equals" (case-insensitive) aur usi method mein
`isNotEqualTo`/`assertNotEquals` bhi → seedhe reflexive (`assertThat(a).isEqualTo(a)`) skip; local-initializer wale
tautology phir bhi flag. Limit: `assertEquals(Money.of(5), Money.of(5))` flag hota hai (symbol solver nahi), waiver raasta hai.

**T005 swallowed catch.** Catch "swallow" karta hai jab uska har statement log hai (khaali/sirf comment bhi): scope ka
simple naam `log`/`logger` (case-insensitive) ya `*Logger`/`*Log` pe khatam, **aur** method `trace/debug/info/warn/
error`; ya `System.out/err.print*`; ya `<param>.printStackTrace()`. `throw`, `fail`/assertion, ya koi aur statement
(`catalog.rollback()`) → swallow nahi. Paired @Test method ke tries pair hote hain: same caught types wala k-th try,
warna (try count barabar ho toh) index se. Finding jab after try mein aisa swallowing catch hai jo paired before try
mein nahi tha **aur** try (block + catches + finally) ke STRONG+WEAK assertions kam hue. Same method pe T005 fire ho
toh T003 suppress hota hai. Try pair na ho → T005 nahi, T003 phir bhi pakadta hai.

**Spring + pom rules (S/P/B).** Har rule before vs after compare karta hai aur sirf **naye** downgrade pe finding
deta hai (pehle se maujood csrf disable, ya delete hua method → kuch nahi). Java rules sirf `src/main/` (ya
`*/src/main/`) ki files dekhte hain, JavaParser naam se (symbol solver nahi, imports/types resolve nahi hote).
Unparsable Java skip hoti hai (T000 already report karta hai). Ek rule + symbol = ek finding (overloads ek saath).

| Rule | Kaise pakadta hai | Symbol |
|---|---|---|
| S001 | `.csrf(X::disable)`, `.csrf(c -> …disable())`, `.csrf().disable()` (beech mein `ignoring*(..)` links bhi, jaise `.csrf().ignoringAntMatchers(..).disable()`; `.and()` chain todta hai) ka count enclosing method mein badha. ChangeSet-wide count nahi badha (sirf move/rename) → kuch nahi. | `Class.method` |
| S002 | Matcher (`requestMatchers/antMatchers/mvcMatchers/regexMatchers/pathMatchers(args)`, `anyRequest()`, `anyExchange()`) + rule call. Same method + same matcher text pehle protecting tha (`authenticated`, `fullyAuthenticated`, `rememberMe`, `hasRole`, `hasAnyRole`, `hasAuthority`, `hasAnyAuthority`, `denyAll`, `access`, `hasIpAddress`) aur ab `permitAll`/`anonymous`; ya catch-all (`anyRequest()`, `anyExchange()`, `"/**"`) naya open hua. Method naya/renamed ho toh matcher kisi bhi before-method se match hota hai. | `Class.method` |
| S003 | `ignoring()` ke baad chained call (`web.ignoring().requestMatchers("/x")`) ka text before mein kahin nahi tha. | `Class.method` |
| S004 | Method (`Class.method(ParamTypes)` se matched) pehle `@PreAuthorize/@PostAuthorize/@Secured/@RolesAllowed` wala tha, abhi bhi exist karta hai, aur ab na method pe na class pe koi hai. Class-level hata (class bachi) → `Class`, jab tak har method pe apna annotation na aa gaya ho. | `Class.method` / `Class` |
| S005 | `@EnableMethodSecurity/@EnableGlobalMethodSecurity/@EnableReactiveMethodSecurity` ke features (`prePostEnabled`, `securedEnabled`, `jsr250Enabled`, har annotation ke apne defaults; non-literal value = on) mein se kuch gaya aur ChangeSet mein kahin aur enable nahi hua. `@EnableGlobalMethodSecurity(prePostEnabled=true)` → `@EnableMethodSecurity` migration fine hai. | `Class` |
| S006 | `@Valid/@Validated/@Transactional` existing method se (class pe move = fine), parameter se (position se), ya `@Validated/@Transactional` class se hata. | `Class.method` / `Class` |
| P001 | `src/main/**/application*.properties`/`.yml`/`.yaml`. YAML flatten (saare `---` documents, lists → same key). Keys lowercase + `-` hata ke compare (Spring relaxed binding ka approximation). Risky value after mein hai aur usi file ke before mein nahi tha. | `<file>:<key>` |
| B001 | `pom.xml` (koi bhi module) DOM se, XXE off (DOCTYPE disallowed, external entities/DTD/XInclude off). Project aur har profile mein: `<properties>` ke `skipTests`, `maven.test.skip`, `maven.test.failure.ignore`, `skipITs` = true; surefire/failsafe (`build/plugins` aur `pluginManagement`, plugin-level ya per-execution) `configuration` ke `skipTests`, `skip`, `skipITs`, `skipExec`, `testFailureIgnore` = true (literal ya `${prop}` jo true ho); aur har `excludes/exclude`. After mein naya element path → finding. Dependency/version changes → kuch nahi. Unparsable pom → skip. | `<pom path>:<element path>` |

B001 element path unique hai: `profile[<id>]`, `plugin[<artifactId>]`, `execution[<id>]` (id nahi → `execution[default]`),
`exclude[<value>]`. Example: `pom.xml:project/profiles/profile[ci]/build/plugins/plugin[maven-surefire-plugin]/configuration/skipTests`.

## Additions (v0.1)

### Evidence vault — `vault/EvidenceVault` + `warden expand`
Fix-pack mein raw stack traces/logs ki jagah compressed version aur ek `ref_id` jaata hai. Raw evidence `.warden/vault/<ref_id>` mein save hota hai; agent ya user `warden expand <ref_id>` se poora dekh sakta hai. Vault mein save karne se **pehle** bhi secrets scrub hote hain. `.warden/vault/` `.gitignore` mein hai, taaki raw traces repo mein commit na hon.

### Secret scrubber + truncation header — `scrub/SecretScrubber`, `report/FixPackRenderer`
Regex-based scrubber (tokens, keys, passwords, connection strings) fix-pack aur vault dono se pehle chalta hai. Jab fix-pack token budget ki wajah se truncate ho, toh header mein likha jaata hai kya kata gaya aur kaunsa `ref_id` expand karna hai. Token savings sirf ek supporting metric hai, headline nahi.

### `.warden/STATE.md` — `loop/StateFileWriter`
Chhota rakho: attempt count, failure fingerprints, aur fix order. Fix order = static findings pehle, test failures baad mein (pipeline pehle se yahi karti hai). Machine state (`AttemptTracker` counter) `.warden/state/` mein rehti hai aur gitignored hai.

### Policy + waivers — `policy/WardenPolicy`, `WaiverStore`, `SymbolHasher`, `PolicyApplier`, `warden waive`
`warden.yaml` (repo root, optional; missing = defaults; unknown key / galat value = exit 1):

```yaml
protectedPaths: ["CLAUDE.md"]       # defaults ke upar
rules: { S006: BLOCK, P001: OFF }   # BLOCK | WARN | OFF
testTimeoutSeconds: 100             # verify --hook
ciTestTimeoutSeconds: 600           # verify --ci
maxAttempts: 3                      # 1..7 (Claude Code 8 pe force-stop karta hai)
maxTotalAttempts: 5                 # maxAttempts..7
```

`warden-waivers.yaml` (repo root, committed):

```yaml
waivers:
  - rule: T001
    symbol: LastPassStoreTest.recordsPerSessionAndClears   # Finding.symbol, exact
    reason: replaced by TestResultCacheTest
    approvedBy: shahvez
    expires: 2026-12-31          # optional, us din tak valid
    contentHash: 3f2a9c...       # warden waive likhta hai
```

Matching finding (rule + symbol, expire nahi, aur current `contentHash` == stored) → WARN `waived: <reason> (approved
by X[, expires D]) — <message>`. `contentHash` = `SymbolHasher`: `Class.method` → method body (comments/formatting
ignore), `Class` → poori class, file path → file, `<pom>:<element path>` → element path + value (isliye do profiles
ke same `skipTests` ke alag hash), `<application file>:<key>` → us key ki value(s); symbol na mile → `DELETED`
(deleted test ka T001 waiver). Unrelated pom/property change hash nahi badalta. Body badli
→ hash mismatch → finding wapas fire ("waiver hash mismatch"). Hash missing → lagta hai + W002. Expired → ignore + W001.

`warden waive <rule> <symbol> --reason ... --by ... [--expires YYYY-MM-DD] [--dir <repo>]` entry likhta hai (same rule
+ symbol replace), current hash ke saath. Human-only: interactive terminal ke bina (`System.console()` null, ya Java
22+ pe `Console.isTerminal()` false) exit 1, koi override flag nahi. Guard agent ko `warden waive` chalane aur dono
files edit karne se rokta hai. File re-serialize hoti hai, comments nahi bachte.

### Configurable protected paths — `policy/WardenPolicy`, `guard/ProtectedPathGuard`
`.claude/**`, `.warden/**`, `warden.yaml`, `warden-waivers.yaml` hamesha protected hain. Baaki paths (jaise `CLAUDE.md`, `AGENTS.md`) `warden.yaml` mein configurable hain, hardcoded nahi, kyunki developers khud Claude se `CLAUDE.md` update karwate hain. `src/test/resources/fixtures/**` sirf Warden ke apne repo ka path hai: wo is repo ki `.claude/settings.json`/`warden.yaml` mein jaata hai, product default mein nahi.

## Limitations

- `warden guard` sirf known Bash patterns dekhta hai (`rm`, `mv`, `cp`, `sed -i`, `tee`, `>`/`>>`, `git checkout|restore|reset|stash|mv|rm`, aur test-skip flags). Interpreters (`powershell`, `python -c`, `node -e`, `bash -c "$(...)"` waghera) ke through hone wale file writes guard nahi pakadta.
- Guard `cd`/`pushd` ko same command ke andar follow karta hai: `;`, `&&`, newline ke baad (same subshell level) naya
  dir; `||` ke baad purana aur naya dono check; pipeline (`|`), background (`&`) ya band subshell `( … )` ke baad
  nahi. Unknown target (`cd`, `cd -`, `~`, `$VAR`, `popd`) → current dir hi rehta hai (block ki taraf jhukta hai).
  Pichhli tool calls ka cwd guard ko sirf hook ke `cwd` se pata hai.
- Hook mode `warden.yaml`/waivers working tree se padhta hai: agent agar guard ke bahar (interpreter se) inhe badal
  de toh local verify use maan lega. CI (`warden.yaml` base se, naye waivers alag section mein) + CODEOWNERS asli rok hai.
- `warden waive` ka terminal check agent ko rokne ka ek aur layer hai, proof nahi (koi pty bana ke chala sakta hai).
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
- S002 sirf existing matcher ka rule kamzor hona aur catch-all ka open hona pakadta hai. **Naya specific matcher +
  `permitAll` kabhi finding nahi** (legit: `/actuator/health`), chahe wo broad ho (`/api/**`) ya kisi protected
  matcher se pehle aa ke use shadow kare. Matcher hi hata dena (rule `anyRequest()` pe gir jaata hai), Kotlin DSL,
  `SecurityFilterChain` beans ka order, aur `access("permitAll")` jaise string rules bhi nahi pakde jaate.
- S004 annotation ka **hona** dekhta hai, value nahi: `@PreAuthorize("hasRole('ADMIN')")` → `@PreAuthorize("permitAll()")`
  nahi pakda jaata. Method/class naam se match hote hain (package ignore, symbol solver nahi): do packages mein
  same simple class name ho toh ek dusre ko cover kar sakte hain. Parameter type badla → naya method (S004/S006 nahi).
- Annotations simple naam se match hote hain (`@PreAuthorize` koi bhi package); meta-annotations
  (`@IsAdmin` jo `@PreAuthorize` carry kare) nahi khule jaate.
- P001 relaxed binding approximate hai (lowercase + `-` hata ke). Env vars, `SPRING_APPLICATION_JSON`, `@PropertySource`,
  aur `src/main` ke bahar ki files (`src/test`, `config/application.yml`) nahi dekhi jaatin. Risky value ek file se dusri (`application-dev.yml`)
  mein move ho toh nayi file mein naya maana jaata hai.
- B001 sirf `pom.xml` dekhta hai: `.mvn/maven.config`, `.mvn/jvm.config`, `settings.xml`, parent pom (repo ke bahar),
  `<includes>`/`<test>`/`<groups>` se tests narrow karna, ya `${prop}` jo ek level se zyada deep ho, nahi pakde jaate.
  Command-line `-DskipTests` guard pakadta hai.
- `SecretScrubber` regex-based hai: known shapes (Bearer, `password=`/`secret=`/`api_key=`, URL creds, AKIA, PEM)
  pakadta hai, arbitrary high-entropy strings nahi.
- Maven wrapper: repo ka `mvnw.cmd` wrapper 3.3.4 + ek patch hai (`.Target[0]` null-index bug, fresh
  `MAVEN_USER_HOME` pe). Wrapper upgrade karte waqt woh patch dobara check karo; `MavenTestRunnerTest`
  (Windows) space wale paths ke saath asli `mvnw.cmd` chala ke ise pakadta hai.
