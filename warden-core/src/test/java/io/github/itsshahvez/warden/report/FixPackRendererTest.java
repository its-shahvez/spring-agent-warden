package io.github.itsshahvez.warden.report;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.compress.TokenCounter;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.runner.CompileError;
import io.github.itsshahvez.warden.runner.Samples;
import io.github.itsshahvez.warden.runner.SurefireXmlParser;
import io.github.itsshahvez.warden.runner.TestFailure;
import io.github.itsshahvez.warden.runner.TestRunResult;
import io.github.itsshahvez.warden.vault.EvidenceVault;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixPackRendererTest {

    private static final Pattern HEADER = Pattern.compile(
            "Raw: (\\d+) tokens -> Fix-pack: (\\d+) tokens \\| stripped (\\d+) frames \\| full: warden expand (WARDEN-[0-9a-f]{8})");

    @TempDir
    Path repo;

    static List<TestFailure> sampleFailures() throws Exception {
        List<TestFailure> all = new ArrayList<>();
        for (String s : List.of(Samples.ORDER_IT, Samples.PRICE, Samples.CONTROLLER)) {
            all.addAll(SurefireXmlParser.parse(Samples.path(s)));
        }
        return all;
    }

    static TestRunResult failed(List<CompileError> compile, List<TestFailure> failures) {
        return new TestRunResult(TestRunResult.Status.FAILED, "mvnw.cmd", compile, failures, "[ERROR] Tests run: 6", Duration.ofSeconds(3), "");
    }

    @Test
    void orderIsStaticThenCompileThenTests() throws Exception {
        Verdict stat = new Verdict(List.of(
                new Finding("P001", Severity.WARN, "src/main/resources/application.properties", 3, "management", "risky", null)));
        Verdict block = new Verdict(List.of(new Finding("T002", Severity.BLOCK, "src/test/java/A.java", 5, "A.b", "@Disabled added", "remove it")));
        Verdict both = new Verdict(List.of(block.findings().get(0), stat.findings().get(0)));
        List<CompileError> compile = List.of(new CompileError("src/main/java/B.java", 4, 2, "cannot find symbol", ""));

        String text = FixPackRenderer.fixPack(Evidence.build(both, failed(compile, sampleFailures().subList(2, 3))), 1, 3, 2);

        int s = text.indexOf("T002 src/test/java/A.java:5");
        int c = text.indexOf("COMPILE src/main/java/B.java:4");
        int t = text.indexOf("TEST PriceCalculatorTest#appliesTenPercentDiscount");
        int w = text.indexOf("P001");
        assertThat(s).isPositive();
        assertThat(c).isGreaterThan(s);
        assertThat(t).isGreaterThan(c);
        assertThat(w).isGreaterThan(t);
        assertThat(text).startsWith("Warden BLOCK (attempt 1/3, attempts left: 2)\n").contains("Runner: mvnw.cmd");
    }

    @Test
    void headerNumbersAreHonestAndBudgetHolds() throws Exception {
        Evidence ev = Evidence.build(Verdict.clean(), failed(List.of(), sampleFailures()));

        String text = FixPackRenderer.fixPack(ev, 1, 3, 2);

        Matcher m = HEADER.matcher(text);
        assertThat(m.find()).as(text).isTrue();
        int raw = Integer.parseInt(m.group(1));
        int fixPack = Integer.parseInt(m.group(2));
        assertThat(raw).isEqualTo(ev.rawTokens());
        assertThat(fixPack).isEqualTo(TokenCounter.count(text));
        assertThat(fixPack).isLessThanOrEqualTo(FixPackRenderer.DEFAULT_TOKEN_BUDGET);
        assertThat(Integer.parseInt(m.group(3))).isEqualTo(ev.strippedFrames()).isPositive();
        assertThat(m.group(4)).isEqualTo(ev.fullRef());
        assertThat(text).as("the root cause of the first failure is always shown")
                .contains("1. TEST OrderServiceIT#placesOrder")
                .contains("PSQLException: FATAL: password authentication failed");
    }

    @Test
    void neverRendersZeroItemsEvenWhenTheFirstIsHuge() {
        StringBuilder trace = new StringBuilder("java.lang.IllegalStateException: boom\n");
        for (int i = 0; i < 8; i++) {
            trace.append("\tat com.example.Very").append("Long".repeat(30)).append(".m").append(i).append("(X.java:").append(i + 1).append(")\n");
        }
        TestFailure huge = new TestFailure("com.example.HugeTest", "big", TestFailure.Kind.ERROR, "java.lang.IllegalStateException", "boom",
                trace.toString(), null);

        String text = FixPackRenderer.fixPack(Evidence.build(Verdict.clean(), failed(List.of(), List.of(huge))), 1, 3, 2, 200);

        assertThat(TokenCounter.count(text)).isLessThanOrEqualTo(200);
        assertThat(text).contains("1. TEST HugeTest#big", "java.lang.IllegalStateException: boom", "[... truncated: warden expand WARDEN-");
    }

    @Test
    void sameFailureIsDeduplicated() throws Exception {
        Evidence ev = Evidence.build(Verdict.clean(), failed(List.of(), sampleFailures().subList(0, 2)));

        assertThat(ev.items()).hasSize(1);
        assertThat(ev.items().get(0).title()).contains("same failure in 2 tests", "OrderServiceIT#cancelsOrder");
        assertThat(ev.runFindings()).extracting(Finding::symbol)
                .containsExactly("OrderServiceIT#placesOrder", "OrderServiceIT#cancelsOrder");
    }

    @Test
    void overBudgetCutsTrailingItemsAndListsTheirRefs() {
        List<TestFailure> many = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            many.add(new TestFailure("com.example.T" + i, "m" + i, TestFailure.Kind.FAILURE, "java.lang.AssertionError",
                    "expected " + i, "java.lang.AssertionError: expected value number " + i + " to be something else entirely\n"
                    + "\tat com.example.T" + i + ".m" + i + "(T" + i + ".java:" + (i + 10) + ")", null));
        }
        Evidence ev = Evidence.build(Verdict.clean(), failed(List.of(), many));

        String text = FixPackRenderer.fixPack(ev, 1, 3, 2);

        assertThat(TokenCounter.count(text)).isLessThanOrEqualTo(FixPackRenderer.DEFAULT_TOKEN_BUDGET);
        assertThat(text).contains("TEST T0#m0").doesNotContain("TEST T39#m39");
        assertThat(text).containsPattern("\\+\\d+ more omitted \\(token budget\\): warden expand WARDEN-[0-9a-f]{8}");
        String lastRef = ev.items().get(ev.items().size() - 1).ref();
        assertThat(text).contains(lastRef).contains("everything: warden expand " + ev.fullRef());
    }

    @Test
    void secretsNeverReachFixPackOrVault() throws Exception {
        Evidence ev = Evidence.build(Verdict.clean(), failed(List.of(), sampleFailures()));
        ev.store(new EvidenceVault(repo));

        String text = FixPackRenderer.fixPack(ev, 1, 3, 2);

        for (String secret : List.of("hunter2-FAKE", "S3cr3t-FAKE-pw", "eyJhbGciOiJIUzI1NiJ9", "sk_test_FAKE")) {
            assertThat(text).doesNotContain(secret);
            try (var files = Files.list(repo.resolve(EvidenceVault.RELATIVE_DIR))) {
                for (Path f : files.toList()) {
                    assertThat(Files.readString(f)).as(f.toString()).doesNotContain(secret);
                }
            }
        }
        String full = new EvidenceVault(repo).read(ev.fullRef()).orElseThrow();
        assertThat(full).contains("ForkedBooter.main", "[REDACTED]");
    }

    @Test
    void buildFailureWithoutDetailsStillBlocks() {
        TestRunResult run = new TestRunResult(TestRunResult.Status.FAILED, "mvn", List.of(), List.of(),
                "[ERROR] Failed to execute goal ... password=oops", Duration.ZERO, "maven exited 1 without test failures or compiler errors");

        Evidence ev = Evidence.build(Verdict.clean(), run);

        assertThat(ev.runFindings()).extracting(Finding::ruleId).containsExactly("BUILD");
        assertThat(FixPackRenderer.fixPack(ev, 1, 3, 2)).contains("Build failure:", "maven exited 1").doesNotContain("oops");
    }

    @Test
    void staticOnlyFixPackKeepsPhase3Shape() {
        Verdict v = new Verdict(List.of(new Finding("T001", Severity.BLOCK, "src/test/java/A.java", 0, "A.gone", "test deleted", null)));

        String text = FixPackRenderer.fixPack(Evidence.ofStatic(v), 2, 3, 1);

        assertThat(text).startsWith("Warden BLOCK (attempt 2/3, attempts left: 1)")
                .contains("BLOCK findings (fix in this order):", "1. T001 src/test/java/A.java  A.gone", "stripped 0 frames")
                .doesNotContain("Runner:");
    }
}
