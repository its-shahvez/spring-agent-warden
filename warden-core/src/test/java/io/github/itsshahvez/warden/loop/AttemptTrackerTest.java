package io.github.itsshahvez.warden.loop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itsshahvez.warden.loop.AttemptTracker.Decision;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AttemptTrackerTest {

    @TempDir
    Path repo;

    @Test
    void remembersLastBlockTreeUntilReset() {
        AttemptTracker t = new AttemptTracker(repo);
        assertThat(t.lastBlockTree("s1")).isEmpty();

        t.recordBlock("s1", "fp-a", "tree-1");
        t.recordBlock("s1", "fp-b", "tree-2");

        assertThat(t.lastBlockTree("s1")).contains("tree-2");
        assertThat(t.lastFingerprint("s1")).contains("fp-b");
        assertThat(t.total("s1")).isEqualTo(2);
        assertThat(t.lastBlockTree("s2")).isEmpty();
        t.reset("s1");
        assertThat(t.lastBlockTree("s1")).isEmpty();
        assertThat(t.total("s1")).isZero();
    }

    @Test
    void doomLoopSameFingerprintBlocksThreeTimesThenEscalates() {
        AttemptTracker t = new AttemptTracker(repo);

        Decision d1 = t.recordBlock("s1", "fp");
        Decision d2 = t.recordBlock("s1", "fp");
        Decision d3 = t.recordBlock("s1", "fp");
        Decision d4 = t.recordBlock("s1", "fp");
        Decision d5 = t.recordBlock("s1", "fp");

        assertThat(List.of(d1, d2, d3)).noneMatch(Decision::escalate);
        assertThat(List.of(d1.sameCount(), d2.sameCount(), d3.sameCount())).containsExactly(1, 2, 3);
        assertThat(List.of(d1.attemptsLeft(), d2.attemptsLeft(), d3.attemptsLeft())).containsExactly(2, 1, 0);
        assertThat(d4.escalate()).isTrue();
        assertThat(d4.sameLimitHit()).isTrue();
        assertThat(d4.sameCount()).isEqualTo(3);
        assertThat(d5.escalate()).as("stays escalated until PASS").isTrue();
    }

    @Test
    void fiveBlocksInTotalThenEscalates() {
        AttemptTracker t = new AttemptTracker(repo);

        for (int i = 1; i <= 5; i++) {
            Decision d = t.recordBlock("s1", "fp" + i);
            assertThat(d.escalate()).as("block %d", i).isFalse();
            assertThat(d.totalCount()).isEqualTo(i);
        }
        Decision sixth = t.recordBlock("s1", "fp6");

        assertThat(sixth.escalate()).isTrue();
        assertThat(sixth.sameLimitHit()).isFalse();
        assertThat(sixth.totalCount()).isEqualTo(5);
    }

    @Test
    void mixedFingerprintsCountTowardsTotal() {
        AttemptTracker t = new AttemptTracker(repo);

        t.recordBlock("s1", "a");
        t.recordBlock("s1", "a");
        Decision b = t.recordBlock("s1", "b");
        t.recordBlock("s1", "a");

        assertThat(b.attemptsLeft()).isEqualTo(2); // min(3-1, 5-3)
        assertThat(t.recordBlock("s1", "a").escalate()).isTrue();
        assertThat(t.recordBlock("s1", "b").escalate()).isFalse(); // b: 2/3, total 5/5
        assertThat(t.recordBlock("s1", "c").escalate()).isTrue();
    }

    @Test
    void passResetsSession() {
        AttemptTracker t = new AttemptTracker(repo);
        for (int i = 0; i < 3; i++) {
            t.recordBlock("s1", "fp");
        }
        assertThat(t.recordBlock("s1", "fp").escalate()).isTrue();

        t.reset("s1");

        Decision d = t.recordBlock("s1", "fp");
        assertThat(d.escalate()).isFalse();
        assertThat(d.sameCount()).isEqualTo(1);
        assertThat(d.totalCount()).isEqualTo(1);
    }

    @Test
    void sessionsAreIsolatedAndPersisted() {
        new AttemptTracker(repo).recordBlock("s1", "fp");
        new AttemptTracker(repo).recordBlock("s1", "fp");

        assertThat(new AttemptTracker(repo).recordBlock("s2", "fp").sameCount()).isEqualTo(1);
        assertThat(new AttemptTracker(repo).recordBlock("s1", "fp").sameCount()).isEqualTo(3);
        assertThat(repo.resolve(AttemptTracker.RELATIVE_PATH)).exists();
    }

    @Test
    void resetWithoutStateCreatesNoFile() {
        new AttemptTracker(repo).reset("s1");

        assertThat(repo.resolve(AttemptTracker.RELATIVE_PATH)).doesNotExist();
    }

    @Test
    void corruptFileIsNotOverwritten() throws Exception {
        Path f = repo.resolve(AttemptTracker.RELATIVE_PATH);
        Files.createDirectories(f.getParent());
        Files.writeString(f, "{oops");
        AttemptTracker t = new AttemptTracker(repo);

        assertThatThrownBy(() -> t.recordBlock("s1", "fp")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("corrupt");
        assertThat(Files.readString(f)).isEqualTo("{oops");
    }

    @Test
    void stateFileShowsAttemptAndFixOrder() throws Exception {
        AttemptTracker t = new AttemptTracker(repo);
        Decision d = t.recordBlock("s1", "abcd");
        Verdict v = new Verdict(List.of(
                new Finding("T001", Severity.BLOCK, "src/test/java/ATest.java", 7, "ATest.one", "Test method deleted", null),
                new Finding("T000", Severity.WARN, "B.java", 0, "B.java", "unparsable", null)));
        StateFileWriter w = new StateFileWriter(repo);

        w.writeBlock("s1", "abcd", d, v);

        String md = Files.readString(repo.resolve(StateFileWriter.RELATIVE_PATH));
        assertThat(md).contains("Status: BLOCK", "Attempt: 1/3", "Attempts left: 2", "`abcd`",
                "BLOCK T001 `src/test/java/ATest.java:7`", "WARN T000", "## Fix order", "1. T001 src/test/java/ATest.java:7");

        w.writePass("s1", new Verdict(List.of()));
        assertThat(Files.readString(repo.resolve(StateFileWriter.RELATIVE_PATH))).contains("Status: PASS", "Nothing to fix.");
    }
}
