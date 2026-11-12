package io.github.itsshahvez.warden.runner;

import java.util.Objects;

/**
 * One {@code [ERROR] File.java:[line,col] message} from Maven's compiler output.
 *
 * @param file    repo-relative path with {@code /} separators (absolute if outside the repo)
 * @param details follow-up lines ({@code symbol:}, {@code location:}, ...), newline-joined; may be empty
 */
public record CompileError(String file, int line, int column, String message, String details) {

    public CompileError {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(message, "message");
        details = details == null ? "" : details;
    }

    public String render() {
        StringBuilder sb = new StringBuilder(file).append(':').append(line).append(':').append(column)
                .append(' ').append(message);
        if (!details.isBlank()) {
            sb.append('\n').append(details.indent(2).stripTrailing());
        }
        return sb.toString();
    }
}
