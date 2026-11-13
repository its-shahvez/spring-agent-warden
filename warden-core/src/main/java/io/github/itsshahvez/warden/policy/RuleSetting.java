package io.github.itsshahvez.warden.policy;

/** Per-rule severity override in {@code warden.yaml}: {@code OFF} drops the rule's findings. */
public enum RuleSetting {
    BLOCK,
    WARN,
    OFF
}
