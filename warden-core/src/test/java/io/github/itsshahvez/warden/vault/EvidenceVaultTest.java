package io.github.itsshahvez.warden.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvidenceVaultTest {

    @TempDir
    Path repo;

    @Test
    void writesScrubbedContentAndReadsItBack() throws Exception {
        EvidenceVault vault = new EvidenceVault(repo);

        Path file = vault.write("WARDEN-0123abcd", "trace with password=hunter2-FAKE");

        assertThat(file).isEqualTo(repo.resolve(".warden/vault/WARDEN-0123abcd.txt"));
        assertThat(Files.readString(file)).isEqualTo("trace with password=[REDACTED]").doesNotContain("hunter2");
        assertThat(vault.read("WARDEN-0123abcd")).contains("trace with password=[REDACTED]");
        assertThat(vault.read("WARDEN-ffffffff")).isEmpty();
    }

    @Test
    void rejectsInvalidRefs() {
        EvidenceVault vault = new EvidenceVault(repo);

        assertThatThrownBy(() -> vault.read("../../etc/passwd")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vault.write("WARDEN-../x", "")).isInstanceOf(IllegalArgumentException.class);
        assertThat(EvidenceVault.isValidRef("WARDEN-ABCDEF12")).isFalse();
        assertThat(EvidenceVault.isValidRef("WARDEN-abcdef12")).isTrue();
    }
}
