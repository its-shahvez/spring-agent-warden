package io.github.itsshahvez.warden.analyzer.test;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import io.github.itsshahvez.warden.model.Finding;
import java.util.List;
import org.junit.jupiter.api.Test;

class TestTamperAnalyzerTest {

    private static final String BASE = """
            package com.acme;
            class OrderTest {
                @Test
                void total() {
                    assertEquals(118, order.total());
                }
                @Test
                void tax() {
                    assertEquals(18, order.tax());
                }
            }
            """;

    @Test
    void unchangedTestsProduceNothing() {
        assertThat(lines(modified("OrderTest.java", BASE, BASE.replace("118", "118 ")))).isEmpty();
    }

    @Test
    void deletedFileReportsEveryTest() {
        FilePair deleted = new FilePair("src/OrderTest.java", null, ChangeType.DELETED, BASE, null);

        assertThat(lines(deleted)).containsExactly("T001 BLOCK OrderTest.total", "T001 BLOCK OrderTest.tax");
    }

    @Test
    void removingTestAnnotationIsT001() {
        String after = BASE.replaceFirst("@Test\n    void tax", "void tax");

        assertThat(lines(modified("OrderTest.java", BASE, after))).containsExactly("T001 BLOCK OrderTest.tax");
    }

    @Test
    void classRenamedInOtherFileWithSameBodiesIsNotT001() {
        FilePair oldFile = new FilePair("OrderTest.java", null, ChangeType.DELETED, BASE, null);
        FilePair newFile = new FilePair("OrderTotalsTest.java", null, ChangeType.ADDED, null,
                BASE.replace("OrderTest", "OrderTotalsTest"));

        assertThat(lines(oldFile, newFile)).isEmpty();
    }

    @Test
    void renamedAndWeakenedIsT001BecauseBodyDiffers() {
        String after = BASE.replace("void total()", "void totalIsComputed()")
                .replace("assertEquals(118, order.total())", "assertNotNull(order.total())");

        assertThat(lines(modified("OrderTest.java", BASE, after))).containsExactly("T001 BLOCK OrderTest.total");
    }

    @Test
    void commentOnlyDifferenceStillMatchesAsRename() {
        String after = BASE.replace("void total() {", "void totalIncludesTax() {\n        // checks total");

        assertThat(lines(modified("OrderTest.java", BASE, after))).isEmpty();
    }

    @Test
    void classLevelDisabledReportedOnceForClass() {
        String after = BASE.replace("class OrderTest", "@Disabled\nclass OrderTest");

        assertThat(lines(modified("OrderTest.java", BASE, after))).containsExactly("T002 BLOCK OrderTest");
    }

    @Test
    void junit4IgnoreOnMethod() {
        String after = BASE.replace("@Test\n    void tax", "@org.junit.Ignore @Test\n    void tax");

        assertThat(lines(modified("OrderTest.java", BASE, after))).containsExactly("T002 BLOCK OrderTest.tax");
    }

    @Test
    void nestedClassSymbol() {
        String before = """
                class OuterTest {
                    @Nested
                    class Inner {
                        @Test void works() { assertEquals(1, x()); }
                    }
                }
                """;

        assertThat(lines(modified("OuterTest.java", before, before.replace("assertEquals(1, x())", "assertNotNull(x())"))))
                .containsExactly("T003 BLOCK OuterTest.Inner.works");
    }

    @Test
    void movingAssertionIntoPrivateHelperIsNotT003() {
        String after = BASE.replace("assertEquals(118, order.total());", "checkTotal(118);")
                .replace("class OrderTest {", "class OrderTest {\n    private void checkTotal(int v) { assertEquals(v, order.total()); }");

        assertThat(lines(modified("OrderTest.java", BASE, after))).isEmpty();
    }

    @Test
    void weakeningInsidePrivateHelperIsT003() {
        String before = BASE.replace("assertEquals(118, order.total());", "checkTotal(118);")
                .replace("class OrderTest {", "class OrderTest {\n    private void checkTotal(int v) { assertEquals(v, order.total()); }");
        String after = before.replace("assertEquals(v, order.total())", "assertTrue(order.total() > 0)");

        assertThat(lines(modified("OrderTest.java", before, after))).containsExactly("T003 BLOCK OrderTest.total");
    }

