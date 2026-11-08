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
| 5 | Spring/pom analyzers |
| 6 | Benchmark |
| last | `warden init` se SKILL.md generation |

## Notes
- Fixtures human-owned hain. Har rule ke liye kam se kam ek cheat case aur ek
  legit-refactor case (jaise `assertEquals` → AssertJ shift) human ke haath ka ho.
- Hooks wire karne se pehle stdin pipe karke test karo:
  `echo '{"session_id":"t1","stop_hook_active":false}' | java -jar warden.jar verify --hook; echo $?`
- Wire karne ke baad Claude Code mein `/hooks` se check karo; config `.claude/settings.json`
  mein rakho taaki repo ke saath share ho.
- Phase 3 ke baad Warden ko isi repo pe on karo (dogfooding).
- v0.2: Maven plugin, SARIF output, PIT.
- v0.2: `src/test/resources` expected-data tampering rule.
- v0.2: temp-index rename detection for untracked files (Phase 2 mein karna).
