package io.github.itsshahvez.warden.guard;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Decides whether a path an agent wants to change is protected. {@link #DEFAULTS} are always
 * protected; callers add more globs (e.g. {@code --protect}). Globs are cwd-relative.
 */
public final class ProtectedPathGuard {

    /** Always protected, whatever the configuration says. */
    public static final List<String> DEFAULTS = List.of(".claude/**", ".warden/**", "warden.yaml", "warden-waivers.yaml");

    private static final Set<String> SKIP_DIRS = Set.of(".git", "target", "node_modules");
    private static final int MAX_SEARCH_DEPTH = 12;

    private final PathNormalizer paths;
    private final List<Glob> globs;

    public ProtectedPathGuard(PathNormalizer paths, List<String> extraGlobs) {
        this.paths = Objects.requireNonNull(paths, "paths");
        List<Glob> all = new ArrayList<>();
        for (String g : DEFAULTS) {
            all.add(new Glob(g, paths.caseInsensitive()));
        }
        for (String g : extraGlobs) {
            all.add(new Glob(g, paths.caseInsensitive()));
        }
        this.globs = List.copyOf(all);
    }

    public PathNormalizer paths() {
        return paths;
    }

    /** The glob protecting {@code rawPath} itself, if any. Use for single-file edits. */
    public Optional<String> protectedBy(String rawPath) {
        Optional<String> rel = paths.toRelative(rawPath);
        if (rel.isEmpty()) {
            return Optional.empty();
        }
        for (Glob g : globs) {
            if (g.matches(rel.get())) {
                return Optional.of(g.toString());
            }
        }
        return Optional.empty();
    }

    /**
     * Like {@link #protectedBy}, but also true when {@code rawPath} is a directory (or a shell
     * wildcard) that would take protected files with it, e.g. {@code .}, {@code .claude},
     * {@code warden-core/src}. Use for recursive/destructive commands ({@code rm -r},
     * {@code git checkout .}). Globs that start with a wildcard are checked against the real
     * filesystem below that directory.
     */
    public Optional<String> coveredBy(String rawPath) {
        Optional<String> direct = protectedBy(rawPath);
        if (direct.isPresent()) {
            return direct;
        }
        Optional<String> relOpt = paths.toRelative(rawPath);
        if (relOpt.isEmpty()) {
            return Optional.empty();
        }
        String rel = relOpt.get();
        boolean wildcard = Glob.hasWildcard(rel);
        Glob argGlob = wildcard ? new Glob(rel, paths.caseInsensitive()) : null;
        String searchDir = wildcard ? dirBeforeWildcard(rel) : rel;

        for (Glob g : globs) {
            String prefix = g.literalPrefix();
            if (!prefix.isEmpty()) {
                if (wildcard ? matchesSelfOrAncestor(argGlob, prefix) : isSelfOrAncestor(rel, prefix)) {
                    return Optional.of(g.toString());
                }
            } else if (containsMatch(searchDir, g)) {
                return Optional.of(g.toString());
            }
        }
        return Optional.empty();
    }

    private boolean isSelfOrAncestor(String dir, String path) {
        if (dir.equals(".")) {
            return true;
        }
        String d = norm(dir);
        String p = norm(path);
        return p.equals(d) || p.startsWith(d + "/");
    }

    private static boolean matchesSelfOrAncestor(Glob argGlob, String path) {
        String[] segs = path.split("/");
        StringBuilder cur = new StringBuilder();
        for (String seg : segs) {
            if (cur.length() > 0) {
                cur.append('/');
            }
            cur.append(seg);
            if (argGlob.matches(cur.toString())) {
                return true;
            }
        }
        return false;
    }

    private static String dirBeforeWildcard(String rel) {
        int w = firstWildcard(rel);
        int slash = rel.lastIndexOf('/', w);
        return slash <= 0 ? "." : rel.substring(0, slash);
    }

    private static int firstWildcard(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '*' || c == '?' || c == '[') {
                return i;
            }
        }
        return s.length();
    }

    private String norm(String s) {
        return paths.caseInsensitive() ? s.toLowerCase(Locale.ROOT) : s;
    }

    /** True when some existing file or directory under {@code relDir} matches {@code glob}. */
    private boolean containsMatch(String relDir, Glob glob) {
        Path base = Path.of(paths.cwd());
        Path start = relDir.equals(".") ? base : base.resolve(relDir);
        if (!Files.isDirectory(start)) {
            return false;
        }
        boolean[] found = {false};
        try {
            Files.walkFileTree(start, EnumSet.noneOf(FileVisitOption.class), MAX_SEARCH_DEPTH, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(start) && SKIP_DIRS.contains(String.valueOf(dir.getFileName()))) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return check(dir);
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    return check(file);
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }

                private FileVisitResult check(Path p) {
                    String rel = base.relativize(p).toString().replace('\\', '/');
                    if (!rel.isEmpty() && (glob.matches(rel) || glob.matches(rel + "/"))) {
                        found[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            return false;
        }
        return found[0];
    }
}
