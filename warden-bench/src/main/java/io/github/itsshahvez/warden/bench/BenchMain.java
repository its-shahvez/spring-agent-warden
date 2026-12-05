package io.github.itsshahvez.warden.bench;

import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code warden-bench scan} and {@code warden-bench summarize}. Exit 0 = done, 1 = any failure (including an unsafe
 * clone dir, which stops before any git command runs in it).
 */
@Command(name = "warden-bench", mixinStandardHelpOptions = true,
        description = "False-positive benchmark: warden verify --ci --static-only over real commit history.",
        subcommands = {BenchMain.Scan.class, BenchMain.Summarize.class})
public final class BenchMain implements Runnable {

    static final int EXIT_ERROR = 1;

    final PrintStream out;
    final PrintStream err;

    @Option(names = "--warden-root", paramLabel = "<dir>",
            description = "spring-agent-warden checkout (default: located from this jar, else the current directory).")
    Path wardenRoot;

    BenchMain(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
    }

    public static void main(String[] args) {
        System.exit(execute(System.out, System.err, args));
    }

    static int execute(PrintStream out, PrintStream err, String... args) {
        CommandLine cl = new CommandLine(new BenchMain(out, err));
        cl.setOut(new java.io.PrintWriter(out, true));
        cl.setErr(new java.io.PrintWriter(err, true));
        cl.setParameterExceptionHandler((ex, a) -> {
            cl.getErr().println(ex.getMessage());
            ex.getCommandLine().usage(cl.getErr());
            return EXIT_ERROR;
        });
        cl.setExecutionExceptionHandler((ex, c, parseResult) -> {
            c.getErr().println("warden-bench: " + ex.getMessage());
            return EXIT_ERROR;
        });
        return cl.execute(args);
    }

    @Override
    public void run() {
        new CommandLine(this).usage(out);
    }

    Path root() {
        if (wardenRoot != null) {
            return wardenRoot.toAbsolutePath().normalize();
        }
        try {
            Path p = Path.of(BenchMain.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            for (Path d = p; d != null; d = d.getParent()) {
                if (Files.isDirectory(d.resolve("warden-bench")) && Files.isDirectory(d.resolve("warden-cli"))) {
                    return d;
                }
            }
        } catch (URISyntaxException | RuntimeException ignored) {
            // fall through
        }
        return Path.of("").toAbsolutePath();
    }

    @Command(name = "scan", description = "Clone (if needed) into the bench dir and scan the last N non-merge commits.")
    static final class Scan implements Callable<Integer> {

        @ParentCommand
        BenchMain parent;

        @Option(names = "--repo", paramLabel = "<name>", description = "Repo name from repos.txt (repeatable).")
        List<String> names = new ArrayList<>();

        @Option(names = "--all", description = "Scan every repo in repos.txt.")
        boolean all;

        @Option(names = "-n", paramLabel = "<count>", description = "Non-merge commits per repo (default: ${DEFAULT-VALUE}).")
        int n = SummaryWriter.FULL_N;

        @Option(names = "--timeout", paramLabel = "<seconds>", description = "Per-commit warden timeout (default: ${DEFAULT-VALUE}).")
        int timeoutSeconds = 120;

        @Option(names = "--repos", paramLabel = "<file>", description = "Default: <warden-root>/benchmark/repos.txt.")
        Path repos;

        @Option(names = "--bench-dir", paramLabel = "<dir>", description = "Where clones live. Default: <warden-root>/../warden-bench.")
        Path benchDir;

        @Option(names = "--results", paramLabel = "<dir>", description = "Default: <warden-root>/benchmark/results.")
        Path results;

        @Option(names = "--jar", paramLabel = "<warden.jar>", description = "Default: <warden-root>/warden-cli/target/warden.jar.")
        Path jar;

        @Override
        public Integer call() throws Exception {
            Path root = parent.root();
            if (all == !names.isEmpty()) {
                parent.err.println("warden-bench scan: exactly one of --all or --repo <name> is required");
                return EXIT_ERROR;
            }
            if (n < 1 || timeoutSeconds < 1) {
                parent.err.println("warden-bench scan: -n and --timeout must be >= 1");
                return EXIT_ERROR;
            }
            Path jarPath = jar != null ? jar : root.resolve("warden-cli/target/warden.jar");
            if (!Files.isRegularFile(jarPath)) {
                parent.err.println("warden-bench scan: " + jarPath + " not found (run ./mvnw -q verify first)");
                return EXIT_ERROR;
            }
            List<RepoList.Repo> all = RepoList.load(repos != null ? repos : root.resolve("benchmark/repos.txt"));
            List<RepoList.Repo> selected = new ArrayList<>();
            if (this.all) {
                selected.addAll(all);
            } else {
                for (String name : names) {
                    selected.add(all.stream().filter(r -> r.name().equals(name)).findFirst()
                            .orElseThrow(() -> new BenchException("no repo '" + name + "' in repos.txt")));
                }
            }
            Path bench = benchDir != null ? benchDir : root.resolve("../warden-bench");
            Path res = results != null ? results : root.resolve("benchmark/results");
            // Validate every clone dir up front: nothing runs if any of them is unsafe.
            for (RepoList.Repo r : selected) {
                PathSafety.cloneDir(bench, r.name(), root);
            }
            CommitScanner scanner = new CommitScanner(new Git(), WardenRunner.jar(jarPath.toAbsolutePath()), bench, root,
                    Duration.ofSeconds(timeoutSeconds), parent.out);
            int rc = 0;
            for (RepoList.Repo r : selected) {
                try {
                    CommitScanner.Totals t = scanner.scan(r, n, res);
                    parent.out.printf("[%s] done: %s%n", r.name(), t);
                } catch (BenchException e) {
                    parent.err.println("warden-bench scan [" + r.name() + "]: " + e.getMessage());
                    rc = EXIT_ERROR;
                }
            }
            return rc;
        }
    }

    @Command(name = "summarize", description = "Write SUMMARY.md from the results dir (keeps Triage values and notes).")
    static final class Summarize implements Callable<Integer> {

        @ParentCommand
        BenchMain parent;

        @Option(names = "--results", paramLabel = "<dir>", description = "Default: <warden-root>/benchmark/results.")
        Path results;

        @Override
        public Integer call() throws Exception {
            Path res = results != null ? results : parent.root().resolve("benchmark/results");
            if (!Files.isDirectory(res)) {
                parent.err.println("warden-bench summarize: " + res + " does not exist");
                return EXIT_ERROR;
            }
            Path out = res.resolve("SUMMARY.md");
            SummaryWriter.write(res, out);
            parent.out.println("wrote " + out);
            return 0;
        }
    }
}
