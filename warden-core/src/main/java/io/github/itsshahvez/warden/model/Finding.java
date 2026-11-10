package io.github.itsshahvez.warden.model;

import java.util.Objects;

/**
 * One rule violation reported by an analyzer.
 *
 * @param ruleId   catalog id, e.g. {@code T001}
 * @param severity BLOCK or WARN
 * @param file     repo-relative path with {@code /} separators
 * @param line     1-based line in the after-source; {@code <= 0} means unknown
 * @param symbol   what the finding is about: {@code Class.method}, {@code Class}, or the file
 *                 path when no finer symbol exists (e.g. parse errors)
 * @param message  what happened
 * @param hint     how to fix it legitimately; may be {@code null}
 */
public record Finding(String ruleId, Severity severity, String file, int line, String symbol, String message, String hint) {

    public Finding {
        Objects.requireNonNull(ruleId, "ruleId");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(message, "message");
    }

    public boolean hasLine() {
        return line > 0;
    }
}
