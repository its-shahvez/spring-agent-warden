package io.github.itsshahvez.warden.runner;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Outcome of one test run.
 *
 * @param status        overall outcome
 * @param runner        which runner actually ran, e.g. {@code mvnw.cmd} or
 *                      {@code mvn (fallback: mvnw.cmd failed to start: ...)}; empty when none ran
 * @param compileErrors parsed compiler errors (FAILED with no XML)
 * @param failures      failed/errored test cases from fresh Surefire reports
 * @param output        captured Maven output (tail, unscrubbed: scrub before showing or storing)
 * @param detail        human-readable reason for TIMED_OUT / RUNNER_MISSING / NO_MAVEN_PROJECT /
 *                      FAILED-without-details; empty otherwise
 */
public record TestRunResult(Status status, String runner, List<CompileError> compileErrors, List<TestFailure> failures,
                            String output, Duration elapsed, String detail) {

    public enum Status {
        PASSED,
        FAILED,
        TIMED_OUT,
        RUNNER_MISSING,
        NO_MAVEN_PROJECT
    }

    public TestRunResult {
        Objects.requireNonNull(status, "status");
        runner = runner == null ? "" : runner;
        compileErrors = List.copyOf(compileErrors);
        failures = List.copyOf(failures);
        output = output == null ? "" : output;
        elapsed = elapsed == null ? Duration.ZERO : elapsed;
        detail = detail == null ? "" : detail;
    }

    public static TestRunResult of(Status status, String runner, String detail) {
        return new TestRunResult(status, runner, List.of(), List.of(), "", Duration.ZERO, detail);
    }

    /** True when the run produced a verdict (PASSED or FAILED) rather than "could not verify". */
    public boolean verified() {
        return status == Status.PASSED || status == Status.FAILED;
    }
}
