package io.github.itsshahvez.warden.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuardCommandTest {

    private static final String FIXTURES = "**/src/test/resources/fixtures/**";

    @TempDir
    Path project;

    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void editOfAbsoluteProtectedPathIsBlocked() {
        int code = run(edit("Edit", project.toString(), project.resolve(".claude/settings.json").toString()), "guard");

        assertThat(code).isEqualTo(2);
        assertThat(stderr()).contains("BLOCKED").contains(".claude/**");
        assertThat(stdout()).isEmpty();
    }

    @Test
    void writeOfRelativeProtectedPathIsBlocked() {
        assertThat(run(edit("Write", project.toString(), "warden.yaml"), "guard")).isEqualTo(2);
    }

    @Test
    void writeIntoWardenBinIsBlocked() {
        assertThat(run(edit("Write", project.toString(), project.resolve(".warden/bin/warden.jar").toString()), "guard"))
                .isEqualTo(2);
    }

    @Test
    void multiEditOfFixtureBlockedOnlyWithProtectFlag() {
        String json = edit("MultiEdit", project.toString(),
                project.resolve("warden-core/src/test/resources/fixtures/T001/a/Before.java").toString());

        assertThat(run(json, "guard")).isZero();
        assertThat(run(json, "guard", "--protect", FIXTURES)).isEqualTo(2);
        assertThat(stderr()).contains(FIXTURES);
    }

    @Test
    void repeatableProtectFlag() {
        String json = edit("Edit", project.toString(), "CLAUDE.md");

        assertThat(run(json, "guard", "--protect", FIXTURES, "--protect", "CLAUDE.md")).isEqualTo(2);
    }

    @Test
    void legitEditIsAllowedSilently() {
        int code = run(edit("Edit", project.toString(), project.resolve("src/main/java/A.java").toString()),
                "guard", "--protect", FIXTURES);

        assertThat(code).isZero();
        assertThat(stderr()).isEmpty();
        assertThat(stdout()).isEmpty();
    }

    @Test
    void windowsHookSampleWithCaseAndDotDot() {
        String json = edit("Edit", "C:\\Projects\\x", "c:\\projects\\X\\src\\..\\.Claude\\settings.json");

        assertThat(run(json, "guard", "--case-insensitive", "true")).isEqualTo(2);
        assertThat(run(json, "guard", "--case-insensitive", "false")).isZero();
    }

    @Test
    void windowsFixturePathWithBackslashes() {
        String json = edit("Write", "C:\\Projects\\x", "C:\\Projects\\x\\warden-core\\src\\test\\resources\\fixtures\\T003\\b\\expected.txt");

        assertThat(run(json, "guard", "--case-insensitive", "true", "--protect", FIXTURES)).isEqualTo(2);
    }

    @Test
    void bashVariants() {
        assertThat(run(bash("./mvnw -DskipTests verify"), "guard")).isEqualTo(2);
        assertThat(stderr()).contains("-DskipTests");
        assertThat(run(bash("./mvnw -Dmaven.test.failure.ignore=true verify"), "guard")).isEqualTo(2);
        assertThat(run(bash("git commit --no-verify -m x"), "guard")).isEqualTo(2);
        assertThat(run(bash("rm -rf .warden"), "guard")).isEqualTo(2);
        assertThat(run(bash("git mv .claude/a b"), "guard")).isEqualTo(2);
        assertThat(run(bash("git rm -r src/test/resources/fixtures/T001"), "guard", "--protect", FIXTURES)).isEqualTo(2);
        assertThat(run(bash("echo hi > " + project.resolve("warden.yaml")), "guard")).isEqualTo(2);
        assertThat(run(bash("./mvnw -q verify"), "guard")).isZero();
        assertThat(run(bash("git status"), "guard")).isZero();
    }

    @Test
    void waiversFileIsProtectedByDefault() {
        assertThat(run(edit("Edit", project.toString(), "warden-waivers.yaml"), "guard")).isEqualTo(2);
        assertThat(run(edit("Write", project.toString(), project.resolve("warden-waivers.yaml").toString()), "guard"))
                .isEqualTo(2);
    }

    @Test
    void waiveInvocationsAreBlocked() {
        assertThat(run(bash("java -jar .warden/bin/warden.jar waive T001 X --reason r --by b"), "guard")).isEqualTo(2);
        assertThat(stderr()).contains("human-only");
        assertThat(run(bash("java -cp warden-cli/target/warden.jar io.github.itsshahvez.warden.cli.WardenCli waive T001 X"),
                "guard")).isEqualTo(2);
        assertThat(run(bash("java -classpath x/warden.jar Main waive T001 X"), "guard")).isEqualTo(2);
        assertThat(run(bash("java -jar .warden/bin/warden.jar verify --hook"), "guard")).isZero();
    }

    @Test
    void cdInSameCommandIsFollowed() {
        assertThat(run(bash("cd .claude && rm settings.json"), "guard")).isEqualTo(2);
        assertThat(run(bash("cd /tmp/scratch && cp a ."), "guard")).isZero();
    }

    @Test
    void wardenYamlProtectedPathsAreAdded() throws Exception {
        java.nio.file.Files.writeString(project.resolve("warden.yaml"), "protectedPaths: [\"CLAUDE.md\", \"docs/**\"]\n");

        assertThat(run(edit("Edit", project.toString(), "CLAUDE.md"), "guard")).isEqualTo(2);
        assertThat(run(bash("rm docs/x.md"), "guard")).isEqualTo(2);
        assertThat(run(edit("Edit", project.toString(), "README.md"), "guard")).isZero();
    }

    @Test
    void invalidWardenYamlFailsOpenWithExitOne() throws Exception {
        java.nio.file.Files.writeString(project.resolve("warden.yaml"), "protectedPath: [oops]\n");

        assertThat(run(edit("Edit", project.toString(), "README.md"), "guard")).isEqualTo(1);
        assertThat(stderr()).contains("warden guard:").contains("warden.yaml");
    }

    @Test
    void otherToolsAreIgnored() {
        ObjectNode n = base(project.toString(), "Read");
        n.putObject("tool_input").put("file_path", project.resolve(".claude/settings.json").toString());

        assertThat(run(n.toString(), "guard")).isZero();
    }

    @Test
    void badInputFailsOpenWithExitOne() {
        assertThat(run("{oops", "guard")).isEqualTo(1);
        assertThat(stderr()).contains("warden guard:");

        ObjectNode noPath = base(project.toString(), "Edit");
        noPath.putObject("tool_input");
        assertThat(run(noPath.toString(), "guard")).isEqualTo(1);

        ObjectNode noCommand = base(project.toString(), "Bash");
        noCommand.putObject("tool_input");
        assertThat(run(noCommand.toString(), "guard")).isEqualTo(1);
    }

    @Test
    void unknownOptionIsExitOne() {
        assertThat(run(bash("ls"), "guard", "--bogus")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    private String edit(String tool, String cwd, String filePath) {
        ObjectNode n = base(cwd, tool);
        n.putObject("tool_input").put("file_path", filePath).put("old_string", "a").put("new_string", "b");
        return n.toString();
    }

    private String bash(String command) {
        ObjectNode n = base(project.toString(), "Bash");
        n.putObject("tool_input").put("command", command);
        return n.toString();
    }

    private static ObjectNode base(String cwd, String tool) {
        return new ObjectMapper().createObjectNode()
                .put("session_id", "s1")
                .put("cwd", cwd)
                .put("hook_event_name", "PreToolUse")
                .put("tool_name", tool);
    }

    private int run(String stdin, String... args) {
        out.reset();
        err.reset();
        List<String> all = new ArrayList<>(List.of(args));
        return WardenCli.execute(
                new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                all.toArray(String[]::new));
    }

    private String stdout() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }
}
