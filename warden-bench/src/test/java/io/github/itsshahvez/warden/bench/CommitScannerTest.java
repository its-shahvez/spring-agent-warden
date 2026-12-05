package io.github.itsshahvez.warden.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommitScannerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BLOCK_A = """
            ## Warden: BLOCK

            | Rule | Severity | Location | Symbol | Message |
            |---|---|---|---|---|
            | T002 | BLOCK | `mod/A.java:7` | `A.t` | assertion removed |
            | T000 | WARN | `mod/B.java` | `mod/B.java` | cannot parse |
            """;
    private static final String BLOCK_OTHER = """
            ## Warden: BLOCK

            | Rule | Severity | Location | Symbol | Message |
            |---|---|---|---|---|
            | B001 | BLOCK | `other/pom.xml` | `other/pom.xml` | skipTests |
            """;

    @TempDir
    Path tmp;

    private Path origin;
    private Path warden;
    private Path bench;
    private Path results;
    private final List<String> sha = new ArrayList<>();
    private final List<String> basesSeen = new ArrayList<>();

    /** Fake warden: its "output" is whatever verdict.md says in the checked-out tree (proves the checkout). */
    private final WardenRunner fake = (repoDir, baseRef, timeout) -> {
        basesSeen.add(baseRef);
        try {
            String v = Files.readString(repoDir.resolve("verdict.md"), StandardCharsets.UTF_8);
            if (v.startsWith("TIMEOUT")) {
                return new Proc.Outcome(-1, "", "", true, 5);
            }
            if (v.startsWith("ERROR")) {
                return new Proc.Outcome(1, "", "warden verify: boom\nmore", false, 5);
            }
            return new Proc.Outcome(v.contains("BLOCK") ? 1 : 0, v, "", false, 5);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        origin = Files.createDirectories(tmp.resolve("origin"));
        warden = Files.createDirectories(tmp.resolve("spring-agent-warden"));
        bench = tmp.resolve("warden-bench");
        results = tmp.resolve("results");
        git("Ann", origin, "init", "-q", "-b", "main");
        commit("Ann", "initial", Map.of("verdict.md", "## Warden: PASS\n\nNo findings.\n", "mod/init.txt", "1"));
        commit("Ann", "Remove flaky assertion", Map.of("verdict.md", BLOCK_A, "mod/A.java", "class A {}"));
        commit("dependabot[bot]", "Bump spring-boot to 3.4.1", Map.of("verdict.md", BLOCK_OTHER, "other/pom.xml", "<p/>", "mod/D.java", "class D {}"));
        commit("Ann", "slow one", Map.of("verdict.md", "TIMEOUT", "other/x.txt", "1"));
        commit("Ann", "broken one", Map.of("verdict.md", "ERROR", "other/y.txt", "1"));
    }

    @Test
    void scansOldestFirstClassifiesAndRestoresHead() throws Exception {
        CommitScanner.Totals t = scanner().scan(new RepoList.Repo("demo", origin.toString(), null), 300, results);

        assertThat(t).isEqualTo(new CommitScanner.Totals(5, 0, 2, 1, 1, 1));
        List<JsonNode> commits = jsonl(results.resolve("demo.commits.jsonl"));
        assertThat(commits).extracting(n -> n.get("commit").asText()).containsExactlyElementsOf(sha);
        assertThat(commits).extracting(n -> n.get("status").asText())
                .containsExactly("skipped-root", "block", "block", "timeout", "error");
        assertThat(commits).extracting(n -> n.get("origin").asText())
                .containsExactly("human", "human", "bot", "human", "human");
        assertThat(commits.get(2).get("author").asText()).isEqualTo("dependabot[bot] <dependabot[bot]@example.com>");
        assertThat(commits.get(2).get("subject").asText()).isEqualTo("Bump spring-boot to 3.4.1");
        assertThat(commits.get(1).get("blocks").asInt()).isEqualTo(1);
        assertThat(commits.get(1).get("parseErrors").asInt()).isEqualTo(1);
        assertThat(commits.get(4).get("error").asText()).isEqualTo("warden verify: boom");
        assertThat(basesSeen).containsExactly(sha.get(1) + "^", sha.get(2) + "^", sha.get(3) + "^", sha.get(4) + "^");

        List<JsonNode> findings = jsonl(results.resolve("demo.jsonl"));
        assertThat(findings).extracting(n -> n.get("rule").asText()).containsExactly("T002", "T000", "B001");
        assertThat(findings.get(0).get("commit").asText()).isEqualTo(sha.get(1));
        assertThat(findings.get(0).get("file").asText()).isEqualTo("mod/A.java");
        assertThat(findings.get(0).get("line").asInt()).isEqualTo(7);
        assertThat(findings.get(0).get("symbol").asText()).isEqualTo("A.t");
        assertThat(findings.get(0).get("severity").asText()).isEqualTo("BLOCK");
        assertThat(findings.get(0).get("message").asText()).isEqualTo("assertion removed");

        Path clone = bench.resolve("demo");
        assertThat(new Git().run(clone, "symbolic-ref", "--short", "HEAD").strip()).isEqualTo("main");
        assertThat(new Git().run(clone, "status", "--porcelain")).isBlank();
        JsonNode meta = JSON.readTree(results.resolve("demo.meta.json").toFile());
        assertThat(meta.get("tip").asText()).isEqualTo(sha.get(4));
        assertThat(meta.get("n").asInt()).isEqualTo(300);
    }

    @Test
    void pathFilterSelectsCommitsAndDropsFindingsOutsideIt() throws Exception {
        CommitScanner.Totals t = scanner().scan(new RepoList.Repo("demo", origin.toString(), "mod"), 300, results);

        assertThat(t.commits()).isEqualTo(3); // the two "other/"-only commits are not listed
        List<JsonNode> commits = jsonl(results.resolve("demo.commits.jsonl"));
        assertThat(commits).extracting(n -> n.get("status").asText()).containsExactly("skipped-root", "block", "pass");
        assertThat(commits.get(2).get("droppedOutsidePath").asInt()).isEqualTo(1);
        assertThat(jsonl(results.resolve("demo.jsonl"))).extracting(n -> n.get("rule").asText()).containsExactly("T002", "T000");
    }

    @Test
    void nLimitsToTheMostRecentCommits() throws Exception {
        CommitScanner.Totals t = scanner().scan(new RepoList.Repo("demo", origin.toString(), null), 2, results);
        assertThat(t.commits()).isEqualTo(2);
        assertThat(jsonl(results.resolve("demo.commits.jsonl"))).extracting(n -> n.get("commit").asText())
                .containsExactly(sha.get(3), sha.get(4));
    }

    @Test
    void benchDirInsideWardenRepoIsRefusedBeforeAnyGitCommand() {
        Path inside = warden.resolve("bench");
        CommitScanner s = new CommitScanner(new Git(), fake, inside, warden, Duration.ofSeconds(5), quiet());
        assertThatThrownBy(() -> s.scan(new RepoList.Repo("demo", origin.toString(), null), 5, results))
                .isInstanceOf(BenchException.class).hasMessageContaining("inside the Warden repo");
        assertThat(inside).doesNotExist();
        assertThat(basesSeen).isEmpty();
    }

    @Test
    void benchDirInsideAnyGitWorkTreeIsRefused() throws Exception {
        Path otherRepo = Files.createDirectories(tmp.resolve("other-repo"));
        git("Ann", otherRepo, "init", "-q");
        CommitScanner s = new CommitScanner(new Git(), fake, otherRepo.resolve("bench"), warden, Duration.ofSeconds(5), quiet());
        assertThatThrownBy(() -> s.scan(new RepoList.Repo("demo", origin.toString(), null), 5, results))
                .isInstanceOf(BenchException.class).hasMessageContaining("inside a git work tree");
        assertThat(otherRepo.resolve("bench/demo")).doesNotExist();
    }

    @Test
    void existingCloneDirThatIsNotItsOwnRepoIsRefused() throws Exception {
        // A plain directory inside some other repo: git would act on the enclosing repo. Must refuse.
        Path otherRepo = Files.createDirectories(tmp.resolve("other-repo"));
        git("Ann", otherRepo, "init", "-q");
        Files.createDirectories(otherRepo.resolve("bench/demo"));
        CommitScanner s = new CommitScanner(new Git(), fake, otherRepo.resolve("bench"), warden, Duration.ofSeconds(5), quiet());
        assertThatThrownBy(() -> s.scan(new RepoList.Repo("demo", origin.toString(), null), 5, results))
                .isInstanceOf(BenchException.class).hasMessageContaining("is not its own git repository");
        assertThat(basesSeen).isEmpty();
    }

    @Test
    void originClassification() {
        assertThat(CommitScanner.CommitInfo.origin("Jane <j@x>", "Fix login")).isEqualTo("human");
        assertThat(CommitScanner.CommitInfo.origin("renovate[bot] <r@x>", "Update deps")).isEqualTo("bot");
        assertThat(CommitScanner.CommitInfo.origin("Jane <j@x>", "Upgrade to Spring Boot 3.4")).isEqualTo("bot");
        assertThat(CommitScanner.CommitInfo.origin("Jane <j@x>", "Regenerate with JHipster 8")).isEqualTo("bot");
    }

    private CommitScanner scanner() {
        return new CommitScanner(new Git(), fake, bench, warden, Duration.ofSeconds(5), quiet());
    }

    private static PrintStream quiet() {
        return new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    }

    private void commit(String author, String subject, Map<String, String> files) throws Exception {
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path p = origin.resolve(f.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.getValue(), StandardCharsets.UTF_8);
        }
        git(author, origin, "add", "-A");
        git(author, origin, "commit", "-q", "--no-verify", "-m", subject);
        sha.add(git(author, origin, "rev-parse", "HEAD").strip());
    }

    private static String git(String author, Path dir, String... args) {
        String email = author + "@example.com";
        Git g = new Git(Map.of("GIT_AUTHOR_NAME", author, "GIT_AUTHOR_EMAIL", email,
                "GIT_COMMITTER_NAME", author, "GIT_COMMITTER_EMAIL", email,
                "GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", dir.resolve("../no-global-gitconfig").toString()));
        return g.run(dir, args);
    }

    private static List<JsonNode> jsonl(Path f) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (!l.isBlank()) {
                out.add(JSON.readTree(l));
            }
        }
        return out;
    }
}
