package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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

class BaselineCommandTest {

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
    }

    @Test
    void recordsBaselineSilentlyAndExitsZero() throws Exception {
        String head = commit("A.java", "class A {}\n");

        int code = run(hookJson("s1", repo), "baseline");

        assertThat(code).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(storedSha("s1")).isEqualTo(head);
    }

    @Test
    void rerunAfterAgentCommitKeepsOriginalBaseline() throws Exception {
        String start = commit("A.java", "class A {}\n");
        assertThat(run(hookJson("s1", repo), "baseline")).isZero();

        commit("A.java", "class A { int x; }\n");
        assertThat(run(hookJson("s1", repo), "baseline")).isZero();

        assertThat(storedSha("s1")).isEqualTo(start);
    }

    @Test
    void zeroCommitRepoStoresEmptyTree() throws Exception {
        assertThat(run(hookJson("s1", repo), "baseline")).isZero();

        assertThat(storedSha("s1")).isEqualTo("4b825dc642cb6eb9a060e54bf8d69288fbee4904");
    }

    @Test
    void invalidJsonFailsOpen() {
        assertThat(run("{oops", "baseline")).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("warden baseline:").contains("not valid JSON");
    }

    @Test
    void missingSessionIdFailsOpen() {
        assertThat(run("{\"cwd\":\"x\"}", "baseline")).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("session_id");
    }

    @Test
    void nonRepoCwdFailsOpen() throws Exception {
        Path plain = Files.createDirectories(tmp.resolve("plain"));

        assertThat(run(hookJson("s1", plain), "baseline")).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("not inside a git repository");
    }

    @Test
    void unknownOptionOnBaselineIsExitOneNotTwo() {
        assertThat(run(hookJson("s1", repo), "baseline", "--bogus")).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("--bogus");
    }

    @Test
    void storesWorkingTreeSnapshotNotJustHead() throws Exception {
        String head = commit("A.java", "class A {}\n");
        String headTree = git("rev-parse", "HEAD^{tree}").strip();
        Files.writeString(repo.resolve("A.java"), "class A { int userEdit; }\n"); // uncommitted, pre-session
        Files.createDirectories(repo.resolve(".warden"));
        Files.writeString(repo.resolve(".warden/STATE.md"), "never part of the snapshot");

        assertThat(run(hookJson("s1", repo), "baseline")).isZero();

        String tree = new ObjectMapper().readTree(repo.resolve(".warden/state/baseline.json").toFile())
                .path("sessions").path("s1").path("baseTree").asText();
        assertThat(storedSha("s1")).isEqualTo(head);
        assertThat(tree).isNotEmpty().isNotEqualTo(headTree);
        assertThat(git("cat-file", "-p", tree + ":A.java")).contains("userEdit");
        assertThat(git("ls-tree", "--name-only", tree)).doesNotContain(".warden");
    }

    // ------------------------------------------------------------------ helpers

    private int run(String stdin, String... args) {
        return WardenCli.execute(
                new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                args);
    }

    private static String hookJson(String sessionId, Path cwd) {
        return new ObjectMapper().createObjectNode()
                .put("session_id", sessionId)
                .put("cwd", cwd.toString())
                .put("hook_event_name", "SessionStart")
                .toString();
    }

    private String storedSha(String sessionId) throws IOException {
        return new ObjectMapper().readTree(repo.resolve(".warden/state/baseline.json").toFile())
                .path("sessions").path(sessionId).path("baseSha").asText();
    }

    private String commit(String path, String content) throws Exception {
        Files.writeString(repo.resolve(path), content);
        git("add", "-A");
        git("commit", "-q", "-m", "c");
        return git("rev-parse", "HEAD").strip();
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
