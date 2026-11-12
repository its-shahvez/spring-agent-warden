package io.github.itsshahvez.warden.loop;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LastPassStoreTest {

    @TempDir
    Path repo;

    @Test
    void recordsPerSessionAndClears() {
        LastPassStore store = new LastPassStore(repo);
        assertThat(store.get("s1")).isEmpty();

        store.record("s1", "tree-a");
        store.record("s2", "tree-b");

        assertThat(store.matches("s1", "tree-a")).isTrue();
        assertThat(store.matches("s1", "tree-b")).isFalse();
        assertThat(store.matches("s2", "tree-b")).isTrue();
        store.clear("s1");
        assertThat(store.get("s1")).isEmpty();
        assertThat(store.get("s2")).contains("tree-b");
    }

    @Test
    void corruptFileIsAnEmptyCache() throws Exception {
        LastPassStore store = new LastPassStore(repo);
        Files.createDirectories(store.file().getParent());
        Files.writeString(store.file(), "{nope");

        assertThat(store.matches("s1", "x")).isFalse();
        store.record("s1", "x");
        assertThat(store.matches("s1", "x")).isTrue();
    }
}
