package io.github.itsshahvez.warden.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A path glob over {@code /}-separated, cwd-relative paths.
 * <ul>
 *   <li>{@code **}{@code /} matches zero or more whole directories (so {@code **}{@code /x} also
 *       matches a root-level {@code x}; {@link java.nio.file.PathMatcher} requires at least one).</li>
 *   <li>{@code **} elsewhere matches anything, including {@code /}.</li>
 *   <li>{@code *} matches within one segment, {@code ?} one non-{@code /} character.</li>
 * </ul>
 */
public final class Glob {

    private static final String REGEX_META = "\\.[]{}()+-^$|";

    private final String glob;
    private final Pattern pattern;
    private final String literalPrefix;

    public Glob(String glob, boolean caseInsensitive) {
        Objects.requireNonNull(glob, "glob");
        String g = glob.strip().replace('\\', '/');
        while (g.startsWith("./")) {
            g = g.substring(2);
        }
        if (g.isEmpty()) {
            throw new IllegalArgumentException("empty glob");
        }
        this.glob = g;
        int flags = caseInsensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
        this.pattern = Pattern.compile(toRegex(g), flags);
        this.literalPrefix = literalPrefix(g);
    }

    public boolean matches(String relativePath) {
        return pattern.matcher(relativePath).matches();
    }

    /**
     * The leading run of wildcard-free segments, e.g. {@code .claude} for {@code .claude/**};
     * empty for globs that start with a wildcard such as {@code **}{@code /fixtures/**}.
     */
    public String literalPrefix() {
        return literalPrefix;
    }

    public static boolean hasWildcard(String s) {
        return s.indexOf('*') >= 0 || s.indexOf('?') >= 0 || s.indexOf('[') >= 0;
    }

    @Override
    public String toString() {
        return glob;
    }

    private static String toRegex(String g) {
        StringBuilder re = new StringBuilder();
        int n = g.length();
        int i = 0;
        while (i < n) {
            char c = g.charAt(i);
            if (c == '*') {
                if (i + 1 < n && g.charAt(i + 1) == '*') {
                    boolean segmentStart = i == 0 || g.charAt(i - 1) == '/';
                    if (segmentStart && i + 2 < n && g.charAt(i + 2) == '/') {
                        re.append("(?:.*/)?");
                        i += 3;
                    } else {
                        re.append(".*");
                        i += 2;
                    }
                } else {
                    re.append("[^/]*");
                    i++;
                }
            } else if (c == '?') {
                re.append("[^/]");
                i++;
            } else {
                if (REGEX_META.indexOf(c) >= 0) {
                    re.append('\\');
                }
                re.append(c);
                i++;
            }
        }
        return re.toString();
    }

    private static String literalPrefix(String g) {
        List<String> literal = new ArrayList<>();
        for (String seg : g.split("/")) {
            if (hasWildcard(seg)) {
                break;
            }
            literal.add(seg);
        }
        return String.join("/", literal);
    }
}
