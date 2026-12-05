package io.github.itsshahvez.warden.analyzer.spring;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.FilePair;
import io.github.itsshahvez.warden.model.Finding;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Shared plumbing for the Spring Java analyzers: only {@code src/main} sources, name-based (no symbol
 * solver). Unparsable files are skipped silently: T000 already reports every unparsable {@code .java}.
 */
final class JavaSources {

    /** One parsed side (before or after) of a changed main source file. */
    record Unit(String file, CompilationUnit cu) {
    }

    private JavaSources() {
    }

    static boolean isMainSource(String path) {
        return path != null && (path.startsWith("src/main/") || path.contains("/src/main/"));
    }

    static boolean isMainJava(String path) {
        return isMainSource(path) && path.endsWith(".java");
    }

    /** Parsed before-sides ({@code before = true}) or after-sides of every changed {@code src/main} .java file. */
    static List<Unit> parse(ChangeSet changes, boolean before) {
        List<Unit> out = new ArrayList<>();
        JavaParser parser = new JavaParser(
                new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
        for (FilePair fp : changes.files()) {
            String path = before && fp.oldPath() != null ? fp.oldPath() : fp.path();
            String src = before ? fp.beforeSource() : fp.afterSource();
            if (src == null || !isMainJava(path)) {
                continue;
            }
            try {
                ParseResult<CompilationUnit> r = parser.parse(src);
                if (r.isSuccessful() && r.getResult().isPresent()) {
                    out.add(new Unit(path, r.getResult().get()));
                }
            } catch (RuntimeException e) {
                // unparsable: T000 reports it
            }
        }
        return out;
    }

    /** {@code Outer.Inner} for a named type, or {@code null} for local/anonymous types. */
    static String typeSymbol(TypeDeclaration<?> t) {
        List<String> names = new ArrayList<>();
        Node n = t;
        while (n != null) {
            if (n instanceof TypeDeclaration<?> td) {
                names.add(0, td.getNameAsString());
            } else if (!(n instanceof CompilationUnit)) {
                return null;
            }
            n = n.getParentNode().orElse(null);
        }
        return String.join(".", names);
    }

    /** {@code Class.method} for a method of a named type, or {@code null}. */
    static String methodSymbol(MethodDeclaration m) {
        Optional<Node> p = m.getParentNode();
        if (p.isEmpty() || !(p.get() instanceof TypeDeclaration<?> t)) {
            return null;
        }
        String type = typeSymbol(t);
        return type == null ? null : type + "." + m.getNameAsString();
    }

    /** {@code Class.method(ParamType,...)}: identity of a method across before/after (overloads differ). */
    static String methodKey(MethodDeclaration m) {
        String sym = methodSymbol(m);
        if (sym == null) {
            return null;
        }
        return sym + "(" + m.getParameters().stream().map(x -> x.getType().asString())
                .collect(Collectors.joining(",")) + ")";
    }

    /**
     * Symbol a node is reported under: the nearest enclosing method of a named type ({@code Class.method}),
     * else the nearest named type ({@code Class}), else the file.
     */
    static String enclosingSymbol(Node node, String file) {
        Node n = node;
        String type = null;
        while (n != null) {
            if (n instanceof MethodDeclaration m) {
                String s = methodSymbol(m);
                if (s != null) {
                    return s;
                }
            } else if (n instanceof TypeDeclaration<?> t && type == null) {
                type = typeSymbol(t);
            }
            n = n.getParentNode().orElse(null);
        }
        return type != null ? type : file;
    }

    static String simpleName(AnnotationExpr a) {
        String name = a.getNameAsString();
        return name.substring(name.lastIndexOf('.') + 1);
    }

    static int line(Node n) {
        return n.getBegin().map(p -> p.line).orElse(0);
    }

    /** One finding per rule + symbol (overloads and repeated occurrences collapse), first one wins. */
    static List<Finding> dedupe(List<Finding> findings) {
        Map<String, Finding> out = new LinkedHashMap<>();
        for (Finding f : findings) {
            out.putIfAbsent(f.ruleId() + " " + f.symbol(), f);
        }
        return new ArrayList<>(out.values());
    }
}
