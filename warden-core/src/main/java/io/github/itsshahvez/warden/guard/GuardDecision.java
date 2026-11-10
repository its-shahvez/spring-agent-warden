package io.github.itsshahvez.warden.guard;

/**
 * Outcome of a PreToolUse check.
 *
 * @param blocked true = the tool call must not run (exit 2)
 * @param reason  why, written for the agent; {@code null} when allowed
 */
public record GuardDecision(boolean blocked, String reason) {

    private static final GuardDecision ALLOW = new GuardDecision(false, null);

    public GuardDecision {
        if (blocked && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException("a block needs a reason");
        }
    }

    public static GuardDecision allow() {
        return ALLOW;
    }

    public static GuardDecision block(String reason) {
        return new GuardDecision(true, reason);
    }
}
