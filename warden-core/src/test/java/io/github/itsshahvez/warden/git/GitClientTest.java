package io.github.itsshahvez.warden.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itsshahvez.warden.model.ChangeType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitClientTest {

    @TempDir
    Path tmp;

    @Test
    void notAGitRepositoryHasClearError() throws Exception {
        Path plain = Files.createDirectories(tmp.resolve("plain"));
        Path cfg = Files.writeString(tmp.resolve("c"), "");
        // GIT_CEILING_DIRECTORIES stops git from finding an enclosing repo above the temp dir.
        Map<String, String> env = Map.of("GIT_CONFIG_NOSYSTEM", "1", "GIT_CONFIG_GLOBAL", cfg.toString(),
                "GIT_CEILING_DIRECTORIES", tmp.toString());

        assertThatThrownBy(() -> GitClient.open(plain, "git", GitClient.DEFAULT_TIMEOUT, env))
                .isInstanceOf(GitException.class)
                .hasMessageContaining("is not inside a git repository");
    }

    @Test
    void missingGitExecutableHasClearError() {
        TestRepo repo = TestRepo.init(tmp);

        assertThatThrownBy(() -> GitClient.open(repo.dir, "git-does-not-exist-warden", GitClient.DEFAULT_TIMEOUT, repo.env))
                .isInstanceOf(GitException.class)
                .hasMessageContaining("git executable not found");
    }

    @Test
    void timeoutKillsGitAndReports() throws Exception {
        TestRepo repo = TestRepo.init(tmp);
        List<Process> started = new CopyOnWriteArrayList<>();
        // stdin stays open, so `hash-object --stdin` (emptyTreeSha) waits forever: the timeout always fires,
        // on every OS, whatever the process start-up time. rev-parse in open() does not read stdin.
        GitClient git = GitClient.open(repo.dir, "git", Duration.ofSeconds(2), repo.env, true, started::add);

        assertThatThrownBy(git::emptyTreeSha)
                .isInstanceOf(GitException.class)
                .hasMessageContaining("timed out");

        Process hung = started.getLast();
        // destroyForcibly() is asynchronous: wait for the kill to land (a surviving process fails this).
        hung.waitFor(10, TimeUnit.SECONDS);
        assertThat(hung.isAlive()).isFalse();
    }

    @Test
    void defaultClientClosesStdin() {
        TestRepo repo = TestRepo.init(tmp);
        // The default path (stdin closed) must let `hash-object --stdin` see EOF and finish at once;
        // with stdin left open it would hang until the timeout.
        GitClient git = GitClient.open(repo.dir, "git", GitClient.DEFAULT_TIMEOUT, repo.env);

        assertThat(git.emptyTreeSha()).isEqualTo("4b825dc642cb6eb9a060e54bf8d69288fbee4904");
    }

    @Test
    void rootIsRepoTopLevelEvenFromSubdirectory() throws Exception {
        TestRepo repo = TestRepo.init(tmp);
        Path sub = Files.createDirectories(repo.dir.resolve("a/b"));

        GitClient git = GitClient.open(sub, "git", GitClient.DEFAULT_TIMEOUT, repo.env);

        assertThat(git.root().toRealPath()).isEqualTo(repo.dir.toRealPath());
    }

    @Test
    void headShaIsEmptyWithZeroCommitsAndPresentAfterCommit() {
        TestRepo repo = TestRepo.init(tmp);
        GitClient git = repo.client();
        assertThat(git.headSha()).isEmpty();

        String sha = repo.write("A.java", "class A {}\n").commitAll("init");

        assertThat(git.headSha()).contains(sha);
    }

    @Test
    void emptyTreeShaForSha1Repo() {
        TestRepo repo = TestRepo.init(tmp);

        assertThat(repo.client().emptyTreeSha()).isEqualTo("4b825dc642cb6eb9a060e54bf8d69288fbee4904");
    }

    @Test
    void changedFilesCoversCommittedStagedUnstagedAndUntracked() {
        TestRepo repo = TestRepo.init(tmp);
        repo.write("Committed.java", "1\n").write("Staged.java", "1\n").write("Unstaged.java", "1\n");
        String base = repo.commitAll("base");

        repo.write("Committed.java", "2\n").commitAll("agent commit");
        repo.write("Staged.java", "2\n").add("Staged.java");
        repo.write("Unstaged.java", "2\n");
        repo.write("Untracked.java", "new\n");

        assertThat(repo.client().changedFiles(base)).containsExactlyInAnyOrder(
                new ChangedFile("Committed.java", null, ChangeType.MODIFIED),
                new ChangedFile("Staged.java", null, ChangeType.MODIFIED),
                new ChangedFile("Unstaged.java", null, ChangeType.MODIFIED),
                new ChangedFile("Untracked.java", null, ChangeType.ADDED));
    }

    @Test
    void untrackedRespectsGitignore() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write(".gitignore", "target/\n").commitAll("base");
        repo.write("target/Gen.java", "x\n").write("src/New.java", "y\n");

        assertThat(repo.client().changedFiles(base))
                .containsExactly(new ChangedFile("src/New.java", null, ChangeType.ADDED));
    }

    @Test
    void renameIsDetected() {
        TestRepo repo = TestRepo.init(tmp);
        String body = "class FooTest {\n" + "    void a() {}\n".repeat(20) + "}\n";
        String base = repo.write("src/FooTest.java", body).commitAll("base");

        repo.git("mv", "src/FooTest.java", "src/BarTest.java");
        repo.write("src/BarTest.java", body.replace("FooTest", "BarTest"));

        assertThat(repo.client().changedFiles(base))
                .containsExactly(new ChangedFile("src/BarTest.java", "src/FooTest.java", ChangeType.RENAMED));
    }

    @Test
    void untrackedFileReplacingDeletedTrackedFileIsARename() {
        TestRepo repo = TestRepo.init(tmp);
        String body = "class FooTest {\n" + "    void a() {}\n".repeat(20) + "}\n";
        String base = repo.write("src/FooTest.java", body).commitAll("base");

        repo.delete("src/FooTest.java"); // plain delete, no git mv
        repo.write("src/BarTest.java", body.replace("FooTest", "BarTest")); // untracked

        assertThat(repo.client().changedFiles(base))
                .containsExactly(new ChangedFile("src/BarTest.java", "src/FooTest.java", ChangeType.RENAMED));
    }

    @Test
    void realIndexIsNeverTouched() throws Exception {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("A.java", "a\n").write("B.java", "b\n").commitAll("base");
        repo.write("A.java", "a2\n").add("A.java"); // staged
        repo.write("B.java", "b2\n"); // unstaged
        repo.write("C.java", "c\n"); // untracked
        Path index = repo.dir.resolve(".git/index");
        byte[] indexBefore = Files.readAllBytes(index);
        String statusBefore = repo.git("status", "--porcelain");

        assertThat(repo.client().changedFiles(base)).hasSize(3);

        assertThat(Files.readAllBytes(index)).isEqualTo(indexBefore);
        assertThat(repo.git("status", "--porcelain")).isEqualTo(statusBefore);
    }

    @Test
    void zeroCommitRepoWithNothingStagedListsUntracked() {
        TestRepo repo = TestRepo.init(tmp);
        repo.write("A.java", "a\n");
        GitClient git = repo.client();

        assertThat(git.changedFiles(git.emptyTreeSha()))
                .containsExactly(new ChangedFile("A.java", null, ChangeType.ADDED));
        assertThat(repo.dir.resolve(".git/index")).doesNotExist();
    }

    @Test
    void deleteIsDetected() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("Gone.java", "x\n").write("Kept.java", "y\n").commitAll("base");
        repo.delete("Gone.java");

        assertThat(repo.client().changedFiles(base))
                .containsExactly(new ChangedFile("Gone.java", null, ChangeType.DELETED));
    }

    @Test
    void changedFilesAgainstEmptyTreeInZeroCommitRepo() {
        TestRepo repo = TestRepo.init(tmp);
        repo.write("Staged.java", "s\n").add("Staged.java");
        repo.write("Untracked.java", "u\n");
        GitClient git = repo.client();

        assertThat(git.changedFiles(git.emptyTreeSha())).containsExactlyInAnyOrder(
                new ChangedFile("Staged.java", null, ChangeType.ADDED),
                new ChangedFile("Untracked.java", null, ChangeType.ADDED));
    }

    @Test
    void showReturnsContentAtSha() {
        TestRepo repo = TestRepo.init(tmp);
        String base = repo.write("A.java", "old\n").commitAll("base");
        repo.write("A.java", "new\n").commitAll("second");
        GitClient git = repo.client();

        assertThat(git.show(base, "A.java")).isEqualTo("old\n");
        assertThatThrownBy(() -> git.show(base, "Missing.java"))
                .isInstanceOf(GitException.class)
                .hasMessageContaining("cat-file");
    }

    @Test
    void snapshotTreeHashTracksWorkingTreeContentIncludingUntracked() {
        TestRepo repo = TestRepo.init(tmp);
        repo.write("A.java", "class A {}\n").write(".gitignore", "target/\n");
        String base = repo.commitAll("base");
        GitClient git = repo.client();

        String clean = git.snapshot(base).treeHash();
        assertThat(git.snapshot(base).treeHash()).as("stable").isEqualTo(clean);

        repo.write("target/ignored.txt", "x");
        assertThat(git.snapshot(base).treeHash()).as("ignored files do not count").isEqualTo(clean);
        repo.write(".warden/STATE.md", "# state");
        assertThat(git.snapshot(base).treeHash()).as("Warden's own state never counts").isEqualTo(clean);
        assertThat(git.snapshot(base).changedFiles()).isEmpty();

        repo.write("B.java", "class B {}\n");
        GitClient.Snapshot withUntracked = git.snapshot(base);
        assertThat(withUntracked.treeHash()).isNotEqualTo(clean);
        assertThat(withUntracked.changedFiles()).extracting(ChangedFile::path).containsExactly("B.java");

        repo.delete("B.java");
        assertThat(git.snapshot(base).treeHash()).as("back to the same content").isEqualTo(clean);
        repo.delete(".warden/STATE.md");
        assertThat(repo.git("status", "--porcelain")).as("real index untouched").isEmpty();
    }

    @Test
    void nonIgnoredTargetDirsNeverCount() {
        TestRepo repo = TestRepo.init(tmp); // no .gitignore: target/ is NOT ignored here
        repo.write("A.java", "class A {}\n");
        String base = repo.commitAll("base");
        GitClient git = repo.client();
        String clean = git.workingTreeHash();

        repo.write("target/classes/A.class", "v1").write("sub/module/target/x.txt", "1");
        assertThat(git.workingTreeHash()).isEqualTo(clean);
        repo.write("target/classes/A.class", "v2");
        assertThat(git.snapshot(base).treeHash()).isEqualTo(clean);
        assertThat(git.snapshot(base).changedFiles()).isEmpty();

        repo.write("src/target.java", "class T {}\n"); // only a *directory* named target is excluded
        assertThat(git.workingTreeHash()).isNotEqualTo(clean);
    }

    @Test
    void workingTreeHashMatchesSnapshotAndCanBeDiffedAgainst() {
        TestRepo repo = TestRepo.init(tmp);
        repo.write("A.java", "class A {}\n");
        String head = repo.commitAll("base");
        GitClient git = repo.client();
        repo.write("A.java", "class A { int x; }\n").write("B.java", "class B {}\n");

        String tree = git.workingTreeHash();
        assertThat(git.snapshot(head).treeHash()).isEqualTo(tree);
        assertThat(git.treeOf(tree)).isEqualTo(tree);
        assertThat(git.treeOf(head)).isNotEqualTo(tree).isEqualTo(repo.git("rev-parse", "HEAD^{tree}").strip());
        assertThat(git.objectExists(tree)).isTrue();
        assertThat(git.objectExists("0".repeat(tree.length()))).isFalse();

        assertThat(git.snapshot(tree).changedFiles()).as("diff base = the snapshot itself").isEmpty();
        repo.write("C.java", "class C {}\n");
        assertThat(git.snapshot(tree).changedFiles()).extracting(ChangedFile::path).containsExactly("C.java");
        assertThat(git.show(tree, "B.java")).isEqualTo("class B {}\n");
        assertThat(repo.git("status", "--porcelain")).as("real index untouched").contains("?? B.java");
    }
}
