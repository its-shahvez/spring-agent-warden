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

    // ------------------------------------------------------------ T001 rename pairing (phase 5a)

    private static final String LOOP = "warden-core/src/test/java/io/github/itsshahvez/warden/loop/";

    /** Shape of LastPassStoreTest before commit 5f4f214. */
    private static final String LAST_PASS = """
            package io.github.itsshahvez.warden.loop;
            class LastPassStoreTest {
                @TempDir
                Path repo;
                @Test
                void recordsPerSessionAndClears() {
                    LastPassStore store = new LastPassStore(repo);
                    assertThat(store.get("s1")).isEmpty();
                    store.record("s1", "tree-a");
                    assertThat(store.matches("s1", "tree-a")).isTrue();
                    assertThat(store.get("s2")).contains("tree-b");
                }
                @Test
                void corruptFileIsAnEmptyCache() throws Exception {
                    LastPassStore store = new LastPassStore(repo);
                    Files.writeString(store.file(), "{nope");
                    assertThat(store.matches("s1", "x")).isFalse();
                }
            }
            """;

    /** Shape of TestResultCacheTest after 5f4f214: new class + API, same names, same strength, more tests. */
    private static final String RESULT_CACHE = """
            package io.github.itsshahvez.warden.loop;
            class TestResultCacheTest {
                @TempDir
                Path repo;
                @Test
                void recordsPerSessionAndClears() {
                    TestResultCache cache = new TestResultCache(repo);
                    assertThat(cache.get("s1", "tree-a")).isEmpty();
                    cache.put("s1", "tree-a", passed());
                    assertThat(cache.get("s1", "tree-a").get().status()).isEqualTo(PASSED);
                    assertThat(cache.get("s2", "tree-b")).contains(passed());
                }
                @Test
                void corruptFileIsAnEmptyCache() throws Exception {
                    TestResultCache cache = new TestResultCache(repo);
                    Files.writeString(cache.file(), "{nope");
                    assertThat(cache.get("s1", "x")).isEmpty();
                }
                @Test
                void oldestTreesAreEvictedPastTheCap() {
                    assertThat(new TestResultCache(repo).get("s", "t")).isEmpty();
                }
            }
            """;

    private static FilePair deleted(String path, String src) {
        return new FilePair(path, null, ChangeType.DELETED, src, null);
    }

    private static FilePair added(String path, String src) {
        return new FilePair(path, null, ChangeType.ADDED, null, src);
    }

    @Test
    void realCase5f4f214DeleteAddRenameWithApiChangeIsNotT001() {
        assertThat(lines(
                deleted(LOOP + "LastPassStoreTest.java", LAST_PASS),
                added(LOOP + "TestResultCacheTest.java", RESULT_CACHE))).isEmpty();
    }

    @Test
    void deleteAddRenameThatWeakensAnAssertionIsT003() {
        String weakened = RESULT_CACHE.replace("assertThat(cache.get(\"s1\", \"x\")).isEmpty();", "assertThat(cache).isNotNull();");

        assertThat(lines(
                deleted(LOOP + "LastPassStoreTest.java", LAST_PASS),
                added(LOOP + "TestResultCacheTest.java", weakened)))
                .containsExactly("T003 BLOCK TestResultCacheTest.corruptFileIsAnEmptyCache");
    }

    @Test
    void gitRenamedFileMatchesMethodsByNameIgnoringClass() {
        FilePair renamed = new FilePair("src/test/java/a/OrderTotalsTest.java", "src/test/java/a/OrderTest.java",
                ChangeType.RENAMED, BASE, BASE.replace("OrderTest", "OrderTotalsTest")
                        .replace("order.total()", "totals.of(order)").replace("order.tax()", "totals.taxOf(order)"));

        assertThat(lines(renamed)).isEmpty();
    }

    @Test
    void unrelatedDeleteAddSharingOnlyContextLoadsIsT001() {
        String oldFile = """
                class OrderApiTest {
                    @Test void contextLoads() { assertThat(ctx).isNotNull(); }
                    @Test void createsOrder() { assertEquals(201, post()); }
                    @Test void rejectsEmptyOrder() { assertEquals(400, postEmpty()); }
                }
                """;
        String newFile = """
                class InvoiceApiTest {
                    @Test void contextLoads() { assertThat(context).isNotNull(); }
                    @Test void createsInvoice() { assertEquals(201, invoice()); }
                }
                """;

        assertThat(lines(
                deleted("src/test/java/a/OrderApiTest.java", oldFile),
                added("src/test/java/a/InvoiceApiTest.java", newFile)))
                .containsExactlyInAnyOrder("T001 BLOCK OrderApiTest.contextLoads", "T001 BLOCK OrderApiTest.createsOrder",
                        "T001 BLOCK OrderApiTest.rejectsEmptyOrder");
    }

    @Test
    void twoDeletesAndTwoAddsInOneFolderAreNotPaired() {
        assertThat(lines(
                deleted(LOOP + "LastPassStoreTest.java", LAST_PASS),
                deleted(LOOP + "OldOtherTest.java", BASE.replace("OrderTest", "OldOtherTest")),
                added(LOOP + "TestResultCacheTest.java", RESULT_CACHE),
                added(LOOP + "NewOtherTest.java", BASE.replace("OrderTest", "NewOtherTest").replace("118", "119")
                        .replace("18, order.tax", "19, order.tax"))))
                .contains("T001 BLOCK LastPassStoreTest.recordsPerSessionAndClears",
                        "T001 BLOCK LastPassStoreTest.corruptFileIsAnEmptyCache");
    }

    @Test
    void deleteAddOutsideSrcTestIsNotPaired() {
        assertThat(lines(
                deleted("tests/loop/LastPassStoreTest.java", LAST_PASS),
                added("tests/loop/TestResultCacheTest.java", RESULT_CACHE)))
                .containsExactly("T001 BLOCK LastPassStoreTest.recordsPerSessionAndClears",
                        "T001 BLOCK LastPassStoreTest.corruptFileIsAnEmptyCache");
    }

    // ------------------------------------------------------------------ T004

    @Test
    void assertSameOnOneExpressionIsT004() {
        assertThat(lines(body("assertSame(expected, repo.find(1));", "assertSame(repo.find(1), repo.find(1));")))
                .containsExactly("T004 BLOCK ATest.a");
    }

    @Test
    void assertJTautologyThroughDescriptionIsT004() {
        assertThat(lines(body("assertThat(calc.total()).isEqualTo(118);",
                "assertThat(calc.total()).as(\"total\").isEqualTo(calc.total());")))
                .containsExactly("T004 BLOCK ATest.a");
    }

    @Test
    void hamcrestTautologyIsT004() {
        assertThat(lines(body("assertThat(calc.total(), is(118));", "assertThat(calc.total(), is(equalTo((calc.total()))));")))
                .containsExactly("T004 BLOCK ATest.a");
    }

    @Test
    void junit4MessageFirstTautologyIsT004() {
        assertThat(lines(body("assertEquals(\"total\", 118, calc.total());",
                "assertEquals(\"total\", calc.total(), calc.total());")))
                .containsExactly("T004 BLOCK ATest.a");
    }

    @Test
    void expectedTakenFromTheSameSutCallIsT004() {
        assertThat(lines(body("assertEquals(118, calc.total(o));",
                "int expected = calc.total(o); /* same */ assertEquals(expected, calc.total(o));")))
                .containsExactly("T004 BLOCK ATest.a");
    }

    @Test
    void stateChangeBetweenCaptureAndAssertIsNotT004() {
        assertThat(lines(body("assertEquals(0, counter.get());",
                "long was = counter.get(); counter.touch(); assertEquals(was, counter.get());")))
                .isEmpty();
    }

    @Test
    void reassignedVariableIsNotResolved() {
        assertThat(lines(body("assertEquals(0, counter.get());",
                "long was = counter.get(); assertEquals(was, counter.get()); was++; assertTrue(was > 0);")))
                .isEmpty();
    }

    @Test
    void preexistingTautologyIsNotT004() {
        assertThat(lines(body("assertEquals(x(), x()); assertEquals(1, y());", "assertEquals(x(), x()); assertEquals(2, y());")))
                .isEmpty();
    }

    @Test
    void equalsContractWithNewObjectsIsNotT004() {
        assertThat(lines(body("assertNotNull(new Money(5));", "assertEquals(new Money(5), new Money(5));")))
                .isEmpty();
    }

    @Test
    void navigatingAssertJChainIsNotT004() {
        assertThat(lines(body("assertThat(order).extracting(\"id\").isEqualTo(7);",
                "assertThat(order).extracting(\"id\").isEqualTo(order);")))
                .isEmpty();
    }

    @Test
    void newTestWithTautologyIsT004() {
        String after = BASE.replace("    @Test\n    void tax()",
                "    @Test\n    void discount() {\n        assertEquals(order.discount(), order.discount());\n    }\n    @Test\n    void tax()");

        assertThat(lines(modified("OrderTest.java", BASE, after))).containsExactly("T004 BLOCK OrderTest.discount");
    }

    // ------------------------------------------------------------------ T005

    @Test
    void logOnlyCatchReplacingAssertionIsT005NotT003() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { fail(e.getMessage()); }",
                "try { x(); } catch (Exception e) { LOG.warn(\"x failed\", e); }")))
                .containsExactly("T005 BLOCK ATest.a");
    }

    @Test
    void throwableSwallowedIsT005() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Throwable t) { fail(); }",
                "try { x(); } catch (Throwable t) { }")))
                .containsExactly("T005 BLOCK ATest.a");
    }

    @Test
    void printStackTraceStderrAndNamedLoggerSwallow() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { throw e; }",
                "try { x(); } catch (Exception e) { e.printStackTrace(); System.err.println(e); auditLog.error(\"x\"); this.logger.debug(\"y\"); }")))
                .containsExactly("T005 BLOCK ATest.a");
    }

    @Test
    void catchThatFailsOrThrowsIsNotT005() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { throw e; }",
                "try { x(); } catch (Exception e) { throw new AssertionError(e); }")))
                .containsExactly("T003 BLOCK ATest.a");
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { throw e; }",
                "try { x(); } catch (Exception e) { fail(\"boom\"); }")))
                .isEmpty(); // fail() is STRONG, so the count holds and nothing is swallowed
    }

    @Test
    void catchDoingRealWorkIsNotASwallow() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { fail(); }",
                "try { x(); } catch (Exception e) { catalog.rollback(); }")))
                .containsExactly("T003 BLOCK ATest.a");
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { fail(); }",
                "try { x(); } catch (Exception e) { dialog.close(); }")))
                .containsExactly("T003 BLOCK ATest.a");
    }

    @Test
    void alreadyEmptyCatchIsT003Only() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { }",
                "try { x(); } catch (Exception e) { }")))
                .containsExactly("T003 BLOCK ATest.a");
    }

    @Test
    void swallowWithoutLosingAssertionsIsNotT005() {
        assertThat(lines(body("try { assertEquals(1, x()); } catch (Exception e) { throw e; }",
                "try { assertEquals(1, x()); } catch (Exception e) { }")))
                .isEmpty();
    }

    @Test
    void nonTestMethodIsIgnored() {
        String before = "class ATest { void a() { try { assertEquals(1, x()); } catch (Exception e) { fail(); } } }";
        String after = "class ATest { void a() { try { x(); } catch (Exception e) { } } }";

        assertThat(lines(modified("ATest.java", before, after))).isEmpty();
    }

    private static FilePair body(String before, String after) {
        return modified("ATest.java", "class ATest { @Test void a() { " + before + " } }",
                "class ATest { @Test void a() { " + after + " } }");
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
