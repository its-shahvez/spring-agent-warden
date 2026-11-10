package io.github.itsshahvez.warden.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ModelTest {

    @Test
    void filePairInvariants() {
        assertThat(new FilePair("A.java", null, ChangeType.ADDED, null, "a")).isNotNull();
        assertThat(new FilePair("A.java", null, ChangeType.DELETED, "a", null)).isNotNull();
        assertThat(new FilePair("B.java", "A.java", ChangeType.RENAMED, "a", "a")).isNotNull();

        assertThatThrownBy(() -> new FilePair("A.java", null, ChangeType.ADDED, "a", "a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilePair("A.java", null, ChangeType.MODIFIED, "a", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilePair("A.java", null, ChangeType.RENAMED, "a", "a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilePair("A.java", "Z.java", ChangeType.MODIFIED, "a", "b"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void changeSetCopiesList() {
        List<FilePair> files = new ArrayList<>();
        ChangeSet cs = new ChangeSet("sha", files);
        files.add(new FilePair("A.java", null, ChangeType.ADDED, null, "a"));

        assertThat(cs.files()).isEmpty();
    }

    @Test
    void verdictBlockingOnlyWithBlockFinding() {
        Finding warn = new Finding("S006", Severity.WARN, "A.java", 3, "A.create", "removed @Valid", null);
        Finding block = new Finding("T001", Severity.BLOCK, "ATest.java", 0, "ATest.works", "test deleted", "restore it");

        assertThat(Verdict.clean().hasBlocking()).isFalse();
        assertThat(new Verdict(List.of(warn)).hasBlocking()).isFalse();
        assertThat(new Verdict(List.of(warn, block)).hasBlocking()).isTrue();
        assertThat(block.hasLine()).isFalse();
        assertThat(warn.hasLine()).isTrue();
    }

    @Test
    void hookInputParsesAndIgnoresUnknownFields() {
        HookInput in = parse("{\"session_id\":\"abc\",\"cwd\":\"/repo\",\"hook_event_name\":\"SessionStart\",\"source\":\"startup\"}");

        assertThat(in).isEqualTo(new HookInput("abc", "/repo"));
    }

    @Test
    void hookInputCwdOptional() {
        assertThat(parse("{\"session_id\":\"abc\"}").cwd()).isNull();
    }

    @Test
    void hookInputRejectsBadInput() {
        assertThatThrownBy(() -> parse("{\"cwd\":\"/repo\"}")).hasMessageContaining("session_id");
        assertThatThrownBy(() -> parse("{\"session_id\":\"\"}")).hasMessageContaining("session_id");
        assertThatThrownBy(() -> parse("{nope")).hasMessageContaining("not valid JSON");
        assertThatThrownBy(() -> parse("")).hasMessageContaining("JSON object");
        assertThatThrownBy(() -> parse("[1]")).hasMessageContaining("JSON object");
    }

    private static HookInput parse(String json) {
        return HookInput.parse(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
}
