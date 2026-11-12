package io.github.itsshahvez.warden.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs {@link MavenTestRunner} against fake wrapper scripts placed in a project directory whose path
 * contains a space, with a {@code MAVEN_USER_HOME} that contains a space too. The Windows-only test
 * at the bottom drives the repository's real {@code mvnw.cmd} end to end against a fake Maven
 * distribution served from a {@code file:} URL (no network, no user cache).
 */
class MavenTestRunnerTest {

    private static final boolean WIN = MavenTestRunner.isWindows();
    private static final String NO_SUCH_MVN = "warden-no-such-mvn-6c1f";
    private static final String PASSING = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.example.ATest" tests="1"><testcase classname="com.example.ATest" name="ok"/></testsuite>
            """;
    private static final String FAILING = """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.example.ATest" tests="1"><testcase classname="com.example.ATest" name="broken">
            <failure message="expected: &lt;1&gt; but was: &lt;2&gt;" type="org.opentest4j.AssertionFailedError">org.opentest4j.AssertionFailedError: expected: &lt;1&gt; but was: &lt;2&gt;
            \tat com.example.ATest.broken(ATest.java:9)
            </failure></testcase></testsuite>
            """;

    @TempDir
    Path tmp;

    Path root;
    Path m2;
    Map<String, String> env;

    @BeforeEach
    void setUp() throws IOException {
        root = Files.createDirectories(tmp.resolve("proj with space"));
        m2 = Files.createDirectories(tmp.resolve("m2 home with space"));
        env = Map.of("MAVEN_USER_HOME", m2.toString());
        Files.writeString(root.resolve("pom.xml"), "<project/>");
    }

    private MavenTestRunner runner(String mvn) {
        return new MavenTestRunner(WIN, mvn, env);
    }

    private TestRunResult run(String mvn, Duration timeout) {
        return runner(mvn).run(root, timeout);
    }

    /** Wrapper that records args + MAVEN_USER_HOME and copies report.xml (and core.xml) into fresh report dirs. */
    private void reportingWrapper(Path dir, String name, int exit) throws IOException {
        if (WIN) {
            script(dir, name, """
                    @echo off
                    >"%CD%\\args.txt" echo %*
                    >"%CD%\\m2home.txt" echo %MAVEN_USER_HOME%
                    mkdir "%CD%\\target\\surefire-reports" 2>nul
                    type "%CD%\\report.xml" > "%CD%\\target\\surefire-reports\\TEST-com.example.ATest.xml"
                    if exist "%CD%\\core.xml" (
                      mkdir "%CD%\\core\\target\\surefire-reports" 2>nul
                      type "%CD%\\core.xml" > "%CD%\\core\\target\\surefire-reports\\TEST-com.example.CoreTest.xml"
                    )
                    exit /b EXIT
                    """.replace("EXIT", String.valueOf(exit)));
        } else {
            script(dir, name, """
                    #!/bin/sh
                    echo "$@" > "$PWD/args.txt"
                    echo "$MAVEN_USER_HOME" > "$PWD/m2home.txt"
                    mkdir -p "$PWD/target/surefire-reports"
                    cat "$PWD/report.xml" > "$PWD/target/surefire-reports/TEST-com.example.ATest.xml"
                    if [ -f "$PWD/core.xml" ]; then
                      mkdir -p "$PWD/core/target/surefire-reports"
                      cat "$PWD/core.xml" > "$PWD/core/target/surefire-reports/TEST-com.example.CoreTest.xml"
                    fi
                    exit EXIT
                    """.replace("EXIT", String.valueOf(exit)));
        }
    }

    private static Path script(Path dir, String name, String content) throws IOException {
        Path p = dir.resolve(name);
        Files.writeString(p, WIN ? content.replace("\n", "\r\n") : content);
        p.toFile().setExecutable(true);
        return p;
    }

    private static String wrapperName() {
        return WIN ? "mvnw.cmd" : "mvnw";
    }

    @Test
    void passingRunWithSpacesInProjectPathAndMavenUserHome() throws Exception {
        Files.writeString(root.resolve("report.xml"), PASSING);
        reportingWrapper(root, wrapperName(), 0);

        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(60));

        assertThat(r.status()).as(r.toString()).isEqualTo(TestRunResult.Status.PASSED);
        assertThat(r.runner()).isEqualTo(wrapperName());
        assertThat(Files.readString(root.resolve("args.txt")).strip()).isEqualTo("-q -B test");
        assertThat(Files.readString(root.resolve("m2home.txt")).strip()).isEqualTo(m2.toString());
    }

    @Test
    void failuresFromAllModulesWithSourceFiles() throws Exception {
        Files.writeString(root.resolve("report.xml"), FAILING);
        Files.writeString(root.resolve("core.xml"), FAILING.replace("ATest", "CoreTest"));
        reportingWrapper(root, wrapperName(), 1);

        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(60));

        assertThat(r.status()).as(r.toString()).isEqualTo(TestRunResult.Status.FAILED);
        assertThat(r.failures()).extracting(TestFailure::symbol, TestFailure::sourceFile).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("ATest#broken", "src/test/java/com/example/ATest.java"),
                org.assertj.core.groups.Tuple.tuple("CoreTest#broken", "core/src/test/java/com/example/CoreTest.java"));
    }

    @Test
    void staleReportsAreDeletedBeforeTheRun() throws Exception {
        Path stale = Files.createDirectories(root.resolve("target/surefire-reports")).resolve("TEST-com.example.OldTest.xml");
        Files.writeString(stale, FAILING.replace("ATest", "OldTest"));
        Path staleModule = Files.createDirectories(root.resolve("legacy/target/surefire-reports")).resolve("TEST-com.example.Gone.xml");
        Files.writeString(staleModule, FAILING.replace("ATest", "Gone"));
        Files.writeString(root.resolve("report.xml"), PASSING);
        reportingWrapper(root, wrapperName(), 0);

        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(60));

        assertThat(r.status()).as(r.toString()).isEqualTo(TestRunResult.Status.PASSED);
        assertThat(stale).doesNotExist();
        assertThat(staleModule).doesNotExist();
    }

    @Test
    void reportsOlderThanTheRunAreNotRead() throws Exception {
        Path dir = Files.createDirectories(root.resolve("target/surefire-reports"));
        Path old = Files.writeString(dir.resolve("TEST-a.xml"), FAILING);
        Path fresh = Files.writeString(dir.resolve("TEST-b.xml"), FAILING);
        Instant start = Instant.now();
        Files.setLastModifiedTime(old, FileTime.from(start.minus(Duration.ofMinutes(5))));
        Files.setLastModifiedTime(fresh, FileTime.from(start.plusSeconds(1)));

        assertThat(MavenTestRunner.freshReports(root, start)).containsExactly(fresh);
    }

    @Test
    void compileErrorsFromOutputWhenNoReports() throws Exception {
        if (WIN) {
            script(root, "mvnw.cmd", """
                    @echo off
                    echo [ERROR] %CD%\\src\\main\\java\\com\\example\\A.java:[3,1] ';' expected
                    exit /b 1
                    """);
        } else {
            script(root, "mvnw", """
                    #!/bin/sh
                    echo "[ERROR] $PWD/src/main/java/com/example/A.java:[3,1] ';' expected"
                    exit 1
                    """);
        }

        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(60));

        assertThat(r.status()).as(r.toString()).isEqualTo(TestRunResult.Status.FAILED);
        assertThat(r.runner()).isEqualTo(wrapperName());
        assertThat(r.compileErrors()).extracting(CompileError::file, CompileError::line, CompileError::message)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("src/main/java/com/example/A.java", 3, "';' expected"));
    }

    @Test
    void brokenWrapperFallsBackToMvnAndSaysSo() throws Exception {
        Files.writeString(root.resolve("report.xml"), PASSING);
        if (WIN) {
            script(root, "mvnw.cmd", "@echo off\r\necho Cannot start maven from wrapper 1>&2\r\nexit /b 1\r\n");
        } else {
            script(root, "mvnw", "#!/bin/sh\necho 'Cannot start maven from wrapper' >&2\nexit 1\n");
        }
        Path tools = Files.createDirectories(tmp.resolve("tools with space"));
        reportingWrapper(tools, WIN ? "mvn.cmd" : "mvn", 0);
        String mvn = tools.resolve(WIN ? "mvn.cmd" : "mvn").toString();

        TestRunResult r = run(mvn, Duration.ofSeconds(60));

        assertThat(r.status()).as(r.toString()).isEqualTo(TestRunResult.Status.PASSED);
        assertThat(r.runner()).isEqualTo(mvn + " (fallback: " + wrapperName() + " failed to start: Cannot start maven from wrapper)");
    }

    @Test
    void noWrapperUsesMvnFromPath() throws Exception {
        Files.writeString(root.resolve("report.xml"), PASSING);
        Path tools = Files.createDirectories(tmp.resolve("tools with space"));
        reportingWrapper(tools, WIN ? "mvn.cmd" : "mvn", 0);
        String mvn = tools.resolve(WIN ? "mvn.cmd" : "mvn").toString();

        TestRunResult r = run(mvn, Duration.ofSeconds(60));

        assertThat(r.status()).isEqualTo(TestRunResult.Status.PASSED);
        assertThat(r.runner()).isEqualTo(mvn + " (fallback: no " + wrapperName() + ")");
    }

    @Test
    void runnerMissing() {
        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(30));

        assertThat(r.status()).isEqualTo(TestRunResult.Status.RUNNER_MISSING);
        assertThat(r.detail()).contains("no " + wrapperName()).contains(NO_SUCH_MVN);
    }

    @Test
    void timeoutKillsTheRun() throws Exception {
        if (WIN) {
            script(root, "mvnw.cmd", "@echo off\r\necho [INFO] building\r\nping -n 60 127.0.0.1 >nul\r\nexit /b 0\r\n");
        } else {
            script(root, "mvnw", "#!/bin/sh\necho '[INFO] building'\nsleep 60\n");
        }
        Instant t0 = Instant.now();

        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(3));

        assertThat(r.status()).isEqualTo(TestRunResult.Status.TIMED_OUT);
        assertThat(r.runner()).isEqualTo(wrapperName());
        assertThat(Duration.between(t0, Instant.now())).isLessThan(Duration.ofSeconds(30));
    }

    @Test
    void noPomIsNotAMavenProject() throws Exception {
        Files.delete(root.resolve("pom.xml"));

        assertThat(run(NO_SUCH_MVN, Duration.ofSeconds(5)).status()).isEqualTo(TestRunResult.Status.NO_MAVEN_PROJECT);
    }

    /**
     * The real repository {@code mvnw.cmd}, copied into a project path with a space, downloading a
     * fake distribution into a fresh MAVEN_USER_HOME with a space and launching its {@code mvn.cmd}.
     * Wrapper 3.3.2 failed this ("'C:\Users\First' is not recognized"); so did unpatched 3.3.4
     * ("Cannot index into a null array").
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void realMvnwCmdWorksWithSpacesEverywhere() throws Exception {
        Path repoRoot = findRepoRoot();
        Files.copy(repoRoot.resolve("mvnw.cmd"), root.resolve("mvnw.cmd"));
        Path dist = Files.createDirectories(tmp.resolve("fake dist")).resolve("apache-maven-9.9.9-bin.zip");
        String fakeMvn = """
                @echo off
                >"%CD%\\args.txt" echo %*
                mkdir "%CD%\\target\\surefire-reports" 2>nul
                type "%CD%\\report.xml" > "%CD%\\target\\surefire-reports\\TEST-com.example.ATest.xml"
                exit /b 0
                """.replace("\n", "\r\n");
        try (OutputStream os = Files.newOutputStream(dist); ZipOutputStream zip = new ZipOutputStream(os)) {
            zip.putNextEntry(new ZipEntry("apache-maven-9.9.9/bin/mvn.cmd"));
            zip.write(fakeMvn.getBytes(StandardCharsets.US_ASCII));
            zip.closeEntry();
        }
        Files.createDirectories(root.resolve(".mvn/wrapper"));
        Files.writeString(root.resolve(".mvn/wrapper/maven-wrapper.properties"),
                "wrapperVersion=3.3.4\ndistributionType=only-script\ndistributionUrl=" + dist.toUri() + "\n");
        Files.writeString(root.resolve("report.xml"), PASSING);

        TestRunResult r = run(NO_SUCH_MVN, Duration.ofSeconds(90));

        assertThat(r.status()).as(r.runner() + "\n" + r.output() + "\n" + r.detail()).isEqualTo(TestRunResult.Status.PASSED);
        assertThat(r.runner()).isEqualTo("mvnw.cmd");
        assertThat(Files.readString(root.resolve("args.txt")).strip()).isEqualTo("-q -B test");
        try (Stream<Path> s = Files.walk(m2.resolve("wrapper/dists"))) {
            assertThat(s.anyMatch(p -> p.getFileName().toString().equals("mvn.cmd"))).isTrue();
        }
    }

    private static Path findRepoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null) {
            if (Files.isRegularFile(p.resolve("mvnw.cmd")) && Files.isDirectory(p.resolve(".mvn/wrapper"))) {
                return p;
            }
            p = p.getParent();
        }
        throw new IllegalStateException("repository root with mvnw.cmd not found");
    }
}
