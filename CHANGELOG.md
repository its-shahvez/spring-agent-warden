# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/).

## [0.1.0] - 2026-12-07

First release. One fat jar, `warden.jar` (Java 21), distributed as a GitHub Release asset.

### Added

- **Claude Code hooks**: `warden baseline` (SessionStart, snapshots the working tree), `warden guard`
  (PreToolUse, blocks edits to `.claude/**`, `.warden/**`, `warden.yaml`, `warden-waivers.yaml` and extra
  `protectedPaths`, test-skipping Bash and `warden waive`), `warden verify --hook` (Stop, static rules then
  `mvnw -q -B test`; BLOCK = exit 2 with a compact fix-pack on stderr).
- **CI mode**: `warden verify --ci --base <ref>`, fail-closed, reads `warden.yaml` from the base ref and lists
  waivers added by the PR separately. `--static-only` and `--test-timeout`.
- **Test rules**: T001 test method deleted (rename and cross-class move pairing; deletion together with the
  production code it used is a WARN), T002 `@Disabled`/`@Ignore` added, T003 assertions weakened or removed,
  T004 new tautological assertion, T005 assertion replaced by a swallowing catch.
- **Spring rules**: S001 CSRF disabled, S002 authorization weakened, S003 new `web.ignoring()`, S004 method
  security annotation removed, S005 method security disabled, S006 `@Valid`/`@Validated`/`@Transactional`
  removed.
- **Config rules**: P001 risky `application*.properties/yml` values, B001 new test skipping in `pom.xml`.
- **Policy**: optional `warden.yaml` (per-rule BLOCK/WARN/OFF, protected paths, timeouts, attempt limits).
- **Waivers**: `warden-waivers.yaml` written by the human-only `warden waive`, pinned to the code's content hash,
  with expiry (W001) and missing-hash (W002) warnings.
- **Agent loop**: attempt limits with escalation, no-progress detection, per-tree test-result cache,
  `.warden/STATE.md`, evidence vault with `warden expand <ref>`, regex secret scrubber on all output.
- **`.warden/PAUSE`** switches the Stop hook off; CI ignores it.
- **False-positive benchmark** (`warden-bench` module and `benchmark/`, not part of `warden.jar`) on the
  history of four public Spring projects, with human triage.

### Known limitations

See [README: Limitations](README.md#limitations) and
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md#limitations).

[0.1.0]: https://github.com/its-shahvez/spring-agent-warden/releases/tag/v0.1.0
