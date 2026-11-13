package io.github.itsshahvez.warden.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.itsshahvez.warden.analyzer.StaticAnalysis;
import io.github.itsshahvez.warden.git.BaselineStore;
import io.github.itsshahvez.warden.git.ChangeSetBuilder;
import io.github.itsshahvez.warden.git.GitClient;
import io.github.itsshahvez.warden.loop.AttemptTracker;
import io.github.itsshahvez.warden.loop.Fingerprint;
import io.github.itsshahvez.warden.loop.StateFileWriter;
import io.github.itsshahvez.warden.loop.TestResultCache;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.HookInput;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.policy.PolicyApplier;
import io.github.itsshahvez.warden.policy.PolicyException;
import io.github.itsshahvez.warden.policy.SymbolHasher;
import io.github.itsshahvez.warden.policy.Waiver;
import io.github.itsshahvez.warden.policy.WaiverStore;
import io.github.itsshahvez.warden.policy.WardenPolicy;
import io.github.itsshahvez.warden.report.Evidence;
import io.github.itsshahvez.warden.report.FixPackRenderer;
import io.github.itsshahvez.warden.runner.TestRunResult;
import io.github.itsshahvez.warden.vault.EvidenceVault;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * {@code verify --hook} (Stop hook): {@code .warden/PAUSE} → exit 0 with a systemMessage. Otherwise
 * static analyzers against the session-start working-tree snapshot (only the agent's changes); BLOCK →
 * fix-pack on stderr + exit 2 (tests are not run). Static PASS → tests ({@code mvnw}/{@code mvn -q -B
 * test}), or the cached PASS/FAIL for this exact tree; failures → fix-pack + exit 2. All BLOCKs count
 * against the AttemptTracker; past the limit → {@code {"systemMessage": ...}} on stdout + exit 0. A tree
 * identical to the last BLOCK escalates at once (no attempt counted, no test run). A tree identical to
 * the session-start snapshot is never blocked (failing tests there are pre-existing). Tests that time
 * out or have no runner → systemMessage + exit 0 ("not verified"). Errors → exit 1 (fail-open).
 *
 * <p>{@code verify --ci --base <ref>}: no stdin, no attempts, no cache, PAUSE ignored. Static
 * analyzers, then tests unless {@code --static-only}. Markdown on stdout. BLOCK / not verified /
 * errors → exit 1 (fail-closed), PASS → 0.
 *
 * <p>Policy: static findings go through {@code warden.yaml} rule overrides and {@code warden-waivers.yaml}
 * ({@link PolicyApplier}). Hook mode reads both from the working tree; CI reads {@code warden.yaml} from the
 * base ref and waivers from the working tree, listing the new ones in a separate markdown section.
 * An invalid file → exit 1.
 */
@Command(name = "verify", description = "Run Warden's analyzers and tests: --hook (Stop hook, reads hook JSON on stdin) or --ci --base <ref>.")
final class VerifyCommand implements Callable<Integer> {

    static final int EXIT_BLOCK = 2;
    static final String PAUSE_FILE = ".warden/PAUSE";
    static final int DEFAULT_HOOK_TIMEOUT_SECONDS = 100;
    static final int DEFAULT_CI_TIMEOUT_SECONDS = 600;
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

    @Option(names = "--static-only", description = "CI mode: skip the test run.")
    boolean staticOnly;

    @Option(names = "--test-timeout", paramLabel = "<seconds>",
            description = "Test-run timeout (default: 100 with --hook, 600 with --ci).")
    Integer testTimeout;

    @Override
    public Integer call() {
        if (hook == ci) {
            return usage("exactly one of --hook or --ci is required");
        }
        if (ci && (base == null || base.isBlank())) {
            return usage("--ci requires --base <ref>");
        }
        if (hook && (base != null || dir != null || staticOnly)) {
            return usage("--base, --dir and --static-only are only valid with --ci");
        }
        if (testTimeout != null && testTimeout < 1) {
            return usage("--test-timeout must be >= 1");
        }
        return hook ? runHook() : runCi();
    }

    /** Set once warden.yaml is loaded; the defaults until then. */
    private WardenPolicy policy = WardenPolicy.defaults();

    /** {@code --test-timeout} > warden.yaml > built-in default. */
    private Duration timeout() {
        if (testTimeout != null) {
            return Duration.ofSeconds(testTimeout);
        }
        return Duration.ofSeconds(hook ? policy.testTimeoutOr(DEFAULT_HOOK_TIMEOUT_SECONDS)
                : policy.ciTestTimeoutOr(DEFAULT_CI_TIMEOUT_SECONDS));
    }

    /** Severity overrides + waivers on the static verdict (test failures are never waivable). */
    private static Verdict applyPolicy(Verdict staticVerdict, WardenPolicy policy, List<Waiver> waivers, Path root) {
        SymbolHasher hasher = new SymbolHasher(root);
        return PolicyApplier.apply(staticVerdict, policy, waivers, LocalDate.now(), hasher::hash);
    }

    private int runHook() {
        try {
            HookInput input = HookInput.parse(parent.in);
            Path cwd = Path.of(input.cwd() != null && !input.cwd().isBlank() ? input.cwd() : System.getProperty("user.dir"));
            if (Files.exists(cwd.resolve(PAUSE_FILE))) {
                return paused();
            }
            GitClient git = GitClient.open(cwd);
            Path root = git.root();
            if (Files.exists(root.resolve(PAUSE_FILE))) {
                return paused();
            }
            String sid = input.sessionId();
            // Working tree, not the baseline: a waiver the user writes mid-session must take effect.
            policy = WardenPolicy.load(root);
            List<Waiver> waivers = WaiverStore.load(root);

            BaselineStore baselines = new BaselineStore(root);
            boolean hadBaseline = baselines.baseline(sid).isPresent();
            BaselineStore.Baseline baseline = baselines.ensureBaseline(sid,
                    () -> BaselineStore.Baseline.ofSha(git.headSha().orElseGet(git::emptyTreeSha)));
            String diffBase = baseline.diffBase();
            if (baseline.baseTree() != null && !git.objectExists(baseline.baseTree())) {
                parent.err.println("(warden: session-start tree snapshot " + baseline.baseTree()
                        + " is gone (git gc?); using session-start HEAD " + baseline.baseSha() + ")");
                diffBase = baseline.baseSha();
            }

            GitClient.Snapshot snap = git.snapshot(diffBase);
            String tree = snap.treeHash();
            boolean unchangedSinceBaseline = tree.equals(git.treeOf(diffBase));
            int maxSame = policy.maxAttemptsOr(AttemptTracker.DEFAULT_MAX_SAME);
            AttemptTracker tracker = new AttemptTracker(root, maxSame,
                    policy.maxTotalAttemptsOr(AttemptTracker.DEFAULT_MAX_TOTAL, maxSame));
            StateFileWriter state = new StateFileWriter(root);
            TestResultCache cache = new TestResultCache(root);
            boolean noProgress = !unchangedSinceBaseline && tracker.lastBlockTree(sid).filter(tree::equals).isPresent();
            Ctx ctx = new Ctx(root, sid, tree, tracker, state, hadBaseline, noProgress);

            // Analyzers see only the agent's changes: the diff against the session-start working tree.
            Verdict staticVerdict = applyPolicy(
                    StaticAnalysis.defaults().run(ChangeSetBuilder.build(git, diffBase, snap.changedFiles())),
                    policy, waivers, root);
            if (staticVerdict.hasBlocking()) {
                return block(ctx, staticVerdict, Evidence.ofStatic(staticVerdict));
            }

            Optional<TestRunResult> cached = cache.get(sid, tree);
            TestRunResult run;
            if (cached.isPresent()) {
                run = cached.get();
            } else if (noProgress) {
                // Same tree as the last BLOCK and nothing cached to show: never re-run the tests for it.
                String fp = tracker.lastFingerprint(sid).orElse("unknown");
                state.writeNoProgress(sid, fp, staticVerdict);
                systemMessage(FixPackRenderer.noProgress(staticVerdict));
                return 0;
            } else {
                run = parent.testRunner.run(root, timeout());
                cache.put(sid, tree, run);
            }
            switch (run.status()) {
                case PASSED, NO_MAVEN_PROJECT -> {
                    tracker.reset(sid);
                    if (cached.isPresent()) {
                        state.writePass(sid, staticVerdict, "Tests: skipped (working tree unchanged since last PASS)");
                        parent.err.println("(warden: tests skipped: working tree unchanged since last PASS)");
                        parent.err.flush();
                    } else {
                        state.writePass(sid, staticVerdict, testsLine(run));
                    }
                    return 0;
                }
                case TIMED_OUT, RUNNER_MISSING -> {
                    String reason = notVerifiedReason(run);
                    state.writeNotVerified(sid, reason, staticVerdict);
                    systemMessage("Warden: tests not verified: " + reason + ". Static analysis passed. See .warden/STATE.md.");
                    return 0;
                }
                default -> {
                    if (cached.isPresent()) {
                        parent.err.println("(warden: tests not rerun: cached FAILED result for this exact working tree)");
                    }
                    Evidence ev = Evidence.build(staticVerdict, run);
                    if (unchangedSinceBaseline) {
                        ev.store(new EvidenceVault(root));
                        state.writePreExisting(sid, merge(staticVerdict, ev),
                                testsLine(run) + (cached.isPresent() ? " [cached for this tree]" : ""));
                        systemMessage(FixPackRenderer.preExisting(ev.runFindings().size()));
                        return 0;
                    }
                    return block(ctx, merge(staticVerdict, ev), ev);
                }
            }
        } catch (Exception e) {
            parent.err.println("warden verify: " + e.getMessage());
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
    }

    /** Per-Stop context for {@link #block}. */
    private record Ctx(Path root, String sid, String tree, AttemptTracker tracker, StateFileWriter state,
                       boolean hadBaseline, boolean noProgress) {
    }

    private int block(Ctx c, Verdict verdict, Evidence evidence) throws Exception {
        evidence.store(new EvidenceVault(c.root()));
        String fp = Fingerprint.of(verdict.findings());
        if (c.noProgress()) {
            // Identical tree to the last BLOCK: the agent did nothing. Escalate now, without spending an attempt.
            c.state().writeNoProgress(c.sid(), fp, verdict);
            systemMessage(FixPackRenderer.noProgress(verdict));
            return 0;
        }
        AttemptTracker.Decision d = c.tracker().recordBlock(c.sid(), fp, c.tree());
        if (d.escalate()) {
            c.state().writeEscalated(c.sid(), fp, d, verdict);
            systemMessage(FixPackRenderer.escalation(verdict, d.sameCount(), d.totalCount(), d.sameLimitHit()));
            return 0;
        }
        c.state().writeBlock(c.sid(), fp, d, verdict);
        if (!c.hadBaseline()) {
            parent.err.println("(warden: no SessionStart baseline for this session; using HEAD at first Stop)");
        }
        parent.err.print(FixPackRenderer.fixPack(evidence, d.sameCount(), d.maxSame(), d.attemptsLeft()));
        parent.err.flush();
        return EXIT_BLOCK;
    }

    private int paused() throws Exception {
        systemMessage("Warden paused (" + PAUSE_FILE + ")");
        return 0;
    }

    private void systemMessage(String msg) throws Exception {
        parent.out.println(MAPPER.writeValueAsString(Map.of("systemMessage", msg)));
        parent.out.flush();
    }

    private int runCi() {
        try {
            GitClient git = GitClient.open(dir != null ? dir : Path.of(System.getProperty("user.dir")));
            String baseSha = git.resolve(base);
            // Policy comes from the BASE ref: a PR cannot relax its own rules. Waivers come from the PR
            // (they are reviewed with it) and the new ones are listed separately for reviewers.
            policy = git.showFile(baseSha, WardenPolicy.FILE)
                    .map(text -> WardenPolicy.parse(text, base + ":" + WardenPolicy.FILE))
                    .orElse(WardenPolicy.defaults());
            List<Waiver> waivers = WaiverStore.load(git.root());
            String newWaiversMd = FixPackRenderer.newWaivers(newWaivers(waivers, baseWaivers(git, baseSha)));
            Verdict staticVerdict = applyPolicy(StaticAnalysis.defaults().run(ChangeSetBuilder.build(git, baseSha)),
                    policy, waivers, git.root());
            if (staticVerdict.hasBlocking()) {
                parent.out.print(FixPackRenderer.markdown(staticVerdict, baseSha, null, "Tests: not run (static BLOCK)", null) + newWaiversMd);
                parent.out.flush();
                return 1;
            }
            if (staticOnly) {
                parent.out.print(FixPackRenderer.markdown(staticVerdict, baseSha, null, "Tests: skipped (--static-only)", null) + newWaiversMd);
                parent.out.flush();
                return 0;
            }
            TestRunResult run = parent.testRunner.run(git.root(), timeout());
            switch (run.status()) {
                case PASSED, NO_MAVEN_PROJECT -> {
                    parent.out.print(FixPackRenderer.markdown(staticVerdict, baseSha, "PASS", testsLine(run), null) + newWaiversMd);
                    parent.out.flush();
                    return 0;
                }
                case TIMED_OUT, RUNNER_MISSING -> {
                    parent.out.print(FixPackRenderer.markdown(staticVerdict, baseSha, "NOT VERIFIED",
                            "Tests: not verified: " + notVerifiedReason(run), null) + newWaiversMd);
                    parent.out.flush();
                    return 1;
                }
                default -> {
                    Evidence ev = Evidence.build(staticVerdict, run);
                    ev.store(new EvidenceVault(git.root()));
                    parent.out.print(FixPackRenderer.markdown(merge(staticVerdict, ev), baseSha, "BLOCK", testsLine(run), ev) + newWaiversMd);
                    parent.out.flush();
                    return 1;
                }
            }
        } catch (RuntimeException e) {
            parent.err.println("warden verify: " + e.getMessage());
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
    }

    /** Waivers at the base ref; an unreadable base file counts as none (every PR waiver then shows as new). */
    private static List<Waiver> baseWaivers(GitClient git, String baseSha) {
        try {
            return git.showFile(baseSha, WaiverStore.FILE).map(t -> WaiverStore.parse(t, "base")).orElse(List.of());
        } catch (PolicyException e) {
            return List.of();
        }
    }

    /** PR waivers with no base entry of the same rule + symbol + contentHash. */
    static List<Waiver> newWaivers(List<Waiver> pr, List<Waiver> atBase) {
        return pr.stream()
                .filter(w -> atBase.stream().noneMatch(b -> b.sameTarget(w) && Objects.equals(b.contentHash(), w.contentHash())))
                .toList();
    }

    private String notVerifiedReason(TestRunResult run) {
        return run.status() == TestRunResult.Status.TIMED_OUT
                ? "timeout " + timeout().toSeconds() + "s" + (run.runner().isEmpty() ? "" : " (" + run.runner() + ")")
                : "runner missing" + (run.detail().isEmpty() ? "" : " (" + run.detail() + ")");
    }

    private static String testsLine(TestRunResult run) {
        return switch (run.status()) {
            case PASSED -> "Tests: PASSED (" + run.runner() + ", " + run.elapsed().toSeconds() + "s)";
            case NO_MAVEN_PROJECT -> "Tests: skipped (no pom.xml)";
            case FAILED -> "Tests: FAILED (" + run.runner() + ")";
            default -> "Tests: " + run.status();
        };
    }

    private static Verdict merge(Verdict staticVerdict, Evidence ev) {
        List<Finding> all = new ArrayList<>(staticVerdict.findings());
        all.addAll(ev.runFindings());
        return new Verdict(all);
    }

    private int usage(String message) {
        parent.err.println("warden verify: " + message);
        parent.err.flush();
        return WardenCli.EXIT_ERROR;
    }
}
