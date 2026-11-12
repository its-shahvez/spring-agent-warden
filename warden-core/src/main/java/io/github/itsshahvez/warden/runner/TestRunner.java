package io.github.itsshahvez.warden.runner;

import java.nio.file.Path;
import java.time.Duration;

/** Runs a project's tests. {@link MavenTestRunner} is the real one; tests substitute fakes. */
@FunctionalInterface
public interface TestRunner {

    TestRunResult run(Path projectRoot, Duration timeout);
}
