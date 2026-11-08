package io.github.itsshahvez.warden.model;

import java.util.Objects;

/**
 * Before/after view of one changed file. Paths are repo-relative with {@code /} separators;
 * sources are LF-normalized.
 *
 * @param path         current path (for DELETED: the path that was removed)
 * @param oldPath      previous path; non-null only for RENAMED
 * @param changeType   kind of change
 * @param beforeSource content at the baseline; {@code null} only for ADDED
 * @param afterSource  content in the working tree; {@code null} only for DELETED
 */
public record FilePair(String path, String oldPath, ChangeType changeType, String beforeSource, String afterSource) {

    public FilePair {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(changeType, "changeType");
        if ((oldPath != null) != (changeType == ChangeType.RENAMED)) {
            throw new IllegalArgumentException("oldPath must be set iff changeType is RENAMED: " + path);
        }
        if ((beforeSource == null) != (changeType == ChangeType.ADDED)) {
            throw new IllegalArgumentException("beforeSource must be null iff changeType is ADDED: " + path);
        }
        if ((afterSource == null) != (changeType == ChangeType.DELETED)) {
            throw new IllegalArgumentException("afterSource must be null iff changeType is DELETED: " + path);
        }
    }
}
