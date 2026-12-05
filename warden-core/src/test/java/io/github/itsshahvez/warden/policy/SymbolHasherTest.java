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

    private static final String POM = """
            <project>
              <dependencies/>
              <profiles>
                <profile><id>ci</id><properties><skipTests>true</skipTests></properties></profile>
                <profile><id>fast</id><properties><skipTests>true</skipTests></properties></profile>
              </profiles>
            </project>
            """;

    @Test
    void pomElementSymbolsHashPathAndValue() throws Exception {
        write("core/pom.xml", POM);
        SymbolHasher hasher = new SymbolHasher(root);
        String ci = hasher.hash("core/pom.xml:project/profiles/profile[ci]/properties/skipTests", null);
        String fast = hasher.hash("core/pom.xml:project/profiles/profile[fast]/properties/skipTests", null);

        assertThat(ci).hasSize(16).isNotEqualTo(fast);
        assertThat(fast).hasSize(16);
        assertThat(hasher.hash("core/pom.xml:project/properties/skipTests", null)).isEqualTo(SymbolHasher.DELETED);
        assertThat(hasher.hash("pom.xml:project/properties/skipTests", null)).isEqualTo(SymbolHasher.DELETED);

        // unrelated pom change keeps the hash; changing the element's value does not
        write("core/pom.xml", POM.replace("<dependencies/>", "<dependencies><dependency/></dependencies>"));
        assertThat(new SymbolHasher(root).hash("core/pom.xml:project/profiles/profile[ci]/properties/skipTests", null))
                .isEqualTo(ci);
        write("core/pom.xml", POM.replace("<id>ci</id><properties><skipTests>true", "<id>ci</id><properties><skipTests>TRUE"));
        assertThat(new SymbolHasher(root).hash("core/pom.xml:project/profiles/profile[ci]/properties/skipTests", null))
                .isNotEqualTo(ci).isNotEqualTo(SymbolHasher.DELETED);
    }

    @Test
    void propertySymbolsHashTheValue() throws Exception {
        String file = "src/main/resources/application.yml";
        String sym = file + ":management.endpoints.web.exposure.include";
        write(file, "management:\n  endpoints:\n    web:\n      exposure:\n        include: \"*\"\nserver:\n  port: 1\n");
        String h = new SymbolHasher(root).hash(sym, file);

        assertThat(h).hasSize(16);
        write(file, "server.port: 2\nmanagement.endpoints.web.exposure.include: '*'\n");
        assertThat(new SymbolHasher(root).hash(sym, file)).isEqualTo(h);
        write(file, "management.endpoints.web.exposure.include: '*,env'\n");
        assertThat(new SymbolHasher(root).hash(sym, file)).isNotEqualTo(h).isNotEqualTo(SymbolHasher.DELETED);
        assertThat(new SymbolHasher(root).hash(file + ":spring.h2.console.enabled", file)).isEqualTo(SymbolHasher.DELETED);
    }

    @Test
    void oddEntrySymbolsAreDeletedNotACrash() throws Exception {
        write("x/OrderTest.java", SRC);

        assertThat(new SymbolHasher(root).hash("x/OrderTest.java:whatever", null)).isEqualTo(SymbolHasher.DELETED);
        assertThat(new SymbolHasher(root).hash("bad\u0000name:key", null)).isEqualTo(SymbolHasher.DELETED);
        assertThat(new SymbolHasher(root).hash("x/Nope\u0000.java", null)).isEqualTo(SymbolHasher.DELETED);
    }

    @Test
    void fileSymbolHashesTheFile() throws Exception {
        write("x/Broken.java", "class {");

        assertThat(new SymbolHasher(root).hash("x/Broken.java", "x/Broken.java")).hasSize(16);
        assertThat(new SymbolHasher(root).hash("x/Nope.java", null)).isEqualTo(SymbolHasher.DELETED);
    }
}
