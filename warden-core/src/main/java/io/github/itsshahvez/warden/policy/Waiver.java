package io.github.itsshahvez.warden.policy;

import java.time.LocalDate;
import java.util.Objects;

/**
 * One human-approved exception from {@code warden-waivers.yaml}.
 *
 * @param rule        rule id, e.g. {@code T001}
 * @param symbol      exact {@code Finding.symbol()} it applies to
 * @param reason      why it is acceptable
 * @param approvedBy  who approved it
 * @param expires     last day it is valid (inclusive); {@code null} = never expires
 * @param contentHash {@link SymbolHasher} hash of the symbol when it was approved; {@code null} for
 *                    hand-written entries (then it applies to any change, with a W002 warning)
 */
public record Waiver(String rule, String symbol, String reason, String approvedBy, LocalDate expires, String contentHash) {

    public Waiver {
        Objects.requireNonNull(rule, "rule");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(approvedBy, "approvedBy");
    }

    public boolean expiredOn(LocalDate today) {
        return expires != null && today.isAfter(expires);
    }

    public boolean sameTarget(Waiver other) {
        return rule.equals(other.rule) && symbol.equals(other.symbol);
    }
}
