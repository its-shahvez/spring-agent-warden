package io.github.itsshahvez.warden.loop;

import io.github.itsshahvez.warden.io.AtomicFiles;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.report.FixPackRenderer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

/**
 * Writes {@code <repo>/.warden/STATE.md}: a short, human- and agent-readable snapshot of the
 * Stop-hook loop (status, attempt n/max, fingerprint, findings, fix order). Machine state lives in
 * {@link AttemptTracker}; this file is only a view of it.
 */
public final class StateFileWriter {

    public static final String RELATIVE_PATH = ".warden/STATE.md";

    private final Path file;

    public StateFileWriter(Path repoRoot) {
        this.file = repoRoot.resolve(RELATIVE_PATH);
    }

    public Path file() {
        return file;
    }

    public void writePass(String sessionId, Verdict verdict) {
        write(render("PASS", sessionId, null, null, verdict));
    }

    public void writeBlock(String sessionId, String fingerprint, AttemptTracker.Decision d, Verdict verdict) {
        write(render("BLOCK", sessionId, fingerprint, d, verdict));
    }

    public void writeEscalated(String sessionId, String fingerprint, AttemptTracker.Decision d, Verdict verdict) {
        write(render("ESCALATED", sessionId, fingerprint, d, verdict));
    }

    /** PASS with a note on how tests were handled ("Tests: PASSED (mvnw)", "Tests: skipped ..."). */
    public void writePass(String sessionId, Verdict verdict, String testsNote) {
        write(render("PASS", sessionId, null, null, verdict, testsNote));
    }

    /** Static analysis passed but the tests could not be run to completion (timeout, no runner). */
    public void writeNotVerified(String sessionId, String reason, Verdict verdict) {
        write(render("NOT VERIFIED", sessionId, null, null, verdict, "Tests not verified: " + reason));
    }

    static String render(String status, String sessionId, String fingerprint, AttemptTracker.Decision d, Verdict verdict) {
        return render(status, sessionId, fingerprint, d, verdict, null);
    }

    static String render(String status, String sessionId, String fingerprint, AttemptTracker.Decision d, Verdict verdict,
                         String testsNote) {
        StringBuilder sb = new StringBuilder("# Warden state\n\n");
        sb.append("- Status: ").append(status).append('\n');
        sb.append("- Session: ").append(sessionId).append('\n');
        if (testsNote != null && !testsNote.isBlank()) {
            sb.append("- ").append(testsNote).append('\n');
        }
        if (d != null) {
            sb.append("- Attempt: ").append(d.sameCount()).append('/').append(d.maxSame())
                    .append(" (session total ").append(d.totalCount()).append('/').append(d.maxTotal()).append(")\n");
            sb.append("- Attempts left: ").append(d.escalate() ? 0 : d.attemptsLeft()).append('\n');
        }
        if (fingerprint != null) {
            sb.append("- Fingerprint: `").append(fingerprint).append("`\n");
        }
        if (status.equals("ESCALATED")) {
            sb.append("\nWarden stopped blocking. A human must review the findings below.\n");
        }

        List<Finding> blocking = FixPackRenderer.blocking(verdict);
        List<Finding> warns = FixPackRenderer.warnings(verdict);
        sb.append("\n## Current findings\n\n");
        if (blocking.isEmpty() && warns.isEmpty()) {
            sb.append("None.\n");
        }
        for (Finding f : blocking) {
            sb.append("- BLOCK ").append(f.ruleId()).append(" `").append(FixPackRenderer.location(f))
                    .append("` `").append(f.symbol()).append("`: ").append(f.message()).append('\n');
        }
        for (Finding f : warns) {
            sb.append("- WARN ").append(f.ruleId()).append(" `").append(FixPackRenderer.location(f))
                    .append("` `").append(f.symbol()).append("`: ").append(f.message()).append('\n');
        }

        sb.append("\n## Fix order\n\n");
        if (blocking.isEmpty()) {
            sb.append("Nothing to fix.\n");
        } else {
            int i = 1;
            for (Finding f : blocking) {
                sb.append(i++).append(". ").append(f.ruleId()).append(' ')
                        .append(FixPackRenderer.location(f)).append('\n');
            }
        }
        sb.append("\nStatic findings first, then compile errors, then test failures. Full evidence: warden expand <ref>.\n");
        return sb.toString();
    }

    private void write(String content) {
        try {
            AtomicFiles.write(file, content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }
}
