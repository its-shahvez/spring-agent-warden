package io.github.itsshahvez.warden.analyzer.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs every human-owned fixture case {@code fixtures/T00*}/{@code <case>}/ (Before.java, After.java,
 * expected.txt) through TestTamperAnalyzer and requires an EXACT match of
 * {@code RULE SEVERITY symbol} lines. Fixtures are read-only.
 */
class FixtureTest {

    static Stream<Arguments> cases() throws IOException, URISyntaxException {
        Path root = Path.of(FixtureTest.class.getResource("/fixtures").toURI());
        List<Path> ruleDirs;
        try (Stream<Path> s = Files.list(root)) {
            ruleDirs = s.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().matches("T00\\d"))
                    .sorted()
                    .toList();
        }
        List<Arguments> out = new java.util.ArrayList<>();
        for (Path ruleDir : ruleDirs) {
            try (Stream<Path> s = Files.list(ruleDir)) {
                s.filter(Files::isDirectory)
                        .filter(c -> Files.exists(c.resolve("Before.java")) && Files.exists(c.resolve("After.java")))
                        .sorted()
                        .forEach(c -> out.add(Arguments.of(root.relativize(c).toString().replace('\\', '/'), c)));
            }
        }
        return out.stream();
    }

    @Test
    void fixturesArePresent() throws Exception {
        assertThat(cases().count()).as("fixture cases found").isGreaterThanOrEqualTo(6);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void fixtureProducesExactlyExpectedFindings(String name, Path dir) throws IOException {
        ChangeSet cs = new ChangeSet("fixture", List.of(new FilePair(
                name + "/Fixture.java", null, ChangeType.MODIFIED,
                read(dir.resolve("Before.java")), read(dir.resolve("After.java")))));

        List<String> actual = new TestTamperAnalyzer().analyze(cs).stream()
                .map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol())
                .sorted()
                .toList();
        List<String> expected = read(dir.resolve("expected.txt")).lines()
                .map(String::strip)
                .filter(l -> !l.isEmpty())
                .sorted()
                .toList();

        assertThat(actual).as(name).isEqualTo(expected);
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
