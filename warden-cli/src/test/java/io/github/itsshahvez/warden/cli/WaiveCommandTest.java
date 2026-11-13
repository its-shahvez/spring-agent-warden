package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.policy.SymbolHasher;
import io.github.itsshahvez.warden.policy.Waiver;
import io.github.itsshahvez.warden.policy.WaiverStore;
import io.github.itsshahvez.warden.runner.TestRunResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WaiveCommandTest {

    private static final String TEST_SRC = """
            class UserServiceTest {
                @Test
                void createsUser() {
                    assertEquals(1, service.count());
                }
            }
            """;

    @TempDir
    Path repo;

    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void init() throws Exception {
        Process p = new ProcessBuilder("git", "init", "-q", repo.toString()).redirectErrorStream(true).start();
        p.getOutputStream().close();
        p.getInputStream().readAllBytes();
        assertThat(p.waitFor()).isZero();
        Files.createDirectories(repo.resolve("src/test/java"));
        Files.writeString(repo.resolve("src/test/java/UserServiceTest.java"), TEST_SRC);
    }

    @Test
    void nonInteractiveWaiveIsRefusedWithExitOne() {
        // Real console check: under Surefire there is no terminal, so System.console() is null.
        int code = WardenCli.execute(new ByteArrayInputStream(new byte[0]),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                "waive", "T001", "UserServiceTest.gone", "--reason", "r", "--by", "b", "--dir", repo.toString());

        assertThat(code).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("must be run by a human in an interactive terminal");
        assertThat(repo.resolve(WaiverStore.FILE)).doesNotExist();
    }

    @Test
    void writesAWaiverPinnedToTheCurrentBody() {
        int code = interactive("waive", "T003", "UserServiceTest.createsUser", "--reason", "count is random",
                "--by", "lead", "--expires", "2999-01-31", "--dir", repo.toString());

        assertThat(code).as(stderr()).isZero();
        String hash = new SymbolHasher(repo).hash("UserServiceTest.createsUser", null);
        assertThat(hash).isNotEqualTo(SymbolHasher.DELETED);
        assertThat(WaiverStore.load(repo)).containsExactly(new Waiver("T003", "UserServiceTest.createsUser",
                "count is random", "lead", LocalDate.of(2999, 1, 31), hash));
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("Waiver recorded").contains(hash);
    }

    @Test
    void deletedSymbolIsPinnedAsDeletedAndSameTargetIsReplaced() {
        assertThat(interactive("waive", "T001", "UserServiceTest.deletesUser", "--reason", "first", "--by", "a",
                "--dir", repo.toString())).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("not found in the working tree");
        assertThat(interactive("waive", "T001", "UserServiceTest.deletesUser", "--reason", "second", "--by", "b",
                "--dir", repo.toString())).isZero();

        List<Waiver> all = WaiverStore.load(repo);
        assertThat(all).containsExactly(new Waiver("T001", "UserServiceTest.deletesUser", "second", "b", null,
                SymbolHasher.DELETED));
    }

    @Test
    void validationErrorsAreExitOne() throws Exception {
        assertThat(interactive("waive", "t1", "X", "--reason", "r", "--by", "b", "--dir", repo.toString())).isEqualTo(1);
        assertThat(interactive("waive", "T001", "X", "--reason", " ", "--by", "b", "--dir", repo.toString())).isEqualTo(1);
        assertThat(interactive("waive", "T001", "X", "--reason", "r", "--by", "b", "--expires", "2001-01-01",
                "--dir", repo.toString())).isEqualTo(1);
        assertThat(stderr()).contains("in the past");
        assertThat(interactive("waive", "T001", "X", "--reason", "r", "--by", "b", "--expires", "soon",
                "--dir", repo.toString())).isEqualTo(1);
        assertThat(interactive("waive", "T001", "X", "--by", "b", "--dir", repo.toString())).isEqualTo(1);
        assertThat(repo.resolve(WaiverStore.FILE)).doesNotExist();

        Files.writeString(repo.resolve(WaiverStore.FILE), "waivers: [");
        assertThat(interactive("waive", "T001", "X", "--reason", "r", "--by", "b", "--dir", repo.toString())).isEqualTo(1);
        assertThat(Files.readString(repo.resolve(WaiverStore.FILE))).isEqualTo("waivers: [");
    }

    private int interactive(String... args) {
        out.reset();
        err.reset();
        return WardenCli.execute(new ByteArrayInputStream(new byte[0]),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8),
                (root, timeout) -> TestRunResult.of(TestRunResult.Status.NO_MAVEN_PROJECT, "", ""),
                () -> true, args);
    }

    private String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }
}
