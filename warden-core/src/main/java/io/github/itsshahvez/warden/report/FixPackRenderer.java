package io.github.itsshahvez.warden.report;

import io.github.itsshahvez.warden.compress.TokenCounter;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import io.github.itsshahvez.warden.scrub.SecretScrubber;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Renders a Verdict for its three readers: the agent (token-budgeted fix-pack on stderr of the Stop
 * hook), the user (escalation {@code systemMessage}), and CI (markdown). All output is scrubbed.
 */
public final class FixPackRenderer {

    private static final int ESCALATION_LIST_LIMIT = 5;

    private FixPackRenderer() {
    }

    /**
     * Fix-pack for the agent, within {@link #DEFAULT_TOKEN_BUDGET} cl100k tokens. Items keep fix
     * order; when the budget is exceeded the trailing items are cut and listed by vault ref.
     *
     * @param attempt      this block's number for the current fingerprint (1-based)
     * @param maxAttempts  per-fingerprint limit
     * @param attemptsLeft blocks left before Warden escalates to the user
     */
    public static String fixPack(Evidence evidence, int attempt, int maxAttempts, int attemptsLeft) {
        return fixPack(evidence, attempt, maxAttempts, attemptsLeft, DEFAULT_TOKEN_BUDGET);
    }

    public static final int DEFAULT_TOKEN_BUDGET = 600;

    static String fixPack(Evidence evidence, int attempt, int maxAttempts, int attemptsLeft, int budget) {
        // One huge trace must not crowd out every other failure: cap each item first.
        int perItem = Math.max(40, budget * 45 / 100);
        List<Evidence.Item> items = evidence.items().stream().map(i -> capItem(i, perItem, evidence.fullRef())).toList();
        String best = null;
        // Never fewer than one item: an empty fix-pack tells the agent nothing.
        for (int keep = items.size(); keep >= Math.min(1, items.size()); keep--) {
            String text = renderSized(evidence, items.subList(0, keep), items.subList(keep, items.size()),
                    attempt, maxAttempts, attemptsLeft);
            best = text;
            if (TokenCounter.count(text) <= budget) {
                return text;
            }
        }
        // Not even the first item fits: cut its body further until the whole fix-pack fits.
        if (!items.isEmpty()) {
            Evidence.Item first = items.get(0);
            List<Evidence.Item> rest = items.subList(1, items.size());
            for (Evidence.Item cut : cuts(first, evidence.fullRef())) {
                String text = renderSized(evidence, List.of(cut), rest, attempt, maxAttempts, attemptsLeft);
                best = text;
                if (TokenCounter.count(text) <= budget) {
                    return text;
                }
            }
        }
        return best;
    }

    /** Cuts an item's body (see {@link #cuts}) until title + body is at most {@code maxTokens}. */
    static Evidence.Item capItem(Evidence.Item it, int maxTokens, String fullRef) {
        if (TokenCounter.count(it.title() + "\n" + it.body()) <= maxTokens) {
            return it;
        }
        Evidence.Item last = it;
        for (Evidence.Item cut : cuts(it, fullRef)) {
            last = cut;
            if (TokenCounter.count(cut.title() + "\n" + cut.body()) <= maxTokens) {
                break;
            }
        }
        return last;
    }

    /**
     * Successively shorter versions of an item, one line removed per step. Always kept: the first
     * line (what failed) and the last {@code Caused by:} header (the root cause). Removed first: the
     * lines between them (wrapper frames, intermediate causes); then root-cause frames from the end.
     */
    static List<Evidence.Item> cuts(Evidence.Item it, String fullRef) {
        String marker = "[... truncated: warden expand " + (it.ref() != null ? it.ref() : fullRef) + "]";
        List<String> lines = new ArrayList<>(List.of(it.body().split("\n")));
        List<Evidence.Item> out = new ArrayList<>();
        while (lines.size() > 2) {
            int root = -1;
            for (int i = lines.size() - 1; i > 0; i--) {
                if (lines.get(i).strip().startsWith("Caused by:")) {
                    root = i;
                    break;
                }
            }
            if (root > 1) {
                lines.remove(1);            // between first line and root cause
            } else if (lines.size() > (root == 1 ? 3 : 2)) {
                lines.remove(lines.size() - 1); // root-cause frames / tail, from the end
            } else {
                break;
            }
            List<String> shown = new ArrayList<>(lines);
            shown.add(1, marker);
            out.add(new Evidence.Item(it.section(), it.title(), String.join("\n", shown), it.ref(), it.raw()));
        }
        return out;
    }

