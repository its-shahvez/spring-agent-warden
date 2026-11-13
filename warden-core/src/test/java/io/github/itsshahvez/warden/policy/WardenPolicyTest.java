package io.github.itsshahvez.warden.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WardenPolicyTest {

    @TempDir
    Path root;

    @Test
    void missingFileIsDefaults() {
        WardenPolicy p = WardenPolicy.load(root);

        assertThat(p).isEqualTo(WardenPolicy.defaults());
        assertThat(p.testTimeoutOr(100)).isEqualTo(100);
        assertThat(p.maxAttemptsOr(3)).isEqualTo(3);
        assertThat(p.maxTotalAttemptsOr(5, 3)).isEqualTo(5);
    }

    @Test
    void fullFileIsParsed() throws Exception {
        Files.writeString(root.resolve("warden.yaml"), """
                protectedPaths: ["CLAUDE.md", "docs/**"]
                rules:
                  S006: BLOCK
                  T003: warn
                  P001: OFF
                testTimeoutSeconds: 90
                ciTestTimeoutSeconds: 900
                maxAttempts: 2
                maxTotalAttempts: 4
                """);

        WardenPolicy p = WardenPolicy.load(root);

        assertThat(p.protectedPaths()).containsExactly("CLAUDE.md", "docs/**");
        assertThat(p.setting("S006")).contains(RuleSetting.BLOCK);
        assertThat(p.setting("T003")).contains(RuleSetting.WARN);
        assertThat(p.setting("P001")).contains(RuleSetting.OFF);
        assertThat(p.setting("T001")).isEmpty();
        assertThat(p.testTimeoutOr(100)).isEqualTo(90);
        assertThat(p.ciTestTimeoutOr(600)).isEqualTo(900);
        assertThat(p.maxAttemptsOr(3)).isEqualTo(2);
        assertThat(p.maxTotalAttemptsOr(5, 2)).isEqualTo(4);
    }

    @Test
    void quotedOffAndLowercaseOffAreOff() {
        WardenPolicy p = WardenPolicy.parse("rules: { T001: 'OFF', T002: off }", "x");

        assertThat(p.setting("T001")).contains(RuleSetting.OFF);
        assertThat(p.setting("T002")).contains(RuleSetting.OFF);
    }

    @Test
    void maxTotalDefaultsToAtLeastMaxAttempts() {
        WardenPolicy p = WardenPolicy.parse("maxAttempts: 6", "x");

        assertThat(p.maxTotalAttemptsOr(5, p.maxAttemptsOr(3))).isEqualTo(6);
    }

    @Test
    void blankFileIsDefaults() {
        assertThat(WardenPolicy.parse("  \n# only a comment\n", "x")).isEqualTo(WardenPolicy.defaults());
    }

    @Test
    void invalidFilesAreRejected() {
        assertThatThrownBy(() -> WardenPolicy.parse("protectedPath: [x]", "w")).isInstanceOf(PolicyException.class)
                .hasMessageContaining("w is invalid");
        assertThatThrownBy(() -> WardenPolicy.parse("rules: { t1: BLOCK }", "w")).isInstanceOf(PolicyException.class)
                .hasMessageContaining("rule id 't1'");
        assertThatThrownBy(() -> WardenPolicy.parse("rules: { T001: LOUD }", "w")).isInstanceOf(PolicyException.class)
                .hasMessageContaining("BLOCK, WARN or OFF");
        assertThatThrownBy(() -> WardenPolicy.parse("maxAttempts: 8", "w")).isInstanceOf(PolicyException.class)
                .hasMessageContaining("maxAttempts must be between 1 and 7");
        assertThatThrownBy(() -> WardenPolicy.parse("maxAttempts: 4\nmaxTotalAttempts: 3", "w"))
                .isInstanceOf(PolicyException.class).hasMessageContaining("maxTotalAttempts must be between 4 and 7");
        assertThatThrownBy(() -> WardenPolicy.parse("testTimeoutSeconds: 0", "w")).isInstanceOf(PolicyException.class);
        assertThatThrownBy(() -> WardenPolicy.parse("protectedPaths: ['']", "w")).isInstanceOf(PolicyException.class);
        assertThatThrownBy(() -> WardenPolicy.parse("rules: [", "w")).isInstanceOf(PolicyException.class);
    }
}
