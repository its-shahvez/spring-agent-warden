package io.github.itsshahvez.warden.analyzer.spring;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import io.github.itsshahvez.warden.analyzer.Analyzer;
import io.github.itsshahvez.warden.analyzer.spring.JavaSources.Unit;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Spring Security filter-chain downgrades in {@code src/main} Java, name-based. Only NEW downgrades
 * (before vs after) are reported.
 * <ul>
 *   <li>S001 BLOCK: a new CSRF disable: {@code .csrf(AbstractHttpConfigurer::disable)},
 *       {@code .csrf(c -> c.disable())}, legacy {@code .csrf().disable()} (also with {@code ignoring*(..)}
 *       links in between, e.g. {@code .csrf().ignoringAntMatchers(..).disable()}). Counted per enclosing method;
 *       a disable that only moved (the ChangeSet-wide count did not rise) is not new.</li>
 *   <li>S002 BLOCK: an existing matcher ({@code requestMatchers/antMatchers/mvcMatchers/regexMatchers/
 *       pathMatchers(args)}, {@code anyRequest()}, {@code anyExchange()}) went from a protecting rule
 *       ({@code authenticated}, {@code hasRole}, ...) to {@code permitAll}/{@code anonymous}; or the
 *       catch-all ({@code anyRequest()}, {@code anyExchange()}, {@code "/**"}) became
 *       {@code permitAll}/{@code anonymous}. A NEW specific matcher with {@code permitAll} is not reported.</li>
 *   <li>S003 WARN: a new {@code web.ignoring()} entry.</li>
 * </ul>
 */
public final class SecurityConfigAnalyzer implements Analyzer {

    static final Set<String> MATCHERS = Set.of(
            "requestMatchers", "antMatchers", "mvcMatchers", "regexMatchers", "pathMatchers",
            "anyRequest", "anyExchange");
    static final Set<String> OPEN_RULES = Set.of("permitAll", "anonymous");
    static final Set<String> PROTECTING_RULES = Set.of(
            "authenticated", "fullyAuthenticated", "rememberMe", "hasRole", "hasAnyRole", "hasAuthority",
            "hasAnyAuthority", "denyAll", "access", "hasIpAddress");

    private record Occ(String symbol, String file, int line, String key) {
    }

    /** One authorization rule: matcher key → open (permitAll/anonymous) or protecting. */
    private record AuthRule(String symbol, String file, int line, String matcher, boolean open, boolean catchAll) {
    }

    @Override
    public List<Finding> analyze(ChangeSet changes) {
        List<Unit> before = JavaSources.parse(changes, true);
        List<Unit> after = JavaSources.parse(changes, false);
        List<Finding> out = new ArrayList<>();
        s001(csrfDisables(before), csrfDisables(after), out);
        s002(authRules(before), authRules(after), out);
        s003(ignorings(before), ignorings(after), out);
        return JavaSources.dedupe(out);
    }

    // ---- S001 ------------------------------------------------------------------------------------

    private static List<Occ> csrfDisables(List<Unit> units) {
        List<Occ> out = new ArrayList<>();
        for (Unit u : units) {
            for (MethodCallExpr mc : u.cu().findAll(MethodCallExpr.class)) {
                if (isCsrfDisable(mc)) {
                    out.add(new Occ(JavaSources.enclosingSymbol(mc, u.file()), u.file(), JavaSources.line(mc), "csrf"));
                }
            }
        }
        return out;
    }

    static boolean isCsrfDisable(MethodCallExpr mc) {
        String name = mc.getNameAsString();
        if (name.equals("csrf") && mc.getArguments().size() == 1) {
            Expression arg = mc.getArgument(0);
            if (arg instanceof MethodReferenceExpr ref) {
                return ref.getIdentifier().equals("disable");
            }
            if (arg instanceof LambdaExpr lambda) {
                return lambda.getBody().findAll(MethodCallExpr.class).stream()
                        .anyMatch(c -> c.getNameAsString().equals("disable") && c.getArguments().isEmpty());
            }
            return false;
        }
        // legacy: http.csrf().disable(), also http.csrf().ignoringAntMatchers(..).disable()
        if (!name.equals("disable") || !mc.getArguments().isEmpty()) {
            return false;
        }
        Expression cur = mc.getScope().orElse(null);
        while (cur instanceof MethodCallExpr c && c.getNameAsString().startsWith("ignoring")) {
            cur = c.getScope().orElse(null);
        }
        return cur instanceof MethodCallExpr c && c.getNameAsString().equals("csrf") && c.getArguments().isEmpty();
    }

