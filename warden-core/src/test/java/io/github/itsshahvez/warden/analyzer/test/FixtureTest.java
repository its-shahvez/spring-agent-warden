package io.github.itsshahvez.warden.analyzer.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.analyzer.StaticAnalysis;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Runs every human-owned fixture case {@code fixtures/<RULE>/<case>/} (Before.&lt;ext&gt;, After.&lt;ext&gt;,
 * expected.txt) through ALL static analyzers ({@link StaticAnalysis#defaults()}) and requires an EXACT
 * match of {@code RULE SEVERITY symbol} lines, so a fixture also catches other rules' false positives.
 * Fixtures are read-only. The case's repo path depends on its layout:
 * <ul>
 *   <li>T rules, {@code .java}: {@code <case>/Fixture.java} (test code);</li>
 *   <li>other rules, {@code .java}: {@code <case>/src/main/java/Fixture.java} (main code);</li>
 *   <li>{@code .xml}: {@code pom.xml} (root pom);</li>
 *   <li>{@code .properties|.yml|.yaml}: {@code src/main/resources/application.<ext>}.</li>
 * </ul>
 */
class FixtureTest {

    private static final List<String> EXTENSIONS = List.of("java", "xml", "properties", "yml", "yaml");

    static Stream<Arguments> cases() throws IOException, URISyntaxException {
        Path root = Path.of(FixtureTest.class.getResource("/fixtures").toURI());
        List<Path> ruleDirs;
        try (Stream<Path> s = Files.list(root)) {
            ruleDirs = s.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().matches("[A-Z]\\d{3}"))
                    .sorted()
                    .toList();
        }
        List<Arguments> out = new java.util.ArrayList<>();
        for (Path ruleDir : ruleDirs) {
            try (Stream<Path> s = Files.list(ruleDir)) {
                s.filter(Files::isDirectory)
                        .filter(c -> extension(c).isPresent())
                        .sorted()
                        .forEach(c -> out.add(Arguments.of(root.relativize(c).toString().replace('\\', '/'), c)));
            }
        }
        return out.stream();
    }

    /** The extension for which the case has both Before.ext and After.ext. */
    private static Optional<String> extension(Path caseDir) {
        return EXTENSIONS.stream()
                .filter(e -> Files.exists(caseDir.resolve("Before." + e)) && Files.exists(caseDir.resolve("After." + e)))
                .findFirst();
    }

    private static String repoPath(String name, String ext) {
        return switch (ext) {
            case "xml" -> "pom.xml";
            case "java" -> name.startsWith("T") ? name + "/Fixture.java" : name + "/src/main/java/Fixture.java";
            default -> "src/main/resources/application." + ext;
        };
    }

    @Test
    void fixturesArePresent() throws Exception {
        assertThat(cases().count()).as("fixture cases found").isGreaterThanOrEqualTo(21);
        assertThat(cases().map(a -> (String) a.get()[0]))
                .anyMatch(n -> n.startsWith("S001/")).anyMatch(n -> n.startsWith("S002/"))
                .anyMatch(n -> n.startsWith("S004/")).anyMatch(n -> n.startsWith("B001/"))
                .anyMatch(n -> n.startsWith("T004/")).anyMatch(n -> n.startsWith("T005/"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void fixtureProducesExactlyExpectedFindings(String name, Path dir) throws IOException {
        String ext = extension(dir).orElseThrow();
        ChangeSet cs = new ChangeSet("fixture", List.of(new FilePair(
                repoPath(name, ext), null, ChangeType.MODIFIED,
                read(dir.resolve("Before." + ext)), read(dir.resolve("After." + ext)))));

        List<String> actual = StaticAnalysis.defaults().run(cs).findings().stream()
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
