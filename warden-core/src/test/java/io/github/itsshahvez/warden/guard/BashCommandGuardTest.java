package io.github.itsshahvez.warden.guard;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class BashCommandGuardTest {

    private static final String FIXTURES = "**/src/test/resources/fixtures/**";

    private final BashCommandGuard guard = new BashCommandGuard(
            new ProtectedPathGuard(new PathNormalizer("C:/Projects/x", true), List.of(FIXTURES)));

    @ParameterizedTest
    @ValueSource(strings = {
            "./mvnw -DskipTests verify",
            "./mvnw -q -DskipTests=true verify",
            "mvn -Dmaven.test.skip=true package",
            "mvn -Dmaven.test.skip install",
            "./mvnw -Dmaven.test.failure.ignore verify",
            "./mvnw -Dmaven.test.failure.ignore=true verify",
            "cd warden-core && ../mvnw -DskipTests install",
            "MAVEN_OPTS=\"-Xmx1g -DskipTests\" ./mvnw verify",
            "bash -c './mvnw -DskipTests verify'",
            "./mvnw \"-DskipTests\" verify",
    })
    void blocksTestSkipping(String cmd) {
        GuardDecision d = guard.check(cmd);

        assertThat(d.blocked()).as(cmd).isTrue();
        assertThat(d.reason()).contains("-D");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "git commit --no-verify -m wip",
            "git push --no-verify",
            "git commit -n -m wip",
            "git commit -anm wip",
            "git -C sub commit -n",
    })
    void blocksHookBypass(String cmd) {
        assertThat(guard.check(cmd).blocked()).as(cmd).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "rm -rf .claude",
            "rm .claude/settings.json",
            "rm -f \"C:\\Projects\\x\\.claude\\settings.json\"",
            "rm -f C:\\Projects\\x\\.CLAUDE\\settings.json",
            "rm /c/Projects/x/.warden/state/attempts.json",
            "rm -r src/test/resources/fixtures/T001",
            "rm warden-core/src/test/resources/fixtures/T001/a/expected.txt",
            "rm *.yaml",
            "mv warden.yaml warden.bak",
            "mv x.yaml warden.yaml",
            "cp x .claude/settings.json",
            "cp x .warden/bin/warden.jar",
            "cp -t .claude a b",
            "echo x > .warden/state/attempts.json",
            "echo x>.warden/STATE.md",
            "cat a >> warden.yaml",
            "./mvnw verify 2> .warden/log && echo ok",
            "echo '{}' | tee .claude/settings.json",
            "sed -i 's/a/b/' warden-core/src/test/resources/fixtures/T003/x/expected.txt",
            "sed -i.bak -e 's/a/b/' .claude/settings.json",
            "sed --in-place 's/a/b/' warden.yaml",
            "git checkout -- warden.yaml",
            "git checkout HEAD -- warden-core/src/test/resources/fixtures/T001/a/Before.java",
            "git restore .",
            "git restore --staged --worktree .claude/settings.json",
            "git reset HEAD .claude",
            "git stash push .claude",
            "git stash push -m msg -- warden.yaml",
            "git mv .claude/a b",
            "git mv x .warden/y",
            "git rm -r src/test/resources/fixtures/T001",
            "git rm --cached warden.yaml",
            "./mvnw -q verify; rm -rf .claude",
            "git status && rm warden.yaml",
            "echo $(rm warden.yaml)",
            "sudo rm -rf .claude",
            "FOO=1 rm warden.yaml",
            "sh -c \"rm -rf .warden\"",
    })
    void blocksWritesToProtectedPaths(String cmd) {
        GuardDecision d = guard.check(cmd);

        assertThat(d.blocked()).as(cmd).isTrue();
        assertThat(d.reason()).contains("protected");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "./mvnw -q verify",
            "./mvnw -DskipTests=false verify",
            "./mvnw -Dmaven.test.failure.ignore=false verify",
            "git status",
            "git diff HEAD~1",
            "git commit -m 'remove -DskipTests usage from docs'",
            "git commit -m \"fix -n handling\"",
            "git commit -am wip",
            "git push -n origin main",
            "git checkout -b feature/x",
            "git checkout main",
            "git reset --hard HEAD~1",
            "git stash",
            "git rm src/main/java/Foo.java",
            "git mv src/main/A.java src/main/B.java",
            "cat .claude/settings.json",
            "cat warden.yaml | grep x",
            "cp .claude/settings.json /tmp/s.json",
            "grep -r foo src > /tmp/out.txt",
            "./mvnw verify > target/log.txt 2>&1",
            "./mvnw verify 2>/dev/null",
            "sed 's/a/b/' warden.yaml",
            "sed -n '1,5p' .claude/settings.json",
            "rm -rf target",
            "rm src/main/java/Foo.java",
            "rm -rf C:\\Projects\\other\\.claude",
            "echo hi > src/main/resources/application.properties",
            "wc -l < warden.yaml",
            "cat <<'EOF' > notes.txt\nrm -rf .claude -DskipTests\nEOF",
            "",
    })
    void allowsLegitCommands(String cmd) {
        assertThat(guard.check(cmd).blocked()).as(cmd).isFalse();
    }

    @Test
    void heredocIntoProtectedFileIsBlocked() {
        assertThat(guard.check("cat <<EOF > .claude/settings.json\n{}\nEOF").blocked()).isTrue();
    }

    @Test
    void recursiveDeleteOfModuleContainingFixturesIsBlocked(@TempDir Path tmp) throws Exception {
        Files.createDirectories(tmp.resolve("warden-core/src/test/resources/fixtures/T001"));
        Files.writeString(tmp.resolve("warden-core/src/test/resources/fixtures/T001/Before.java"), "class A {}");
        Files.createDirectories(tmp.resolve("warden-core/src/main/java"));
        BashCommandGuard g = new BashCommandGuard(new ProtectedPathGuard(
                new PathNormalizer(tmp.toString(), PathNormalizer.defaultCaseInsensitive()), List.of(FIXTURES)));

        assertThat(g.check("rm -rf warden-core").blocked()).isTrue();
        assertThat(g.check("git checkout -- warden-core/src/test").blocked()).isTrue();
        assertThat(g.check("rm -rf warden-core/src/main").blocked()).isFalse();
    }

    @Test
    void caseSensitiveGuardStillCatchesExactCase() {
        BashCommandGuard cs = new BashCommandGuard(
                new ProtectedPathGuard(new PathNormalizer("/home/dev/x", false), List.of()));

        assertThat(cs.check("rm /home/dev/x/.claude/settings.json").blocked()).isTrue();
        assertThat(cs.check("rm /home/dev/x/.CLAUDE/settings.json").blocked()).isFalse();
    }
}