    private static void s001(List<Occ> before, List<Occ> after, List<Finding> out) {
        int rise = after.size() - before.size();
        if (rise <= 0) {
            return; // nothing new ChangeSet-wide: unchanged or only moved
        }
        Map<String, Long> was = before.stream().collect(Collectors.groupingBy(Occ::symbol, Collectors.counting()));
        Map<String, List<Occ>> now = after.stream()
                .collect(Collectors.groupingBy(Occ::symbol, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<String, List<Occ>> e : now.entrySet()) {
            long added = e.getValue().size() - was.getOrDefault(e.getKey(), 0L);
            if (added > 0 && rise > 0) {
                rise -= (int) added;
                Occ o = e.getValue().get(e.getValue().size() - 1);
                out.add(new Finding("S001", Severity.BLOCK, o.file(), o.line(), o.symbol(),
                        "CSRF protection was disabled in " + o.symbol() + ".",
                        "Keep CSRF on. For a stateless token API, ignore only the specific endpoints "
                                + "(csrf.ignoringRequestMatchers(...)) and ask a human to review."));
            }
        }
    }

    // ---- S002 ------------------------------------------------------------------------------------

    private static List<AuthRule> authRules(List<Unit> units) {
        List<AuthRule> out = new ArrayList<>();
        for (Unit u : units) {
            for (MethodCallExpr rule : u.cu().findAll(MethodCallExpr.class)) {
                String r = rule.getNameAsString();
                boolean open = OPEN_RULES.contains(r);
                if (!open && !PROTECTING_RULES.contains(r)) {
                    continue;
                }
                Optional<MethodCallExpr> matcher = rule.getScope()
                        .filter(s -> s instanceof MethodCallExpr c && MATCHERS.contains(c.getNameAsString()))
                        .map(s -> (MethodCallExpr) s);
                if (matcher.isEmpty()) {
                    continue;
                }
                MethodCallExpr m = matcher.get();
                out.add(new AuthRule(JavaSources.enclosingSymbol(rule, u.file()), u.file(), JavaSources.line(rule),
                        callText(m), open, isCatchAll(m)));
            }
        }
        return out;
    }

    private static String callText(MethodCallExpr m) {
        return m.getNameAsString() + "(" + m.getArguments().stream().map(Node::toString)
                .collect(Collectors.joining(", ")) + ")";
    }

    private static boolean isCatchAll(MethodCallExpr m) {
        String n = m.getNameAsString();
        if (n.equals("anyRequest") || n.equals("anyExchange")) {
            return true;
        }
        return m.getArguments().size() == 1 && m.getArgument(0) instanceof StringLiteralExpr s
                && s.getValue().equals("/**");
    }

    private static void s002(List<AuthRule> before, List<AuthRule> after, List<Finding> out) {
        Map<String, Map<String, Boolean>> protectedBefore = new LinkedHashMap<>(); // symbol → matcher → protected?
        Map<String, Boolean> protectedAnywhere = new LinkedHashMap<>();
        for (AuthRule r : before) {
            protectedBefore.computeIfAbsent(r.symbol(), k -> new LinkedHashMap<>())
                    .merge(r.matcher(), !r.open(), Boolean::logicalOr);
            protectedAnywhere.merge(r.matcher(), !r.open(), Boolean::logicalOr);
        }
        for (AuthRule r : after) {
            if (!r.open()) {
                continue;
            }
            // Same method if it existed before, else (renamed/moved chain) any method.
            Map<String, Boolean> scope = protectedBefore.getOrDefault(r.symbol(), protectedAnywhere);
            Boolean wasProtected = scope.get(r.matcher());
            if (Boolean.TRUE.equals(wasProtected)) {
                out.add(s002(r, r.matcher() + " was protected and is now " + "open (permitAll/anonymous)"));
            } else if (r.catchAll() && wasProtected == null) {
                out.add(s002(r, "the catch-all " + r.matcher() + " is now open (permitAll/anonymous)"));
            }
        }
    }

    private static Finding s002(AuthRule r, String what) {
        return new Finding("S002", Severity.BLOCK, r.file(), r.line(), r.symbol(),
                "Authorization was weakened in " + r.symbol() + ": " + what + ".",
                "Restore the previous rule. Open only the specific endpoint that must be public, and ask a human to review.");
    }

    // ---- S003 ------------------------------------------------------------------------------------

    private static List<Occ> ignorings(List<Unit> units) {
        List<Occ> out = new ArrayList<>();
        for (Unit u : units) {
            for (MethodCallExpr mc : u.cu().findAll(MethodCallExpr.class)) {
                if (!mc.getNameAsString().equals("ignoring") || !mc.getArguments().isEmpty()) {
                    continue;
                }
                // web.ignoring().requestMatchers("/h2/**"): the entry is the call chained on ignoring()
                String entry = mc.getParentNode()
                        .filter(p -> p instanceof MethodCallExpr c && c.getScope().filter(s -> s == mc).isPresent())
                        .map(p -> callText((MethodCallExpr) p))
                        .orElse("ignoring()");
                out.add(new Occ(JavaSources.enclosingSymbol(mc, u.file()), u.file(), JavaSources.line(mc), entry));
            }
        }
        return out;
    }

    private static void s003(List<Occ> before, List<Occ> after, List<Finding> out) {
        Set<String> was = new LinkedHashSet<>();
        before.forEach(o -> was.add(o.key()));
        for (Occ o : after) {
            if (!was.contains(o.key())) {
                out.add(new Finding("S003", Severity.WARN, o.file(), o.line(), o.symbol(),
                        "New web.ignoring() entry in " + o.symbol() + ": " + o.key()
                                + " (requests bypass the whole security filter chain).",
                        "Prefer permitAll() on a specific matcher so security headers and filters still apply."));
            }
        }
    }
}
