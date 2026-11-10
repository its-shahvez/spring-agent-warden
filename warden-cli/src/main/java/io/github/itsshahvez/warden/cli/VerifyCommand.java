package io.github.itsshahvez.warden.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.itsshahvez.warden.analyzer.StaticAnalysis;
import io.github.itsshahvez.warden.git.BaselineStore;
import io.github.itsshahvez.warden.git.ChangeSetBuilder;
import io.github.itsshahvez.warden.git.GitClient;
import io.github.itsshahvez.warden.loop.AttemptTracker;
import io.github.itsshahvez.warden.loop.Fingerprint;
import io.github.itsshahvez.warden.loop.StateFileWriter;
import io.github.itsshahvez.warden.model.HookInput;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.report.FixPackRenderer;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code verify --hook} (Stop hook): static analyzers against the session baseline. BLOCK →
 * fix-pack on stderr + exit 2, until the AttemptTracker limit; then {@code {"systemMessage": ...}}
 * on stdout + exit 0 (escalate to the user). Errors → exit 1 (fail-open).
 *
 * <p>{@code verify --ci --base <ref>}: no stdin, no attempts. Markdown on stdout. BLOCK → exit 1,
 * PASS → 0, errors → 1 (fail-closed).
 */
@Command(name = "verify", description = "Run Warden's analyzers: --hook (Stop hook, reads hook JSON on stdin) or --ci --base <ref>.")
final class VerifyCommand implements Callable<Integer> {

    static final int EXIT_BLOCK = 2;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @ParentCommand
    WardenCli parent;

    @Option(names = "--hook", description = "Stop-hook mode.")
    boolean hook;

    @Option(names = "--ci", description = "CI mode (fail-closed).")
    boolean ci;

    @Option(names = "--base", paramLabel = "<ref>", description = "CI mode: compare the working tree against this ref.")
    String base;

    @Option(names = "--dir", paramLabel = "<dir>", description = "CI mode: repository directory (default: current directory).")
    Path dir;

    @Override
    public Integer call() {
        if (hook == ci) {
            return usage("exactly one of --hook or --ci is required");
        }
        if (ci && (base == null || base.isBlank())) {
            return usage("--ci requires --base <ref>");
        }
        if (hook && (base != null || dir != null)) {
            return usage("--base and --dir are only valid with --ci");
        }
        return hook ? runHook() : runCi();
    }

    private int runHook() {
        try {
            HookInput input = HookInput.parse(parent.in);
            Path cwd = Path.of(input.cwd() != null && !input.cwd().isBlank() ? input.cwd() : System.getProperty("user.dir"));
            GitClient git = GitClient.open(cwd);
            Path root = git.root();
            String sid = input.sessionId();

            BaselineStore baselines = new BaselineStore(root);
            boolean hadBaseline = baselines.get(sid).isPresent();
            String baseSha = baselines.ensure(sid, () -> git.headSha().orElseGet(git::emptyTreeSha));

            Verdict verdict = StaticAnalysis.defaults().run(ChangeSetBuilder.build(git, baseSha));
            AttemptTracker tracker = new AttemptTracker(root);
            StateFileWriter state = new StateFileWriter(root);

            if (!verdict.hasBlocking()) {
                tracker.reset(sid);
                state.writePass(sid, verdict);
                return 0;
            }

            String fp = Fingerprint.of(verdict.findings());
            AttemptTracker.Decision d = tracker.recordBlock(sid, fp);
            if (d.escalate()) {
                state.writeEscalated(sid, fp, d, verdict);
                String msg = FixPackRenderer.escalation(verdict, d.sameCount(), d.totalCount(), d.sameLimitHit());
                parent.out.println(MAPPER.writeValueAsString(Map.of("systemMessage", msg)));
                parent.out.flush();
                return 0;
            }
            state.writeBlock(sid, fp, d, verdict);
            if (!hadBaseline) {
                parent.err.println("(warden: no SessionStart baseline for this session; using HEAD at first Stop)");
            }
            parent.err.print(FixPackRenderer.fixPack(verdict, d.sameCount(), d.maxSame(), d.attemptsLeft()));
            parent.err.flush();
            return EXIT_BLOCK;
        } catch (Exception e) {
            parent.err.println("warden verify: " + e.getMessage());
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
    }

    private int runCi() {
        try {
            GitClient git = GitClient.open(dir != null ? dir : Path.of(System.getProperty("user.dir")));
            String baseSha = git.resolve(base);
            Verdict verdict = StaticAnalysis.defaults().run(ChangeSetBuilder.build(git, baseSha));
            parent.out.print(FixPackRenderer.markdown(verdict, baseSha));
            parent.out.flush();
            return verdict.hasBlocking() ? 1 : 0;
        } catch (RuntimeException e) {
            parent.err.println("warden verify: " + e.getMessage());
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
    }

    private int usage(String message) {
        parent.err.println("warden verify: " + message);
        parent.err.flush();
        return WardenCli.EXIT_ERROR;
    }
}
