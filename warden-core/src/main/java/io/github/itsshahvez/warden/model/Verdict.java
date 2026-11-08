package io.github.itsshahvez.warden.model;

import java.util.List;

/** Aggregated result of all analyzers for one ChangeSet. */
public record Verdict(List<Finding> findings) {

    private static final Verdict CLEAN = new Verdict(List.of());

    public Verdict {
        findings = List.copyOf(findings);
    }

    public static Verdict clean() {
        return CLEAN;
    }

    public boolean hasBlocking() {
        return findings.stream().anyMatch(f -> f.severity() == Severity.BLOCK);
    }
}
