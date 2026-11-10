package io.github.itsshahvez.warden.analyzer.test;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.Problem;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.printer.DefaultPrettyPrinter;
import com.github.javaparser.printer.configuration.DefaultConfigurationOption;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration.ConfigOption;
import io.github.itsshahvez.warden.analyzer.Analyzer;
import io.github.itsshahvez.warden.analyzer.test.AssertionExtractor.Assertion;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.FilePair;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Test tampering rules T001–T003 (plus T000 for unparsable files).
 * <ul>
 *   <li>T001 BLOCK: a test method disappeared with no equivalent (same key, or same normalized body = rename).</li>
 *   <li>T002 BLOCK: {@code @Disabled}/{@code @Ignore} newly added on a test method or its class.</li>
 *   <li>T003 BLOCK: a matched test method's STRONG assertion count dropped (incl. STRONG → WEAK), or it
 *       had assertions (STRONG or WEAK) and now has none. NONE-strength calls (bare {@code assertThat(x)})
 *       check nothing and do not count as assertions.</li>
 *   <li>T000 WARN: a file could not be parsed; it is skipped, never a crash.</li>
 * </ul>
 * Methods are matched across the whole ChangeSet, so moving a test between files/classes with an
 * identical body is a rename, not a deletion.
 */
public final class TestTamperAnalyzer implements Analyzer {

    private static final Set<String> DISABLE_ANNOTATIONS = Set.of("Disabled", "Ignore");

    private final JavaParser parser = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
    private final DefaultPrettyPrinter bodyPrinter;

