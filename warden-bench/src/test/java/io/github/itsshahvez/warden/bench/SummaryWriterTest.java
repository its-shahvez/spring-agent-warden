package io.github.itsshahvez.warden.bench;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
        Files.writeString(res.resolve("demo.commits.jsonl"), String.join("\n",
                "{\"commit\":\"" + A + "\",\"origin\":\"human\",\"status\":\"block\",\"blocks\":2,\"parseErrors\":1}",
                "{\"commit\":\"" + B + "\",\"origin\":\"bot\",\"status\":\"block\",\"blocks\":1,\"parseErrors\":0}",
                "{\"commit\":\"" + C + "\",\"origin\":\"human\",\"status\":\"timeout\"}") + "\n");
        Files.writeString(res.resolve("demo.jsonl"), String.join("\n",
                "{\"commit\":\"" + A + "\",\"rule\":\"T002\",\"severity\":\"BLOCK\",\"file\":\"src/ATest.java\",\"line\":5,\"symbol\":\"ATest.x\",\"message\":\"a | b\"}",
                "{\"commit\":\"" + A + "\",\"rule\":\"S001\",\"severity\":\"BLOCK\",\"file\":\"src/Sec.java\",\"line\":9,\"symbol\":\"Sec.chain\",\"message\":\"permitAll\"}",
                "{\"commit\":\"" + A + "\",\"rule\":\"T000\",\"severity\":\"WARN\",\"file\":\"src/X.java\",\"line\":0,\"symbol\":\"src/X.java\",\"message\":\"parse\"}",
                "{\"commit\":\"" + B + "\",\"rule\":\"T002\",\"severity\":\"BLOCK\",\"file\":\"pom.xml\",\"line\":0,\"symbol\":\"pom.xml\",\"message\":\"m\"}") + "\n");
    }

    @Test
    void countsPerOriginAndPerRuleWithEmptyTriage() throws Exception {
        Path out = res.resolve("SUMMARY.md");
        SummaryWriter.write(res, out);
        String md = Files.readString(out, StandardCharsets.UTF_8);

        assertThat(md).contains("**SMOKE RUN**");
        assertThat(md).contains("| demo | human | 2 | 1 | 1 | 100.0% | 2 | 0 | 1 | 1 | 0 | 0 |");
        assertThat(md).contains("| demo | bot | 1 | 1 | 1 | 100.0% | 1 | 0 | 0 | 0 | 0 | 0 |");
        assertThat(md).contains("| **demo** | **all** | 3 | 2 | 2 | 100.0% | 3 | 0 | 1 | 1 | 0 | 0 |");
        assertThat(md).contains("| Rule | demo human | demo bot | Total human | Total bot | **Total** |");
        assertThat(md).contains("| S001 | 1 | 0 | 1 | 0 | **1** |");
        assertThat(md).contains("| T002 | 1 | 1 | 1 | 1 | **2** |");
        assertThat(md).contains("| 1 | demo | [`aaaaaaaaaa`](https://github.com/acme/demo/commit/" + A
                + ") | human | T002 | `src/ATest.java:5` | `ATest.x` | a \\| b |  |");
        assertThat(md).contains("| 3 | demo | [`bbbbbbbbbb`](https://github.com/acme/demo/commit/" + B
                + ") | bot | T002 | `pom.xml` | `pom.xml` | m |  |");
        assertThat(md).doesNotContain("| T000 |"); // WARN never in triage/rule tables
        assertThat(md).contains("| demo | [`cccccccccc`]");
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
}
