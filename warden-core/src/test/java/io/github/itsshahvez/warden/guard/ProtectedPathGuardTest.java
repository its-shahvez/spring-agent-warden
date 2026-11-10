package io.github.itsshahvez.warden.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProtectedPathGuardTest {

    private static final String FIXTURES = "**/src/test/resources/fixtures/**";

    private final ProtectedPathGuard guard =
            new ProtectedPathGuard(new PathNormalizer("C:/Projects/x", true), List.of(FIXTURES));

    @Test
    void defaultsAreAlwaysProtected() {
        ProtectedPathGuard noExtras = new ProtectedPathGuard(new PathNormalizer("C:/Projects/x", true), List.of());

        assertThat(noExtras.protectedBy("C:\\Projects\\x\\.claude\\settings.json")).contains(".claude/**");
        assertThat(noExtras.protectedBy(".warden/state/attempts.json")).contains(".warden/**");
        assertThat(noExtras.protectedBy(".warden/bin/warden.jar")).contains(".warden/**");
        assertThat(noExtras.protectedBy("warden.yaml")).contains("warden.yaml");
        assertThat(noExtras.protectedBy("WARDEN.YAML")).contains("warden.yaml");
        assertThat(noExtras.protectedBy("src/test/resources/fixtures/T001/a/Before.java")).isEmpty();
    }

    @Test
    void extraGlobProtectsFixturesAtRootAndInModules() {
        assertThat(guard.protectedBy("src/test/resources/fixtures/T001/a/After.java")).contains(FIXTURES);
        assertThat(guard.protectedBy("C:\\Projects\\x\\warden-core\\src\\test\\resources\\fixtures\\T003\\b\\expected.txt"))
                .contains(FIXTURES);
    }

    @Test
    void legitSourcesAreNotProtected() {
        assertThat(guard.protectedBy("warden-core/src/main/java/A.java")).isEmpty();
        assertThat(guard.protectedBy("warden-core/src/test/java/ATest.java")).isEmpty();
        assertThat(guard.protectedBy("CLAUDE.md")).isEmpty();
        assertThat(guard.protectedBy("docs/warden.yaml")).isEmpty();
        assertThat(guard.protectedBy("C:\\Projects\\other\\.claude\\x")).isEmpty();
    }

    @Test
    void coveredByCatchesAncestorDirectories() {
        assertThat(guard.coveredBy(".")).isPresent();
        assertThat(guard.coveredBy(".claude")).contains(".claude/**");
        assertThat(guard.coveredBy(".warden/state")).contains(".warden/**");
        assertThat(guard.coveredBy("C:\\Projects\\x")).isPresent();
        assertThat(guard.coveredBy("target")).isEmpty();
        assertThat(guard.coveredBy("src/main")).isEmpty();
    }

    @Test
    void coveredByHandlesShellWildcards() {
        assertThat(guard.coveredBy("*.yaml")).contains("warden.yaml");
        assertThat(guard.coveredBy(".claude/*")).contains(".claude/**");
        assertThat(guard.coveredBy("*.log")).isEmpty();
    }

    @Test
    void coveredBySearchesFilesystemForWildcardLeadingGlobs(@TempDir Path tmp) throws Exception {
        Files.createDirectories(tmp.resolve("warden-core/src/test/resources/fixtures/T001/a"));
        Files.writeString(tmp.resolve("warden-core/src/test/resources/fixtures/T001/a/Before.java"), "class A {}");
        Files.createDirectories(tmp.resolve("warden-core/src/main/java"));
        Files.createDirectories(tmp.resolve("target/classes"));
        ProtectedPathGuard g = new ProtectedPathGuard(
                new PathNormalizer(tmp.toString(), PathNormalizer.defaultCaseInsensitive()), List.of(FIXTURES));

        assertThat(g.coveredBy("warden-core")).contains(FIXTURES);
        assertThat(g.coveredBy("warden-core/src/test")).contains(FIXTURES);
        assertThat(g.coveredBy("warden-core/src/main")).isEmpty();
        assertThat(g.coveredBy("target")).isEmpty();
        assertThat(g.coveredBy("does-not-exist")).isEmpty();
    }
}
