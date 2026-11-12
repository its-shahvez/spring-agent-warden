package io.github.itsshahvez.warden.compress;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Shrinks a Java stack trace to what an agent needs: the exception headers, the application frames,
 * and the root cause. Framework frames (Spring, JDK internals, reflection, JUnit, Surefire, Tomcat,
 * ...) and {@code ... N more} lines are stripped and counted.
 *
 * <p>Ported from {@code com.tokenopt.core.StackTraceCompressor} in agent-token-optimizer
 * (sibling project by the same author): same idea (noise-package list, per-section cap on
 * app frames, collapsed "omitted" markers), minus Spring and the chunk store, plus Caused-by chain
 * handling (middle causes collapse to their header line, the root cause keeps its app frames).
 */
public final class StackCompressor {

    /** Package prefixes treated as framework noise (after any {@code module@version/} prefix). */
    static final List<String> NOISE_PREFIXES = List.of(
            "org.springframework.",
            "jdk.internal.",
            "java.lang.reflect.",
            "sun.",
            "com.sun.proxy.",
            "jdk.proxy",
            "org.junit.",
            "junit.framework.",
            "org.apache.maven.surefire.",
            "org.apache.catalina.",
            "org.apache.coyote.",
            "org.apache.tomcat.",
            "org.gradle.",
            // JDK stream/collection plumbing between framework calls (lambdas, forEach): never the bug
            "java.util.stream.",
            "java.util.ArrayList",
            "java.util.Optional.",
            "java.util.Iterator");

    static final int MAX_APP_FRAMES_PER_SECTION = 8;
    /** Top-level exception of a Caused-by chain. */
    static final int MAX_APP_FRAMES_WRAPPER = 3;
    static final int MAX_HEADER_LINES = 6;
    static final int MAX_HEADER_LINE_CHARS = 300;
    /** Intermediate causes: the type and the start of the message are enough to follow the chain. */
    static final int MAX_CAUSE_LINE_CHARS = 160;

    private static final Pattern MORE_LINE = Pattern.compile("^\\.\\.\\. \\d+ (more|common frames omitted)$");

    /**
     * @param text           compressed trace
     * @param strippedFrames frames (and {@code ... N more} lines) removed from the output
     * @param exceptionType  type of the top-level exception, e.g. {@code java.lang.IllegalStateException}
     * @param rootCause      header line of the deepest cause (the top header when there is no chain)
     * @param topAppFrame    first application frame of the root cause section (or of the top section)
     */
    public record Compressed(String text, int strippedFrames, String exceptionType, String rootCause, String topAppFrame) {
    }

    private StackCompressor() {
    }

