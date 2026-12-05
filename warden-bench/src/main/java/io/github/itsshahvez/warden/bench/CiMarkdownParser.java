package io.github.itsshahvez.warden.bench;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Parses the markdown that {@code warden verify --ci} prints: the {@code ## Warden: <STATUS>} headline and the
 * findings table {@code | Rule | Severity | Location | Symbol | Message |}. Cells escape {@code |} as {@code \|}.
 * Other sections (e.g. "New waivers in this PR") are ignored.
 */
final class CiMarkdownParser {

    static final String HEADLINE = "## Warden: ";
    static final String TABLE_HEADER = "| Rule | Severity | Location | Symbol | Message |";

    record Row(String rule, String severity, String file, int line, String symbol, String message) {
    }

    record Report(String status, List<Row> rows) {
    }

    private CiMarkdownParser() {
    }

    /** Empty when stdout holds no Warden report (Warden failed before printing one). */
    static Optional<Report> parse(String stdout) {
        String[] lines = stdout.replace("\r\n", "\n").split("\n");
        String status = null;
        int i = 0;
        for (; i < lines.length; i++) {
            if (lines[i].startsWith(HEADLINE)) {
                status = lines[i].substring(HEADLINE.length()).strip();
                break;
            }
        }
        if (status == null) {
            return Optional.empty();
        }
        List<Row> rows = new ArrayList<>();
        for (; i < lines.length; i++) {
            if (lines[i].strip().equals(TABLE_HEADER)) {
                i += 2; // header + |---|
                for (; i < lines.length && lines[i].startsWith("|"); i++) {
                    List<String> c = cells(lines[i]);
                    if (c.size() != 5) {
                        throw new BenchException("unexpected findings row: " + lines[i]);
                    }
                    String loc = unquote(c.get(2));
                    String file = loc;
                    int line = 0;
                    int colon = loc.lastIndexOf(':');
                    if (colon > 0 && colon < loc.length() - 1 && loc.substring(colon + 1).chars().allMatch(Character::isDigit)) {
                        file = loc.substring(0, colon);
                        line = Integer.parseInt(loc.substring(colon + 1));
                    }
                    rows.add(new Row(c.get(0), c.get(1), file, line, unquote(c.get(3)), c.get(4)));
                }
                break;
            }
        }
        return Optional.of(new Report(status, List.copyOf(rows)));
    }

    /** Cells of one markdown table row, split on unescaped {@code |}, with {@code \|} unescaped and trimmed. */
    static List<String> cells(String row) {
        String r = row.strip();
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int start = r.startsWith("|") ? 1 : 0;
        for (int i = start; i < r.length(); i++) {
            char ch = r.charAt(i);
            if (ch == '\\' && i + 1 < r.length() && r.charAt(i + 1) == '|') {
                cur.append('|');
                i++;
            } else if (ch == '|') {
                out.add(cur.toString().strip());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString().strip());
        }
        return out;
    }

    static String unquote(String s) {
        return s.length() >= 2 && s.startsWith("`") && s.endsWith("`") ? s.substring(1, s.length() - 1) : s;
    }
}
