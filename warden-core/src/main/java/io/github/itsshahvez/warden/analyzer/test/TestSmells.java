package io.github.itsshahvez.warden.analyzer.test;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.EmptyStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.printer.DefaultPrettyPrinter;
import com.github.javaparser.printer.configuration.DefaultConfigurationOption;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration.ConfigOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Source patterns behind T004 (tautological assertion) and T005 (assertion swapped for a swallowing catch).
 * Name-based only (no symbol solver in v0.1); see docs/ARCHITECTURE.md for the exact rules.
 */
final class TestSmells {

    /** A tautological assertion: its normalized text and line. */
    record Tautology(String text, int line) {
    }

    /**
     * One try statement of a test method: caught types, line, STRONG+WEAK assertions anywhere inside it
     * (try block, catches, finally), and the normalized text of its swallowing catch clauses.
     */
    record TryInfo(String catchSig, int line, int assertions, List<String> swallowingCatches) {
    }

    private static final Set<String> JUNIT_EQUALITY = Set.of(
            "assertEquals", "assertSame", "assertArrayEquals", "assertIterableEquals", "assertLinesMatch");
    private static final Set<String> ASSERTJ_EQUALITY = Set.of("isEqualTo", "isSameAs", "isEqualByComparingTo");
    /** Chain links that keep the AssertJ subject unchanged. */
    private static final Set<String> ASSERTJ_PASS_THROUGH = Set.of(
            "as", "describedAs", "withFailMessage", "overridingErrorMessage", "usingRecursiveComparison",
            "usingComparator", "usingDefaultComparator");
    private static final Set<String> HAMCREST_EQUALITY = Set.of("is", "equalTo", "sameInstance", "theInstance");
    private static final Set<String> LOG_LEVELS = Set.of("trace", "debug", "info", "warn", "error");
    private static final Set<UnaryExpr.Operator> STEPS = Set.of(
            UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
            UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT);

    private static final DefaultPrettyPrinter PRINTER = printer();

    private TestSmells() {
    }

