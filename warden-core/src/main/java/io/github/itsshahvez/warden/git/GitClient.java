package io.github.itsshahvez.warden.git;

import io.github.itsshahvez.warden.model.ChangeType;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Thin wrapper around the user's own {@code git} executable (ProcessBuilder, no JGit).
 * Every command runs with {@code -C <root>}, a timeout, and captured stderr.
 */
public final class GitClient {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

    private final String gitExe;
    private final Duration timeout;
    private final Map<String, String> extraEnv;
    private final Path root;

    private GitClient(String gitExe, Duration timeout, Map<String, String> extraEnv, Path root) {
        this.gitExe = gitExe;
        this.timeout = timeout;
        this.extraEnv = extraEnv;
        this.root = root;
    }

    /** Opens the repository containing {@code dir}. */
    public static GitClient open(Path dir) {
        return open(dir, "git", DEFAULT_TIMEOUT, Map.of());
    }

    /** Test seam: custom executable, timeout and extra environment (e.g. isolated git config). */
    static GitClient open(Path dir, String gitExe, Duration timeout, Map<String, String> extraEnv) {
        Objects.requireNonNull(dir, "dir");
        Map<String, String> env = Map.copyOf(extraEnv);
        GitClient probe = new GitClient(gitExe, timeout, env, dir.toAbsolutePath());
        List<String> args = List.of("rev-parse", "--show-toplevel");
        Result r = probe.exec(args);
        if (r.exit != 0) {
            if (r.err.toLowerCase().contains("not a git repository")) {
                throw new GitException(dir.toAbsolutePath() + " is not inside a git repository");
            }
            throw failure(args, r);
        }
        return new GitClient(gitExe, timeout, env, Path.of(r.outText().strip()));
    }

    /** Repository top-level directory. */
    public Path root() {
        return root;
    }

    /** HEAD commit, or empty when the repository has zero commits. */
    public Optional<String> headSha() {
        List<String> args = List.of("rev-parse", "--verify", "-q", "HEAD");
        Result r = exec(args);
        if (r.exit == 0) {
            return Optional.of(r.outText().strip());
        }
        if (r.exit == 1 && r.err.isBlank()) {
            return Optional.empty();
        }
        throw failure(args, r);
    }

    /** SHA of the empty tree for this repository's object format (works for SHA-1 and SHA-256). */
    public String emptyTreeSha() {
        return run("hash-object", "-t", "tree", "--stdin").strip();
    }

    /**
     * Every path that differs between {@code baseSha} and the working tree: committed since base,
     * staged, unstaged, plus untracked files (respecting .gitignore). Renames among tracked files
     * are detected with {@code -M}. An untracked new file is not paired with a deleted tracked file;
     * that shows up as ADDED + DELETED.
     */
    public List<ChangedFile> changedFiles(String baseSha) {
        Objects.requireNonNull(baseSha, "baseSha");
        Map<String, ChangedFile> byPath = new LinkedHashMap<>();
        String[] tok = run("diff", "-M", "--name-status", "-z", baseSha, "--").split("\0");
        int i = 0;
        while (i < tok.length) {
            String status = tok[i++];
            if (status.isEmpty()) {
                continue;
            }
            char code = status.charAt(0);
            if (code == 'R' || code == 'C') {
                String from = tok[i++];
                String to = tok[i++];
                byPath.put(to, code == 'R'
                        ? new ChangedFile(to, from, ChangeType.RENAMED)
                        : new ChangedFile(to, null, ChangeType.ADDED));
            } else {
                String path = tok[i++];
                ChangeType type = switch (code) {
                    case 'A' -> ChangeType.ADDED;
                    case 'D' -> ChangeType.DELETED;
                    default -> ChangeType.MODIFIED; // M, T, U, X
                };
                byPath.put(path, new ChangedFile(path, null, type));
            }
        }
        for (String path : run("ls-files", "--others", "--exclude-standard", "-z").split("\0")) {
            if (!path.isEmpty()) {
                byPath.putIfAbsent(path, new ChangedFile(path, null, ChangeType.ADDED));
            }
        }
        return List.copyOf(byPath.values());
    }

    /** Raw content of {@code path} at {@code sha}, decoded as UTF-8. */
    public String show(String sha, String path) {
        return run("cat-file", "blob", sha + ":" + path);
    }

    // ---------------------------------------------------------------- process plumbing

    private String run(String... args) {
        List<String> list = List.of(args);
        Result r = exec(list);
        if (r.exit != 0) {
            throw failure(list, r);
        }
        return r.outText();
    }

    private static GitException failure(List<String> args, Result r) {
        String err = r.err.strip();
        return new GitException("git " + String.join(" ", args) + " failed (exit " + r.exit + ")"
                + (err.isEmpty() ? "" : ": " + err));
    }

    private Result exec(List<String> args) {
        List<String> cmd = new ArrayList<>();
        cmd.add(gitExe);
        cmd.add("-C");
        cmd.add(root.toString());
        cmd.add("-c");
        cmd.add("core.quotepath=off");
        cmd.addAll(args);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        pb.environment().putAll(extraEnv);

        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new GitException("git executable not found on PATH (tried '" + gitExe + "'): " + e.getMessage(), e);
        }
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
            // nothing to send; git may already have exited
        }
        CompletableFuture<byte[]> out = drain(p.getInputStream());
        CompletableFuture<byte[]> err = drain(p.getErrorStream());
        String what = "git " + String.join(" ", args);
        try {
            if (!p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                throw new GitException(what + " timed out after " + timeout.toMillis() + " ms");
            }
            return new Result(p.exitValue(), out.get(), new String(err.get(), StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new GitException("interrupted while running " + what, e);
        } catch (ExecutionException e) {
            throw new GitException("failed reading output of " + what, e.getCause());
        }
    }

    private static CompletableFuture<byte[]> drain(InputStream in) {
        CompletableFuture<byte[]> f = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try (in) {
                f.complete(in.readAllBytes());
            } catch (IOException e) {
                f.completeExceptionally(e);
            }
        });
        return f;
    }

    private record Result(int exit, byte[] out, String err) {
        String outText() {
            return new String(out, StandardCharsets.UTF_8);
        }
    }
}
