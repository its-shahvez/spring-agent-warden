package io.github.itsshahvez.warden.analyzer.spring;

import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.BooleanLiteralExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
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
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Method-security and validation annotations removed from code that still exists ({@code src/main},
 * name-based). Methods are matched by {@code Class.method(ParamTypes)}; a deleted method is never reported.
 * <ul>
 *   <li>S004 BLOCK: {@code @PreAuthorize/@PostAuthorize/@Secured/@RolesAllowed} removed and the method is
 *       now unprotected (its own annotations + its class's). Removing it from a class reports {@code Class},
 *       unless every remaining method now carries its own.</li>
 *   <li>S005 WARN: {@code @EnableMethodSecurity/@EnableGlobalMethodSecurity/@EnableReactiveMethodSecurity}
 *       removed from a class that still exists, or one of its features (prePost/secured/jsr250) turned off,
 *       unless the ChangeSet enables that feature elsewhere.</li>
 *   <li>S006 WARN: {@code @Valid/@Validated/@Transactional} removed from an existing method, one of its
 *       parameters (by position), or class. Moving it from method to class is not reported.</li>
 * </ul>
 */
public final class MethodSecurityAnalyzer implements Analyzer {

    static final Set<String> SECURED = Set.of("PreAuthorize", "PostAuthorize", "Secured", "RolesAllowed");
    static final Set<String> ENABLE = Set.of("EnableMethodSecurity", "EnableGlobalMethodSecurity",
            "EnableReactiveMethodSecurity");
    static final Set<String> GUARDS = Set.of("Valid", "Validated", "Transactional");
    private static final Set<String> PARAM_GUARDS = Set.of("Valid", "Validated");

    private record MethodInfo(String symbol, String classSymbol, String file, int line,
                              Set<String> annotations, List<Set<String>> paramAnnotations) {
    }

    private record ClassInfo(String symbol, String file, int line, Set<String> annotations, Set<String> features,
                             List<String> methodKeys) {
    }

    private record Side(Map<String, MethodInfo> methods, Map<String, ClassInfo> classes) {
        Set<String> allFeatures() {
            Set<String> out = new TreeSet<>();
            classes.values().forEach(c -> out.addAll(c.features()));
            return out;
        }
    }

    @Override
    public List<Finding> analyze(ChangeSet changes) {
        Side before = collect(JavaSources.parse(changes, true));
        Side after = collect(JavaSources.parse(changes, false));
        List<Finding> out = new ArrayList<>();
        s004(before, after, out);
        s005(before, after, out);
        s006(before, after, out);
        return JavaSources.dedupe(out);
    }

    private static Side collect(List<Unit> units) {
        Map<String, MethodInfo> methods = new LinkedHashMap<>();
        Map<String, ClassInfo> classes = new LinkedHashMap<>();
        for (Unit u : units) {
            for (TypeDeclaration<?> t : u.cu().findAll(TypeDeclaration.class)) {
                String sym = JavaSources.typeSymbol(t);
                if (sym == null) {
                    continue;
                }
                List<String> keys = new ArrayList<>();
                for (MethodDeclaration m : t.getMethods()) {
                    String key = JavaSources.methodKey(m);
                    keys.add(key);
                    methods.putIfAbsent(key, new MethodInfo(JavaSources.methodSymbol(m), sym, u.file(),
                            JavaSources.line(m), names(m.getAnnotations()),
                            m.getParameters().stream().map(Parameter::getAnnotations).map(MethodSecurityAnalyzer::names).toList()));
                }
                classes.putIfAbsent(sym, new ClassInfo(sym, u.file(), JavaSources.line(t), names(t.getAnnotations()),
                        features(t.getAnnotations()), keys));
            }
        }
        return new Side(methods, classes);
    }

    private static Set<String> names(List<AnnotationExpr> annotations) {
        return annotations.stream().map(JavaSources::simpleName).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Method-security features an enable annotation turns on, with each annotation's own defaults:
     * {@code @EnableMethodSecurity} prePost on; {@code @EnableGlobalMethodSecurity} everything off.
     * A non-literal value counts as on (never guess a downgrade).
     */
    static Set<String> features(List<AnnotationExpr> annotations) {
        Set<String> out = new TreeSet<>();
        for (AnnotationExpr a : annotations) {
            String n = JavaSources.simpleName(a);
            if (!ENABLE.contains(n)) {
                continue;
            }
            Map<String, Boolean> f = new LinkedHashMap<>();
            f.put("prePostEnabled", !n.equals("EnableGlobalMethodSecurity"));
            f.put("securedEnabled", false);
            f.put("jsr250Enabled", false);
            if (a instanceof NormalAnnotationExpr na) {
                for (MemberValuePair p : na.getPairs()) {
                    if (f.containsKey(p.getNameAsString())) {
                        f.put(p.getNameAsString(), !(p.getValue() instanceof BooleanLiteralExpr b) || b.getValue());
                    }
                }
            }
            f.forEach((k, on) -> {
                if (on) {
                    out.add(k);
                }
            });
            out.add("enabled"); // the annotation itself (reactive/other features)
        }
        return out;
    }

    private static Set<String> only(Set<String> names, Set<String> keep) {
        Set<String> out = new TreeSet<>(names);
        out.retainAll(keep);
        return out;
    }

    // ---- S004 ------------------------------------------------------------------------------------

    private static void s004(Side before, Side after, List<Finding> out) {
        Set<String> classesReported = new LinkedHashSet<>();
        for (ClassInfo was : before.classes().values()) {
            ClassInfo now = after.classes().get(was.symbol());
            if (now == null || only(was.annotations(), SECURED).isEmpty() || !only(now.annotations(), SECURED).isEmpty()) {
                continue;
            }
            boolean allCovered = now.methodKeys().stream()
                    .allMatch(k -> !only(after.methods().get(k).annotations(), SECURED).isEmpty());
            if (!allCovered) {
                classesReported.add(was.symbol());
                out.add(new Finding("S004", Severity.BLOCK, now.file(), now.line(), now.symbol(),
                        only(was.annotations(), SECURED).stream().map(s -> "@" + s).collect(Collectors.joining(", "))
                                + " was removed from class " + now.symbol() + "; its methods are now unprotected.",
                        "Restore the annotation. If access rules really change, ask a human to review."));
            }
        }
        for (Map.Entry<String, MethodInfo> e : before.methods().entrySet()) {
            MethodInfo was = e.getValue();
            MethodInfo now = after.methods().get(e.getKey());
            Set<String> own = only(was.annotations(), SECURED);
            if (now == null || own.isEmpty() || classesReported.contains(now.classSymbol())) {
                continue;
            }
            ClassInfo nowClass = after.classes().get(now.classSymbol());
            boolean stillProtected = !only(now.annotations(), SECURED).isEmpty()
                    || (nowClass != null && !only(nowClass.annotations(), SECURED).isEmpty());
            if (!stillProtected) {
                out.add(new Finding("S004", Severity.BLOCK, now.file(), now.line(), now.symbol(),
                        own.stream().map(s -> "@" + s).collect(Collectors.joining(", "))
                                + " was removed from " + now.symbol() + ", which still exists and is now unprotected.",
                        "Restore the annotation. If access rules really change, ask a human to review."));
            }
        }
    }

    // ---- S005 ------------------------------------------------------------------------------------

    private static void s005(Side before, Side after, List<Finding> out) {
        Set<String> enabledAnywhere = after.allFeatures();
        for (ClassInfo was : before.classes().values()) {
            ClassInfo now = after.classes().get(was.symbol());
            if (now == null || was.features().isEmpty()) {
                continue;
            }
            Set<String> lost = new TreeSet<>(was.features());
            lost.removeAll(enabledAnywhere);
            if (lost.isEmpty()) {
                continue;
            }
            String what = lost.contains("enabled")
                    ? "method security (" + only(was.annotations(), ENABLE).stream().map(s -> "@" + s)
                            .collect(Collectors.joining(", ")) + ") was removed from " + now.symbol()
                    : String.join(", ", lost) + " was turned off on " + now.symbol();
            out.add(new Finding("S005", Severity.WARN, now.file(), now.line(), now.symbol(),
                    "Method security weakened: " + what + "; @PreAuthorize/@Secured/@RolesAllowed may no longer be enforced.",
                    "Restore the annotation and its settings."));
        }
    }

    // ---- S006 ------------------------------------------------------------------------------------

    private static void s006(Side before, Side after, List<Finding> out) {
        for (Map.Entry<String, MethodInfo> e : before.methods().entrySet()) {
            MethodInfo was = e.getValue();
            MethodInfo now = after.methods().get(e.getKey());
            if (now == null) {
                continue;
            }
            ClassInfo nowClass = after.classes().get(now.classSymbol());
            Set<String> removed = only(was.annotations(), GUARDS);
            removed.removeAll(now.annotations());
            if (nowClass != null) {
                removed.removeAll(nowClass.annotations()); // moved up to the class
            }
            List<String> what = new ArrayList<>();
            removed.forEach(a -> what.add("@" + a));
            if (was.paramAnnotations().size() == now.paramAnnotations().size()) {
                for (int i = 0; i < was.paramAnnotations().size(); i++) {
                    Set<String> p = only(was.paramAnnotations().get(i), PARAM_GUARDS);
                    p.removeAll(now.paramAnnotations().get(i));
                    final int idx = i;
                    p.forEach(a -> what.add("@" + a + " on parameter " + (idx + 1)));
                }
            }
            if (!what.isEmpty()) {
                out.add(s006(now.file(), now.line(), now.symbol(), what));
            }
        }
        for (ClassInfo was : before.classes().values()) {
            ClassInfo now = after.classes().get(was.symbol());
            if (now == null) {
                continue;
            }
            Set<String> removed = only(was.annotations(), Set.of("Validated", "Transactional"));
            removed.removeAll(now.annotations());
            if (!removed.isEmpty()) {
                out.add(s006(now.file(), now.line(), now.symbol(), removed.stream().map(a -> "@" + a).toList()));
            }
        }
    }

    private static Finding s006(String file, int line, String symbol, List<String> what) {
        return new Finding("S006", Severity.WARN, file, line, symbol,
                String.join(", ", what) + " removed from " + symbol + ".",
                "Restore it; removing validation or a transaction boundary to make a test pass hides a real bug.");
    }
}
