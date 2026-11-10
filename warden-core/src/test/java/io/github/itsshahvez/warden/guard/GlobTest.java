package io.github.itsshahvez.warden.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class GlobTest {

    @Test
    void leadingDoubleStarMatchesZeroOrMoreDirectories() {
        Glob g = new Glob("**/src/test/resources/fixtures/**", false);

        assertThat(g.matches("src/test/resources/fixtures/T001/a/Before.java")).isTrue();
        assertThat(g.matches("warden-core/src/test/resources/fixtures/T001/a/Before.java")).isTrue();
        assertThat(g.matches("a/b/src/test/resources/fixtures/x")).isTrue();
        assertThat(g.matches("warden-core/src/test/resources/other/x")).isFalse();
        assertThat(g.matches("warden-core/src/test/java/FixturesTest.java")).isFalse();
        assertThat(g.literalPrefix()).isEmpty();
    }

    @Test
    void trailingDoubleStarMatchesEverythingBelow() {
        Glob g = new Glob(".claude/**", false);

        assertThat(g.matches(".claude/settings.json")).isTrue();
        assertThat(g.matches(".claude/hooks/x/y.sh")).isTrue();
        assertThat(g.matches("x/.claude/settings.json")).isFalse();
        assertThat(g.matches(".claudex/a")).isFalse();
        assertThat(g.literalPrefix()).isEqualTo(".claude");
    }

    @Test
    void singleStarAndQuestionMarkStayInOneSegment() {
        Glob g = new Glob("docs/*.md", false);

        assertThat(g.matches("docs/ROADMAP.md")).isTrue();
        assertThat(g.matches("docs/sub/ROADMAP.md")).isFalse();
        assertThat(new Glob("a?c", false).matches("abc")).isTrue();
        assertThat(new Glob("a?c", false).matches("a/c")).isFalse();
    }

    @Test
    void regexMetaCharactersAreLiteral() {
        Glob g = new Glob("warden.yaml", false);

        assertThat(g.matches("warden.yaml")).isTrue();
        assertThat(g.matches("wardenXyaml")).isFalse();
        assertThat(new Glob("a+(b)/c", false).matches("a+(b)/c")).isTrue();
    }

    @Test
    void caseInsensitiveMode() {
        assertThat(new Glob(".claude/**", true).matches(".CLAUDE/Settings.json")).isTrue();
        assertThat(new Glob(".claude/**", false).matches(".CLAUDE/Settings.json")).isFalse();
    }

    @Test
    void backslashesAndLeadingDotSlashAreNormalized() {
        Glob g = new Glob(".\\docs\\*.md", false);

        assertThat(g.matches("docs/a.md")).isTrue();
        assertThat(g.toString()).isEqualTo("docs/*.md");
    }

    @Test
    void emptyGlobRejected() {
        assertThatThrownBy(() -> new Glob("  ", false)).isInstanceOf(IllegalArgumentException.class);
    }
}
