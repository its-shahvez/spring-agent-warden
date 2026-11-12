package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.vault.EvidenceVault;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExpandCommandTest {

    @TempDir
    Path dir;

    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        out.reset();
        err.reset();
        return WardenCli.execute(new ByteArrayInputStream(new byte[0]),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8), args);
    }

    @Test
    void printsVaultEntry() {
        new EvidenceVault(dir).write("WARDEN-00aa11bb", "full trace\nsecret=abc\n");

        assertThat(run("expand", "WARDEN-00aa11bb", "--dir", dir.toString())).isZero();
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("full trace\nsecret=[REDACTED]\n");
    }

    @Test
    void unknownRefIsExitOne() {
        assertThat(run("expand", "WARDEN-deadbeef", "--dir", dir.toString())).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("no evidence for WARDEN-deadbeef");
    }

    @Test
    void invalidRefIsExitOne() {
        assertThat(run("expand", "../../etc/passwd", "--dir", dir.toString())).isEqualTo(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("invalid ref");
        assertThat(run("expand")).as("missing ref is a usage error").isEqualTo(1);
    }
}