    /** Renders, then fixes up the "Fix-pack: Y tokens" number (Y is part of the text it counts). */
    private static String renderSized(Evidence ev, List<Evidence.Item> shown, List<Evidence.Item> omitted,
                                      int attempt, int maxAttempts, int attemptsLeft) {
        int guess = 0;
        String text = "";
        for (int i = 0; i < 4; i++) {
            text = SecretScrubber.scrub(render(ev, shown, omitted, attempt, maxAttempts, attemptsLeft, guess));
            int actual = TokenCounter.count(text);
            if (actual == guess) {
                break;
            }
            guess = actual;
        }
        return text;
    }

    private static String render(Evidence ev, List<Evidence.Item> shown, List<Evidence.Item> omitted,
                                 int attempt, int maxAttempts, int attemptsLeft, int fixPackTokens) {
        StringBuilder sb = new StringBuilder();
        sb.append("Warden BLOCK (attempt ").append(attempt).append('/').append(maxAttempts)
                .append(", attempts left: ").append(attemptsLeft).append(")\n");
        sb.append(header(ev, fixPackTokens)).append('\n');
        if (!ev.runner().isEmpty()) {
            sb.append("Runner: ").append(ev.runner()).append('\n');
        }
        boolean staticBlock = ev.items().stream().anyMatch(i -> i.section() == Evidence.Section.STATIC_BLOCK);
        if (staticBlock) {
            sb.append("Your changes weaken tests or security checks. Fix the production code, not the tests.\n");
        } else {
            sb.append("The build or tests fail. Fix the production code; do not weaken, skip or delete tests.\n");
        }
        sb.append("If you believe a finding is wrong, stop and ask the user; do not work around it.\n");

        Evidence.Section current = null;
        int n = 1;
        for (Evidence.Item it : shown) {
            if (it.section() != current) {
                current = it.section();
                sb.append('\n').append(current.heading).append('\n');
            }
            if (current == Evidence.Section.STATIC_WARN) {
                sb.append("- ").append(it.title()).append(": ").append(it.body().replace("\n", " ")).append('\n');
                continue;
            }
            sb.append(n++).append(". ").append(it.title()).append('\n');
            sb.append(it.body().strip().indent(3));
            if (it.ref() != null) {
                sb.append("   full: warden expand ").append(it.ref()).append('\n');
            }
        }
        if (!omitted.isEmpty()) {
            Set<String> refs = new LinkedHashSet<>();
            int staticOmitted = 0;
            for (Evidence.Item it : omitted) {
                if (it.ref() != null) {
                    refs.add(it.ref());
                } else {
                    staticOmitted++;
                }
            }
            sb.append("\n+").append(omitted.size()).append(" more omitted (token budget):");
            if (!refs.isEmpty()) {
                sb.append(" warden expand ").append(String.join(", ", refs)).append(';');
            }
            if (staticOmitted > 0) {
                sb.append(' ').append(staticOmitted).append(" static findings in .warden/STATE.md;");
            }
            sb.append(" everything: warden expand ").append(ev.fullRef()).append('\n');
        }
        sb.append("\nState: .warden/STATE.md\n");
        return sb.toString();
    }

    /** {@code Raw: X tokens -> Fix-pack: Y tokens | stripped N frames | full: warden expand <ref>}. */
    static String header(Evidence ev, int fixPackTokens) {
        return "Raw: " + ev.rawTokens() + " tokens -> Fix-pack: " + fixPackTokens + " tokens | stripped "
                + ev.strippedFrames() + " frames | full: warden expand " + ev.fullRef();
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
        sb.append(" Stopped blocking; human review needed.");
        appendFindings(sb, verdict);
        return sb.toString();
    }

