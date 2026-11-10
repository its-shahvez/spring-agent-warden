package io.github.itsshahvez.warden.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class PathNormalizerTest {

    private final PathNormalizer win = new PathNormalizer("C:\\Projects\\x", true);
    private final PathNormalizer unix = new PathNormalizer("/home/dev/x", false);

    @Test
    void windowsAbsoluteBackslashPathBecomesRelative() {
        assertThat(win.toRelative("C:\\Projects\\x\\.claude\\settings.json")).contains(".claude/settings.json");
    }

    @Test
    void windowsIsCaseInsensitiveIncludingDriveLetter() {
        assertThat(win.toRelative("c:/PROJECTS/X/.CLAUDE/a")).contains(".CLAUDE/a");
    }

    @Test
    void caseSensitiveModeTreatsDifferentCaseAsOutside() {
        PathNormalizer cs = new PathNormalizer("C:/Projects/x", false);

        assertThat(cs.toRelative("c:/projects/x/.claude/a")).isEmpty();
        assertThat(cs.toRelative("C:/Projects/x/.claude/a")).contains(".claude/a");
    }

    @Test
    void dotDotAndDotAreCollapsed() {
        assertThat(win.toRelative("src/../.warden/state/attempts.json")).contains(".warden/state/attempts.json");
        assertThat(win.toRelative("./a/./b//c")).contains("a/b/c");
        assertThat(win.toRelative("C:\\Projects\\x\\sub\\..\\warden.yaml")).contains("warden.yaml");
        assertThat(unix.toRelative("/home/dev/x/a/../../x/.claude/k")).contains(".claude/k");
    }

    @Test
    void msysDrivePathOnWindows() {
        assertThat(win.toRelative("/c/Projects/x/.claude/settings.json")).contains(".claude/settings.json");
        assertThat(unix.toRelative("/c/Projects/x/.claude/settings.json")).isEmpty();
    }

    @Test
    void cwdItselfIsDot() {
        assertThat(win.toRelative(".")).contains(".");
        assertThat(win.toRelative("C:\\Projects\\x\\")).contains(".");
        assertThat(unix.toRelative("/home/dev/x")).contains(".");
    }

    @Test
    void outsideCwdIsEmpty() {
        assertThat(win.toRelative("C:\\Projects\\other\\.claude\\a")).isEmpty();
        assertThat(win.toRelative("D:\\Projects\\x\\.claude\\a")).isEmpty();
        assertThat(win.toRelative("..\\x2\\a")).isEmpty();
        assertThat(win.toRelative("C:\\Projects\\xy\\a")).isEmpty();
        assertThat(unix.toRelative("/tmp/a")).isEmpty();
        assertThat(unix.toRelative("/dev/null")).isEmpty();
        assertThat(unix.toRelative("../../../../../../etc/passwd")).isEmpty();
    }

    @Test
    void blankIsEmpty() {
        assertThat(win.toRelative("  ")).isEqualTo(Optional.empty());
        assertThat(win.toRelative(null)).isEmpty();
    }

    @Test
    void relativeCwdRejected() {
        assertThatThrownBy(() -> new PathNormalizer("rel/dir", false)).isInstanceOf(IllegalArgumentException.class);
    }
}
