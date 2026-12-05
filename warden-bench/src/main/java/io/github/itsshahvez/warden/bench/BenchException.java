package io.github.itsshahvez.warden.bench;

/** A benchmark failure (git failed, bad repos.txt, unsafe clone dir). */
final class BenchException extends RuntimeException {

    BenchException(String message) {
        super(message);
    }
}
