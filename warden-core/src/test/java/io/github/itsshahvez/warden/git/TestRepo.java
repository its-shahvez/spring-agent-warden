package io.github.itsshahvez.warden.git;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A real git repository in a temp dir, isolated from the machine's system/global git config
 * (Windows ships {@code core.autocrlf=true} system-wide, which would make CRLF tests flaky).
 */
final class TestRepo {

    final Path dir;
    final Map<String, String> env;

    private TestRepo(Path dir, Map<String, String> env) {
        this.dir = dir;
        this.env = env;
    }

    static TestRepo init(Path tempDir) {
        try {
            Path dir = Files.createDirectories(tempDir.resolve("repo"));
            Path emptyConfig = Files.writeString(tempDir.resolve("empty.gitconfig"), "");
            TestRepo repo = new TestRepo(dir, Map.of(
                    "GIT_CONFIG_NOSYSTEM", "1",
                    "GIT_CONFIG_GLOBAL", emptyConfig.toString()));
            repo.git("init", "-q", "-b", "main");
            repo.git("config", "user.name", "Warden Test");
            repo.git("config", "user.email", "warden-test@example.invalid");
            repo.git("config", "commit.gpgsign", "false");
            repo.git("config", "core.autocrlf", "false");
            return repo;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    GitClient client() {
        return GitClient.open(dir, "git", GitClient.DEFAULT_TIMEOUT, env);
    }

    TestRepo write(String path, String content) {
        try {
            Path p = dir.resolve(path);
            Files.createDirectories(p.getParent());
            Files.writeString(p, content, StandardCharsets.UTF_8);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TestRepo delete(String path) {
        try {
            Files.delete(dir.resolve(path));
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TestRepo add(String... paths) {
        List<String> args = new ArrayList<>(List.of("add", "--"));
        args.addAll(List.of(paths));
        git(args.toArray(String[]::new));
        return this;
    }

    String commitAll(String message) {
        git("add", "-A");
        git("commit", "-q", "-m", message);
        return git("rev-parse", "HEAD").strip();
    }

    String git(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", dir.toString()));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().putAll(env);
        try {
            Process p = pb.start();
            p.getOutputStream().close();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(Duration.ofSeconds(30).toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("git timed out: " + cmd);
            }
            String text = new String(out, StandardCharsets.UTF_8);
            if (p.exitValue() != 0) {
                throw new IllegalStateException("git failed: " + cmd + "\n" + text);
            }
            return text;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
