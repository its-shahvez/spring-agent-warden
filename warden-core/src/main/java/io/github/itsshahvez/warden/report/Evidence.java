package io.github.itsshahvez.warden.report;

import io.github.itsshahvez.warden.compress.FailureFingerprint;
import io.github.itsshahvez.warden.compress.StackCompressor;
import io.github.itsshahvez.warden.compress.TokenCounter;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.runner.CompileError;
import io.github.itsshahvez.warden.runner.TestFailure;
import io.github.itsshahvez.warden.runner.TestRunResult;
import io.github.itsshahvez.warden.scrub.SecretScrubber;
import io.github.itsshahvez.warden.vault.EvidenceVault;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything one verify run has to report, in fix order (static BLOCK findings, compile errors,
 * test failures, build failures, then WARN findings), each item with its compressed body and, for
 * runtime evidence, a vault ref holding the full scrubbed raw text.
 */
public final class Evidence {

    public static final String RULE_TEST = "TEST";
    public static final String RULE_COMPILE = "COMPILE";
    public static final String RULE_BUILD = "BUILD";
    static final int BUILD_TAIL_LINES = 20;

    public enum Section {
        STATIC_BLOCK("BLOCK findings (fix in this order):"),
        COMPILE("Compile errors:"),
        TEST("Test failures:"),
        BUILD("Build failure:"),
        STATIC_WARN("WARN findings (not blocking):");

        final String heading;

        Section(String heading) {
            this.heading = heading;
        }
    }

    /**
     * @param ref  vault ref with the full raw evidence, or {@code null} (static findings are shown in full)
     * @param raw  uncompressed text this item stands for (counted in "Raw: X tokens")
     */
    public record Item(Section section, String title, String body, String ref, String raw) {
    }

    private final List<Item> items;
    private final Map<String, String> vaultEntries;
    private final List<Finding> runFindings;
    private final String runner;
    private final String fullRef;
    private final String fullText;
    private final int rawTokens;
    private final int strippedFrames;

    private Evidence(List<Item> items, Map<String, String> vaultEntries, List<Finding> runFindings, String runner, int strippedFrames) {
        this.items = List.copyOf(items);
        this.vaultEntries = vaultEntries;
        this.runFindings = List.copyOf(runFindings);
        this.runner = runner;
        this.strippedFrames = strippedFrames;
        StringBuilder full = new StringBuilder();
        StringBuilder identity = new StringBuilder();
        for (Item it : items) {
            full.append("=== ").append(it.title()).append(it.ref() != null ? "  (" + it.ref() + ")" : "").append(" ===\n")
                    .append(it.raw().stripTrailing()).append("\n\n");
            identity.append(it.title()).append('\n').append(it.ref()).append('\n');
        }
        this.fullText = SecretScrubber.scrub(full.toString());
        this.fullRef = FailureFingerprint.ref("RUN\n" + identity);
        this.rawTokens = TokenCounter.count(fullText);
    }

    /** Static findings only (static BLOCK: tests were not run). */
    public static Evidence ofStatic(Verdict staticVerdict) {
        return build(staticVerdict, null);
    }

    /** @param run test run result, or {@code null} when tests did not run */
    public static Evidence build(Verdict staticVerdict, TestRunResult run) {
        List<Item> items = new ArrayList<>();
        Map<String, String> vault = new LinkedHashMap<>();
        List<Finding> findings = new ArrayList<>();
        int stripped = 0;

        for (Finding f : FixPackRenderer.blocking(staticVerdict)) {
            items.add(staticItem(Section.STATIC_BLOCK, f));
        }
        if (run != null && run.status() == TestRunResult.Status.FAILED) {
            String output = SecretScrubber.scrub(run.output());
            if (!run.compileErrors().isEmpty()) {
                StringBuilder id = new StringBuilder("COMPILE\n");
                run.compileErrors().forEach(e -> id.append(e.render()).append('\n'));
                String ref = FailureFingerprint.ref(id.toString());
                vault.put(ref, "Maven output (" + run.runner() + "):\n\n" + output);
                for (CompileError e : run.compileErrors()) {
                    String title = RULE_COMPILE + " " + e.file() + ":" + e.line();
                    items.add(new Item(Section.COMPILE, title, e.render(), ref, e.render()));
                    findings.add(new Finding(RULE_COMPILE, Severity.BLOCK, e.file(), e.line(), e.file(), e.message(),
                            "full compiler output: warden expand " + ref));
                }
            }
            stripped += addTestItems(run.failures(), items, vault, findings);
            if (run.compileErrors().isEmpty() && (run.failures().isEmpty() || !run.detail().isBlank())) {
                String detail = run.detail().isBlank() ? "maven failed" : run.detail();
                String ref = FailureFingerprint.ref("BUILD\n" + detail);
                vault.put(ref, detail + "\n\nMaven output (" + run.runner() + "):\n\n" + output);
                String body = detail + "\n" + tail(output, BUILD_TAIL_LINES);
                items.add(new Item(Section.BUILD, RULE_BUILD + " maven", body, ref, detail + "\n" + output));
                findings.add(new Finding(RULE_BUILD, Severity.BLOCK, "pom.xml", 0, "maven", firstLine(detail),
                        "full maven output: warden expand " + ref));
            }
        }
        for (Finding f : FixPackRenderer.warnings(staticVerdict)) {
            items.add(staticItem(Section.STATIC_WARN, f));
        }
        return new Evidence(items, vault, findings, run == null ? "" : run.runner(), stripped);
    }

