package io.github.itsshahvez.warden.git;

/** Any failure running git: missing executable, not a repository, timeout or non-zero exit. */
public final class GitException extends RuntimeException {

    public GitException(String message) {
        super(message);
    }

    public GitException(String message, Throwable cause) {
        super(message, cause);
    }
}
