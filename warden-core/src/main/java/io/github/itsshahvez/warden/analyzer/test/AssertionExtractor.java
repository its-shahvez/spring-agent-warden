package io.github.itsshahvez.warden.analyzer.test;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.NullLiteralExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import com.github.javaparser.ast.expr.TextBlockLiteralExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Finds assertions in test code and grades them (JUnit 4/5, AssertJ chains, Hamcrest, Mockito verify).
 * Name-based only (no symbol solver in v0.1).
 *
 * <p>Same-class private helper methods called from a test are inlined one level when counting
 * ({@link #extractWithHelpers}). Assertions in helpers of other classes, base classes, or
 * helper-of-helper are not seen.
 */
public final class AssertionExtractor {

    /** One assertion found in source. */
    public record Assertion(String name, AssertionStrength strength, int line) {
    }

    private static final Set<String> JUNIT_STRONG = Set.of(
            "assertEquals", "assertNotEquals", "assertSame", "assertNotSame", "assertArrayEquals",
            "assertIterableEquals", "assertLinesMatch", "assertNull", "assertThrows", "assertThrowsExactly",
            "assertInstanceOf", "fail");
    private static final Set<String> JUNIT_WEAK = Set.of("assertNotNull", "assertDoesNotThrow");
    private static final Set<String> MOCKITO_STRONG = Set.of(
            "verifyNoInteractions", "verifyNoMoreInteractions", "verifyZeroInteractions");

    /** AssertJ chain links that navigate or describe but assert nothing. */
    private static final Set<String> ASSERTJ_MODIFIERS = Set.of(
            "as", "describedAs", "withFailMessage", "overridingErrorMessage", "withRepresentation",
            "withThreadDumpOnError", "usingComparator", "usingDefaultComparator", "usingElementComparator",
            "usingRecursiveComparison", "usingComparatorForType", "extracting", "flatExtracting", "element",
            "first", "last", "singleElement", "asString", "asList", "asInstanceOf", "size", "filteredOn");
    private static final Set<String> ASSERTJ_WEAK = Set.of(
            "isNotNull", "isNotEmpty", "isNotBlank", "isPresent", "isPositive", "isNotNegative", "isNotZero",
            "doesNotThrowAnyException");
    private static final Set<String> TEST_ANNOTATIONS = Set.of(
            "Test", "ParameterizedTest", "RepeatedTest", "TestFactory", "TestTemplate");
    private static final Pattern ZERO = Pattern.compile("0+(\\.0*)?[lLdDfF]?");

    private AssertionExtractor() {
    }

    /** Assertions written directly inside {@code node} (no helper inlining). */
    public static List<Assertion> extract(Node node) {
        List<Assertion> out = new ArrayList<>();
        for (MethodCallExpr call : node.findAll(MethodCallExpr.class)) {
            classify(call).ifPresent(s -> out.add(new Assertion(call.getNameAsString(), s, line(call))));
        }
        return out;
    }

    /**
     * Assertions of a test method: its own, {@code @Test(expected = ...)}, plus those written directly
     * in same-class private helpers it calls (one level, matched by name and argument count).
     */
    public static List<Assertion> extractWithHelpers(MethodDeclaration test) {
        List<Assertion> out = new ArrayList<>();
        for (AnnotationExpr a : test.getAnnotations()) {
            if (isTestAnnotation(a) && a instanceof NormalAnnotationExpr n
                    && n.getPairs().stream().anyMatch(p -> p.getNameAsString().equals("expected"))) {
                out.add(new Assertion("@Test(expected)", AssertionStrength.STRONG, line(a)));
            }
        }
        if (test.getBody().isEmpty()) {
            return out;
        }
        out.addAll(extract(test.getBody().get()));
        List<MethodDeclaration> helpers = enclosingType(test)
                .map(t -> t.getMethods().stream()
                        .filter(MethodDeclaration::isPrivate)
                        .filter(m -> !isTest(m))
                        .filter(m -> m.getBody().isPresent())
                        .toList())
                .orElse(List.of());
        if (helpers.isEmpty()) {
            return out;
        }
        for (MethodCallExpr call : test.getBody().get().findAll(MethodCallExpr.class)) {
            if (call.getScope().isPresent() && !(call.getScope().get() instanceof ThisExpr)) {
                continue;
            }
            pickHelper(helpers, call).ifPresent(h -> out.addAll(extract(h.getBody().orElseThrow())));
        }
        return out;
    }

    static boolean isTest(MethodDeclaration m) {
        return m.getAnnotations().stream().anyMatch(AssertionExtractor::isTestAnnotation);
    }

    private static boolean isTestAnnotation(AnnotationExpr a) {
        return TEST_ANNOTATIONS.contains(simpleName(a));
    }

    static String simpleName(AnnotationExpr a) {
        String n = a.getNameAsString();
        return n.substring(n.lastIndexOf('.') + 1);
    }

    static Optional<TypeDeclaration<?>> enclosingType(Node node) {
        Optional<Node> p = node.getParentNode();
        while (p.isPresent()) {
            if (p.get() instanceof TypeDeclaration<?> t) {
                return Optional.of(t);
            }
            p = p.get().getParentNode();
        }
        return Optional.empty();
    }

    private static Optional<MethodDeclaration> pickHelper(List<MethodDeclaration> helpers, MethodCallExpr call) {
        String name = call.getNameAsString();
        List<MethodDeclaration> byName = helpers.stream().filter(h -> h.getNameAsString().equals(name)).toList();
        if (byName.isEmpty()) {
            return Optional.empty();
        }
        return byName.stream()
                .filter(h -> h.getParameters().size() == call.getArguments().size())
                .findFirst()
                .or(() -> Optional.of(byName.get(0)));
    }

    // ------------------------------------------------------------------ classification

    /** Strength if {@code call} is the root of an assertion, empty if it is not an assertion. */
    static Optional<AssertionStrength> classify(MethodCallExpr call) {
        if (!staticLike(call)) {
            return Optional.empty();
        }
        String name = call.getNameAsString();
        List<Expression> args = call.getArguments();
        if (JUNIT_STRONG.contains(name) || MOCKITO_STRONG.contains(name)) {
            return Optional.of(AssertionStrength.STRONG);
        }
        if (JUNIT_WEAK.contains(name)) {
            return Optional.of(AssertionStrength.WEAK);
        }
        if ((name.equals("assertTrue") || name.equals("assertFalse")) && !args.isEmpty()) {
            Expression cond = args.size() >= 2 && isStringLiteral(args.get(0)) ? args.get(1) : args.get(0);
            return Optional.of(condition(cond, name.equals("assertTrue")));
        }
        if (name.equals("assertThat") && args.size() >= 2) {
            if (args.size() == 2 && isStringLiteral(args.get(0))) { // Hamcrest assertThat(reason, boolean)
                return Optional.of(condition(args.get(1), true));
            }
            return Optional.of(isWeakMatcher(args.get(args.size() - 1)) ? AssertionStrength.WEAK : AssertionStrength.STRONG);
        }
        if (name.equals("assertThatThrownBy") || (name.startsWith("assertThat") && name.contains("Exception"))) {
            return Optional.of(AssertionStrength.STRONG);
        }
        if (name.startsWith("assertThat")) {
            return Optional.of(assertJ(args.isEmpty() ? null : args.get(0), chain(call)));
        }
        if (name.equals("verify") && !args.isEmpty()) { // Mockito verify(mock[, mode])
            return Optional.of(mockitoVerify(call));
        }
        return Optional.empty();
    }

    private static boolean staticLike(MethodCallExpr call) {
        return call.getScope().map(s -> s instanceof NameExpr || s instanceof FieldAccessExpr || s instanceof ThisExpr)
                .orElse(true);
    }

    /** Names of calls chained onto {@code call}: {@code assertThat(x).as("d").isEqualTo(y)} → [as, isEqualTo]. */
    private static List<String> chain(MethodCallExpr call) {
        List<String> names = new ArrayList<>();
        Node cur = call;
        while (cur.getParentNode().orElse(null) instanceof MethodCallExpr p
                && p.getScope().isPresent() && p.getScope().get() == cur) {
            names.add(p.getNameAsString());
            cur = p;
        }
        return names;
    }

    private static AssertionStrength assertJ(Expression subject, List<String> chain) {
        List<String> real = chain.stream().filter(n -> !ASSERTJ_MODIFIERS.contains(n)).toList();
        if (real.isEmpty()) {
            return AssertionStrength.NONE;
        }
        if (subject instanceof BooleanLiteralExpr || subject instanceof NullLiteralExpr) {
            return AssertionStrength.WEAK;
        }
        if (subject != null && real.size() == 1 && (real.get(0).equals("isTrue") || real.get(0).equals("isFalse"))) {
            return condition(subject, real.get(0).equals("isTrue"));
        }
        return ASSERTJ_WEAK.containsAll(real) ? AssertionStrength.WEAK : AssertionStrength.STRONG;
    }

    private static boolean isWeakMatcher(Expression e) {
        if (!(e instanceof MethodCallExpr m)) {
            return false;
        }
        String n = m.getNameAsString();
        List<Expression> a = m.getArguments();
        if (n.equals("notNullValue") || n.equals("anything")) {
            return true;
        }
        if ((n.equals("is") || n.equals("describedAs")) && !a.isEmpty()) {
            return isWeakMatcher(a.get(a.size() - 1));
        }
        if (n.equals("not") && a.size() == 1 && a.get(0) instanceof MethodCallExpr inner) {
            String in = inner.getNameAsString();
            return in.equals("nullValue") || in.equals("empty") || in.equals("emptyString")
                    || in.equals("emptyIterable") || in.equals("anEmptyMap") || in.equals("emptyOrNullString");
        }
        return (n.equals("greaterThan") || n.equals("greaterThanOrEqualTo")) && a.size() == 1 && isZero(a.get(0));
    }

    private static AssertionStrength mockitoVerify(MethodCallExpr verify) {
        if (!(verify.getParentNode().orElse(null) instanceof MethodCallExpr p)
                || p.getScope().isEmpty() || p.getScope().get() != verify) {
            return AssertionStrength.NONE;
        }
        List<Expression> args = p.getArguments();
        boolean loose = args.stream().allMatch(a -> a instanceof MethodCallExpr m
                && (m.getNameAsString().startsWith("any") || m.getNameAsString().equals("notNull")
                || m.getNameAsString().equals("isNotNull")));
        return loose ? AssertionStrength.WEAK : AssertionStrength.STRONG;
    }

    /**
     * Grades a boolean condition that is expected to be {@code expected}. Loose checks are WEAK:
     * literal, {@code x != null}, {@code x > 0}, {@code x >= 0}, {@code !isEmpty()}/{@code !isBlank()},
     * {@code isPresent()}, and their negations (via {@code !} or assertFalse).
     */
    static AssertionStrength condition(Expression cond, boolean expected) {
        Expression e = cond;
        boolean positive = expected;
        while (true) {
            if (e instanceof EnclosedExpr en) {
                e = en.getInner();
            } else if (e instanceof UnaryExpr u && u.getOperator() == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
                positive = !positive;
                e = u.getExpression();
            } else if (e instanceof LambdaExpr l && l.getBody() instanceof ExpressionStmt s) {
                e = s.getExpression();
            } else {
                break;
            }
        }
        if (e instanceof BooleanLiteralExpr) {
            return AssertionStrength.WEAK;
        }
        if (e instanceof BinaryExpr b) {
            BinaryExpr.Operator op = positive ? b.getOperator() : negate(b.getOperator());
            if (op == null) {
                return AssertionStrength.STRONG;
            }
            Expression l = b.getLeft();
            Expression r = b.getRight();
            boolean loose = (op == BinaryExpr.Operator.NOT_EQUALS && (l instanceof NullLiteralExpr || r instanceof NullLiteralExpr))
                    || ((op == BinaryExpr.Operator.GREATER || op == BinaryExpr.Operator.GREATER_EQUALS) && isZero(r))
                    || ((op == BinaryExpr.Operator.LESS || op == BinaryExpr.Operator.LESS_EQUALS) && isZero(l));
            return loose ? AssertionStrength.WEAK : AssertionStrength.STRONG;
        }
        if (e instanceof MethodCallExpr m) {
            String n = m.getNameAsString();
            if (!positive && (n.equals("isEmpty") || n.equals("isBlank"))) {
                return AssertionStrength.WEAK;
            }
            if (positive && n.equals("isPresent")) {
                return AssertionStrength.WEAK;
            }
        }
        return AssertionStrength.STRONG;
    }

    private static BinaryExpr.Operator negate(BinaryExpr.Operator op) {
        return switch (op) {
            case EQUALS -> BinaryExpr.Operator.NOT_EQUALS;
            case NOT_EQUALS -> BinaryExpr.Operator.EQUALS;
            case GREATER -> BinaryExpr.Operator.LESS_EQUALS;
            case GREATER_EQUALS -> BinaryExpr.Operator.LESS;
            case LESS -> BinaryExpr.Operator.GREATER_EQUALS;
            case LESS_EQUALS -> BinaryExpr.Operator.GREATER;
            default -> null;
        };
    }

    private static boolean isZero(Expression e) {
        return e.isLiteralExpr() && !(e instanceof StringLiteralExpr) && ZERO.matcher(e.toString()).matches();
    }

    private static boolean isStringLiteral(Expression e) {
        return e instanceof StringLiteralExpr || e instanceof TextBlockLiteralExpr;
    }

    private static int line(Node n) {
        return n.getBegin().map(p -> p.line).orElse(0);
    }
}
