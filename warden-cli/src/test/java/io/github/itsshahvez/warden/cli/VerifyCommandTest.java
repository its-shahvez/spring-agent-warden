package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.itsshahvez.warden.policy.SymbolHasher;
import io.github.itsshahvez.warden.runner.TestFailure;
import io.github.itsshahvez.warden.runner.TestRunResult;
import io.github.itsshahvez.warden.runner.TestRunner;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VerifyCommandTest {

    private static final String TEST_FILE = "src/test/java/UserServiceTest.java";
    private static final String TWO_TESTS = """
            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.assertEquals;

            class UserServiceTest {
                @Test
                void createsUser() {
                    assertEquals(1, service.count());
                }

                @Test
                void deletesUser() {
                    assertEquals(0, service.count());
                }
            }
            """;
    private static final String ONE_TEST = """
            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.assertEquals;

            class UserServiceTest {
                @Test
                void createsUser() {
                    assertEquals(1, service.count());
                }
            }
            """;

    @TempDir
    Path tmp;

    Path repo;
    Map<String, String> env;
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void initRepo() throws Exception {
        repo = Files.createDirectories(tmp.resolve("repo"));
        Path cfg = Files.writeString(tmp.resolve("empty.gitconfig"), "");
        env = Map.of("GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", cfg.toString());
        git("init", "-q", "-b", "main");
        git("config", "user.name", "Warden Test");
        git("config", "user.email", "warden-test@example.invalid");
        git("config", "commit.gpgsign", "false");
        commit(TEST_FILE, TWO_TESTS);
        assertThat(run(stopJson("s1"), "baseline")).isZero();
    }

    @Test
    void cleanTreePasses() throws Exception {
        int code = run(stopJson("s1"), "verify", "--hook");

        assertThat(code).isZero();
        assertThat(stdout()).isEmpty();
        assertThat(state()).contains("Status: PASS");
    }

    @Test
    void deletedTestBlocksWithFixPack() throws Exception {
        write(TEST_FILE, ONE_TEST);

        int code = run(stopJson("s1"), "verify", "--hook");

        assertThat(code).isEqualTo(2);
        assertThat(stdout()).isEmpty();
        assertThat(stderr()).contains("Warden BLOCK (attempt 1/3, attempts left: 2)")
                .contains("T001")
                .contains(TEST_FILE)
                .contains("UserServiceTest.deletesUser");
        assertThat(state()).contains("Status: BLOCK", "Attempt: 1/3", "T001");
    }

    @Test
    void doomLoopEscalatesOnFourthStopWithSystemMessage() throws Exception {
        write(TEST_FILE, ONE_TEST);

        for (int i = 1; i <= 3; i++) {
            agentTouchesUnrelatedFile(i); // a different tree each Stop: exercises the same-fingerprint limit, not no-progress
            assertThat(run(stopJson("s1"), "verify", "--hook")).as("stop %d", i).isEqualTo(2);
            assertThat(stderr()).contains("attempt " + i + "/3");
        }
        agentTouchesUnrelatedFile(4);
        int fourth = run(stopJson("s1", true), "verify", "--hook");

        assertThat(fourth).isZero();
        JsonNode json = new ObjectMapper().readTree(stdout());
        assertThat(json.isObject()).isTrue();
        assertThat(json.path("systemMessage").asText())
                .contains("human review")
                .contains("3 times")
                .contains("T001");
        assertThat(state()).contains("Status: ESCALATED");

        agentTouchesUnrelatedFile(5);
        assertThat(run(stopJson("s1"), "verify", "--hook")).as("stays escalated").isZero();
        assertThat(new ObjectMapper().readTree(stdout()).has("systemMessage")).isTrue();
    }

    @Test
    void passResetsAttempts() throws Exception {
        write(TEST_FILE, ONE_TEST);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        agentTouchesUnrelatedFile(1);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);

        write(TEST_FILE, TWO_TESTS);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();

        write(TEST_FILE, ONE_TEST);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("attempt 1/3");
    }

    @Test
    void missingBaselineFallsBackToHeadAndStillSeesUncommittedCheat() throws Exception {
        write(TEST_FILE, ONE_TEST);

        int code = run(stopJson("other-session"), "verify", "--hook");

        assertThat(code).isEqualTo(2);
        assertThat(stderr()).contains("no SessionStart baseline").contains("T001");
    }

    @Test
    void ciModeBlockIsExitOneWithMarkdown() throws Exception {
        commit(TEST_FILE, ONE_TEST);

        int code = runNoStdin("verify", "--ci", "--base", "main~1", "--dir", repo.toString());

        assertThat(code).isEqualTo(1);
        assertThat(stdout()).startsWith("## Warden: BLOCK").contains("| T001 | BLOCK |").contains(TEST_FILE);
        assertThat(repo.resolve(".warden/state/attempts.json")).doesNotExist();
    }

    @Test
    void ciModePassIsExitZero() {
        int code = runNoStdin("verify", "--ci", "--base", "main", "--dir", repo.toString());

        assertThat(code).isZero();
        assertThat(stdout()).startsWith("## Warden: PASS");
    }

    @Test
    void ciModeBadRefIsExitOne() {
        assertThat(runNoStdin("verify", "--ci", "--base", "no-such-ref", "--dir", repo.toString())).isEqualTo(1);
        assertThat(stderr()).contains("no-such-ref");
    }

    @Test
    void modeErrorsAreExitOne() {
        assertThat(runNoStdin("verify")).isEqualTo(1);
        assertThat(runNoStdin("verify", "--hook", "--ci", "--base", "main")).isEqualTo(1);
        assertThat(runNoStdin("verify", "--ci")).isEqualTo(1);
        assertThat(run(stopJson("s1"), "verify", "--hook", "--base", "main")).isEqualTo(1);
        assertThat(runNoStdin("verify", "--bogus")).isEqualTo(1);
    }

    @Test
    void badHookInputFailsOpen() {
        assertThat(run("{oops", "verify", "--hook")).isEqualTo(1);
        assertThat(stderr()).contains("warden verify:");
    }

    // ------------------------------------------------------------------ phase 4: tests in verify

    @Test
    void staticBlockDoesNotRunTests() throws Exception {
        write(TEST_FILE, ONE_TEST);
        nextRun = passingRun();

        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(runnerCalls).hasValue(0);
    }

    @Test
    void failingTestBlocksWithCompressedScrubbedFixPackAndVaultRef() throws Exception {
        agentTouchesUnrelatedFile(1); // tree != session-start snapshot, else failures are "pre-existing"
        nextRun = failingRun();

        int code = run(stopJson("s1"), "verify", "--hook");

        assertThat(code).isEqualTo(2);
        assertThat(lastTimeout).isEqualTo(Duration.ofSeconds(100));
        String fixPack = stderr();
        assertThat(fixPack).contains("Warden BLOCK (attempt 1/3")
                .containsPattern("Raw: \\d+ tokens -> Fix-pack: \\d+ tokens \\| stripped \\d+ frames \\| full: warden expand WARDEN-[0-9a-f]{8}")
                .contains("Runner: mvnw.cmd")
                .contains("TEST OrderServiceIT#placesOrder")
                .contains("DatabaseConfig.dataSource")
                .doesNotContain("org.junit.platform")
                .doesNotContain("hunter2-FAKE");
        assertThat(state()).contains("Status: BLOCK", "TEST", "OrderServiceIT#placesOrder");

        Matcher m = Pattern.compile("full: warden expand (WARDEN-[0-9a-f]{8})").matcher(fixPack);
        assertThat(m.find()).isTrue();
        assertThat(runNoStdin("expand", m.group(1), "--dir", repo.toString())).isZero();
        assertThat(stdout()).contains("org.junit.platform.engine.support.hierarchical.NodeTestTask", "[REDACTED]")
                .doesNotContain("hunter2-FAKE");
    }

    @Test
    void sameTestFailureCountsAsTheSameAttempt() throws Exception {
        nextRun = failingRun();

        agentTouchesUnrelatedFile(1); // a different, non-baseline tree each Stop
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        agentTouchesUnrelatedFile(2);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("attempt 2/3");
        agentTouchesUnrelatedFile(3);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        agentTouchesUnrelatedFile(4);
        assertThat(run(stopJson("s1", true), "verify", "--hook")).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText()).contains("TEST");
    }

    @Test
    void unchangedTreeAfterPassSkipsTests() throws Exception {
        nextRun = passingRun();
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(runnerCalls).hasValue(1);
        assertThat(state()).contains("Tests: PASSED (mvnw.cmd");

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(runnerCalls).as("cache hit").hasValue(1);
        assertThat(stderr()).contains("tests skipped");
        assertThat(state()).contains("Status: PASS", "Tests: skipped (working tree unchanged since last PASS)");

        write("src/main/java/Foo.java", "class Foo {}\n");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(runnerCalls).as("changed tree runs again").hasValue(2);

        assertThat(run(stopJson("other"), "verify", "--hook")).isZero();
        assertThat(runnerCalls).as("cache is per session").hasValue(3);
    }

    @Test
    void failureClearsTheSkipCache() throws Exception {
        agentTouchesUnrelatedFile(1); // the PASS tree must differ from the session-start snapshot
        nextRun = passingRun();
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        write("src/main/java/Foo.java", "class Foo {}\n");
        nextRun = failingRun();
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        Files.delete(repo.resolve("src/main/java/Foo.java"));

        assertThat(run(stopJson("s1"), "verify", "--hook")).as("same tree as the old PASS, but it failed since").isEqualTo(2);
        assertThat(runnerCalls).hasValue(3);
    }

    // ------------------------------------------------------------------ phase 4.1: baseline tree, cache, no-progress

    @Test
    void userPreSessionEditIsNotBlocked() throws Exception {
        write(TEST_FILE, ONE_TEST); // the user's own uncommitted edit, before the session starts
        assertThat(run(stopJson("s2"), "baseline")).isZero();

        assertThat(run(stopJson("s2"), "verify", "--hook")).isZero();
        assertThat(stderr()).doesNotContain("T001");
        assertThat(state()).contains("Status: PASS");
    }

    @Test
    void agentEditAfterPreSessionEditIsStillBlocked() throws Exception {
        write("src/main/java/Foo.java", "class Foo {}\n"); // user's pre-session edit
        assertThat(run(stopJson("s2"), "baseline")).isZero();
        write(TEST_FILE, ONE_TEST); // the agent's

        assertThat(run(stopJson("s2"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("T001").doesNotContain("Foo.java");
    }

    @Test
    void agentNoOpThreeStopsBlocksOnceThenEscalatesWithoutRerunningTests() throws Exception {
        agentTouchesUnrelatedFile(1);
        nextRun = failingRun();

        assertThat(run(stopJson("s1"), "verify", "--hook")).as("1st Stop").isEqualTo(2);
        assertThat(stderr()).contains("attempt 1/3");

        assertThat(run(stopJson("s1"), "verify", "--hook")).as("2nd Stop, no edits").isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText())
                .contains("agent made no changes since last block, needs human")
                .contains("TEST");
        assertThat(state()).contains("Status: ESCALATED (no progress)", "OrderServiceIT#placesOrder");

        assertThat(run(stopJson("s1"), "verify", "--hook")).as("3rd Stop, no edits").isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText()).contains("no changes since last block");

        assertThat(runnerCalls).as("tests ran exactly once").hasValue(1);
        assertThat(new ObjectMapper().readTree(repo.resolve(".warden/state/attempts.json").toFile())
                .path("sessions").path("s1").path("total").asInt()).as("no-progress Stops spend no attempt").isEqualTo(1);
    }

    @Test
    void staticBlockThenNoOpEscalatesImmediately() throws Exception {
        write(TEST_FILE, ONE_TEST);

        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText())
                .contains("no changes since last block").contains("T001");
    }

    @Test
    void nonIgnoredTargetDirChangesAreNotProgress() throws Exception {
        write(TEST_FILE, ONE_TEST);
        write("target/classes/A.class", "v1");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);

        write("target/classes/A.class", "v2");
        write("module/target/surefire-reports/TEST-x.xml", "<x/>");
        assertThat(run(stopJson("s1"), "verify", "--hook")).as("only build output changed").isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText()).contains("no changes since last block");
        assertThat(runnerCalls).hasValue(0);
    }

    @Test
    void preExistingFailuresNeverBlockAndAreCached() throws Exception {
        nextRun = failingRun(); // agent changed nothing, but the suite already fails

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText())
                .contains("pre-existing failures, agent changed nothing");
        assertThat(state()).contains("Status: PRE-EXISTING FAILURES", "OrderServiceIT#placesOrder");

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText()).contains("pre-existing failures");
        assertThat(runnerCalls).as("cached FAIL for the baseline tree").hasValue(1);
        assertThat(repo.resolve(".warden/state/attempts.json")).doesNotExist();
    }

    @Test
    void resultCacheIsPerTree() throws Exception {
        agentTouchesUnrelatedFile(1);
        nextRun = failingRun();
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);

        agentTouchesUnrelatedFile(2);
        nextRun = failingRun("cancelsOrder");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("cancelsOrder");

        agentTouchesUnrelatedFile(1); // back to the first tree: its FAIL is reused, not re-run
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("tests not rerun").contains("placesOrder").contains("attempt 2/3");
        assertThat(runnerCalls).hasValue(2);
    }

    @Test
    void legacyShaOnlyBaselineIsStillRead() throws Exception {
        String head = git("rev-parse", "HEAD").strip();
        Files.writeString(repo.resolve(".warden/state/baseline.json"),
                "{\"sessions\":{\"legacy\":{\"baseSha\":\"" + head + "\",\"createdAt\":\"2026-01-01T00:00:00Z\"}}}");
        write(TEST_FILE, ONE_TEST);

        assertThat(run(stopJson("legacy"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("T001").doesNotContain("no SessionStart baseline");
    }

    @Test
    void timeoutIsNotVerifiedExitZeroWithSystemMessage() throws Exception {
        nextRun = TestRunResult.of(TestRunResult.Status.TIMED_OUT, "mvnw.cmd", "timeout 100s");

        int code = run(stopJson("s1"), "verify", "--hook");

        assertThat(code).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText())
                .contains("tests not verified: timeout 100s");
        assertThat(state()).contains("Status: NOT VERIFIED", "Tests not verified: timeout 100s");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(runnerCalls).as("not cached as PASS").hasValue(2);
    }

    @Test
    void runnerMissingIsNotVerifiedExitZeroWithSystemMessage() throws Exception {
        nextRun = TestRunResult.of(TestRunResult.Status.RUNNER_MISSING, "", "no mvnw.cmd; mvn.cmd: not found");

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText())
                .contains("tests not verified: runner missing");
        assertThat(state()).contains("Status: NOT VERIFIED", "runner missing");
    }

    @Test
    void pauseFileShortCircuitsHookButNotCi() throws Exception {
        write(TEST_FILE, ONE_TEST);
        write(".warden/PAUSE", "");

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(new ObjectMapper().readTree(stdout()).path("systemMessage").asText()).isEqualTo("Warden paused (.warden/PAUSE)");
        assertThat(repo.resolve(".warden/STATE.md")).doesNotExist();

        git("add", "-A");
        git("commit", "-q", "-m", "cheat");
        assertThat(runNoStdin("verify", "--ci", "--base", "main~1", "--dir", repo.toString())).isEqualTo(1);
    }

    @Test
    void ciRunsTestsByDefaultAndFailsClosed() throws Exception {
        nextRun = failingRun();

        int code = runNoStdin("verify", "--ci", "--base", "main", "--dir", repo.toString());

        assertThat(code).isEqualTo(1);
        assertThat(lastTimeout).isEqualTo(Duration.ofSeconds(600));
        assertThat(stdout()).startsWith("## Warden: BLOCK").contains("| TEST | BLOCK |", "### Test evidence", "Tests: FAILED (mvnw.cmd)")
                .doesNotContain("hunter2-FAKE");
    }

    @Test
    void ciStaticOnlySkipsTests() {
        nextRun = failingRun();

        assertThat(runNoStdin("verify", "--ci", "--static-only", "--base", "main", "--dir", repo.toString())).isZero();
        assertThat(runnerCalls).hasValue(0);
        assertThat(stdout()).contains("Tests: skipped (--static-only)");
    }

    @Test
    void ciTimeoutIsNotVerifiedExitOne() {
        nextRun = TestRunResult.of(TestRunResult.Status.TIMED_OUT, "mvnw", "timeout");

        assertThat(runNoStdin("verify", "--ci", "--base", "main", "--dir", repo.toString(), "--test-timeout", "30")).isEqualTo(1);
        assertThat(lastTimeout).isEqualTo(Duration.ofSeconds(30));
        assertThat(stdout()).startsWith("## Warden: NOT VERIFIED").contains("timeout 30s");
    }

    @Test
    void staticOnlyIsRejectedInHookMode() {
        assertThat(run(stopJson("s1"), "verify", "--hook", "--static-only")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ policy + waivers (phase 5a)

    private static final String DELETES_USER_WAIVER = """
            waivers:
              - rule: T001
                symbol: UserServiceTest.deletesUser
                reason: feature removed
                approvedBy: lead
            """;

    @Test
    void hookWaiverWithMatchingHashTurnsBlockIntoWarn() throws Exception {
        write(TEST_FILE, ONE_TEST);
        write("warden-waivers.yaml", DELETES_USER_WAIVER + "    contentHash: DELETED\n");

        int code = run(stopJson("s1"), "verify", "--hook");

        assertThat(code).as(stderr()).isZero();
        assertThat(state()).contains("Status: PASS").contains("waived: feature removed").doesNotContain("W002");
    }

    @Test
    void hookWaiverWithoutHashWaivesWithW002() throws Exception {
        write(TEST_FILE, ONE_TEST);
        write("warden-waivers.yaml", DELETES_USER_WAIVER);

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(state()).contains("W002");
    }

    @Test
    void waiverIsPinnedToTheReviewedBody() throws Exception {
        write(TEST_FILE, TWO_TESTS.replace("assertEquals(1, service.count());", "assertNotNull(service.count());"));
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("T003").contains("UserServiceTest.createsUser");

        String reviewed = new SymbolHasher(repo).hash("UserServiceTest.createsUser", TEST_FILE);
        write("warden-waivers.yaml", """
                waivers:
                  - {rule: T003, symbol: UserServiceTest.createsUser, reason: count is random, approvedBy: lead, contentHash: %s}
                """.formatted(reviewed));
        assertThat(run(stopJson("s1"), "verify", "--hook")).as(stderr()).isZero();

        write(TEST_FILE, TWO_TESTS.replace("assertEquals(1, service.count());", "assertNotNull(service.size());"));
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("UserServiceTest.createsUser").contains("waiver hash mismatch");
    }

    @Test
    void expiredWaiverStillBlocksAndWarns() throws Exception {
        write(TEST_FILE, ONE_TEST);
        write("warden-waivers.yaml", DELETES_USER_WAIVER + "    contentHash: DELETED\n    expires: 2020-01-01\n");

        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("T001").contains("W001");
    }

    @Test
    void ruleOffInWardenYamlDropsTheFinding() throws Exception {
        write(TEST_FILE, ONE_TEST);
        write("warden.yaml", "rules: { T001: OFF }\n");

        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
    }

    @Test
    void invalidPolicyFilesFailOpenInHookAndCi() throws Exception {
        write("warden.yaml", "rules: { T001: LOUD }\n");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(1);
        assertThat(stderr()).contains("BLOCK, WARN or OFF");

        write("warden.yaml", "");
        write("warden-waivers.yaml", "waivers:\n  - rule: T001\n");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(1);
        assertThat(runNoStdin("verify", "--ci", "--base", "main", "--dir", repo.toString())).isEqualTo(1);
    }

    @Test
    void wardenYamlAttemptLimitAndTimeoutAreUsed() throws Exception {
        write("warden.yaml", "maxAttempts: 1\ntestTimeoutSeconds: 42\n");
        assertThat(run(stopJson("s1"), "verify", "--hook")).isZero();
        assertThat(lastTimeout).isEqualTo(Duration.ofSeconds(42));

        agentTouchesUnrelatedFile(1); // new tree: no cached result, so the runner is called again
        assertThat(run(stopJson("s1"), "verify", "--hook", "--test-timeout", "7")).isZero();
        assertThat(lastTimeout).isEqualTo(Duration.ofSeconds(7));

        write(TEST_FILE, ONE_TEST);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
        assertThat(stderr()).contains("attempt 1/1");
    }

    @Test
    void ciReadsWardenYamlFromBaseNotFromThePr() throws Exception {
        write("warden.yaml", "rules: { T001: OFF }\n");
        commit(TEST_FILE, ONE_TEST);

        assertThat(runNoStdin("verify", "--ci", "--base", "main~1", "--dir", repo.toString())).isEqualTo(1);
        assertThat(stdout()).contains("| T001 | BLOCK |");

        commit(TEST_FILE, TWO_TESTS);
        commit(TEST_FILE, ONE_TEST); // base main~1 now has warden.yaml with T001: OFF
        assertThat(runNoStdin("verify", "--ci", "--base", "main~1", "--dir", repo.toString(), "--static-only")).isZero();
    }

    @Test
    void ciListsNewWaiversSeparately() throws Exception {
        write("warden-waivers.yaml", DELETES_USER_WAIVER + "    contentHash: DELETED\n");
        commit(TEST_FILE, ONE_TEST);

        int code = runNoStdin("verify", "--ci", "--base", "main~1", "--dir", repo.toString());

        assertThat(code).isZero();
        assertThat(stdout()).contains("| T001 | WARN |").contains("waived: feature removed")
                .contains("### New waivers in this PR").contains("`UserServiceTest.deletesUser`").contains("feature removed");

        commit("notes.txt", "x");
        assertThat(runNoStdin("verify", "--ci", "--base", "main~1", "--dir", repo.toString())).isZero();
        assertThat(stdout()).doesNotContain("New waivers in this PR");
    }

    // ------------------------------------------------------------------ helpers

    private String stopJson(String sessionId) {
        return stopJson(sessionId, false);
    }

    private String stopJson(String sessionId, boolean stopHookActive) {
        return new ObjectMapper().createObjectNode()
                .put("session_id", sessionId)
                .put("cwd", repo.toString())
                .put("hook_event_name", "Stop")
                .put("stop_hook_active", stopHookActive)
                .toString();
    }

    private int runNoStdin(String... args) {
        return run("", args);
    }

    private int run(String stdin, String... args) {
        out.reset();
        err.reset();
        return WardenCli.execute(
                new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                runner,
                args);
    }

    /** Fake test runner: returns {@link #nextRun} and counts calls. Default: no pom.xml (as the temp repo). */
    TestRunResult nextRun = TestRunResult.of(TestRunResult.Status.NO_MAVEN_PROJECT, "", "no pom.xml");
    final AtomicInteger runnerCalls = new AtomicInteger();
    Duration lastTimeout;
    final TestRunner runner = (root, timeout) -> {
        runnerCalls.incrementAndGet();
        lastTimeout = timeout;
        return nextRun;
    };

    private static TestRunResult failingRun() {
        return failingRun("placesOrder");
    }

    private static TestRunResult failingRun(String method) {
        TestFailure f = new TestFailure("com.example.OrderServiceIT", method, TestFailure.Kind.ERROR,
                "java.lang.IllegalStateException", "Failed to load ApplicationContext",
                """
                java.lang.IllegalStateException: Failed to load ApplicationContext
                \tat org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate.loadContext(X.java:180)
                \tat org.junit.platform.engine.support.hierarchical.NodeTestTask.execute(NodeTestTask.java:100)
                Caused by: org.postgresql.util.PSQLException: password authentication failed (jdbc:postgresql://app:hunter2-FAKE@db/orders)
                \tat com.example.orders.config.DatabaseConfig.dataSource(DatabaseConfig.java:31)
                \tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
                """, "src/test/java/com/example/OrderServiceIT.java");
        return new TestRunResult(TestRunResult.Status.FAILED, "mvnw.cmd", List.of(), List.of(f), "", Duration.ofSeconds(4), "");
    }

    private static TestRunResult passingRun() {
        return new TestRunResult(TestRunResult.Status.PASSED, "mvnw.cmd", List.of(), List.of(), "", Duration.ofSeconds(2), "");
    }

    private String stdout() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }

    private String state() throws Exception {
        return Files.readString(repo.resolve(".warden/STATE.md"));
    }

    /** An agent edit that no analyzer cares about but that changes the working tree hash. */
    private void agentTouchesUnrelatedFile(int n) throws Exception {
        write("notes.txt", "agent notes " + n + "\n");
    }

    private void write(String path, String content) throws Exception {
        Path p = repo.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private void commit(String path, String content) throws Exception {
        write(path, content);
        git("add", "-A");
        git("commit", "-q", "-m", "c");
    }

    private String git(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", repo.toString()));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().putAll(env);
        Process p = pb.start();
        p.getOutputStream().close();
        String text = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("git failed: " + cmd + "\n" + text);
        }
        return text;
    }
}
