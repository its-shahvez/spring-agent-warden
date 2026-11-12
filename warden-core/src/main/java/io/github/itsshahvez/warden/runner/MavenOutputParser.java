package io.github.itsshahvez.warden.runner;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compiler errors from Maven output. A compile failure writes no Surefire XML, so this is the only
 * signal. Matches {@code [ERROR] /C:/repo/src/Foo.java:[12,5] cannot find symbol} (and
 * {@code C:\...}, {@code /home/...}, relative), attaches the indented {@code symbol:}/
 * {@code location:} lines that follow, and de-duplicates (Maven prints the list twice).
 */
public final class MavenOutputParser {

    private static final Pattern ERROR = Pattern.compile("^\\[ERROR]\\s+(.+?\\.java):\\[(\\d+),(\\d+)]\\s*(.*)$");
    private static final Pattern DETAIL = Pattern.compile("^(?:\\[ERROR])?\\s{2,}(\\S.*)$");
    private static final Pattern WINDOWS_URI_PATH = Pattern.compile("^/[A-Za-z]:[/\\\\].*");

    private MavenOutputParser() {
    }

    public static List<CompileError> parse(String output, Path repoRoot) {
        Map<String, CompileError> unique = new LinkedHashMap<>();
        String[] lines = output.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            Matcher m = ERROR.matcher(lines[i].strip());
            if (!m.matches()) {
                continue;
            }
            List<String> details = new ArrayList<>();
            while (i + 1 < lines.length) {
                String next = lines[i + 1];
                Matcher d = DETAIL.matcher(next);
                if (ERROR.matcher(next.strip()).matches() || !d.matches()) {
                    break;
                }
                details.add(d.group(1).strip());
                i++;
            }
            CompileError e = new CompileError(relativize(m.group(1), repoRoot), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), m.group(4).strip(), String.join("\n", details));
            unique.putIfAbsent(e.file() + ":" + e.line() + ":" + e.column() + ":" + e.message(), e);
        }
        return List.copyOf(unique.values());
    }

    static String relativize(String raw, Path repoRoot) {
        String s = raw.strip();
        if (WINDOWS_URI_PATH.matcher(s).matches()) {
            s = s.substring(1);
        }
        try {
            Path p = Path.of(s);
            if (p.isAbsolute() && repoRoot != null) {
                Path root = repoRoot.toAbsolutePath().normalize();
                Path abs = p.normalize();
                if (abs.startsWith(root)) {
                    return root.relativize(abs).toString().replace('\\', '/');
                }
                // case-insensitive file systems (Windows): compare lower-cased string forms
                String rootStr = root.toString().replace('\\', '/').toLowerCase();
                String absStr = abs.toString().replace('\\', '/');
                if (absStr.toLowerCase().startsWith(rootStr + "/")) {
                    return absStr.substring(rootStr.length() + 1);
                }
            }
            return p.toString().replace('\\', '/');
        } catch (InvalidPathException e) {
            return s.replace('\\', '/');
        }
    }
}
