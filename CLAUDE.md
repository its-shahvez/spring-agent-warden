# spring-agent-warden
Plain Java 21 CLI. Claude Code hooks (SessionStart/PreToolUse/Stop) se agent ki
test-cheating aur Spring Security downgrades pakadta hai. Design: docs/ARCHITECTURE.md.

## Stack (fixed)
- Java 21, picocli, JavaParser (NO symbol solver in v0.1), Jackson (+YAML), JTokkit,
  maven-shade (ek fat jar), JUnit 5 + AssertJ.
- NO Spring Boot, NO JGit (git = ProcessBuilder). maven-enforcer inhe ban karta hai.
- Dependency versions exact pin karo (parent pom), ranges nahi.

## Rules
- Har analyzer = ek class, `Analyzer` interface, sirf `ChangeSet` leta hai.
- `**/src/test/resources/fixtures/**` human-owned hai: KABHI edit/create/delete mat karo.
  Fixture galat lage toh ruko aur batao.
- Har rule ke liye cheat fixture + legit-refactor fixture dono pass hone chahiye.
- Kisi test ko @Disabled, delete, ya weaken mat karo.
- Har task ke end pe `./mvnw -q verify` pass hona zaroori hai.
- Exit 2 = only a BLOCK decision (guard or verify). Everything else 0 or 1. (Usage/parse errors, bad hook
  input, Warden crashes → exit 1, fail-open.)
- Tools: sirf java, git, ./mvnw. python/perl nahi.
- Ek phase = ek session. Order: docs/ROADMAP.md. Jo phase chal raha hai uske bahar ka kaam mat karo.

## Layout
- Package root: `io.github.itsshahvez.warden` (groupId `io.github.its-shahvez`).
- `warden-core` = saara logic; `warden-cli` = sirf picocli wiring + `warden.jar`.
