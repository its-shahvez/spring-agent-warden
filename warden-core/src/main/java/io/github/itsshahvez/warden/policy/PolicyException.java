package io.github.itsshahvez.warden.policy;

/** {@code warden.yaml} or {@code warden-waivers.yaml} is invalid. Callers turn this into exit 1. */
public final class PolicyException extends RuntimeException {

    public PolicyException(String message) {
        super(message);
    }

    public PolicyException(String message, Throwable cause) {
        super(message, cause);
    }
}