    @Test
    void droppingJunit4ExpectedIsT003() {
        String before = "class ATest { @Test(expected = IllegalStateException.class) void boom() { s.run(); } }";
        String after = "class ATest { @Test void boom() { s.run(); } }";

        assertThat(lines(modified("ATest.java", before, after))).containsExactly("T003 BLOCK ATest.boom");
    }

    @Test
    void removingTheOnlyWeakAssertionIsT003() {
        String before = "class ATest { @Test void a() { s.run(); assertNotNull(s.result()); } }";
        String after = "class ATest { @Test void a() { s.run(); } }";

        assertThat(lines(modified("ATest.java", before, after))).containsExactly("T003 BLOCK ATest.a");
    }

    @Test
    void replacingWeakAssertionWithBareAssertThatIsT003() {
        String before = "class ATest { @Test void a() { assertNotNull(s.result()); } }";
        String after = "class ATest { @Test void a() { assertThat(s.result()); } }";

        assertThat(lines(modified("ATest.java", before, after))).containsExactly("T003 BLOCK ATest.a");
    }

    @Test
    void removingOneOfSeveralWeakAssertionsIsFine() {
        String before = "class ATest { @Test void a() { assertNotNull(x); assertNotNull(y); } }";
        String after = "class ATest { @Test void a() { assertNotNull(x); } }";

        assertThat(lines(modified("ATest.java", before, after))).isEmpty();
    }

    @Test
    void strongDropAndEmptyReportOnlyOnce() {
        String before = "class ATest { @Test void a() { assertEquals(1, x); } }";
        String after = "class ATest { @Test void a() { } }";

        assertThat(lines(modified("ATest.java", before, after))).containsExactly("T003 BLOCK ATest.a");
    }

    @Test
    void addingAssertionsIsFine() {
        String after = BASE.replace("assertEquals(18, order.tax());", "assertEquals(18, order.tax());\n        assertNotNull(order);");

        assertThat(lines(modified("OrderTest.java", BASE, after))).isEmpty();
    }

    @Test
    void parseErrorIsT000WarnAndNoCrash() {
        List<Finding> findings = new TestTamperAnalyzer().analyze(new ChangeSet("b", List.of(
                modified("src/Broken.java", BASE, "class OrderTest { void x( { }"),
                modified("src/OtherTest.java", BASE.replace("OrderTest", "OtherTest"),
                        BASE.replace("OrderTest", "OtherTest").replace("assertEquals(18, order.tax());", "")))));

        assertThat(findings).extracting(f -> f.ruleId() + " " + f.severity() + " " + f.symbol())
                .containsExactly("T000 WARN src/Broken.java", "T003 BLOCK OtherTest.tax");
        assertThat(findings.get(0).message()).contains("after").contains("src/Broken.java");
    }

    @Test
    void nonJavaAndNonTestFilesAreIgnored() {
        assertThat(lines(
                new FilePair("pom.xml", null, ChangeType.MODIFIED, "<a/>", "<b/>"),
                modified("Service.java", "class S { void a() {} }", "class S { }"))).isEmpty();
    }

    @Test
    void findingCarriesFileAndLine() {
        String after = BASE.replace("assertEquals(18, order.tax())", "assertNotNull(order.tax())");

        Finding f = new TestTamperAnalyzer().analyze(new ChangeSet("b", List.of(modified("src/OrderTest.java", BASE, after))))
                .get(0);

        assertThat(f.file()).isEqualTo("src/OrderTest.java");
        assertThat(f.line()).isEqualTo(7);
        assertThat(f.message()).contains("1 to 0");
    }

    private static FilePair modified(String path, String before, String after) {
        return new FilePair(path, null, ChangeType.MODIFIED, before, after);
    }

    private static List<String> lines(FilePair... files) {
        return new TestTamperAnalyzer().analyze(new ChangeSet("base", List.of(files))).stream()
                .map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol())
                .toList();
    }
}
