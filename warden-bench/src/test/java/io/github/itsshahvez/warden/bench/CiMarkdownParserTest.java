package io.github.itsshahvez.warden.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class CiMarkdownParserTest {

    @Test
    void passWithoutFindings() {
        Optional<CiMarkdownParser.Report> r = CiMarkdownParser.parse("""
                ## Warden: PASS

                Base: `abc`

                Tests: skipped (--static-only)

                No findings.
                """);
        assertThat(r).isPresent();
        assertThat(r.get().status()).isEqualTo("PASS");
        assertThat(r.get().rows()).isEmpty();
    }

    @Test
    void blockTableWithEscapedPipesAndLocationsWithAndWithoutLine() {
        String md = "## Warden: BLOCK\r\n\r\nBase: `abc`\r\n\r\nTests: not run (static BLOCK)\r\n\r\n"
                + "| Rule | Severity | Location | Symbol | Message |\r\n"
                + "|---|---|---|---|---|\r\n"
                + "| T002 | BLOCK | `src/test/java/FooTest.java:42` | `FooTest.bar` | assert a \\| b removed |\r\n"
                + "| B001 | BLOCK | `pom.xml` | `pom.xml` | skipTests set |\r\n"
                + "| T000 | WARN | `src/main/java/X.java:3` | `src/main/java/X.java` | cannot parse |\r\n"
                + "\r\n### New waivers in this PR\r\n\r\n"
                + "| Rule | Symbol | Reason | Approved by | Expires | Content hash |\r\n|---|---|---|---|---|---|\r\n"
                + "| T002 | `FooTest.bar` | r | me | never | `h` |\r\n";
        CiMarkdownParser.Report r = CiMarkdownParser.parse(md).orElseThrow();
        assertThat(r.status()).isEqualTo("BLOCK");
        assertThat(r.rows()).containsExactly(
                new CiMarkdownParser.Row("T002", "BLOCK", "src/test/java/FooTest.java", 42, "FooTest.bar", "assert a | b removed"),
                new CiMarkdownParser.Row("B001", "BLOCK", "pom.xml", 0, "pom.xml", "skipTests set"),
                new CiMarkdownParser.Row("T000", "WARN", "src/main/java/X.java", 3, "src/main/java/X.java", "cannot parse"));
    }

    @Test
    void noHeadlineMeansNoReport() {
        assertThat(CiMarkdownParser.parse("")).isEmpty();
        assertThat(CiMarkdownParser.parse("warden verify: not a git repository\n")).isEmpty();
    }

    @Test
    void cellsSplitOnlyOnUnescapedPipes() {
        assertThat(CiMarkdownParser.cells("| a | b \\| c | `d` |")).containsExactly("a", "b | c", "`d`");
        assertThat(CiMarkdownParser.cells("| a |  |")).containsExactly("a", "");
    }
}