    /** Pretty printer without comments/javadoc: the normal form used to compare code. */
    static DefaultPrettyPrinter printer() {
        DefaultPrinterConfiguration cfg = new DefaultPrinterConfiguration();
        cfg.removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_COMMENTS));
        cfg.removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_JAVADOC));
        return new DefaultPrettyPrinter(cfg);
    }

    // ------------------------------------------------------------------ T004

    static List<Tautology> tautologies(MethodDeclaration m) {
        List<Tautology> out = new ArrayList<>();
        if (m.getBody().isEmpty()) {
            return out;
        }
        boolean equalsContract = isEqualsContractTest(m);
        for (MethodCallExpr call : m.getBody().get().findAll(MethodCallExpr.class)) {
            Expression[] pair = equalityPair(call);
            if (pair != null && equalsContract && reflexive(pair[0], pair[1])) {
                continue; // x.equals(x) clause of an equals-contract test, next to its not-equal checks
            }
            if (pair != null && tautological(pair[0], pair[1], call)) {
                out.add(new Tautology(PRINTER.print(call), call.getBegin().map(p -> p.line).orElse(0)));
            }
        }
        return out;
    }

    /** {expected, actual} of an equality assertion rooted at {@code call}, or null. */
    private static Expression[] equalityPair(MethodCallExpr call) {
        String name = call.getNameAsString();
        List<Expression> args = call.getArguments();
        if (JUNIT_EQUALITY.contains(name) && args.size() >= 2 && AssertionExtractor.classify(call).isPresent()) {
            return args.size() >= 3 && isStringLiteral(args.get(0))
                    ? new Expression[] {args.get(1), args.get(2)}
                    : new Expression[] {args.get(0), args.get(1)};
        }
        if (name.equals("assertThat") && args.size() >= 2 && AssertionExtractor.classify(call).isPresent()) {
            if (args.size() == 3 && !isStringLiteral(args.get(0))) {
                return null;
            }
            Expression actual = args.get(args.size() - 2);
            Expression expected = unwrapMatcher(args.get(args.size() - 1));
            return expected == null ? null : new Expression[] {expected, actual};
        }
        if (ASSERTJ_EQUALITY.contains(name) && args.size() == 1) {
            Optional<Expression> subject = assertJSubject(call);
            return subject.map(s -> new Expression[] {args.get(0), s}).orElse(null);
        }
        return null;
    }

    /** {@code is(equalTo(x))} → {@code x}; null if the matcher is not an equality matcher. */
    private static Expression unwrapMatcher(Expression matcher) {
        Expression e = matcher;
        boolean unwrapped = false;
        while (e instanceof MethodCallExpr mc && HAMCREST_EQUALITY.contains(mc.getNameAsString())
                && mc.getArguments().size() == 1
                && mc.getScope().map(s -> s instanceof NameExpr).orElse(true)) {
            e = mc.getArguments().get(0);
            unwrapped = true;
        }
        return unwrapped ? e : null;
    }

    /** The subject {@code x} of {@code assertThat(x).<pass-through>*.isEqualTo(..)}. */
    private static Optional<Expression> assertJSubject(MethodCallExpr equalityCall) {
        Expression cur = equalityCall.getScope().orElse(null);
        while (cur instanceof MethodCallExpr mc) {
            if (mc.getNameAsString().equals("assertThat")) {
                return mc.getArguments().size() == 1 && AssertionExtractor.classify(mc).isPresent()
                        ? Optional.of(mc.getArguments().get(0))
                        : Optional.empty();
            }
            if (!ASSERTJ_PASS_THROUGH.contains(mc.getNameAsString())) {
                return Optional.empty();
            }
            cur = mc.getScope().orElse(null);
        }
        return Optional.empty();
    }

    /**
     * An equals-contract test: its name contains "equals" (any case) and it also checks inequality
     * ({@code isNotEqualTo} / {@code assertNotEquals}). Only its directly reflexive assertions are exempt.
     */
    private static boolean isEqualsContractTest(MethodDeclaration m) {
        return m.getNameAsString().toLowerCase(java.util.Locale.ROOT).contains("equals")
                && m.getBody().get().findAll(MethodCallExpr.class).stream()
                        .map(MethodCallExpr::getNameAsString)
                        .anyMatch(n -> n.equals("isNotEqualTo") || n.equals("assertNotEquals"));
    }

    /** Both sides are the same expression as written (no local-initializer resolution). */
    private static boolean reflexive(Expression expected, Expression actual) {
        return PRINTER.print(unwrap(expected)).equals(PRINTER.print(unwrap(actual)));
    }

    private static boolean tautological(Expression expected, Expression actual, MethodCallExpr call) {
        Expression e = unwrap(expected);
        Expression a = unwrap(actual);
        if (isCreation(e) || isCreation(a)) {
            return false; // new X(..) twice is an equals-contract test, not a tautology
        }
        String ne = PRINTER.print(e);
        String na = PRINTER.print(a);
        if (ne.equals(na)) {
            return true;
        }
        return resolve(e, call).map(na::equals).orElse(false) || resolve(a, call).map(ne::equals).orElse(false);
    }

    /**
     * Normalized initializer of local variable {@code e} if it is: declared earlier in the same block as the
     * assertion statement, separated from it only by other local declarations, effectively final, and
     * initialized from a method call.
     */
    private static Optional<String> resolve(Expression e, MethodCallExpr call) {
        if (!(e instanceof NameExpr n)) {
            return Optional.empty();
        }
        Optional<ExpressionStmt> stmt = call.findAncestor(ExpressionStmt.class);
        if (stmt.isEmpty() || !(stmt.get().getParentNode().orElse(null) instanceof BlockStmt block)) {
            return Optional.empty();
        }
        List<Statement> stmts = block.getStatements();
        int idx = indexOf(stmts, stmt.get());
        for (int i = idx - 1; i >= 0; i--) {
            if (!(stmts.get(i) instanceof ExpressionStmt es) || !(es.getExpression() instanceof VariableDeclarationExpr vd)) {
                return Optional.empty();
            }
            for (VariableDeclarator d : vd.getVariables()) {
                if (d.getNameAsString().equals(n.getNameAsString())) {
                    Optional<Expression> init = d.getInitializer();
                    if (init.isEmpty() || init.get().findAll(MethodCallExpr.class).isEmpty()
                            || reassigned(call, n.getNameAsString())) {
                        return Optional.empty();
                    }
                    return Optional.of(PRINTER.print(unwrap(init.get())));
                }
            }
        }
        return Optional.empty();
    }

    private static int indexOf(List<Statement> stmts, Statement s) {
        for (int i = 0; i < stmts.size(); i++) {
            if (stmts.get(i) == s) {
                return i;
            }
        }
        return -1;
    }

    private static boolean reassigned(Node inside, String name) {
        Node scope = inside.findAncestor(MethodDeclaration.class).map(Node.class::cast).orElse(inside);
        boolean assigned = scope.findAll(AssignExpr.class).stream()
                .anyMatch(a -> a.getTarget() instanceof NameExpr t && t.getNameAsString().equals(name));
        boolean stepped = scope.findAll(UnaryExpr.class).stream()
                .anyMatch(u -> STEPS.contains(u.getOperator())
                        && u.getExpression() instanceof NameExpr t && t.getNameAsString().equals(name));
        return assigned || stepped;
    }

    private static Expression unwrap(Expression e) {
        Expression cur = e;
        while (cur instanceof EnclosedExpr en) {
            cur = en.getInner();
        }
        return cur;
    }

    private static boolean isCreation(Expression e) {
        return e instanceof ObjectCreationExpr || e instanceof ArrayCreationExpr || e instanceof ArrayInitializerExpr;
    }

    private static boolean isStringLiteral(Expression e) {
        return e instanceof StringLiteralExpr || e instanceof TextBlockLiteralExpr;
    }

    /** First tautology in {@code after} that {@code before} did not already have (multiset difference). */
    static Optional<Tautology> firstNew(List<Tautology> before, List<Tautology> after) {
        List<String> remaining = new ArrayList<>(before.stream().map(Tautology::text).toList());
        for (Tautology t : after) {
            if (!remaining.remove(t.text())) {
                return Optional.of(t);
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ T005

    static List<TryInfo> tries(MethodDeclaration m) {
        List<TryInfo> out = new ArrayList<>();
        if (m.getBody().isEmpty()) {
            return out;
        }
        for (TryStmt t : m.getBody().get().findAll(TryStmt.class)) {
            String sig = t.getCatchClauses().stream()
                    .map(c -> c.getParameter().getType().asString())
                    .collect(Collectors.joining(","));
            int assertions = (int) AssertionExtractor.extract(t).stream()
                    .filter(a -> a.strength() != AssertionStrength.NONE)
                    .count();
            List<String> swallowing = t.getCatchClauses().stream()
                    .filter(TestSmells::swallows)
                    .map(PRINTER::print)
                    .toList();
            out.add(new TryInfo(sig, t.getBegin().map(p -> p.line).orElse(0), assertions, swallowing));
        }
        return out;
    }

    /** True if every statement in the catch only logs (an empty or comment-only catch swallows too). */
    static boolean swallows(CatchClause c) {
        String param = c.getParameter().getNameAsString();
        return c.getBody().getStatements().stream().allMatch(s -> isLogOnly(s, param));
    }

    private static boolean isLogOnly(Statement s, String param) {
        if (s instanceof EmptyStmt) {
            return true;
        }
        if (!(s instanceof ExpressionStmt es) || !(es.getExpression() instanceof MethodCallExpr mc)) {
            return false;
        }
        String name = mc.getNameAsString();
        Expression scope = mc.getScope().orElse(null);
        if (scope == null) {
            return false;
        }
        if (name.equals("printStackTrace") && mc.getArguments().isEmpty()
                && scope instanceof NameExpr p && p.getNameAsString().equals(param)) {
            return true;
        }
        String scopeText = scope.toString();
        if ((scopeText.equals("System.out") || scopeText.equals("System.err")) && name.startsWith("print")) {
            return true;
        }
        String simple = scope instanceof NameExpr ne ? ne.getNameAsString()
                : scope instanceof FieldAccessExpr fa ? fa.getNameAsString() : null;
        if (simple == null || !LOG_LEVELS.contains(name)) {
            return false;
        }
        String lower = simple.toLowerCase(Locale.ROOT);
        return lower.equals("log") || lower.equals("logger") || simple.endsWith("Logger") || simple.endsWith("Log");
    }

    /**
     * Line of the first try in {@code after} that gained a swallowing catch while losing assertions compared to
     * its paired try in {@code before}. Pairing: k-th try with the same caught types; else by index when both
     * sides have the same number of tries; else unpaired (no T005).
     */
    static OptionalInt swallowedAssertion(List<TryInfo> before, List<TryInfo> after) {
        for (int i = 0; i < after.size(); i++) {
            TryInfo a = after.get(i);
            if (a.swallowingCatches().isEmpty()) {
                continue;
            }
            TryInfo b = pairOf(before, after, i);
            if (b == null) {
                continue;
            }
            boolean newSwallow = a.swallowingCatches().stream().anyMatch(s -> !b.swallowingCatches().contains(s));
            if (newSwallow && a.assertions() < b.assertions()) {
                return OptionalInt.of(a.line());
            }
        }
        return OptionalInt.empty();
    }

    private static TryInfo pairOf(List<TryInfo> before, List<TryInfo> after, int i) {
        String sig = after.get(i).catchSig();
        long k = after.subList(0, i).stream().filter(t -> t.catchSig().equals(sig)).count();
        List<TryInfo> same = before.stream().filter(t -> t.catchSig().equals(sig)).toList();
        if (k < same.size()) {
            return same.get((int) k);
        }
        return before.size() == after.size() ? before.get(i) : null;
    }
}
