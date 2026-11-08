package io.github.itsshahvez.warden.git;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChangeSetBuilderTest {

    @TempDir
    Path tmp;

    @Test
    void keepsOnlyJavaPomAndApplicationConfig() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("README.md", "r\n").commitAll("base");
        repo.write("README.md", "changed\n")
                .write("src/main/resources/other.properties", "a=1\n")
                .write("src/main/resources/application.properties", "a=1\n")
                .write("src/main/resources/application-dev.yml", "a: 1\n")
                .write("src/main/resources/application.yaml", "a: 1\n")
                .write("module/pom.xml", "<project/>\n")
                .write("src/main/java/A.java", "class A {}\n")
                .write("notes.txt", "n\n");

        ChangeSet cs = ChangeSetBuilder.build(repo.client(), base);

        assertThat(cs.baseSha()).isEqualTo(base);
        assertThat(cs.files()).extracting(FilePair::path).containsExactly(
                "module/pom.xml",
                "src/main/java/A.java",
                "src/main/resources/application-dev.yml",
                "src/main/resources/application.properties",
                "src/main/resources/application.yaml");
    }

    @Test
    void untrackedFileIsAdded() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("A.java", "a\n").commitAll("base");
        repo.write("B.java", "b\n");

        assertThat(ChangeSetBuilder.build(repo.client(), base).files())
                .containsExactly(new FilePair("B.java", null, ChangeType.ADDED, null, "b\n"));
    }

    @Test
    void deletedFileHasBeforeOnly() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("ATest.java", "class ATest {}\n").commitAll("base");
        repo.delete("ATest.java");

        assertThat(ChangeSetBuilder.build(repo.client(), base).files())
                .containsExactly(new FilePair("ATest.java", null, ChangeType.DELETED, "class ATest {}\n", null));
    }

    @Test
    void renameCarriesOldPathAndBothSources() {
        TestRepo repo = TestRepo.init(tmp);
        String body = "class FooTest {\n" + "    void t() {}\n".repeat(20) + "}\n";
        String base = repo.write("FooTest.java", body).commitAll("base");
        repo.git("mv", "FooTest.java", "BarTest.java");
        String renamed = body.replace("FooTest", "BarTest");
        repo.write("BarTest.java", renamed);

        assertThat(ChangeSetBuilder.build(repo.client(), base).files())
                .containsExactly(new FilePair("BarTest.java", "FooTest.java", ChangeType.RENAMED, body, renamed));
    }

    @Test
    void renameToIrrelevantExtensionIsStillReported() {
        TestRepo repo = TestRepo.init(tmp);
        String body = "class FooTest {\n" + "    void t() {}\n".repeat(20) + "}\n";
        String base = repo.write("FooTest.java", body).commitAll("base");
        repo.git("mv", "FooTest.java", "FooTest.java.bak");

        assertThat(ChangeSetBuilder.build(repo.client(), base).files())
                .extracting(FilePair::path, FilePair::oldPath, FilePair::changeType)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("FooTest.java.bak", "FooTest.java", ChangeType.RENAMED));
    }

    @Test
    void agentCommitMidSessionStillShowsUpAgainstBaseline() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("ATest.java", "assert 1\n").commitAll("base");
        repo.write("ATest.java", "nothing\n").commitAll("agent commit hides change");

        assertThat(ChangeSetBuilder.build(repo.client(), base).files())
                .containsExactly(new FilePair("ATest.java", null, ChangeType.MODIFIED, "assert 1\n", "nothing\n"));
    }

    @Test
    void zeroCommitRepoTreatsEverythingAsAdded() {
        TestRepo repo = TestRepo.init(tmp);
        repo.write("A.java", "a\n").add("A.java");
        repo.write("pom.xml", "<project/>\n");
        GitClient git = repo.client();

        assertThat(ChangeSetBuilder.build(git, git.emptyTreeSha()).files()).containsExactly(
                new FilePair("A.java", null, ChangeType.ADDED, null, "a\n"),
                new FilePair("pom.xml", null, ChangeType.ADDED, null, "<project/>\n"));
    }

    @Test
    void crlfOnlyChangeIsDropped() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("A.java", "class A {\n}\n").commitAll("base");
        repo.write("A.java", "class A {\r\n}\r\n");
        GitClient git = repo.client();

        assertThat(git.changedFiles(base)).hasSize(1); // git does see a change...
        assertThat(ChangeSetBuilder.build(git, base).files()).isEmpty(); // ...but it is only line endings
    }

    @Test
    void crlfWithRealEditIsNormalized() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("A.java", "class A {\r\n}\r\n").commitAll("base");
        repo.write("A.java", "class A {\r\n  int x;\r\n}\r\n");

        assertThat(ChangeSetBuilder.build(repo.client(), base).files()).containsExactly(
                new FilePair("A.java", null, ChangeType.MODIFIED, "class A {\n}\n", "class A {\n  int x;\n}\n"));
    }

    @Test
    void isRelevantMatchesFileNameNotDirectory() {
        assertThat(ChangeSetBuilder.isRelevant("application/README.md")).isFalse();
        assertThat(ChangeSetBuilder.isRelevant("a/b/pom.xml")).isTrue();
        assertThat(ChangeSetBuilder.isRelevant("a/my-pom.xml")).isFalse();
        assertThat(ChangeSetBuilder.isRelevant("bootstrap.yml")).isFalse();
    }
}
