package io.github.itsshahvez.warden.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SummaryWriterTest {

    private static final String A = "a".repeat(40);
    private static final String B = "b".repeat(40);
    private static final String C = "c".repeat(40);

    @TempDir
    Path res;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(res.resolve("demo.meta.json"), """
                {"repo":"demo","url":"https://github.com/acme/demo.git","pathFilter":null,"tip":"%s","n":20,
                 "timeoutSeconds":120,"warden":"0123456789abcdef-dirty"}
                """.formatted(C));
        // A: human. B: bot author + suspect subject. C: human author, suspect subject only (stays human).
        Files.writeString(res.resolve("demo.commits.jsonl"), String.join("\n",
                "{\"commit\":\"" + A + "\",\"author\":\"Jane <j@x>\",\"subject\":\"Fix login\",\"status\":\"block\",\"blocks\":2,\"parseErrors\":1}",
                "{\"commit\":\"" + B + "\",\"author\":\"dependabot[bot] <d@x>\",\"subject\":\"Bump spring-boot\",\"status\":\"block\",\"blocks\":1,\"parseErrors\":0}",
                "{\"commit\":\"" + C + "\",\"author\":\"Ann <a@x>\",\"subject\":\"Upgrade to Spring Boot 4.2\",\"status\":\"timeout\"}") + "\n");
        Files.writeString(res.resolve("demo.jsonl"), String.join("\n",
                "{\"commit\":\"" + A + "\",\"rule\":\"T002\",\"severity\":\"BLOCK\",\"file\":\"src/ATest.java\",\"line\":5,\"symbol\":\"ATest.x\",\"message\":\"a | b\"}",
                "{\"commit\":\"" + A + "\",\"rule\":\"S001\",\"severity\":\"BLOCK\",\"file\":\"src/Sec.java\",\"line\":9,\"symbol\":\"Sec.chain\",\"message\":\"permitAll\"}",
                "{\"commit\":\"" + A + "\",\"rule\":\"T000\",\"severity\":\"WARN\",\"file\":\"src/X.java\",\"line\":0,\"symbol\":\"src/X.java\",\"message\":\"parse\"}",
                "{\"commit\":\"" + B + "\",\"rule\":\"T002\",\"severity\":\"BLOCK\",\"file\":\"pom.xml\",\"line\":0,\"symbol\":\"pom.xml\",\"message\":\"m\"}") + "\n");
    }

    @Test
    void originComesFromAuthorOnlySubjectIsASeparateFlag() {
        assertThat(SummaryWriter.CommitRec.origin("Jane <j@x>")).isEqualTo("human");
        assertThat(SummaryWriter.CommitRec.origin("dependabot[bot] <49699333+dependabot[bot]@users.noreply.github.com>")).isEqualTo("bot");
        assertThat(SummaryWriter.CommitRec.origin("renovate <r@x>")).isEqualTo("bot");
        assertThat(SummaryWriter.CommitRec.origin("github-actions <ga@x>")).isEqualTo("bot");
        assertThat(SummaryWriter.CommitRec.origin("jhipster-bot <jb@x>")).isEqualTo("bot");
        assertThat(SummaryWriter.CommitRec.origin("some-ci[bot] <x@x>")).isEqualTo("bot");
        // "bot" alone is not a bot marker any more (e.g. Abbott), nor is a JHipster maintainer's name.
        assertThat(SummaryWriter.CommitRec.origin("Jim Abbott <ja@x>")).isEqualTo("human");
        assertThat(SummaryWriter.CommitRec.origin("Jane <jane@jhipster.tech>")).isEqualTo("human");

        assertThat(SummaryWriter.CommitRec.suspectGenerated("Upgrade to Spring Boot 4.2.0")).isTrue();
        assertThat(SummaryWriter.CommitRec.suspectGenerated("Bump jackson")).isTrue();
        assertThat(SummaryWriter.CommitRec.suspectGenerated("Regenerate with JHipster 8")).isTrue();
        assertThat(SummaryWriter.CommitRec.suspectGenerated("Fix login")).isFalse();
    }

    @Test
    void countsPerOriginWithSuspectGeneratedColumnsAndEmptyTriage() throws Exception {
        Path out = res.resolve("SUMMARY.md");
        SummaryWriter.write(res, out);
        String md = Files.readString(out, StandardCharsets.UTF_8);

        assertThat(md).contains("**SMOKE RUN**");
        assertThat(md).contains("| demo | human | 2 | 1 | 1 | 1 | 100.0% | 2 | 0 | 0 | 1 | 1 | 0 | 0 |");
        assertThat(md).contains("| demo | bot | 1 | 1 | 1 | 1 | 100.0% | 1 | 1 | 0 | 0 | 0 | 0 | 0 |");
        assertThat(md).contains("| **demo** | **all** | 3 | 2 | 2 | 2 | 100.0% | 3 | 1 | 0 | 1 | 1 | 0 | 0 |");
        assertThat(md).contains("| Rule | demo human | demo bot | Total human | Total bot | **Total** | of which suspect-generated |");
        assertThat(md).contains("| S001 | 1 | 0 | 1 | 0 | **1** | 0 |");
        assertThat(md).contains("| T002 | 1 | 1 | 1 | 1 | **2** | 1 |");
        assertThat(md).contains("| 1 | demo | [`aaaaaaaaaa`](https://github.com/acme/demo/commit/" + A
                + ") | human |  | T002 | `src/ATest.java:5` | `ATest.x` | a \\| b |  |");
        assertThat(md).contains("| 3 | demo | [`bbbbbbbbbb`](https://github.com/acme/demo/commit/" + B
                + ") | bot | yes | T002 | `pom.xml` | `pom.xml` | m |  |");
        assertThat(md).doesNotContain("| T000 |"); // WARN never in triage/rule tables
        assertThat(md).contains("| demo | [`cccccccccc`](https://github.com/acme/demo/commit/" + C + ") | human | yes | timeout |  |");
    }

    @Test
    void rerunKeepsTriageValuesAndNotes() throws Exception {
        Path out = res.resolve("SUMMARY.md");
        SummaryWriter.write(res, out);
        String md = Files.readString(out, StandardCharsets.UTF_8)
                .replace("| `ATest.x` | a \\| b |  |", "| `ATest.x` | a \\| b | FP (AssertJ migration) |")
                .replace("_Rule + pattern only; no analyzer changes in this phase._", "- T002: AssertJ migrations look like removals.");
        Files.writeString(out, md, StandardCharsets.UTF_8);

        SummaryWriter.write(res, out);
        String again = Files.readString(out, StandardCharsets.UTF_8);
        assertThat(again).contains("| `ATest.x` | a \\| b | FP (AssertJ migration) |");
        assertThat(again).contains("| `Sec.chain` | permitAll |  |");
        assertThat(again).contains(SummaryWriter.NOTES_HEADING + "\n\n- T002: AssertJ migrations look like removals.\n");
    }

    @Test
    void triageFromTheOlderColumnLayoutStillCarriesOver() {
        String old = SummaryWriter.TRIAGE_HEADING + "\n\n"
                + "| # | Repo | Commit | Origin | Rule | Location | Symbol | Message | Triage |\n"
                + "|---|---|---|---|---|---|---|---|---|\n"
                + "| 1 | demo | [`aaaaaaaaaa`](https://x/commit/a) | bot | T002 | `src/ATest.java:5` | `ATest.x` | a \\| b | FP |\n";
        assertThat(SummaryWriter.triageValues(old)).isEqualTo(Map.of(
                SummaryWriter.triageKey("demo", "aaaaaaaaaa", "T002", "src/ATest.java:5", "ATest.x"), "FP"));
    }
}