    /** Escalation when the working tree is identical to the one Warden last blocked. */
    public static String noProgress(Verdict verdict) {
        StringBuilder sb = new StringBuilder("Warden: agent made no changes since last block, needs human.");
        appendFindings(sb, verdict);
        return sb.toString();
    }

    /** Tests fail, but the working tree is exactly the session-start snapshot: nothing to blame the agent for. */
    public static String preExisting(int failing) {
        return "Warden: pre-existing failures, agent changed nothing (" + failing + " failing"
                + (failing == 1 ? " item" : " items") + " in the session-start tree). Not blocking. See .warden/STATE.md.";
    }

    private static void appendFindings(StringBuilder sb, Verdict verdict) {
        List<Finding> blocking = blocking(verdict);
        if (blocking.isEmpty()) {
            sb.append(" See .warden/STATE.md.");
            return;
        }
        sb.append(" Open BLOCK findings: ");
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
    }

    /** Markdown report for {@code verify --ci} (static only). */
    public static String markdown(Verdict verdict, String baseSha) {
        return markdown(verdict, baseSha, null, null);
    }

    /**
     * Markdown report for {@code verify --ci}.
     *
     * @param status   overall headline ({@code PASS}, {@code BLOCK}, {@code NOT VERIFIED}); null = from verdict
     * @param testLine one-line test summary ("Tests: PASSED (mvnw)", "Tests: skipped (--static-only)");
     *                 may be null
     * @param evidence compressed test evidence to append; may be null
     */
    public static String markdown(Verdict verdict, String baseSha, String status, String testLine, Evidence evidence) {
        String body = markdown(verdict, baseSha, status, testLine);
        if (evidence == null || evidence.items().stream().noneMatch(i -> i.ref() != null)) {
            return SecretScrubber.scrub(body);
        }
        StringBuilder sb = new StringBuilder(body);
        sb.append("\n### Test evidence\n\n");
        sb.append(header(evidence, 0).replace("Fix-pack: 0 tokens | ", "")).append("\n\n");
        for (Evidence.Item it : evidence.items()) {
            if (it.ref() == null) {
                continue;
            }
            sb.append("**").append(it.title()).append("** (`").append(it.ref()).append("`)\n\n```\n")
                    .append(it.body().strip()).append("\n```\n\n");
        }
        return SecretScrubber.scrub(sb.toString());
    }

    /**
     * CI markdown section listing waivers the change under review adds (present in the working tree, not at
     * the base ref), so reviewers see every new exception explicitly. Empty string when there are none.
     */
    public static String newWaivers(List<io.github.itsshahvez.warden.policy.Waiver> added) {
        if (added.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n### New waivers in this PR\n\n");
        sb.append("| Rule | Symbol | Reason | Approved by | Expires | Content hash |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (io.github.itsshahvez.warden.policy.Waiver w : added) {
            sb.append("| ").append(cell(w.rule()))
                    .append(" | `").append(cell(w.symbol())).append('`')
                    .append(" | ").append(cell(w.reason()))
                    .append(" | ").append(cell(w.approvedBy()))
                    .append(" | ").append(w.expires() == null ? "never" : w.expires().toString())
                    .append(" | ").append(w.contentHash() == null ? "**none (applies to any change)**" : "`" + w.contentHash() + "`")
                    .append(" |\n");
        }
        return SecretScrubber.scrub(sb.toString());
    }

    private static String markdown(Verdict verdict, String baseSha, String status, String testLine) {
        StringBuilder sb = new StringBuilder();
        sb.append("## Warden: ").append(status != null ? status : verdict.hasBlocking() ? "BLOCK" : "PASS").append("\n\n");
        sb.append("Base: `").append(baseSha).append("`\n\n");
        if (testLine != null) {
            sb.append(testLine).append("\n\n");
        }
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