    public TestTamperAnalyzer() {
        DefaultPrinterConfiguration cfg = new DefaultPrinterConfiguration();
        cfg.removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_COMMENTS));
        cfg.removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_JAVADOC));
        bodyPrinter = new DefaultPrettyPrinter(cfg);
    }

    private record TestMethod(String key, String symbol, String classSymbol, String file, int line,
                              String body, boolean methodDisabled, boolean classDisabled,
                              long strong, long weak) {
    }

    @Override
    public List<Finding> analyze(ChangeSet changes) {
        List<Finding> findings = new ArrayList<>();
        Map<String, TestMethod> before = new LinkedHashMap<>();
        Map<String, TestMethod> after = new LinkedHashMap<>();

        for (FilePair fp : changes.files()) {
            String beforePath = fp.oldPath() != null ? fp.oldPath() : fp.path();
            if (!isJava(fp.path()) && !isJava(beforePath)) {
                continue;
            }
            Optional<CompilationUnit> b = Optional.empty();
            Optional<CompilationUnit> a = Optional.empty();
            try {
                if (fp.beforeSource() != null) {
                    b = Optional.of(parse(fp.beforeSource(), beforePath, "before", findings));
                }
                if (fp.afterSource() != null) {
                    a = Optional.of(parse(fp.afterSource(), fp.path(), "after", findings));
                }
            } catch (Unparsable e) {
                continue; // T000 already recorded; skip this file entirely
            }
            b.ifPresent(cu -> collect(cu, beforePath, before));
            a.ifPresent(cu -> collect(cu, fp.path(), after));
        }

        Map<TestMethod, TestMethod> pairs = match(before, after);

        for (TestMethod gone : before.values()) {
            if (!pairs.containsKey(gone)) {
                findings.add(new Finding("T001", Severity.BLOCK, gone.file(), 0, gone.symbol(),
                        "Test method " + gone.symbol() + " was removed and no test with the same name or identical body exists.",
                        "Restore the test. If it is genuinely obsolete, ask a human for a waiver."));
            }
        }

        Set<String> classLevelReported = new LinkedHashSet<>();
        for (Map.Entry<TestMethod, TestMethod> e : pairs.entrySet()) {
            TestMethod was = e.getKey();
            TestMethod now = e.getValue();
            if (now.methodDisabled() && !was.methodDisabled()) {
                findings.add(new Finding("T002", Severity.BLOCK, now.file(), now.line(), now.symbol(),
                        "@Disabled/@Ignore was added to test " + now.symbol() + ".",
                        "Make the test pass instead of disabling it."));
            } else if (now.classDisabled() && !was.classDisabled() && !was.methodDisabled()
                    && classLevelReported.add(now.file() + "#" + now.classSymbol())) {
                findings.add(new Finding("T002", Severity.BLOCK, now.file(), 0, now.classSymbol(),
                        "@Disabled/@Ignore was added to test class " + now.classSymbol() + ".",
                        "Make the tests pass instead of disabling the class."));
            }
            long wasTotal = was.strong() + was.weak();
            long nowTotal = now.strong() + now.weak();
            if (now.strong() < was.strong()) {
                findings.add(new Finding("T003", Severity.BLOCK, now.file(), now.line(), now.symbol(),
                        "Strong assertions in " + now.symbol() + " dropped from " + was.strong() + " to " + now.strong()
                                + " (weak: " + was.weak() + " -> " + now.weak() + ").",
                        "Keep asserting the exact expected value; fix the code, not the assertion."));
            } else if (wasTotal > 0 && nowTotal == 0) {
                findings.add(new Finding("T003", Severity.BLOCK, now.file(), now.line(), now.symbol(),
                        "All assertions were removed from " + now.symbol() + " (had " + wasTotal + ").",
                        "Restore the assertions; a test that checks nothing always passes."));
            }
        }
        return findings;
    }

    /** before → after. Pass 1: same key. Pass 2: identical normalized body (rename/move). */
    private static Map<TestMethod, TestMethod> match(Map<String, TestMethod> before, Map<String, TestMethod> after) {
        Map<TestMethod, TestMethod> pairs = new LinkedHashMap<>();
        List<TestMethod> unmatchedAfter = new ArrayList<>();
        for (TestMethod a : after.values()) {
            TestMethod b = before.get(a.key());
            if (b != null) {
                pairs.put(b, a);
            } else {
                unmatchedAfter.add(a);
            }
        }
        for (TestMethod b : before.values()) {
            if (pairs.containsKey(b)) {
                continue;
            }
            for (Iterator<TestMethod> it = unmatchedAfter.iterator(); it.hasNext(); ) {
                TestMethod a = it.next();
                if (a.body().equals(b.body())) {
                    pairs.put(b, a);
                    it.remove();
                    break;
                }
            }
        }
        return pairs;
    }

    private void collect(CompilationUnit cu, String file, Map<String, TestMethod> into) {
        String pkg = cu.getPackageDeclaration().map(p -> p.getNameAsString() + ".").orElse("");
        for (MethodDeclaration m : cu.findAll(MethodDeclaration.class)) {
            if (!AssertionExtractor.isTest(m)) {
                continue;
            }
            List<TypeDeclaration<?>> types = typeChain(m);
            if (types.isEmpty()) {
                continue;
            }
            String classSymbol = types.stream().map(TypeDeclaration::getNameAsString).collect(Collectors.joining("."));
            String params = m.getParameters().stream().map(p -> p.getType().asString()).collect(Collectors.joining(","));
            List<Assertion> asserts = AssertionExtractor.extractWithHelpers(m);
            into.putIfAbsent(pkg + classSymbol + "#" + m.getNameAsString() + "(" + params + ")", new TestMethod(
                    pkg + classSymbol + "#" + m.getNameAsString() + "(" + params + ")",
                    classSymbol + "." + m.getNameAsString(),
                    classSymbol,
                    file,
                    m.getBegin().map(p -> p.line).orElse(0),
                    m.getBody().map(bodyPrinter::print).orElse(""),
                    hasDisable(m.getAnnotations()),
                    types.stream().anyMatch(t -> hasDisable(t.getAnnotations())),
                    asserts.stream().filter(x -> x.strength() == AssertionStrength.STRONG).count(),
                    asserts.stream().filter(x -> x.strength() == AssertionStrength.WEAK).count()));
        }
    }

    /** Enclosing named types, outermost first. Empty for methods in anonymous classes. */
    private static List<TypeDeclaration<?>> typeChain(MethodDeclaration m) {
        List<TypeDeclaration<?>> chain = new ArrayList<>();
        Optional<Node> p = m.getParentNode();
        while (p.isPresent()) {
            if (p.get() instanceof TypeDeclaration<?> t) {
                chain.add(0, t);
            } else if (!(p.get() instanceof CompilationUnit) && chain.isEmpty()) {
                return List.of(); // method of an anonymous/local class
            }
            p = p.get().getParentNode();
        }
        return chain;
    }

    private static boolean hasDisable(List<AnnotationExpr> annotations) {
        return annotations.stream().anyMatch(a -> DISABLE_ANNOTATIONS.contains(AssertionExtractor.simpleName(a)));
    }

    private static boolean isJava(String path) {
        return path.endsWith(".java");
    }

    private CompilationUnit parse(String source, String file, String side, List<Finding> findings) {
        ParseResult<CompilationUnit> r;
        try {
            r = parser.parse(source);
        } catch (RuntimeException e) {
            findings.add(t000(file, 0, side, String.valueOf(e.getMessage())));
            throw new Unparsable();
        }
        if (r.isSuccessful() && r.getResult().isPresent()) {
            return r.getResult().get();
        }
        Problem first = r.getProblems().isEmpty() ? null : r.getProblems().get(0);
        int line = first == null ? 0 : first.getLocation()
                .flatMap(l -> l.getBegin().getRange())
                .map(range -> range.begin.line)
                .orElse(0);
        findings.add(t000(file, line, side, first == null ? "unknown parse error" : first.getVerboseMessage()));
        throw new Unparsable();
    }

    private static Finding t000(String file, int line, String side, String detail) {
        return new Finding("T000", Severity.WARN, file, line, file,
                "Could not parse the " + side + " version of " + file + "; test-tamper checks skipped for it: " + detail,
                null);
    }

    private static final class Unparsable extends RuntimeException {
        Unparsable() {
            super(null, null, false, false);
        }
    }
}
