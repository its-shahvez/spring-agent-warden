package io.github.itsshahvez.warden.policy;

import io.github.itsshahvez.warden.analyzer.StaticAnalysis;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Post-processes the STATIC verdict with the repo policy and waivers (test/compile failures are never
 * waivable). Not an Analyzer: it does not look at the ChangeSet.
 * <ol>
 *   <li>{@code rules} overrides: OFF drops, WARN downgrades, BLOCK upgrades.</li>
 *   <li>Waiver for the same rule + symbol, not expired, and its {@code contentHash} equals the symbol's
 *       current hash → the finding becomes WARN {@code "waived: <reason> ..."}. Hash differs → the finding
 *       stays as it was, with a "waiver hash mismatch" note. No hash → waived, plus a W002 WARN.</li>
 *   <li>Every expired waiver is ignored and reported as a W001 WARN.</li>
 * </ol>
 */
public final class PolicyApplier {

    public static final String EXPIRED_RULE = "W001";
    public static final String NO_HASH_RULE = "W002";

    private PolicyApplier() {
    }

    /**
     * @param currentHash (symbol, file) → {@link SymbolHasher#hash}; only called for findings with a hashed waiver
     */
    public static Verdict apply(Verdict verdict, WardenPolicy policy, List<Waiver> waivers, LocalDate today,
                                BiFunction<String, String, String> currentHash) {
        List<Finding> out = new ArrayList<>();
        Set<Waiver> noHashUsed = new LinkedHashSet<>();
        for (Finding orig : verdict.findings()) {
            Optional<RuleSetting> s = policy.setting(orig.ruleId());
            if (s.isPresent() && s.get() == RuleSetting.OFF) {
                continue;
            }
            Finding f = s.isEmpty() ? orig
                    : withSeverity(orig, s.get() == RuleSetting.BLOCK ? Severity.BLOCK : Severity.WARN, orig.message());
            Optional<Waiver> w = waivers.stream()
                    .filter(x -> x.rule().equals(f.ruleId()) && x.symbol().equals(f.symbol()))
                    .reduce((a, b) -> b); // last entry wins
            if (w.isEmpty() || w.get().expiredOn(today)) {
                out.add(f);
                continue;
            }
            Waiver waiver = w.get();
            if (waiver.contentHash() == null) {
                noHashUsed.add(waiver);
                out.add(waived(f, waiver));
            } else if (waiver.contentHash().equals(currentHash.apply(f.symbol(), f.file()))) {
                out.add(waived(f, waiver));
            } else {
                out.add(withSeverity(f, f.severity(), f.message()
                        + " (waiver hash mismatch: the code changed since the waiver was approved; ask for a new waiver)"));
            }
        }
        for (Waiver w : noHashUsed) {
            out.add(new Finding(NO_HASH_RULE, Severity.WARN, WaiverStore.FILE, 0, w.symbol(),
                    "waiver for " + w.rule() + " " + w.symbol() + " has no contentHash, applies to any change.",
                    "Re-create it with `warden waive` so it is pinned to the reviewed code."));
        }
        for (Waiver w : waivers) {
            if (w.expiredOn(today)) {
                out.add(new Finding(EXPIRED_RULE, Severity.WARN, WaiverStore.FILE, 0, w.symbol(),
                        "waiver for " + w.rule() + " " + w.symbol() + " expired on " + w.expires() + " (ignored).",
                        "Remove it, or have a human renew it with `warden waive`."));
            }
        }
        out.sort(StaticAnalysis.ORDER);
        return new Verdict(out);
    }

    private static Finding waived(Finding f, Waiver w) {
        String by = " (approved by " + w.approvedBy() + (w.expires() == null ? "" : ", expires " + w.expires()) + ")";
        return withSeverity(f, Severity.WARN, "waived: " + w.reason() + by + " — " + f.message());
    }

    private static Finding withSeverity(Finding f, Severity s, String message) {
        return new Finding(f.ruleId(), s, f.file(), f.line(), f.symbol(), message, f.hint());
    }
}
