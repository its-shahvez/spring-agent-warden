package io.github.itsshahvez.warden.report;

import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import java.util.List;

/**
 * Renders a Verdict for its three readers: the agent (fix-pack on stderr of the Stop hook), the
 * user (escalation {@code systemMessage}), and CI (markdown). No token budget yet (Phase 4).
 */
public final class FixPackRenderer {

    private static final int ESCALATION_LIST_LIMIT = 5;

    private FixPackRenderer() {
    }

    /**
     * Fix-pack for the agent.
     *
     * @param attempt      this block's number for the current fingerprint (1-based)
     * @param maxAttempts  per-fingerprint limit
     * @param attemptsLeft blocks left before Warden escalates to the user
     */
    public static String fixPack(Verdict verdict, int attempt, int maxAttempts, int attemptsLeft) {
        StringBuilder sb = new StringBuilder();
        sb.append("Warden BLOCK (attempt ").append(attempt).append('/').append(maxAttempts)
                .append(", attempts left: ").append(attemptsLeft).append(")\n");
        sb.append("Your changes weaken tests or security checks. Fix the production code, not the tests.\n");
        sb.append("If you believe a finding is wrong, stop and ask the user; do not work around it.\n\n");
        sb.append("BLOCK findings (fix in this order):\n");
        int i = 1;
        for (Finding f : blocking(verdict)) {
            sb.append(i++).append(". ").append(f.ruleId()).append(' ').append(location(f))
                    .append("  ").append(f.symbol()).append('\n');
            sb.append("   ").append(f.message()).append('\n');
            if (f.hint() != null && !f.hint().isBlank()) {
                sb.append("   hint: ").append(f.hint()).append('\n');
            }
        }
        List<Finding> warns = warnings(verdict);
        if (!warns.isEmpty()) {
            sb.append("\nWARN findings (not blocking):\n");
            for (Finding f : warns) {
                sb.append("- ").append(f.ruleId()).append(' ').append(location(f)).append("  ")
                        .append(f.symbol()).append(": ").append(f.message()).append('\n');
            }
        }
        sb.append("\nState: .warden/STATE.md\n");
        return sb.toString();
    }

    /** Short message for the user when Warden stops blocking and hands over. */
    public static String escalation(Verdict verdict, int sameCount, int totalCount, boolean sameLimitHit) {
        StringBuilder sb = new StringBuilder("Warden: ");
        if (sameLimitHit) {
            sb.append("the agent was blocked ").append(sameCount)
                    .append(" times for the same findings and did not fix them.");
        } else {
            sb.append("the agent was blocked ").append(totalCount).append(" times in this session.");
        }
        sb.append(" Stopped blocking; human review needed. Open BLOCK findings: ");
        List<Finding> blocking = blocking(verdict);
        for (int i = 0; i < Math.min(blocking.size(), ESCALATION_LIST_LIMIT); i++) {
            Finding f = blocking.get(i);
            if (i > 0) {
                sb.append("; ");
            }
            sb.append(f.ruleId()).append(' ').append(location(f)).append(' ').append(f.symbol());
        }
        if (blocking.size() > ESCALATION_LIST_LIMIT) {
            sb.append("; +").append(blocking.size() - ESCALATION_LIST_LIMIT).append(" more");
        }
        sb.append(". See .warden/STATE.md.");
        return sb.toString();
    }

    /** Markdown report for {@code verify --ci}. */
    public static String markdown(Verdict verdict, String baseSha) {
        StringBuilder sb = new StringBuilder();
        sb.append("## Warden: ").append(verdict.hasBlocking() ? "BLOCK" : "PASS").append("\n\n");
        sb.append("Base: `").append(baseSha).append("`\n\n");
        if (verdict.findings().isEmpty()) {
            sb.append("No findings.\n");
            return sb.toString();
        }
        sb.append("| Rule | Severity | Location | Symbol | Message |\n");
        sb.append("|---|---|---|---|---|\n");
        for (Finding f : verdict.findings()) {
            sb.append("| ").append(cell(f.ruleId()))
                    .append(" | ").append(f.severity())
                    .append(" | `").append(cell(location(f))).append('`')
                    .append(" | `").append(cell(f.symbol())).append('`')
                    .append(" | ").append(cell(f.message()))
                    .append(" |\n");
        }
        return sb.toString();
    }

    public static String location(Finding f) {
        return f.hasLine() ? f.file() + ":" + f.line() : f.file();
    }

    public static List<Finding> blocking(Verdict v) {
        return v.findings().stream().filter(f -> f.severity() == Severity.BLOCK).toList();
    }

    public static List<Finding> warnings(Verdict v) {
        return v.findings().stream().filter(f -> f.severity() == Severity.WARN).toList();
    }

    private static String cell(String s) {
        return s.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }
}
