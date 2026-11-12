package io.github.itsshahvez.warden.compress;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.runner.Samples;
import io.github.itsshahvez.warden.runner.SurefireXmlParser;
import io.github.itsshahvez.warden.runner.TestFailure;
import java.util.List;
import org.junit.jupiter.api.Test;

class StackCompressorTest {

    @Test
    void keepsAppFramesAndRootCauseStripsFrameworkFrames() throws Exception {
        String raw = SurefireXmlParser.parse(Samples.path(Samples.ORDER_IT)).get(0).stackTrace();

        StackCompressor.Compressed c = StackCompressor.compress(raw);

        assertThat(c.text())
                .startsWith("java.lang.IllegalStateException: Failed to load ApplicationContext")
                .contains("Caused by: org.postgresql.util.PSQLException: FATAL: password authentication failed")
                .contains("com.example.orders.config.DatabaseConfig.dataSource(DatabaseConfig.java:31)")
                .contains("framework frames stripped")
                .doesNotContain("org.springframework.beans.factory.support")
                .doesNotContain("org.junit.platform")
                .doesNotContain("org.apache.maven.surefire")
                .doesNotContain("jdk.internal.reflect")
                .doesNotContain("java.lang.reflect.Method.invoke")
                .doesNotContain("... 72 more");
        assertThat(c.strippedFrames()).isGreaterThan(80);
        assertThat(c.exceptionType()).isEqualTo("java.lang.IllegalStateException");
        assertThat(c.rootCause()).startsWith("org.postgresql.util.PSQLException");
    }

    @Test
    void intermediateCausesCollapseToTheirHeaderLine() throws Exception {
        String raw = SurefireXmlParser.parse(Samples.path(Samples.ORDER_IT)).get(0).stackTrace();

        String text = StackCompressor.compress(raw).text();

        assertThat(text).contains("Caused by: org.flywaydb.core.internal.exception.FlywaySqlException")
                .contains("frames of intermediate cause stripped")
                .doesNotContain("SQL State  : 28P01") // multi-line message of a middle cause: header line only
                .doesNotContain("com.example.orders.config.DatabaseConfig.lambda$flywayInitializer$0");
    }

    @Test
    void simpleAssertionKeepsTestFrame() throws Exception {
        List<TestFailure> f = SurefireXmlParser.parse(Samples.path(Samples.PRICE));

        StackCompressor.Compressed c = StackCompressor.compress(f.get(0).stackTrace());

        assertThat(c.text()).contains("expected: <90.00> but was: <100.00>")
                .contains("at com.example.orders.PriceCalculatorTest.appliesTenPercentDiscount(PriceCalculatorTest.java:24)")
                .doesNotContain("AssertionFailureBuilder");
        assertThat(c.topAppFrame()).contains("PriceCalculatorTest.appliesTenPercentDiscount");
    }

    @Test
    void capsAppFramesPerSection() {
        StringBuilder sb = new StringBuilder("java.lang.RuntimeException: boom\n");
        for (int i = 0; i < 20; i++) {
            sb.append("\tat com.example.Deep.level").append(i).append("(Deep.java:").append(i + 1).append(")\n");
        }

        StackCompressor.Compressed c = StackCompressor.compress(sb.toString());

        assertThat(c.text().lines().filter(l -> l.contains("com.example.Deep"))).hasSize(StackCompressor.MAX_APP_FRAMES_PER_SECTION);
        assertThat(c.text()).contains("[... 12 more app frames stripped]");
        assertThat(c.strippedFrames()).isEqualTo(12);
    }

    @Test
    void moduleQualifiedFramesAreRecognized() {
        assertThat(StackCompressor.isNoise("at java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(X.java:1)")).isTrue();
        assertThat(StackCompressor.isNoise("at app//org.springframework.Foo.bar(Foo.java:1)")).isTrue();
        assertThat(StackCompressor.isNoise("at java.base/java.util.ArrayList.forEach(ArrayList.java:1)")).isTrue();
        assertThat(StackCompressor.isNoise("at java.base/java.util.HashMap.get(HashMap.java:1)")).isFalse();
        assertThat(StackCompressor.isNoise("at com.example.Foo.bar(Foo.java:1)")).isFalse();
        assertThat(StackCompressor.isNoise("... 42 more")).isTrue();
    }

    @Test
    void blankInput() {
        assertThat(StackCompressor.compress("  ").text()).isEmpty();
    }

    @Test
    void sameFailureInTwoTestsHasSameFingerprintKey() throws Exception {
        List<TestFailure> f = SurefireXmlParser.parse(Samples.path(Samples.ORDER_IT));
        StackCompressor.Compressed a = StackCompressor.compress(f.get(0).stackTrace());
        StackCompressor.Compressed b = StackCompressor.compress(f.get(1).stackTrace());
        StackCompressor.Compressed other = StackCompressor.compress(SurefireXmlParser.parse(Samples.path(Samples.PRICE)).get(0).stackTrace());

        assertThat(FailureFingerprint.key(a.rootCause(), a.topAppFrame()))
                .isEqualTo(FailureFingerprint.key(b.rootCause(), b.topAppFrame()))
                .isNotEqualTo(FailureFingerprint.key(other.rootCause(), other.topAppFrame()));
        assertThat(FailureFingerprint.ref("x")).matches("WARDEN-[0-9a-f]{8}");
    }
}
