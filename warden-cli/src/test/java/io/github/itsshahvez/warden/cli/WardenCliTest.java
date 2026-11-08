package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class WardenCliTest {

    @Test
    void versionExitsZero() {
        assertThat(WardenCli.execute("--version")).isZero();
    }

    @Test
    void unknownOptionIsUsageError() {
        assertThat(WardenCli.execute("--no-such-option")).isEqualTo(2);
    }
}
