package io.github.itsshahvez.warden.runner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class SurefireXmlParserTest {

    @Test
    void readsErrorsWithClassMethodTypeMessageAndTrace() throws Exception {
        List<TestFailure> failures = SurefireXmlParser.parse(Samples.path(Samples.ORDER_IT));

        assertThat(failures).extracting(TestFailure::symbol)
                .containsExactly("OrderServiceIT#placesOrder", "OrderServiceIT#cancelsOrder");
        TestFailure first = failures.get(0);
        assertThat(first.className()).isEqualTo("com.example.orders.OrderServiceIT");
        assertThat(first.kind()).isEqualTo(TestFailure.Kind.ERROR);
        assertThat(first.type()).isEqualTo("java.lang.IllegalStateException");
        assertThat(first.message()).startsWith("Failed to load ApplicationContext");
        assertThat(first.stackTrace())
                .contains("Caused by: org.postgresql.util.PSQLException")
                .contains("JdbcConnectionFactory.<init>");
    }

    @Test
    void sampleIsARealisticDeepTrace() throws Exception {
        String trace = SurefireXmlParser.parse(Samples.path(Samples.ORDER_IT)).get(0).stackTrace();

        assertThat(trace.lines().filter(l -> l.strip().startsWith("at ")).count()).isGreaterThanOrEqualTo(80);
        assertThat(trace.lines().filter(l -> l.startsWith("Caused by:")).count()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void failuresAndErrorsCountSkippedAndFlakyDoNot() throws Exception {
        List<TestFailure> price = SurefireXmlParser.parse(Samples.path(Samples.PRICE));

        assertThat(price).extracting(TestFailure::method, TestFailure::kind).containsExactly(
                org.assertj.core.groups.Tuple.tuple("appliesTenPercentDiscount", TestFailure.Kind.FAILURE),
                org.assertj.core.groups.Tuple.tuple("roundsHalfUp", TestFailure.Kind.ERROR));
        assertThat(SurefireXmlParser.parse(Samples.path(Samples.ORDER_IT)))
                .extracting(TestFailure::method).doesNotContain("listsOrders"); // flakyFailure only
    }

    @Test
    void doctypeIsRejected() {
        String xxe = """
                <?xml version="1.0"?>
                <!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
                <testsuite><testcase classname="A" name="b"><failure>&e;</failure></testcase></testsuite>
                """;
        assertThatThrownBy(() -> SurefireXmlParser.parse(new ByteArrayInputStream(xxe.getBytes(StandardCharsets.UTF_8)), "x.xml"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void malformedXmlIsIllegalArgument() {
        assertThatThrownBy(() -> SurefireXmlParser.parse(new ByteArrayInputStream("<testsuite><testcase".getBytes(StandardCharsets.UTF_8)), "bad.xml"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bad.xml");
    }
}
