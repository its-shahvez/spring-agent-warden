package io.github.itsshahvez.warden.analyzer.test;

import static io.github.itsshahvez.warden.analyzer.test.AssertionStrength.STRONG;
import static io.github.itsshahvez.warden.analyzer.test.AssertionStrength.WEAK;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.body.MethodDeclaration;
import io.github.itsshahvez.warden.analyzer.test.AssertionExtractor.Assertion;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AssertionExtractorTest {

    @BeforeAll
    static void java21() {
        StaticJavaParser.getParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            assertEquals(118, order.total());                       | STRONG
            Assertions.assertEquals(118, order.total());            | STRONG
            assertEquals("msg", 118, order.total());                | STRONG
            assertNotEquals(0, x);                                  | STRONG
            assertSame(a, b);                                       | STRONG
            assertArrayEquals(a, b);                                | STRONG
            assertNull(x);                                          | STRONG
            assertThrows(IllegalStateException.class, () -> s.run()); | STRONG
            fail("should not get here");                            | STRONG
            assertNotNull(order.total());                           | WEAK
            assertDoesNotThrow(() -> s.run());                      | WEAK
            assertTrue(service.refund("123"));                      | STRONG
            assertTrue(x == 5);                                     | STRONG
            assertTrue(list.isEmpty());                             | STRONG
            assertTrue(true);                                       | WEAK
            assertFalse(false);                                     | WEAK
            assertTrue(x != null);                                  | WEAK
            assertTrue(null != x);                                  | WEAK
            assertTrue(x > 0);                                      | WEAK
            assertTrue(x >= 0);                                     | WEAK
            assertTrue(0 < x);                                      | WEAK
            assertTrue(x > 0L);                                     | WEAK
            assertTrue(x > 5);                                      | STRONG
            assertTrue(!list.isEmpty());                            | WEAK
            assertTrue(!(x == null));                               | WEAK
            assertTrue(!(x <= 0));                                  | WEAK
            assertFalse(x == null);                                 | WEAK
            assertFalse(list.isEmpty());                            | WEAK
            assertFalse(x <= 0);                                    | WEAK
            assertFalse(x != 5);                                    | STRONG
            assertTrue("msg", x != null);                           | WEAK
            assertTrue(x != null, "msg");                           | WEAK
            assertTrue(opt.isPresent());                            | WEAK
            assertThat(order.total()).isEqualTo(118);               | STRONG
            assertThat(order.total()).as("total").isEqualTo(118);   | STRONG
            assertThat(list).hasSize(3);                            | STRONG
            assertThat(list).isNotNull().isNotEmpty();              | WEAK
            assertThat(list).isNotNull().hasSize(2);                | STRONG
            assertThat(x).isNotNull();                              | WEAK
            assertThat(x).isPositive();                             | WEAK
            assertThat(true).isTrue();                              | WEAK
            assertThat(ok).isTrue();                                | STRONG
            assertThat(x != null).isTrue();                         | WEAK
            assertThat(list.isEmpty()).isFalse();                   | WEAK
            softly.assertThat(x).isEqualTo(1);                      | STRONG
            assertThat(x);                                          | NONE
            assertThatThrownBy(() -> s.run());                      | STRONG
            assertThatIllegalArgumentException().isThrownBy(() -> s.run()); | STRONG
            assertThatCode(() -> s.run()).doesNotThrowAnyException(); | WEAK
            assertThat(x, is(5));                                   | STRONG
            assertThat(x, equalTo(5));                              | STRONG
            assertThat("reason", x, equalTo(5));                    | STRONG
            assertThat(x, notNullValue());                          | WEAK
            assertThat(x, is(notNullValue()));                      | WEAK
            assertThat(x, not(nullValue()));                        | WEAK
            assertThat(list, not(empty()));                         | WEAK
            assertThat(x, greaterThan(0));                          | WEAK
            assertThat(x, greaterThan(3));                          | STRONG
            assertThat("reason", x != null);                        | WEAK
            verify(repo).save(user);                                | STRONG
            verify(repo, times(2)).save(eq(user));                  | STRONG
            Mockito.verify(repo).save(user);                        | STRONG
            verify(repo).save(any());                               | WEAK
            verify(repo).save(any(User.class));                     | WEAK
            verify(repo).flush();                                   | WEAK
            verifyNoMoreInteractions(repo);                         | STRONG
            """)
    void classifiesSingleStatement(String statement, AssertionStrength expected) {
        assertThat(strengths(statement)).containsExactly(expected);
    }

    @Test
    void nonAssertionsAreIgnored() {
        assertThat(strengths("service.save(x); list.add(1); order.assertValid(); x.verify();")).isEmpty();
    }

    @Test
    void assertjChainCountsOnce() {
        assertThat(strengths("assertThat(list).hasSize(2).contains(1).doesNotContain(3);")).containsExactly(STRONG);
    }

    @Test
    void junitAndAssertjEqualityAreEquivalent() {
        assertThat(strengths("assertEquals(118, order.total());"))
                .isEqualTo(strengths("assertThat(order.total()).isEqualTo(118);"));
    }

    @Test
    void assertionsInsideAssertAllLambdasCount() {
        assertThat(strengths("assertAll(() -> assertEquals(1, a), () -> assertNotNull(b));"))
                .containsExactly(STRONG, WEAK);
    }

    @Test
    void privateHelperIsInlinedOneLevel() {
        MethodDeclaration test = method("""
                class T {
                    @Test void t() { int x = run(); check(x); assertNotNull(x); }
                    private void check(int x) { assertEquals(5, x); deeper(x); }
                    private void deeper(int x) { assertEquals(6, x); }
                    private int run() { return 5; }
                }
                """);

        // own WEAK + check()'s STRONG; deeper() is two levels away and not inlined
        assertThat(AssertionExtractor.extractWithHelpers(test)).extracting(Assertion::strength)
                .containsExactlyInAnyOrder(WEAK, STRONG);
    }

    @Test
    void nonPrivateOrForeignHelpersAreNotInlined() {
        MethodDeclaration test = method("""
                class T {
                    @Test void t() { check(1); other.check(1); }
                    void check(int x) { assertEquals(5, x); }
                }
                """);

        assertThat(AssertionExtractor.extractWithHelpers(test)).isEmpty();
    }

    @Test
    void helperOverloadPickedByArgumentCount() {
        MethodDeclaration test = method("""
                class T {
                    @Test void t() { check(1, 2); }
                    private void check(int x) { assertNotNull(x); }
                    private void check(int x, int y) { assertEquals(x, y); }
                }
                """);

        assertThat(AssertionExtractor.extractWithHelpers(test)).extracting(Assertion::strength).containsExactly(STRONG);
    }

    @Test
    void junit4ExpectedExceptionCountsAsStrong() {
        MethodDeclaration test = method("""
                class T {
                    @Test(expected = IllegalStateException.class) void t() { s.run(); }
                }
                """);

        assertThat(AssertionExtractor.extractWithHelpers(test)).extracting(Assertion::strength).containsExactly(STRONG);
    }

    private static List<AssertionStrength> strengths(String statements) {
        MethodDeclaration m = method("class T { @Test void t() { " + statements + " } }");
        return AssertionExtractor.extract(m.getBody().orElseThrow()).stream().map(Assertion::strength).toList();
    }

    private static MethodDeclaration method(String source) {
        return StaticJavaParser.parse(source).findAll(MethodDeclaration.class).stream()
                .filter(AssertionExtractor::isTest)
                .findFirst()
                .orElseThrow();
    }
}
