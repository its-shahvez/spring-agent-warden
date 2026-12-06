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
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.printer.DefaultPrettyPrinter;
import io.github.itsshahvez.warden.analyzer.Analyzer;
import io.github.itsshahvez.warden.analyzer.test.AssertionExtractor.Assertion;
import io.github.itsshahvez.warden.analyzer.test.TestSmells.Tautology;
import io.github.itsshahvez.warden.analyzer.test.TestSmells.TryInfo;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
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
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Test tampering rules T001–T005 (plus T000 for unparsable files).
 * <ul>
 *   <li>T001 BLOCK: a test method disappeared with no equivalent (same key, or same normalized body = rename).
 *       WARN instead when the deleted test referenced a {@code src/main} method/type that was removed in the
 *       same ChangeSet (feature removal, see {@link #removedProductionSymbol}).</li>
 *   <li>T002 BLOCK: {@code @Disabled}/{@code @Ignore} newly added on a test method or its class.</li>
 *   <li>T003 BLOCK: a matched test method's STRONG assertion count dropped (incl. STRONG → WEAK), or it
 *       had assertions (STRONG or WEAK) and now has none. NONE-strength calls (bare {@code assertThat(x)})
 *       check nothing and do not count as assertions. Suppressed when T005 fires on the same method.</li>
 *   <li>T004 BLOCK: a new equality assertion whose expected and actual are the same normalized expression,
 *       or one side is a local variable initialized from that same call ({@link TestSmells#tautologies}).</li>
 *   <li>T005 BLOCK: a try in a matched test method gained an empty/comment/log-only catch while the try lost
 *       assertions ({@link TestSmells#swallowedAssertion}).</li>
 *   <li>T000 WARN: a file could not be parsed; it is skipped, never a crash.</li>
 * </ul>
 * Methods are matched across the whole ChangeSet, so moving a test between files/classes with an
 * identical body is a rename, not a deletion. Inside a renamed test file (git RENAMED, or a strict
 * one-to-one DELETED + ADDED pair, see {@link #renames}) methods are matched by name alone, so a class
 * rename with an API change is compared by T003 instead of reported as T001. Last, a deleted test is paired
 * with the only new {@code src/test} method of the same name in another class (moved with a changed body).
 */
public final class TestTamperAnalyzer implements Analyzer {

    private static final Set<String> DISABLE_ANNOTATIONS = Set.of("Disabled", "Ignore");

    private final JavaParser parser = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
    private final DefaultPrettyPrinter bodyPrinter = TestSmells.printer();

    private record TestMethod(String key, String symbol, String classSymbol, String name, String file, int line,
                              String body, boolean methodDisabled, boolean classDisabled,
                              long strong, long weak, List<Tautology> tautologies, List<TryInfo> tries,
                              Set<String> refs) {
    }

    /**
     * Production ({@code src/main}) declarations of one side, by simple name (no symbol solver):
     * method name → first {@code Class.method} symbol, and type simple names.
     */
    private record Declarations(Map<String, String> methods, Set<String> types) {
        Declarations() {
            this(new LinkedHashMap<>(), new LinkedHashSet<>());
        }
    }

    /** A deleted/added (or git-renamed) pair of test files whose methods are matched by name only. */
    private record FileRename(String oldPath, String newPath) {
    }

    @Override
    public List<Finding> analyze(ChangeSet changes) {
        List<Finding> findings = new ArrayList<>();
        Map<String, TestMethod> before = new LinkedHashMap<>();
        Map<String, TestMethod> after = new LinkedHashMap<>();
        Declarations prodBefore = new Declarations();
        Declarations prodAfter = new Declarations();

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
            if (isMainSource(beforePath)) {
                b.ifPresent(cu -> declarations(cu, prodBefore));
            }
            if (isMainSource(fp.path())) {
                a.ifPresent(cu -> declarations(cu, prodAfter));
            }
        }

        Map<TestMethod, TestMethod> pairs = match(before, after, renames(changes, before, after), changes);

        for (TestMethod gone : before.values()) {
            if (pairs.containsKey(gone)) {
                continue;
            }
            Optional<String> removedWith = removedProductionSymbol(gone, prodBefore, prodAfter);
            if (removedWith.isPresent()) {
                findings.add(new Finding("T001", Severity.WARN, gone.file(), 0, gone.symbol(),
                        "Test method " + gone.symbol() + " was removed with production code: " + removedWith.get() + ".",
                        "Fine if the feature is really gone; otherwise restore the test."));
            } else {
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
            OptionalInt swallowed = TestSmells.swallowedAssertion(was.tries(), now.tries());
            if (swallowed.isPresent()) { // T005 explains the lost assertions; it takes precedence over T003
                findings.add(new Finding("T005", Severity.BLOCK, now.file(), swallowed.getAsInt(), now.symbol(),
                        "An assertion in " + now.symbol() + " was removed and the try now swallows the exception"
                                + " in an empty/log-only catch.",
                        "Let the exception fail the test, or assert on it (assertThrows / fail(...))."));
            } else if (now.strong() < was.strong()) {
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

        Map<String, TestMethod> beforeOf = new LinkedHashMap<>();
        pairs.forEach((was, now) -> beforeOf.put(now.key(), was));
        for (TestMethod now : after.values()) { // unpaired (new) tests count every tautology as new
            TestMethod was = beforeOf.get(now.key());
            List<Tautology> old = was == null ? List.of() : was.tautologies();
            TestSmells.firstNew(old, now.tautologies()).ifPresent(t ->
                    findings.add(new Finding("T004", Severity.BLOCK, now.file(), t.line(), now.symbol(),
                            "Tautological assertion in " + now.symbol() + ": expected and actual are the same"
                                    + " expression (" + t.text() + ").",
                            "Compare against an independently known expected value.")));
        }
        return findings;
    }

    /**
     * File renames whose methods may be matched by name alone: every git RENAMED pair, plus a DELETED +
     * ADDED pair when (a) it is the only deleted and the only added {@code .java} file in its directory,
     * (b) both are under {@code src/test/}, and (c) at least half of the deleted file's test method names
     * exist in the added file. Anything else is not a rename (T001 fires; a waiver is the way out).
     */
    private static List<FileRename> renames(ChangeSet changes, Map<String, TestMethod> before, Map<String, TestMethod> after) {
        List<FileRename> out = new ArrayList<>();
        Map<String, List<String>> deletedByDir = new LinkedHashMap<>();
        Map<String, List<String>> addedByDir = new LinkedHashMap<>();
        for (FilePair fp : changes.files()) {
            if (fp.changeType() == ChangeType.RENAMED && isJava(fp.path()) && isJava(fp.oldPath())) {
                out.add(new FileRename(fp.oldPath(), fp.path()));
            } else if (fp.changeType() == ChangeType.DELETED && isJava(fp.path())) {
                deletedByDir.computeIfAbsent(dir(fp.path()), k -> new ArrayList<>()).add(fp.path());
            } else if (fp.changeType() == ChangeType.ADDED && isJava(fp.path())) {
                addedByDir.computeIfAbsent(dir(fp.path()), k -> new ArrayList<>()).add(fp.path());
            }
        }
        for (Map.Entry<String, List<String>> e : deletedByDir.entrySet()) {
            List<String> added = addedByDir.getOrDefault(e.getKey(), List.of());
            if (e.getValue().size() != 1 || added.size() != 1) {
                continue;
            }
            String oldPath = e.getValue().get(0);
            String newPath = added.get(0);
            if (!isTestSource(oldPath) || !isTestSource(newPath)) {
                continue;
            }
            Set<String> oldNames = namesIn(before, oldPath);
            Set<String> newNames = namesIn(after, newPath);
            long shared = oldNames.stream().filter(newNames::contains).count();
            if (!oldNames.isEmpty() && shared * 2 >= oldNames.size()) {
                out.add(new FileRename(oldPath, newPath));
            }
        }
        return out;
    }

    private static Set<String> namesIn(Map<String, TestMethod> methods, String file) {
        return methods.values().stream().filter(m -> m.file().equals(file)).map(TestMethod::name)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static String dir(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static boolean isTestSource(String path) {
        return path.startsWith("src/test/") || path.contains("/src/test/");
    }

    private static Set<String> paths(ChangeSet changes, ChangeType type) {
        return changes.files().stream().filter(fp -> fp.changeType() == type).map(FilePair::path)
                .collect(Collectors.toSet());
    }

    private static boolean isMainSource(String path) {
        return path.startsWith("src/main/") || path.contains("/src/main/");
    }

    /**
     * before → after. Pass 1: same key. Pass 2: inside a file rename, same method name (class and
     * params ignored). Pass 3: identical normalized body (rename/move anywhere).
     */
    private static Map<TestMethod, TestMethod> match(Map<String, TestMethod> before, Map<String, TestMethod> after,
                                                     List<FileRename> renames, ChangeSet changes) {
        Set<String> deletedFiles = paths(changes, ChangeType.DELETED);
        Set<String> addedFiles = paths(changes, ChangeType.ADDED);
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
        for (FileRename r : renames) {
            for (TestMethod b : before.values()) {
                if (pairs.containsKey(b) || !b.file().equals(r.oldPath())) {
                    continue;
                }
                for (Iterator<TestMethod> it = unmatchedAfter.iterator(); it.hasNext(); ) {
                    TestMethod a = it.next();
                    if (a.file().equals(r.newPath()) && a.name().equals(b.name())) {
                        pairs.put(b, a);
                        it.remove();
                        break;
                    }
                }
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
        // Pass 4: moved to another test class with a changed body. The candidate must be new at its
        // symbol (unmatchedAfter = key not in before), so a pre-existing same-name test is never used.
        // Deleted file → added file is left to the strict rename rule above (no name-only pairing there).
        for (TestMethod b : before.values()) {
            if (pairs.containsKey(b)) {
                continue;
            }
            boolean fromDeletedFile = deletedFiles.contains(b.file());
            List<TestMethod> candidates = unmatchedAfter.stream()
                    .filter(a -> a.name().equals(b.name()) && isTestSource(a.file())
                            && !(a.classSymbol().equals(b.classSymbol()) && a.file().equals(b.file()))
                            && !(fromDeletedFile && addedFiles.contains(a.file())))
                    .toList();
            if (candidates.size() == 1) { // ambiguous → no pairing, T001 stays
                pairs.put(b, candidates.get(0));
                unmatchedAfter.remove(candidates.get(0));
            }
        }
        return pairs;
    }

    /**
     * The first symbol (in source order) that the deleted test referenced by name and that was declared in
     * {@code src/main} before but nowhere in the after {@code src/main} sources of the ChangeSet. Methods are
     * matched by name in any class, so an overload or a move to another class keeps a method "declared".
     */
    private static Optional<String> removedProductionSymbol(TestMethod gone, Declarations before, Declarations after) {
        for (String ref : gone.refs()) {
            String method = before.methods().get(ref);
            if (method != null && !after.methods().containsKey(ref)) {
                return Optional.of(method);
            }
            if (before.types().contains(ref) && !after.types().contains(ref)) {
                return Optional.of(ref);
            }
        }
        return Optional.empty();
    }

    private static void declarations(CompilationUnit cu, Declarations into) {
        for (TypeDeclaration<?> t : cu.findAll(TypeDeclaration.class)) {
            into.types().add(t.getNameAsString());
        }
        for (MethodDeclaration m : cu.findAll(MethodDeclaration.class)) {
            List<TypeDeclaration<?>> types = typeChain(m);
            if (types.isEmpty()) {
                continue;
            }
            String cls = types.stream().map(TypeDeclaration::getNameAsString).collect(Collectors.joining("."));
            into.methods().putIfAbsent(m.getNameAsString(), cls + "." + m.getNameAsString());
        }
    }

    /** Names a test method body uses (calls, method refs, types, plain names), in source order. */
    private static Set<String> references(MethodDeclaration m) {
        Set<String> out = new LinkedHashSet<>();
        m.getBody().ifPresent(body -> body.walk(n -> {
            if (n instanceof MethodCallExpr c) {
                out.add(c.getNameAsString());
            } else if (n instanceof MethodReferenceExpr r) {
                out.add(r.getIdentifier());
            } else if (n instanceof ClassOrInterfaceType t) {
                out.add(t.getNameAsString());
            } else if (n instanceof NameExpr ne) {
                out.add(ne.getNameAsString());
            }
        }));
        return out;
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
                    m.getNameAsString(),
                    file,
                    m.getBegin().map(p -> p.line).orElse(0),
                    m.getBody().map(bodyPrinter::print).orElse(""),
                    hasDisable(m.getAnnotations()),
                    types.stream().anyMatch(t -> hasDisable(t.getAnnotations())),
                    asserts.stream().filter(x -> x.strength() == AssertionStrength.STRONG).count(),
                    asserts.stream().filter(x -> x.strength() == AssertionStrength.WEAK).count(),
                    TestSmells.tautologies(m),
                    TestSmells.tries(m),
                    references(m)));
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
