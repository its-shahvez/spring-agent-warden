package io.github.itsshahvez.warden.runner;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

class MavenOutputParserTest {

    @Test
    void parsesAndDeduplicatesCompileErrorsWithDetails() throws Exception {
        String out = Files.readString(Samples.path(Samples.COMPILE_OUTPUT));

        List<CompileError> errors = MavenOutputParser.parse(out, null);

        assertThat(errors).hasSize(2);
        CompileError first = errors.get(0);
        assertThat(first.file()).isEqualTo("C:/work/orders/src/main/java/com/example/orders/OrderService.java");
        assertThat(first.line()).isEqualTo(42);
        assertThat(first.column()).isEqualTo(17);
        assertThat(first.message()).isEqualTo("cannot find symbol");
        assertThat(first.details()).contains("symbol:   method findByCustomerId(java.lang.Long)", "location: variable repository");
        assertThat(errors.get(1).message()).startsWith("class OrderControler is public");
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void windowsPathsAreRelativizedToRepoRootCaseInsensitively() {
        String out = "[ERROR] /C:/Work/Orders/src/main/java/A.java:[3,1] ';' expected";

        assertThat(MavenOutputParser.parse(out, Path.of("C:\\work\\orders")))
                .extracting(CompileError::file).containsExactly("src/main/java/A.java");
    }

    @Test
    void unixPathsAreRelativized() {
        String out = "[ERROR] /home/dev/orders/core/src/main/java/A.java:[3,1] ';' expected";
        Path root = Path.of("/home/dev/orders");
        String expected = root.isAbsolute() ? "core/src/main/java/A.java" : "/home/dev/orders/core/src/main/java/A.java";

        assertThat(MavenOutputParser.parse(out, root)).extracting(CompileError::file).containsExactly(expected);
    }

    @Test
    void ignoresOtherErrorLines() {
        assertThat(MavenOutputParser.parse("[ERROR] Tests run: 3, Failures: 1\n[ERROR] -> [Help 1]\n", null)).isEmpty();
    }
}
