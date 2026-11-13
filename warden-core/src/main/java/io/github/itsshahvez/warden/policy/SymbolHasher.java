package io.github.itsshahvez.warden.policy;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.printer.DefaultPrettyPrinter;
import com.github.javaparser.printer.configuration.DefaultConfigurationOption;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration.ConfigOption;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Content hash of a finding's symbol in the current working tree, so a waiver only covers the code a
 * human actually looked at. Comments and formatting do not change the hash.
 * <ul>
 *   <li>{@code Class.method} (nested: {@code Outer.Inner.method}) → the method body(ies), all overloads;</li>
 *   <li>{@code Class} → the whole printed type;</li>
 *   <li>a file path ({@code a/B.java}, or anything with {@code /}) → the LF-normalized file;</li>
 *   <li>not found → {@link #DELETED}.</li>
 * </ul>
 * Lookup tries the finding's file first, then every {@code *.java} under the root (skipping
 * {@code target/}, {@code .git/}, {@code .warden/}, {@code node_modules/}).
 */
public final class SymbolHasher {

    public static final String DELETED = "DELETED";
    private static final Set<String> SKIP_DIRS = Set.of(".git", "target", ".warden", "node_modules");

    private final Path root;
    private final JavaParser parser = new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
    private final DefaultPrettyPrinter printer;
    private List<Path> allJava;

    public SymbolHasher(Path root) {
        this.root = root;
        DefaultPrinterConfiguration cfg = new DefaultPrinterConfiguration();
        cfg.removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_COMMENTS));
        cfg.removeOption(new DefaultConfigurationOption(ConfigOption.PRINT_JAVADOC));
        printer = new DefaultPrettyPrinter(cfg);
    }

    /** @param hintFile repo-relative file the symbol probably lives in; may be {@code null} */
    public String hash(String symbol, String hintFile) {
        if (symbol.contains("/") || symbol.endsWith(".java")) {
            Path f = root.resolve(symbol);
            try {
                return Files.isRegularFile(f) ? sha(Files.readString(f, StandardCharsets.UTF_8).replace("\r\n", "\n")) : DELETED;
            } catch (IOException e) {
                return DELETED;
            }
        }
        String simple = lastTypeCandidate(symbol);
        if (hintFile != null && !hintFile.isBlank()) {
            Optional<String> h = hashIn(root.resolve(hintFile), symbol, simple);
            if (h.isPresent()) {
                return h.get();
            }
        }
        for (Path p : allJava()) {
            Optional<String> h = hashIn(p, symbol, simple);
            if (h.isPresent()) {
                return h.get();
            }
        }
        return DELETED;
    }

    private Optional<String> hashIn(Path file, String symbol, String simple) {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        String src;
        try {
            src = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return Optional.empty();
        }
        if (!src.contains(simple)) {
            return Optional.empty();
        }
        ParseResult<CompilationUnit> r;
        try {
            r = parser.parse(src);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (r.getResult().isEmpty()) {
            return Optional.empty();
        }
        CompilationUnit cu = r.getResult().get();
        List<String> bodies = new ArrayList<>();
        for (MethodDeclaration m : cu.findAll(MethodDeclaration.class)) {
            String chain = typeChain(m);
            if (chain != null && symbol.equals(chain + "." + m.getNameAsString())) {
                bodies.add(m.getBody().map(printer::print).orElse(""));
            }
        }
        if (!bodies.isEmpty()) {
            return Optional.of(sha(String.join("\n", bodies)));
        }
        for (TypeDeclaration<?> t : cu.findAll(TypeDeclaration.class)) {
            if (symbol.equals(typeChainOf(t))) {
                return Optional.of(sha(printer.print(t)));
            }
        }
        return Optional.empty();
    }

    /** {@code Outer.Inner} for a method's enclosing named types, or {@code null} inside anonymous/local classes. */
    private static String typeChain(MethodDeclaration m) {
        Optional<Node> p = m.getParentNode();
        if (p.isEmpty() || !(p.get() instanceof TypeDeclaration<?> t)) {
            return null;
        }
        return typeChainOf(t);
    }

    private static String typeChainOf(TypeDeclaration<?> t) {
        List<String> names = new ArrayList<>();
        Node n = t;
        while (n != null) {
            if (n instanceof TypeDeclaration<?> td) {
                names.add(0, td.getNameAsString());
            } else if (!(n instanceof CompilationUnit)) {
                return null; // local/anonymous
            }
            n = n.getParentNode().orElse(null);
        }
        return names.stream().collect(Collectors.joining("."));
    }

    /** Text that must appear in a file holding {@code symbol}: its first type name. */
    private static String lastTypeCandidate(String symbol) {
        int dot = symbol.indexOf('.');
        return dot < 0 ? symbol : symbol.substring(0, dot);
    }

    private List<Path> allJava() {
        if (allJava != null) {
            return allJava;
        }
        List<Path> out = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return !dir.equals(root) && SKIP_DIRS.contains(String.valueOf(dir.getFileName()))
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (file.getFileName().toString().endsWith(".java")) {
                        out.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            // best effort: whatever was collected
        }
        out.sort(null);
        allJava = out;
        return out;
    }

    static String sha(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
