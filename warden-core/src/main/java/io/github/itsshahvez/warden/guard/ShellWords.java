package io.github.itsshahvez.warden.guard;

import java.util.ArrayList;
import java.util.List;

/**
 * A deliberately small POSIX-shell tokenizer: enough to see which commands a Bash tool call runs,
 * with which arguments and which output redirections. Not a shell parser: no expansion, no
 * variables. {@code ; && || | & ( ) `} and newlines split commands, so {@code $(rm x)} is seen as
 * its own command. Heredoc bodies are skipped. Outside quotes a backslash only escapes shell
 * metacharacters, so unquoted Windows paths ({@code C:\x\y}) survive.
 */
final class ShellWords {

    /**
     * One simple command: its words and the targets of its output redirections.
     *
     * @param sep   the list/pipe operator before it: {@code ""} (first), {@code ;}, newline,
     *              {@code &&}, {@code ||}, {@code |} or {@code &}; parentheses and backticks do not reset it
     * @param depth subshell depth: {@code (}, {@code $(} and an opening backtick go one level down
     */
    record Segment(List<String> words, List<String> outputRedirects, String sep, int depth) {
    }

    private static final String ESCAPABLE = " \t\n'\"\\;&|<>()$`*?[]#~=%";

    private final String src;
    private final List<Segment> segments = new ArrayList<>();
    private final List<String> heredocDelimiters = new ArrayList<>();
    private List<String> words = new ArrayList<>();
    private List<String> redirects = new ArrayList<>();
    private final StringBuilder cur = new StringBuilder();
    private boolean inToken;
    private Pending pending = Pending.NONE;
    private String sep = "";
    private int depth;
    private boolean inBacktick;

    private enum Pending { NONE, OUTPUT, INPUT, HEREDOC }

    private ShellWords(String src) {
        this.src = src;
    }

    static List<Segment> split(String command) {
        ShellWords w = new ShellWords(command);
        w.run();
        return w.segments;
    }

    private void run() {
        int n = src.length();
        int i = 0;
        while (i < n) {
            char c = src.charAt(i);
            char next = i + 1 < n ? src.charAt(i + 1) : '\0';
            switch (c) {
                case '\'' -> {
                    int end = src.indexOf('\'', i + 1);
                    end = end < 0 ? n : end;
                    cur.append(src, i + 1, end);
                    inToken = true;
                    i = end + 1;
                    continue;
                }
                case '"' -> {
                    i = doubleQuoted(i + 1);
                    inToken = true;
                    continue;
                }
                case '\\' -> {
                    if (next == '\n') {
                        i += 2;
                        continue;
                    }
                    if (next != '\0' && ESCAPABLE.indexOf(next) >= 0) {
                        cur.append(next);
                        i += 2;
                    } else {
                        cur.append(c);
                        i++;
                    }
                    inToken = true;
                    continue;
                }
                case ' ', '\t', '\r' -> endToken();
                case '\n' -> {
                    endToken();
                    endSegment();
                    sep = "\n";
                    i = skipHeredocBodies(i + 1);
                    continue;
                }
                case ';' -> {
                    endToken();
                    endSegment();
                    sep = ";";
                }
                case '(' -> {
                    endToken();
                    endSegment();
                    depth++;
                }
                case ')' -> {
                    endToken();
                    endSegment();
                    depth = Math.max(0, depth - 1);
                }
                case '`' -> {
                    endToken();
                    endSegment();
                    depth = inBacktick ? Math.max(0, depth - 1) : depth + 1;
                    inBacktick = !inBacktick;
                }
                case '|' -> {
                    endToken();
                    endSegment();
                    sep = next == '|' ? "||" : "|";
                    if (next == '|' || next == '&') {
                        i++;
                    }
                }
                case '&' -> {
                    endToken();
                    if (next == '>') {
                        i += src.startsWith("&>>", i) ? 3 : 2;
                        pending = Pending.OUTPUT;
                        continue;
                    }
                    endSegment();
                    sep = next == '&' ? "&&" : "&";
                    if (next == '&') {
                        i++;
                    }
                }
                case '>' -> {
                    if (inToken && isAllDigits(cur)) {
                        cur.setLength(0);
                        inToken = false;
                    }
                    endToken();
                    i++;
                    if (i < n && (src.charAt(i) == '>' || src.charAt(i) == '|')) {
                        i++;
                    }
                    if (i < n && src.charAt(i) == '&') {
                        // fd duplication like 2>&1 / >&2: no file target
                        i++;
                        while (i < n && (Character.isDigit(src.charAt(i)) || src.charAt(i) == '-')) {
                            i++;
                        }
                        continue;
                    }
                    pending = Pending.OUTPUT;
                    continue;
                }
                case '<' -> {
                    endToken();
                    if (src.startsWith("<<<", i)) {
                        pending = Pending.INPUT;
                        i += 3;
                    } else if (next == '<') {
                        pending = Pending.HEREDOC;
                        i += 2;
                        if (i < n && src.charAt(i) == '-') {
                            i++;
                        }
                    } else {
                        pending = Pending.INPUT;
                        i++;
                    }
                    continue;
                }
                default -> {
                    cur.append(c);
                    inToken = true;
                }
            }
            i++;
        }
        endToken();
        endSegment();
    }

    private int doubleQuoted(int i) {
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '"') {
                return i + 1;
            }
            if (c == '\\' && i + 1 < n && "\"\\$`\n".indexOf(src.charAt(i + 1)) >= 0) {
                if (src.charAt(i + 1) != '\n') {
                    cur.append(src.charAt(i + 1));
                }
                i += 2;
                continue;
            }
            cur.append(c);
            i++;
        }
        return n;
    }

    private int skipHeredocBodies(int i) {
        int n = src.length();
        for (String delim : heredocDelimiters) {
            while (i < n) {
                int eol = src.indexOf('\n', i);
                int end = eol < 0 ? n : eol;
                String line = src.substring(i, end).strip();
                i = eol < 0 ? n : eol + 1;
                if (line.equals(delim)) {
                    break;
                }
            }
        }
        heredocDelimiters.clear();
        return i;
    }

    private void endToken() {
        if (!inToken) {
            return;
        }
        String token = cur.toString();
        cur.setLength(0);
        inToken = false;
        switch (pending) {
            case OUTPUT -> redirects.add(token);
            case HEREDOC -> heredocDelimiters.add(token);
            case INPUT -> { /* input redirection: nothing is written */ }
            case NONE -> words.add(token);
        }
        pending = Pending.NONE;
    }

    private void endSegment() {
        if (!words.isEmpty() || !redirects.isEmpty()) {
            segments.add(new Segment(List.copyOf(words), List.copyOf(redirects), sep, depth));
            sep = "";
        }
        words = new ArrayList<>();
        redirects = new ArrayList<>();
    }

    private static boolean isAllDigits(CharSequence s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