    public static Compressed compress(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Compressed("", 0, "", "", "");
        }
        List<Section> sections = split(raw);
        StringBuilder out = new StringBuilder();
        int stripped = 0;
        int last = sections.size() - 1;
        for (int i = 0; i < sections.size(); i++) {
            Section s = sections.get(i);
            boolean full = i == 0 || i == last;
            if (full) {
                appendHeader(out, s.header, MAX_HEADER_LINES, MAX_HEADER_LINE_CHARS);
                // with a cause chain the root cause matters most; the wrapper only needs where it surfaced
                int cap = (i == 0 && last > 0) ? MAX_APP_FRAMES_WRAPPER : MAX_APP_FRAMES_PER_SECTION;
                stripped += appendFrames(out, s.frames, cap);
            } else {
                appendHeader(out, s.header, 1, MAX_CAUSE_LINE_CHARS);
                if (!s.frames.isEmpty()) {
                    out.append("\t[... ").append(s.frames.size()).append(" frames of intermediate cause stripped]\n");
                    stripped += s.frames.size();
                }
            }
        }
        Section top = sections.get(0);
        Section root = sections.get(last);
        String topHeader = top.header.isEmpty() ? "" : top.header.get(0).strip();
        String rootHeader = root.header.isEmpty() ? "" : stripCauseLabel(root.header.get(0).strip());
        String appFrame = firstAppFrame(root);
        if (appFrame.isEmpty()) {
            appFrame = firstAppFrame(top);
        }
        return new Compressed(out.toString().stripTrailing(), stripped, exceptionType(topHeader), rootHeader, appFrame);
    }

    /** True for framework/JDK frames and {@code ... N more} lines; {@code trimmedLine} starts with "at " or "...". */
    static boolean isNoise(String trimmedLine) {
        if (MORE_LINE.matcher(trimmedLine).matches()) {
            return true;
        }
        String frame = frameTarget(trimmedLine);
        for (String prefix : NOISE_PREFIXES) {
            if (frame.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code at java.base/jdk.internal.Foo.bar(Foo.java:1)} → {@code jdk.internal.Foo.bar(Foo.java:1)};
     * also {@code app//com.x.Y.z(...)} (class-loader prefix).
     */
    static String frameTarget(String trimmedLine) {
        String f = trimmedLine.startsWith("at ") ? trimmedLine.substring(3).strip() : trimmedLine;
        int paren = f.indexOf('(');
        int slash = (paren < 0 ? f : f.substring(0, paren)).lastIndexOf('/');
        if (slash >= 0) {
            f = f.substring(slash + 1);
        }
        return f;
    }

    private static boolean isFrameLine(String trimmed) {
        return trimmed.startsWith("at ") || MORE_LINE.matcher(trimmed).matches();
    }

    private static boolean isCauseStart(String trimmed) {
        return trimmed.startsWith("Caused by:") || trimmed.startsWith("Suppressed:");
    }

    private static List<Section> split(String raw) {
        List<Section> sections = new ArrayList<>();
        Section cur = new Section();
        sections.add(cur);
        for (String line : raw.split("\\R")) {
            String t = line.strip();
            if (t.isEmpty()) {
                continue;
            }
            if (isFrameLine(t)) {
                cur.frames.add(line);
            } else if (isCauseStart(t) || !cur.frames.isEmpty()) {
                cur = new Section();
                sections.add(cur);
                cur.header.add(line);
            } else {
                cur.header.add(line);
            }
        }
        return sections;
    }

    private static void appendHeader(StringBuilder out, List<String> header, int maxLines, int maxChars) {
        int n = Math.min(header.size(), maxLines);
        for (int i = 0; i < n; i++) {
            String line = header.get(i);
            if (line.length() > maxChars) {
                line = line.substring(0, maxChars) + " [...]";
            }
            out.append(line).append('\n');
        }
        if (header.size() > n) {
            out.append("\t[... ").append(header.size() - n).append(" more message lines]\n");
        }
    }

    /** Appends app frames (capped), collapsing noise runs; returns the number of stripped lines. */
    private static int appendFrames(StringBuilder out, List<String> frames, int maxAppFrames) {
        int stripped = 0;
        int noiseRun = 0;
        int kept = 0;
        int overCap = 0;
        for (String line : frames) {
            String t = line.strip();
            if (isNoise(t)) {
                noiseRun++;
                stripped++;
                continue;
            }
            if (kept >= maxAppFrames) {
                overCap++;
                stripped++;
                continue;
            }
            if (noiseRun > 0) {
                out.append("\t[... ").append(noiseRun).append(" framework frames stripped]\n");
                noiseRun = 0;
            }
            out.append('\t').append(t).append('\n');
            kept++;
        }
        if (noiseRun > 0) {
            out.append("\t[... ").append(noiseRun).append(" framework frames stripped]\n");
        }
        if (overCap > 0) {
            out.append("\t[... ").append(overCap).append(" more app frames stripped]\n");
        }
        return stripped;
    }

    private static String firstAppFrame(Section s) {
        for (String line : s.frames) {
            String t = line.strip();
            if (!isNoise(t)) {
                return t;
            }
        }
        return "";
    }

    private static String stripCauseLabel(String header) {
        for (String label : List.of("Caused by:", "Suppressed:")) {
            if (header.startsWith(label)) {
                return header.substring(label.length()).strip();
            }
        }
        return header;
    }

    static String exceptionType(String header) {
        String h = stripCauseLabel(header);
        int colon = h.indexOf(':');
        return (colon >= 0 ? h.substring(0, colon) : h).strip();
    }

    private static final class Section {
        final List<String> header = new ArrayList<>();
        final List<String> frames = new ArrayList<>();
    }
}
