package io.github.itsshahvez.warden.runner;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Runs {@code -q -B test} in the repository root and collects results.
 *
 * <p>Runner choice: Windows → {@code <root>\mvnw.cmd}, else {@code <root>/mvnw}; when there is no
 * wrapper, or the wrapper fails to start (non-zero exit, no Maven output, no reports), falls back to
 * {@code mvn} on PATH. {@link TestRunResult#runner()} says which one ran and why.
 *
 * <p>Every path goes to {@link ProcessBuilder} as its own list element (Java quotes arguments with
 * spaces); nothing is concatenated into a shell string.
 *
 * <p>Stale reports: every {@code **}{@code /target/surefire-reports} is deleted before the run, and
 * only reports modified after the run started are read. Multi-module: all
 * {@code **}{@code /target/surefire-reports/TEST-*.xml} are read.
 */
public final class MavenTestRunner implements TestRunner {

    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(100);
    static final List<String> ARGS = List.of("-q", "-B", "test");
    static final int OUTPUT_LINE_LIMIT = 4000;
    /** File systems with coarse mtimes (FAT: 2 s) must not make a fresh report look stale. */
    private static final Duration MTIME_SLACK = Duration.ofSeconds(2);
    private static final Set<String> SKIP_DIRS = Set.of(".git", ".warden", ".idea", ".vscode", "node_modules", ".mvn");
    private static final List<String> MAVEN_MARKERS = List.of("[ERROR]", "[INFO]", "[WARNING]", "BUILD ", "Tests run:");

    private final boolean windows;
    private final String mvnCommand;
    private final Map<String, String> extraEnv;

    public MavenTestRunner() {
        this(isWindows(), isWindows() ? "mvn.cmd" : "mvn", Map.of());
    }

    /** Test seam: platform, fallback command (name on PATH or absolute path) and extra environment. */
    public MavenTestRunner(boolean windows, String mvnCommand, Map<String, String> extraEnv) {
        this.windows = windows;
        this.mvnCommand = mvnCommand;
        this.extraEnv = Map.copyOf(extraEnv);
    }

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    @Override
    public TestRunResult run(Path projectRoot, Duration timeout) {
        Path root = projectRoot.toAbsolutePath().normalize();
        if (!Files.isRegularFile(root.resolve("pom.xml"))) {
            return TestRunResult.of(TestRunResult.Status.NO_MAVEN_PROJECT, "", "no pom.xml in " + root);
        }
        Instant start = Instant.now();
        Instant deadline = start.plus(timeout);
        try {
            deleteStaleReports(root);
        } catch (IOException e) {
            throw new IllegalStateException("cannot delete stale surefire reports: " + e.getMessage(), e);
        }

        String wrapperName = windows ? "mvnw.cmd" : "mvnw";
        Path wrapper = root.resolve(wrapperName);
        String fallbackReason;
        if (Files.isRegularFile(wrapper)) {
            List<String> cmd = new ArrayList<>();
            if (!windows && !Files.isExecutable(wrapper)) {
                cmd.add("sh");
            }
            cmd.add(wrapper.toString());
            Attempt a = launch(cmd, root, start, deadline);
            if (a.startError == null && !a.failedToStart(root, start)) {
                return collect(a, wrapperName, root, start);
            }
            fallbackReason = wrapperName + " failed to start: "
                    + (a.startError != null ? a.startError : firstLine(a.output));
        } else {
            fallbackReason = "no " + wrapperName;
        }

        Attempt a = launch(List.of(mvnCommand), root, start, deadline);
        String label = mvnCommand + " (fallback: " + fallbackReason + ")";
        if (a.startError != null) {
            return new TestRunResult(TestRunResult.Status.RUNNER_MISSING, "", List.of(), List.of(), "",
                    Duration.between(start, Instant.now()),
                    "runner missing (" + wrapperName + ": " + fallbackReason + "; " + mvnCommand + ": " + a.startError + ")");
        }
        return collect(a, label, root, start);
    }

    // ---------------------------------------------------------------- process

    private final class Attempt {
        String startError;
        boolean timedOut;
        int exit = -1;
        String output = "";

        boolean failedToStart(Path root, Instant start) {
            if (timedOut || exit == 0) {
                return false;
            }
            for (String marker : MAVEN_MARKERS) {
                if (output.contains(marker)) {
                    return false;
                }
            }
            return freshReports(root, start).isEmpty();
        }
    }

    private Attempt launch(List<String> command, Path root, Instant start, Instant deadline) {
        Attempt a = new Attempt();
        List<String> cmd = new ArrayList<>(command);
        cmd.addAll(ARGS);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true);
        pb.environment().putAll(extraEnv);
        Process p;
        try {
            p = pb.start();
        } catch (IOException e) {
            a.startError = e.getMessage();
            return a;
        }
        try {
            p.getOutputStream().close();
        } catch (IOException ignored) {
            // nothing to send
        }
        Deque<String> lines = new ArrayDeque<>();
        Thread reader = Thread.ofVirtual().start(() -> drain(p, lines));
        try {
            long millis = Math.max(1, Duration.between(Instant.now(), deadline).toMillis());
            if (!p.waitFor(millis, TimeUnit.MILLISECONDS)) {
                a.timedOut = true;
                killTree(p);
            } else {
                a.exit = p.exitValue();
            }
            reader.join(Duration.ofSeconds(5));
        } catch (InterruptedException e) {
            killTree(p);
            Thread.currentThread().interrupt();
            a.timedOut = true;
        }
        synchronized (lines) {
            a.output = String.join("\n", lines);
        }
        return a;
    }

    private static void drain(Process p, Deque<String> lines) {
        Charset cs = Charset.forName(System.getProperty("native.encoding", Charset.defaultCharset().name()), Charset.defaultCharset());
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), cs))) {
            String line;
            while ((line = r.readLine()) != null) {
                synchronized (lines) {
                    lines.addLast(line);
                    if (lines.size() > OUTPUT_LINE_LIMIT) {
                        lines.removeFirst();
                    }
                }
            }
        } catch (IOException ignored) {
            // process killed or stream closed
        }
    }

    /** Windows: mvnw.cmd → powershell/cmd → java; kill children first, then the parent. */
    private static void killTree(Process p) {
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly();
        try {
            p.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------- results

    private TestRunResult collect(Attempt a, String runner, Path root, Instant start) {
        Duration elapsed = Duration.between(start, Instant.now());
        if (a.timedOut) {
            return new TestRunResult(TestRunResult.Status.TIMED_OUT, runner, List.of(), List.of(), a.output, elapsed,
                    "timeout " + Duration.between(start, Instant.now()).toSeconds() + "s");
        }
        List<CompileError> compile = MavenOutputParser.parse(a.output, root);
        if (!compile.isEmpty()) {
            return new TestRunResult(TestRunResult.Status.FAILED, runner, compile, List.of(), a.output, elapsed, "");
        }
        List<TestFailure> failures = new ArrayList<>();
        List<String> unreadable = new ArrayList<>();
        for (Path xml : freshReports(root, start)) {
            try {
                Path moduleDir = xml.getParent().getParent().getParent();
                for (TestFailure f : SurefireXmlParser.parse(xml)) {
                    failures.add(f.withSourceFile(sourceFileFor(root, moduleDir, f.className())));
                }
            } catch (IOException | IllegalArgumentException e) {
                unreadable.add(root.relativize(xml).toString().replace('\\', '/') + ": " + e.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            return new TestRunResult(TestRunResult.Status.FAILED, runner, List.of(), failures, a.output, elapsed,
                    String.join("\n", unreadable));
        }
        if (a.exit == 0 && unreadable.isEmpty()) {
            return new TestRunResult(TestRunResult.Status.PASSED, runner, List.of(), List.of(), a.output, elapsed, "");
        }
        String detail = !unreadable.isEmpty()
                ? "unreadable surefire reports:\n" + String.join("\n", unreadable)
                : "maven exited " + a.exit + " without test failures or compiler errors";
        return new TestRunResult(TestRunResult.Status.FAILED, runner, List.of(), List.of(), a.output, elapsed, detail);
    }

    static String sourceFileFor(Path root, Path moduleDir, String className) {
        String top = className.contains("$") ? className.substring(0, className.indexOf('$')) : className;
        Path p = moduleDir.resolve("src/test/java").resolve(top.replace('.', '/') + ".java");
        return root.relativize(p).toString().replace('\\', '/');
    }

    private static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        String line = (nl >= 0 ? t.substring(0, nl) : t).strip();
        return line.isEmpty() ? "no output" : line;
    }

    // ---------------------------------------------------------------- report files

    static void deleteStaleReports(Path root) throws IOException {
        List<Path> dirs = new ArrayList<>();
        walk(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (isReportsDir(dir)) {
                    dirs.add(dir);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return skip(root, dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }
        });
        for (Path d : dirs) {
            try (Stream<Path> s = Files.walk(d)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    static List<Path> freshReports(Path root, Instant start) {
        FileTime cutoff = FileTime.from(start.minus(MTIME_SLACK));
        List<Path> out = new ArrayList<>();
        try {
            walk(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return skip(root, dir) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString();
                    if (name.startsWith("TEST-") && name.endsWith(".xml") && isReportsDir(file.getParent())
                            && attrs.lastModifiedTime().compareTo(cutoff) >= 0) {
                        out.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new IllegalStateException("cannot scan for surefire reports: " + e.getMessage(), e);
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private static void walk(Path root, SimpleFileVisitor<Path> visitor) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                return visitor.preVisitDirectory(dir, attrs);
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                return visitor.visitFile(file, attrs);
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE; // unreadable entries are not ours to report
            }
        });
    }

    private static boolean isReportsDir(Path dir) {
        Path parent = dir == null ? null : dir.getParent();
        return dir != null && parent != null && dir.getFileName() != null
                && dir.getFileName().toString().equals("surefire-reports")
                && parent.getFileName() != null && parent.getFileName().toString().equals("target");
    }

    private static boolean skip(Path root, Path dir) {
        return !dir.equals(root) && dir.getFileName() != null && SKIP_DIRS.contains(dir.getFileName().toString());
    }
}
