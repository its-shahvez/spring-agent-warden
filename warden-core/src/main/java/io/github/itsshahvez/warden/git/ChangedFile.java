package io.github.itsshahvez.warden.git;

import io.github.itsshahvez.warden.model.ChangeType;
import java.util.Objects;

/**
 * One entry from {@link GitClient#changedFiles(String)}: path and change kind, no content.
 *
 * @param path    repo-relative path with {@code /} separators
 * @param oldPath previous path; non-null only for RENAMED
 * @param type    kind of change
 */
public record ChangedFile(String path, String oldPath, ChangeType type) {

    public ChangedFile {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(type, "type");
        if ((oldPath != null) != (type == ChangeType.RENAMED)) {
            throw new IllegalArgumentException("oldPath must be set iff type is RENAMED: " + path);
        }
    }
}
