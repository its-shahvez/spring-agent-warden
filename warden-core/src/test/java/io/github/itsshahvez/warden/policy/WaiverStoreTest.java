package io.github.itsshahvez.warden.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WaiverStoreTest {

    @TempDir
    Path root;

    @Test
    void missingFileHasNoWaivers() {
        assertThat(WaiverStore.load(root)).isEmpty();
    }

    @Test
    void handWrittenFileIsParsed() throws Exception {
        Files.writeString(root.resolve("warden-waivers.yaml"), """
                # approved in review
                waivers:
                  - rule: T001
                    symbol: LastPassStoreTest.recordsPerSessionAndClears
                    reason: replaced by TestResultCacheTest
                    approvedBy: shahvez
                    expires: 2026-12-31
                  - rule: S006
                    symbol: OrderService.place
                    reason: "tx handled upstream"
                    approvedBy: lead
                    contentHash: abc123
                """);

        List<Waiver> w = WaiverStore.load(root);

        assertThat(w).containsExactly(
                new Waiver("T001", "LastPassStoreTest.recordsPerSessionAndClears", "replaced by TestResultCacheTest",
                        "shahvez", LocalDate.of(2026, 12, 31), null),
                new Waiver("S006", "OrderService.place", "tx handled upstream", "lead", null, "abc123"));
    }

    @Test
    void upsertReplacesSameRuleAndSymbolAndRoundTrips() throws Exception {
        Waiver a = new Waiver("T001", "A.x", "first", "me", null, "h1");
        Waiver b = new Waiver("T003", "A.y", "other", "me", LocalDate.of(2027, 1, 2), "h2");
        WaiverStore.upsert(root, a);
        WaiverStore.upsert(root, b);
        Waiver a2 = new Waiver("T001", "A.x", "second: with colon", "you", null, "h3");

        WaiverStore.upsert(root, a2);

        assertThat(WaiverStore.load(root)).containsExactly(b, a2);
    }

    @Test
    void invalidFilesAreRejected() {
        assertThatThrownBy(() -> WaiverStore.parse("waivers:\n  - rule: T001\n    symbol: X\n    reason: r\n", "f"))
                .isInstanceOf(PolicyException.class).hasMessageContaining("waivers[0].approvedBy is required");
        assertThatThrownBy(() -> WaiverStore.parse(
                "waivers:\n  - {rule: T001, symbol: X, reason: r, approvedBy: b, expires: soon}", "f"))
                .isInstanceOf(PolicyException.class).hasMessageContaining("not a YYYY-MM-DD date");
        assertThatThrownBy(() -> WaiverStore.parse(
                "waivers:\n  - {rule: bad, symbol: X, reason: r, approvedBy: b}", "f"))
                .isInstanceOf(PolicyException.class).hasMessageContaining("must look like T001");
        assertThatThrownBy(() -> WaiverStore.parse(
                "waivers:\n  - {rule: T001, symbol: X, reason: r, approvedBy: b, file: Y}", "f"))
                .isInstanceOf(PolicyException.class);
        assertThatThrownBy(() -> WaiverStore.parse("waivers: [", "f")).isInstanceOf(PolicyException.class);
    }
}
