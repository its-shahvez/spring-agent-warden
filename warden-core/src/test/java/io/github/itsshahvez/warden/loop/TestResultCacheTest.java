package io.github.itsshahvez.warden.loop;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.runner.CompileError;
import io.github.itsshahvez.warden.runner.TestFailure;
import io.github.itsshahvez.warden.runner.TestRunResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TestResultCacheTest {

    @TempDir
    Path repo;

    private static final TestRunResult PASS =
            new TestRunResult(TestRunResult.Status.PASSED, "mvnw.cmd", List.of(), List.of(), "", Duration.ofSeconds(2), "");
    /** A second, distinguishable result, so a lookup proves it returned the entry of the exact tree. */
    private static final TestRunResult PASS_B =
            new TestRunResult(TestRunResult.Status.NO_MAVEN_PROJECT, "mvn", List.of(), List.of(), "", Duration.ofSeconds(3), "no pom");

    private static TestRunResult pass(int seconds) {
        return new TestRunResult(TestRunResult.Status.PASSED, "mvnw.cmd", List.of(), List.of(), "", Duration.ofSeconds(seconds), "");
    }

    private static TestRunResult fail(String method) {
        TestFailure f = new TestFailure("com.example.FooTest", method, TestFailure.Kind.FAILURE, "java.lang.AssertionError",
                "expected 1 password=hunter2-FAKE", "java.lang.AssertionError: expected 1\n\tat com.example.FooTest." + method + "(FooTest.java:9)",
                "src/test/java/com/example/FooTest.java");
        return new TestRunResult(TestRunResult.Status.FAILED, "mvnw.cmd", List.of(new CompileError("A.java", 3, 4, "boom", "symbol: x")),
                List.of(f), "maven out", Duration.ofMillis(4200), "");
    }

    @Test
    void recordsPerSessionAndClears() {
        TestResultCache store = new TestResultCache(repo);
        assertThat(store.get("s1", "tree-a")).isEmpty();

        store.put("s1", "tree-a", PASS);
        store.put("s2", "tree-b", PASS_B);

        assertThat(store.get("s1", "tree-a")).get().isEqualTo(PASS);
        assertThat(store.get("s1", "tree-b")).isEmpty();
        assertThat(store.get("s2", "tree-b")).get().isEqualTo(PASS_B);
        store.clear("s1");
        assertThat(store.get("s1", "tree-a")).isEmpty();
        assertThat(store.get("s2", "tree-b")).get().isEqualTo(PASS_B);
    }

    @Test
    void corruptFileIsAnEmptyCache() throws Exception {
        TestResultCache store = new TestResultCache(repo);
        Files.createDirectories(store.file().getParent());
        Files.writeString(store.file(), "{nope");

        assertThat(store.get("s1", "x")).isEmpty();
        store.put("s1", "x", PASS);
        assertThat(store.get("s1", "x")).get().isEqualTo(PASS);
    }

    @Test
    void failRoundTripsAndIsScrubbed() throws Exception {
        TestResultCache store = new TestResultCache(repo);
        store.put("s1", "t", fail("adds"));

        TestRunResult r = store.get("s1", "t").orElseThrow();
        assertThat(r.status()).isEqualTo(TestRunResult.Status.FAILED);
        assertThat(r.runner()).isEqualTo("mvnw.cmd");
        assertThat(r.elapsed()).isEqualTo(Duration.ofMillis(4200));
        assertThat(r.compileErrors()).containsExactly(new CompileError("A.java", 3, 4, "boom", "symbol: x"));
        assertThat(r.failures()).hasSize(1);
        TestFailure f = r.failures().get(0);
        assertThat(f.symbol()).isEqualTo("FooTest#adds");
        assertThat(f.sourceFile()).isEqualTo("src/test/java/com/example/FooTest.java");
        assertThat(f.stackTrace()).contains("FooTest.java:9");
        assertThat(Files.readString(store.file())).doesNotContain("hunter2-FAKE");
    }

    @Test
    void unverifiedOutcomesAreNotCached() {
        TestResultCache store = new TestResultCache(repo);
        store.put("s1", "t", TestRunResult.of(TestRunResult.Status.TIMED_OUT, "mvnw.cmd", "timeout"));
        store.put("s1", "u", TestRunResult.of(TestRunResult.Status.RUNNER_MISSING, "", "no mvn"));

        assertThat(store.get("s1", "t")).isEmpty();
        assertThat(store.get("s1", "u")).isEmpty();
    }

    @Test
    void failureEvictsCachedPassesButKeepsFailures() {
        TestResultCache store = new TestResultCache(repo);
        store.put("s1", "pass-1", PASS);
        store.put("s1", "fail-1", fail("a"));
        store.put("s1", "fail-2", fail("b"));

        assertThat(store.get("s1", "pass-1")).isEmpty();
        assertThat(store.get("s1", "fail-1").orElseThrow().failures()).extracting(TestFailure::method).containsExactly("a");
        assertThat(store.get("s1", "fail-2").orElseThrow().failures()).extracting(TestFailure::method).containsExactly("b");
    }

    @Test
    void oldestTreesAreEvictedPastTheCap() {
        TestResultCache store = new TestResultCache(repo);
        for (int i = 0; i < TestResultCache.MAX_TREES + 3; i++) {
            store.put("s1", "t" + i, pass(i));
        }

        int last = TestResultCache.MAX_TREES + 2;
        assertThat(store.size("s1")).isEqualTo(TestResultCache.MAX_TREES);
        assertThat(store.get("s1", "t0")).isEmpty();
        assertThat(store.get("s1", "t2")).isEmpty();
        assertThat(store.get("s1", "t3")).get().isEqualTo(pass(3));
        assertThat(store.get("s1", "t" + last)).get().isEqualTo(pass(last));
    }
}
