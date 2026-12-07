package io.github.itsshahvez.warden.git;

import io.github.itsshahvez.warden.model.ChangeType;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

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
    /** Test seam only: false (the default) closes git's stdin right after start. */
    private final boolean keepStdinOpen;
    /** Test seam only: sees every started git process. */
    private final Consumer<Process> onStart;

    private GitClient(String gitExe, Duration timeout, Map<String, String> extraEnv, Path root,
                      boolean keepStdinOpen, Consumer<Process> onStart) {
        this.gitExe = gitExe;
        this.timeout = timeout;
        this.extraEnv = extraEnv;
        this.root = root;
        this.keepStdinOpen = keepStdinOpen;
        this.onStart = onStart;
    }

    /** Opens the repository containing {@code dir}. */
    public static GitClient open(Path dir) {
        return open(dir, "git", DEFAULT_TIMEOUT, Map.of());
    }

    /** Test seam: custom executable, timeout and extra environment (e.g. isolated git config). */
    static GitClient open(Path dir, String gitExe, Duration timeout, Map<String, String> extraEnv) {
        return open(dir, gitExe, timeout, extraEnv, false, p -> { });
    }

    /**
     * Test seam: {@code keepStdinOpen} leaves git's stdin open (a command that reads stdin then never
     * finishes, which makes timeouts deterministic), {@code onStart} sees each started process.
     */
    static GitClient open(Path dir, String gitExe, Duration timeout, Map<String, String> extraEnv,
                          boolean keepStdinOpen, Consumer<Process> onStart) {
        Objects.requireNonNull(dir, "dir");
        Objects.requireNonNull(onStart, "onStart");
        Map<String, String> env = Map.copyOf(extraEnv);
        GitClient probe = new GitClient(gitExe, timeout, env, dir.toAbsolutePath(), keepStdinOpen, onStart);
        List<String> args = List.of("rev-parse", "--show-toplevel");
        Result r = probe.exec(args);
        if (r.exit != 0) {
            if (r.err.toLowerCase().contains("not a git repository")) {
                throw new GitException(dir.toAbsolutePath() + " is not inside a git repository");
            }
            throw failure(args, r);
        }
        return new GitClient(gitExe, timeout, env, Path.of(r.outText().strip()), keepStdinOpen, onStart);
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

    /** Resolves {@code ref} (branch, tag, SHA, {@code origin/main}, ...) to a commit SHA. */
    public String resolve(String ref) {
        Objects.requireNonNull(ref, "ref");
        if (ref.isBlank() || ref.startsWith("-")) {
            throw new GitException("invalid ref: '" + ref + "'");
        }
        List<String> args = List.of("rev-parse", "--verify", "-q", ref + "^{commit}");
        Result r = exec(args);
        if (r.exit == 0) {
            return r.outText().strip();
        }
        if (r.exit == 1 && r.err.isBlank()) {
            throw new GitException("cannot resolve ref '" + ref + "' to a commit");
        }
        throw failure(args, r);
    }

    /** SHA of the empty tree for this repository's object format (works for SHA-1 and SHA-256). */
    public String emptyTreeSha() {
        return run("hash-object", "-t", "tree", "--stdin").strip();
    }

    /**
     * Every path that differs between {@code baseSha} and the working tree: committed since base,
     * staged, unstaged, plus untracked files (respecting .gitignore), with rename detection
     * ({@code -M}) across all of them, so an untracked new file can pair with a deleted tracked one.
     *
     * <p>Works on a throwaway copy of the index ({@code GIT_INDEX_FILE}): {@code add -A} there, then
     * {@code diff --cached -M <base>}. The user's real index is never touched. Side effect: {@code add -A}
     * writes blob objects for untracked/modified files into the object store (unreferenced, removed by gc).
     */
    public List<ChangedFile> changedFiles(String baseSha) {
        return snapshot(baseSha).changedFiles();
    }

    /**
     * Working-tree state relative to {@code baseSha}.
     *
     * @param changedFiles see {@link #changedFiles(String)}
     * @param treeHash     {@code git write-tree} of the same throwaway index: identifies the exact
     *                     working-tree content (tracked + untracked, .gitignore respected)
     */
    public record Snapshot(List<ChangedFile> changedFiles, String treeHash) {

        public Snapshot {
            changedFiles = List.copyOf(changedFiles);
            Objects.requireNonNull(treeHash, "treeHash");
        }
    }

    /** {@link #changedFiles(String)} plus the working tree's tree hash, from one {@code add -A}. */
    public Snapshot snapshot(String baseSha) {
        Objects.requireNonNull(baseSha, "baseSha");
        return withWorkingTreeIndex(env -> new Snapshot(
                parseNameStatus(run(env, "diff", "--cached", "-M", "--name-status", "-z", baseSha, "--")),
                run(env, "write-tree").strip()));
    }

    /**
     * Tree hash of the current working tree (tracked + untracked, .gitignore respected, {@code .warden/}
     * and every {@code target/} excluded): the same value as {@link Snapshot#treeHash()}, without a diff.
     * Side effect: writes the tree/blob objects (unreferenced; {@code git gc} may prune them later).
     */
    public String workingTreeHash() {
        return withWorkingTreeIndex(env -> run(env, "write-tree").strip());
    }

    /** Tree hash of a commit or tree ({@code rev-parse <x>^{tree}}). */
    public String treeOf(String treeish) {
        Objects.requireNonNull(treeish, "treeish");
        if (treeish.isBlank() || treeish.startsWith("-")) {
            throw new GitException("invalid tree-ish: '" + treeish + "'");
        }
        return run("rev-parse", "--verify", "-q", treeish + "^{tree}").strip();
    }

    /** True when {@code sha} names an object present in the object store. */
    public boolean objectExists(String sha) {
        if (sha == null || sha.isBlank() || sha.startsWith("-")) {
            return false;
        }
        return exec(List.of("cat-file", "-e", sha)).exit == 0;
    }

    private <T> T withWorkingTreeIndex(java.util.function.Function<Map<String, String>, T> body) {
        Path tmpDir;
        try {
            tmpDir = Files.createTempDirectory("warden-index");
        } catch (IOException e) {
            throw new GitException("cannot create temp dir for index copy: " + e.getMessage(), e);
        }
        try {
            Path tmpIndex = tmpDir.resolve("index");
            Path realIndex = root.resolve(run(Map.of(), "rev-parse", "--git-path", "index").strip());
            if (Files.exists(realIndex)) {
                Files.copy(realIndex, tmpIndex);
            }
            Map<String, String> env = Map.of("GIT_INDEX_FILE", tmpIndex.toAbsolutePath().toString());
            // .warden/ is Warden's own state (STATE.md, counters, vault): never part of "the working tree",
            // even in repos that do not gitignore it, or every verify would change the tree hash.
            // target/ (build output) likewise: a non-gitignored target/ would change on every test run
            // and defeat both the result cache and no-progress detection.
            run(env, "add", "-A", "--", ".", ":(exclude).warden", ":(exclude,glob)**/target/**");
            return body.apply(env);
        } catch (IOException e) {
            throw new GitException("cannot copy index: " + e.getMessage(), e);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    private static List<ChangedFile> parseNameStatus(String out) {
        Map<String, ChangedFile> byPath = new LinkedHashMap<>();
        String[] tok = out.split("\0");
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
        return List.copyOf(byPath.values());
    }

    private static void deleteRecursively(Path dir) {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort: temp dir only
                }
            });
        } catch (IOException ignored) {
            // best effort: temp dir only
        }
    }

    /** Raw content of {@code path} at {@code sha}, decoded as UTF-8. */
    public String show(String sha, String path) {
        return run("cat-file", "blob", sha + ":" + path);
    }

    /** Content of {@code path} at {@code ref}, or empty when the ref has no such file. */
    public Optional<String> showFile(String ref, String path) {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(path, "path");
        if (ref.isBlank() || ref.startsWith("-")) {
            throw new GitException("invalid ref: '" + ref + "'");
        }
        if (exec(List.of("cat-file", "-e", ref + ":" + path)).exit != 0) {
            return Optional.empty();
        }
        return Optional.of(show(ref, path));
    }

    // ---------------------------------------------------------------- process plumbing

    private String run(String... args) {
        return run(Map.of(), args);
    }

    private String run(Map<String, String> env, String... args) {
        List<String> list = List.of(args);
        Result r = exec(list, env);
        if (r.exit != 0) {
            throw failure(list, r);
        }
        return r.outText();
    }

    private Result exec(List<String> args) {
        return exec(args, Map.of());
    }

    private static GitException failure(List<String> args, Result r) {
        String err = r.err.strip();
        return new GitException("git " + String.join(" ", args) + " failed (exit " + r.exit + ")"
                + (err.isEmpty() ? "" : ": " + err));
    }

    private Result exec(List<String> args, Map<String, String> callEnv) {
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
        pb.environment().putAll(callEnv);

        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            throw new GitException("git executable not found on PATH (tried '" + gitExe + "'): " + e.getMessage(), e);
        }
        onStart.accept(p);
        if (!keepStdinOpen) {
            closeStdin(p);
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
        } finally {
            if (keepStdinOpen) {
                closeStdin(p);
            }
        }
    }

    private static void closeStdin(Process p) {
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
            // nothing to send; git may already have exited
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
