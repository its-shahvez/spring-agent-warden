package io.github.itsshahvez.warden.git;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BaselineStoreTest {

    @TempDir
    Path tmp;

    @Test
    void firstEnsureWritesFile() {
        BaselineStore store = new BaselineStore(tmp);

        assertThat(store.ensure("s1", () -> "abc")).isEqualTo("abc");
        assertThat(store.file()).isEqualTo(tmp.resolve(".warden/state/baseline.json")).exists();
        assertThat(store.get("s1")).contains("abc");
        assertThat(store.get("other")).isEmpty();
    }

    @Test
    void treeBaselineRoundTripsAndDiffsAgainstTheTree() {
        BaselineStore store = new BaselineStore(tmp);

        store.ensureBaseline("s1", () -> new BaselineStore.Baseline("head-sha", "tree-hash"));

        BaselineStore.Baseline b = store.baseline("s1").orElseThrow();
        assertThat(b.baseSha()).isEqualTo("head-sha");
        assertThat(b.baseTree()).isEqualTo("tree-hash");
        assertThat(b.diffBase()).isEqualTo("tree-hash");
        assertThat(store.get("s1")).contains("head-sha");
        assertThat(store.ensureBaseline("s1", () -> {
            throw new AssertionError("never overwritten");
        })).isEqualTo(b);
    }

    @Test
    void legacyShaOnlyEntryIsReadAsSha() throws Exception {
        BaselineStore store = new BaselineStore(tmp);
        Files.createDirectories(store.file().getParent());
        Files.writeString(store.file(), "{\"sessions\":{\"old\":{\"baseSha\":\"abc\",\"createdAt\":\"2026-01-01T00:00:00Z\"}}}");

        BaselineStore.Baseline b = store.baseline("old").orElseThrow();
        assertThat(b.baseTree()).isNull();
        assertThat(b.diffBase()).isEqualTo("abc");
    }

    @Test
    void sameSessionIsNeverOverwritten() throws Exception {
        BaselineStore store = new BaselineStore(tmp);
        store.ensure("s1", () -> "first");
        byte[] before = Files.readAllBytes(store.file());

        String result = store.ensure("s1", () -> {
            throw new AssertionError("supplier must not be called for an existing session");
        });

        assertThat(result).isEqualTo("first");
        assertThat(Files.readAllBytes(store.file())).isEqualTo(before);
    }

    @Test
    void sessionsAreKeyedIndependently() {
        BaselineStore store = new BaselineStore(tmp);
        store.ensure("s1", () -> "one");
        store.ensure("s2", () -> "two");

        assertThat(new BaselineStore(tmp).get("s1")).contains("one");
        assertThat(new BaselineStore(tmp).get("s2")).contains("two");
    }

    @Test
    void agentCommitMidSessionDoesNotMoveBaseline() {
        TestRepo repo = TestRepo.init(tmp);
        String start = repo.write("A.java", "class A {}\n").commitAll("start");
        GitClient git = repo.client();
        BaselineStore store = new BaselineStore(git.root());
        store.ensure("s1", () -> git.headSha().orElseThrow());

        String later = repo.write("A.java", "class A { int x; }\n").commitAll("agent commit");
        String again = store.ensure("s1", () -> git.headSha().orElseThrow());

        assertThat(later).isNotEqualTo(start);
        assertThat(again).isEqualTo(start);
    }

    @Test
    void zeroCommitRepoUsesEmptyTree() {
        TestRepo repo = TestRepo.init(tmp);
        GitClient git = repo.client();

        String sha = new BaselineStore(git.root()).ensure("s1", () -> git.headSha().orElseGet(git::emptyTreeSha));

        assertThat(sha).isEqualTo(git.emptyTreeSha());
    }

    @Test
    void corruptFileIsReportedAndLeftUntouched() throws Exception {
        BaselineStore store = new BaselineStore(tmp);
        Files.createDirectories(store.file().getParent());
        Files.writeString(store.file(), "{not json");

        assertThatThrownBy(() -> store.ensure("s1", () -> "x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("corrupt");
        assertThat(store.file()).hasContent("{not json");
    }

    @Test
    void blankSessionIdIsRejected() {
        assertThatThrownBy(() -> new BaselineStore(tmp).ensure(" ", () -> "x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
