package io.github.itsshahvez.warden.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SymbolHasherTest {

    @TempDir
    Path root;

    private static final String SRC = """
            package a;
            class OrderTest {
                @Test
                void total() {
                    assertEquals(118, order.total());
                }
                static class Nested {
                    @Test void inner() { assertTrue(x); }
                }
            }
            """;

    private void write(String rel, String content) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    @Test
    void methodHashIgnoresCommentsAndFormattingButNotCode() throws Exception {
        write("src/test/java/a/OrderTest.java", SRC);
        String h = new SymbolHasher(root).hash("OrderTest.total", "src/test/java/a/OrderTest.java");

        write("src/test/java/a/OrderTest.java", SRC.replace("assertEquals(118, order.total());",
                "// why\n        assertEquals(118,   order.total());"));
        assertThat(new SymbolHasher(root).hash("OrderTest.total", null)).isEqualTo(h);

        write("src/test/java/a/OrderTest.java", SRC.replace("118", "119"));
        assertThat(new SymbolHasher(root).hash("OrderTest.total", null)).isNotEqualTo(h).isNotEqualTo(SymbolHasher.DELETED);
    }

    @Test
    void nestedClassAndClassSymbols() throws Exception {
        write("x/OrderTest.java", SRC);
        SymbolHasher hasher = new SymbolHasher(root);

        assertThat(hasher.hash("OrderTest.Nested.inner", null)).hasSize(16);
        assertThat(hasher.hash("OrderTest", null)).hasSize(16);
        assertThat(hasher.hash("OrderTest.Nested", null)).hasSize(16);
    }

    @Test
    void missingSymbolIsDeleted() throws Exception {
        write("x/OrderTest.java", SRC);

        assertThat(new SymbolHasher(root).hash("OrderTest.tax", "x/OrderTest.java")).isEqualTo(SymbolHasher.DELETED);
        assertThat(new SymbolHasher(root).hash("Gone.x", null)).isEqualTo(SymbolHasher.DELETED);
    }

    @Test
    void targetDirIsIgnored() throws Exception {
        write("target/classes/OrderTest.java", SRC);

        assertThat(new SymbolHasher(root).hash("OrderTest.total", null)).isEqualTo(SymbolHasher.DELETED);
    }

    @Test
    void fileSymbolHashesTheFile() throws Exception {
        write("x/Broken.java", "class {");

        assertThat(new SymbolHasher(root).hash("x/Broken.java", "x/Broken.java")).hasSize(16);
        assertThat(new SymbolHasher(root).hash("x/Nope.java", null)).isEqualTo(SymbolHasher.DELETED);
    }
}
