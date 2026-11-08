package io.github.itsshahvez.warden.model;

/** How a finding affects the verdict: BLOCK stops the agent (exit 2), WARN only reports. */
public enum Severity {
    BLOCK,
    WARN
}
