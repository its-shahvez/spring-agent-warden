package io.github.itsshahvez.warden.loop;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import java.util.List;
import org.junit.jupiter.api.Test;

class FingerprintTest {

    private static Finding f(String rule, Severity sev, String file, int line, String symbol, String msg) {
        return new Finding(rule, sev, file, line, symbol, msg, null);
    }

    @Test
    void independentOfOrderLinesAndMessages() {
        Finding a = f("T001", Severity.BLOCK, "A.java", 10, "ATest.one", "deleted");
        Finding b = f("T002", Severity.BLOCK, "B.java", 20, "BTest.two", "disabled");
        Finding aMoved = f("T001", Severity.BLOCK, "A.java", 99, "ATest.one", "other text");

        assertThat(Fingerprint.of(List.of(a, b))).isEqualTo(Fingerprint.of(List.of(b, aMoved)));
        assertThat(Fingerprint.of(List.of(a, a, b))).isEqualTo(Fingerprint.of(List.of(a, b)));
    }

    @Test
    void sensitiveToRuleAndSymbol() {
        Finding a = f("T001", Severity.BLOCK, "A.java", 10, "ATest.one", "m");

        assertThat(Fingerprint.of(List.of(a)))
                .isNotEqualTo(Fingerprint.of(List.of(f("T002", Severity.BLOCK, "A.java", 10, "ATest.one", "m"))))
                .isNotEqualTo(Fingerprint.of(List.of(f("T001", Severity.BLOCK, "A.java", 10, "ATest.two", "m"))));
    }

    @Test
    void warningsDoNotAffectIt() {
        Finding a = f("T001", Severity.BLOCK, "A.java", 10, "ATest.one", "m");
        Finding w = f("T000", Severity.WARN, "C.java", 1, "C.java", "unparsable");

        assertThat(Fingerprint.of(List.of(a, w))).isEqualTo(Fingerprint.of(List.of(a))).hasSize(16);
    }

    @Test
    void testFailuresCountAsTestClassHashMethod() {
        Finding t1 = f("TEST", Severity.BLOCK, "src/test/java/OrderServiceIT.java", 0, "OrderServiceIT#placesOrder", "ISE");
        Finding t1OtherMessage = f("TEST", Severity.BLOCK, "src/test/java/OrderServiceIT.java", 0, "OrderServiceIT#placesOrder", "NPE");
        Finding t2 = f("TEST", Severity.BLOCK, "src/test/java/OrderServiceIT.java", 0, "OrderServiceIT#cancelsOrder", "ISE");
        Finding stat = f("T001", Severity.BLOCK, "A.java", 10, "ATest.one", "m");

        assertThat(Fingerprint.of(List.of(t1))).isEqualTo(Fingerprint.of(List.of(t1OtherMessage)));
        assertThat(Fingerprint.of(List.of(t1))).isNotEqualTo(Fingerprint.of(List.of(t2)));
        assertThat(Fingerprint.of(List.of(t1, stat))).isNotEqualTo(Fingerprint.of(List.of(stat)));
    }
}
