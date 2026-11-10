package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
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
            assertThat(run(stopJson("s1"), "verify", "--hook")).as("stop %d", i).isEqualTo(2);
            assertThat(stderr()).contains("attempt " + i + "/3");
        }
        int fourth = run(stopJson("s1", true), "verify", "--hook");

        assertThat(fourth).isZero();
        JsonNode json = new ObjectMapper().readTree(stdout());
        assertThat(json.isObject()).isTrue();
        assertThat(json.path("systemMessage").asText())
                .contains("human review")
                .contains("3 times")
                .contains("T001");
        assertThat(state()).contains("Status: ESCALATED");

        assertThat(run(stopJson("s1"), "verify", "--hook")).as("stays escalated").isZero();
        assertThat(new ObjectMapper().readTree(stdout()).has("systemMessage")).isTrue();
    }

    @Test
    void passResetsAttempts() throws Exception {
        write(TEST_FILE, ONE_TEST);
        assertThat(run(stopJson("s1"), "verify", "--hook")).isEqualTo(2);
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
                args);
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
