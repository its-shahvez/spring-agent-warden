package io.github.itsshahvez.warden.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PathSafetyTest {

    @TempDir
    Path tmp;

    @Test
    void cloneDirDirectlyUnderBenchDirOutsideWardenIsAllowed() throws Exception {
        Path warden = Files.createDirectories(tmp.resolve("spring-agent-warden"));
        Path bench = warden.resolve("../warden-bench"); // not yet existing, given relative to the warden root
        Path clone = PathSafety.cloneDir(bench, "spring-petclinic", warden);
        assertThat(clone).isEqualTo(tmp.toRealPath().resolve("warden-bench").resolve("spring-petclinic"));
    }

    @Test
    void benchDirInsideWardenRepoIsRefused() throws Exception {
        Path warden = Files.createDirectories(tmp.resolve("spring-agent-warden"));
        assertThatThrownBy(() -> PathSafety.cloneDir(warden.resolve("bench"), "x", warden))
                .isInstanceOf(BenchException.class).hasMessageContaining("inside the Warden repo");
        assertThatThrownBy(() -> PathSafety.cloneDir(warden, "x", warden))
                .isInstanceOf(BenchException.class).hasMessageContaining("inside the Warden repo");
    }

    @Test
    void cloneDirResolvingToTheWardenRepoIsRefused() throws Exception {
        Path warden = Files.createDirectories(tmp.resolve("spring-agent-warden"));
        // bench = parent of the warden repo, name = the warden repo itself
        assertThatThrownBy(() -> PathSafety.cloneDir(tmp, "spring-agent-warden", warden))
                .isInstanceOf(BenchException.class).hasMessageContaining("inside the Warden repo");
    }

    @Test
    void traversalAndSeparatorsInNamesAreRefused() throws Exception {
        Path warden = Files.createDirectories(tmp.resolve("spring-agent-warden"));
        Path bench = tmp.resolve("warden-bench");
        for (String bad : new String[] {"..", "../spring-agent-warden", "a/b", "a\\b", ".hidden", "", "x..y"}) {
            assertThatThrownBy(() -> PathSafety.cloneDir(bench, bad, warden)).as(bad)
                    .isInstanceOf(BenchException.class).hasMessageContaining("unsafe repo name");
        }
    }

    @Test
    void benchDirGivenViaDotDotIntoWardenIsRefused() throws Exception {
        Path warden = Files.createDirectories(tmp.resolve("spring-agent-warden"));
        Path sneaky = tmp.resolve("warden-bench/../spring-agent-warden/benchmark");
        assertThatThrownBy(() -> PathSafety.cloneDir(sneaky, "x", warden))
                .isInstanceOf(BenchException.class).hasMessageContaining("inside the Warden repo");
    }
}
