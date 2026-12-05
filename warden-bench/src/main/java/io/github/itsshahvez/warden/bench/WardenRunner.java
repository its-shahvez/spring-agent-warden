package io.github.itsshahvez.warden.bench;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Runs {@code warden verify --ci --static-only --base <ref>} on a checked-out repo. */
interface WardenRunner {

    Proc.Outcome verify(Path repoDir, String baseRef, Duration timeout);

    /** Production: the real {@code warden.jar} in a fresh JVM per commit. */
    static WardenRunner jar(Path wardenJar) {
        String java = ProcessHandle.current().info().command().orElse("java");
        return (repoDir, baseRef, timeout) -> Proc.run(List.of(java,
                        // Findings quote source text; keep it intact whatever the platform encoding is.
                        "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                        "-jar", wardenJar.toString(),
                        "verify", "--ci", "--static-only", "--base", baseRef, "--dir", repoDir.toString()),
                Map.of(), timeout);
    }
}
