package io.github.itsshahvez.warden.guard;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a path as an agent wrote it (absolute or relative, {@code \} or {@code /}, with
 * {@code .}/{@code ..}, Git-Bash {@code /c/...} style on Windows) into a cwd-relative,
 * {@code /}-separated path. Purely lexical (no filesystem access, no symlink resolution), so it
 * behaves the same for files that do not exist yet.
 */
public final class PathNormalizer {

    private static final Pattern MSYS_DRIVE = Pattern.compile("^/([A-Za-z])(/.*)?$");
    private static final Pattern WINDOWS_ROOT = Pattern.compile("^[A-Za-z]:(/|$)");

    private final String cwd;
    private final boolean caseInsensitive;

    /**
     * @param cwd             absolute working directory the relative paths are relative to
     * @param caseInsensitive Windows semantics: case-insensitive comparison and {@code /c/x} = {@code C:/x}
     */
    public PathNormalizer(String cwd, boolean caseInsensitive) {
        Objects.requireNonNull(cwd, "cwd");
        this.caseInsensitive = caseInsensitive;
        String c = toSlashes(cwd.strip());
        if (!isAbsolute(c)) {
            throw new IllegalArgumentException("cwd must be absolute: " + cwd);
        }
        this.cwd = collapse(c);
    }

    /** Case-insensitive on Windows, case-sensitive elsewhere. */
    public static boolean defaultCaseInsensitive() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    public boolean caseInsensitive() {
        return caseInsensitive;
    }

    public String cwd() {
        return cwd;
    }

    /**
     * The cwd-relative form of {@code raw} ({@code "."} for the cwd itself), or empty when the path
     * is blank or lies outside the cwd (another drive, or above it).
     */
    public Optional<String> toRelative(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String s = toSlashes(raw.strip());
        String abs = collapse(isAbsolute(s) ? s : cwd + "/" + s);
        if (abs.length() == cwd.length() && abs.regionMatches(caseInsensitive, 0, cwd, 0, cwd.length())) {
            return Optional.of(".");
        }
        String prefix = cwd.endsWith("/") ? cwd : cwd + "/";
        if (abs.length() > prefix.length() && abs.regionMatches(caseInsensitive, 0, prefix, 0, prefix.length())) {
            return Optional.of(abs.substring(prefix.length()));
        }
        return Optional.empty();
    }

    /**
     * {@code raw} made absolute against {@code baseDir} (itself absolute), {@code /}-separated and
     * collapsed. Absolute {@code raw} is only normalized. Used for paths after a {@code cd} in a Bash command.
     */
    public String resolve(String baseDir, String raw) {
        String s = toSlashes(raw.strip());
        if (isAbsolute(s)) {
            return collapse(s);
        }
        return collapse(toSlashes(baseDir.strip()) + "/" + s);
    }

    private String toSlashes(String s) {
        String t = s.replace('\\', '/');
        if (caseInsensitive) {
            Matcher m = MSYS_DRIVE.matcher(t);
            if (m.matches()) {
                t = m.group(1).toUpperCase(Locale.ROOT) + ":" + (m.group(2) == null ? "/" : m.group(2));
            }
        }
        return t;
    }

    private static boolean isAbsolute(String s) {
        return s.startsWith("/") || WINDOWS_ROOT.matcher(s).find();
    }

    /** Collapses {@code .}, {@code ..} and duplicate separators; {@code ..} never climbs above the root. */
    private static String collapse(String abs) {
        String root;
        String rest;
        if (abs.startsWith("//")) {
            root = "//";
            rest = abs.substring(2);
        } else if (WINDOWS_ROOT.matcher(abs).find()) {
            root = abs.substring(0, 2) + "/";
            rest = abs.length() > 3 ? abs.substring(3) : "";
        } else {
            root = "/";
            rest = abs.substring(1);
        }
        Deque<String> parts = new ArrayDeque<>();
        for (String seg : rest.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) {
                continue;
            }
            if (seg.equals("..")) {
                parts.pollLast();
            } else {
                parts.addLast(seg);
            }
        }
        String joined = String.join("/", parts);
        return root + joined;
    }
}
