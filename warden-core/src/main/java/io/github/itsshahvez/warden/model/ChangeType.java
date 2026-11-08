package io.github.itsshahvez.warden.model;

/** Kind of change a file went through between the baseline and the working tree. */
public enum ChangeType {
    ADDED,
    MODIFIED,
    DELETED,
    RENAMED
}