    private static int addTestItems(List<TestFailure> failures, List<Item> items, Map<String, String> vault, List<Finding> findings) {
        record Group(StackCompressor.Compressed compressed, List<TestFailure> members) {
        }
        Map<String, Group> groups = new LinkedHashMap<>();
        for (TestFailure f : failures) {
            StackCompressor.Compressed c = StackCompressor.compress(SecretScrubber.scrub(f.traceOrHeader()));
            String key = FailureFingerprint.key(c.rootCause(), c.topAppFrame());
            groups.computeIfAbsent(key, k -> new Group(c, new ArrayList<>())).members().add(f);
        }
        int stripped = 0;
        for (Map.Entry<String, Group> e : groups.entrySet()) {
            Group g = e.getValue();
            String ref = FailureFingerprint.ref("TEST\n" + e.getKey());
            TestFailure first = g.members().get(0);
            StringBuilder raw = new StringBuilder();
            for (TestFailure f : g.members()) {
                raw.append("--- ").append(f.className()).append('#').append(f.method()).append(" [").append(f.kind()).append("]\n")
                        .append(f.traceOrHeader().stripTrailing()).append("\n\n");
                findings.add(new Finding(RULE_TEST, Severity.BLOCK, f.sourceFile() != null ? f.sourceFile() : f.className(), 0,
                        f.symbol(), firstLine(f.type().isBlank() ? f.message() : f.type() + ": " + f.message()),
                        "full trace: warden expand " + ref));
            }
            vault.put(ref, raw.toString());
            String title = RULE_TEST + " " + first.symbol() + " [" + first.kind() + "]";
            if (g.members().size() > 1) {
                Set<String> others = new LinkedHashSet<>();
                g.members().subList(1, g.members().size()).forEach(f -> others.add(f.symbol()));
                title += " (same failure in " + g.members().size() + " tests; also: " + String.join(", ", others) + ")";
            }
            items.add(new Item(Section.TEST, title, g.compressed().text(), ref, raw.toString()));
            stripped += g.compressed().strippedFrames() * g.members().size();
        }
        return stripped;
    }

    private static Item staticItem(Section section, Finding f) {
        String title = f.ruleId() + " " + FixPackRenderer.location(f) + "  " + f.symbol();
        String body = f.message() + (f.hint() != null && !f.hint().isBlank() ? "\nhint: " + f.hint() : "");
        return new Item(section, title, body, null, title + "\n" + body);
    }

    /** Writes every per-item entry and the combined run entry (all scrubbed by the vault). */
    public void store(EvidenceVault vault) {
        vaultEntries.forEach(vault::write);
        vault.write(fullRef, fullText);
    }

    public List<Item> items() {
        return items;
    }

    /** TEST/COMPILE/BUILD findings (BLOCK) for the verdict, fingerprint and STATE.md. */
    public List<Finding> runFindings() {
        return runFindings;
    }

    public String runner() {
        return runner;
    }

    public String fullRef() {
        return fullRef;
    }

    public int rawTokens() {
        return rawTokens;
    }

    public int strippedFrames() {
        return strippedFrames;
    }

    static String tail(String text, int lines) {
        String[] all = text.strip().split("\\R");
        int from = Math.max(0, all.length - lines);
        return String.join("\n", List.of(all).subList(from, all.length));
    }

    static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        return nl >= 0 ? t.substring(0, nl).strip() : t;
    }
}
