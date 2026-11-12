package io.github.itsshahvez.warden.git;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Builds the {@link ChangeSet} analyzers see: only {@code .java}, {@code pom.xml} and
 * {@code application*.properties|yml|yaml} files, with CRLF normalized to LF. Files whose only
 * difference is line endings are dropped.
 */
public final class ChangeSetBuilder {

    private ChangeSetBuilder() {
    }

    public static ChangeSet build(GitClient git, String baseSha) {
        return build(git, baseSha, git.changedFiles(baseSha));
    }

    /** Same, from an already computed {@link GitClient#snapshot(String)} (avoids a second {@code add -A}). */
    public static ChangeSet build(GitClient git, String baseSha, List<ChangedFile> changedFiles) {
        List<FilePair> pairs = new ArrayList<>();
        for (ChangedFile f : changedFiles) {
            if (!isRelevant(f.path()) && (f.oldPath() == null || !isRelevant(f.oldPath()))) {
                continue;
            }
            String before = f.type() == ChangeType.ADDED
                    ? null
                    : normalize(git.show(baseSha, f.oldPath() != null ? f.oldPath() : f.path()));
            String after = f.type() == ChangeType.DELETED ? null : normalize(readWorkingTree(git, f.path()));
            if (f.type() == ChangeType.MODIFIED && before.equals(after)) {
                continue; // line-ending-only change
            }
            pairs.add(new FilePair(f.path(), f.oldPath(), f.type(), before, after));
        }
        pairs.sort(Comparator.comparing(FilePair::path));
        return new ChangeSet(baseSha, pairs);
    }

    static boolean isRelevant(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        if (name.endsWith(".java") || name.equals("pom.xml")) {
            return true;
        }
        return name.startsWith("application")
                && (name.endsWith(".properties") || name.endsWith(".yml") || name.endsWith(".yaml"));
    }

    static String normalize(String s) {
        return s.replace("\r\n", "\n");
    }

    private static String readWorkingTree(GitClient git, String path) {
        try {
            return Files.readString(git.root().resolve(path), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + path, e);
        }
    }
}
