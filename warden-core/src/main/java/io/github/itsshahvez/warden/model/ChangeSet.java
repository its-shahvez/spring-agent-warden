package io.github.itsshahvez.warden.model;

import java.util.List;
import java.util.Objects;

/** All relevant changes between {@code baseSha} and the working tree. The only input analyzers get. */
public record ChangeSet(String baseSha, List<FilePair> files) {

    public ChangeSet {
        Objects.requireNonNull(baseSha, "baseSha");
        files = List.copyOf(files);
    }
}
