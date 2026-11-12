package io.github.itsshahvez.warden.runner;

import java.util.Objects;

/**
 * One failed/errored test case from a Surefire report.
 *
 * @param className  fully-qualified test class ({@code testcase@classname})
 * @param method     test method ({@code testcase@name})
 * @param kind       FAILURE (assertion) or ERROR (unexpected exception)
 * @param type       exception type, may be empty
 * @param message    exception message, may be empty
 * @param stackTrace raw trace text from the report, may be empty
 * @param sourceFile repo-relative path of the test source (best effort), or {@code null}
 */
public record TestFailure(String className, String method, Kind kind, String type, String message, String stackTrace, String sourceFile) {

    public enum Kind {
        FAILURE,
        ERROR
    }

    public TestFailure {
        Objects.requireNonNull(className, "className");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(kind, "kind");
        type = type == null ? "" : type;
        message = message == null ? "" : message;
        stackTrace = stackTrace == null ? "" : stackTrace;
    }

    /** {@code OrderServiceIT#placesOrder} (simple class name, nested classes keep {@code $}). */
    public String symbol() {
        return simpleClassName() + "#" + method;
    }

    public String simpleClassName() {
        int dot = className.lastIndexOf('.');
        return dot >= 0 ? className.substring(dot + 1) : className;
    }

    public TestFailure withSourceFile(String file) {
        return new TestFailure(className, method, kind, type, message, stackTrace, file);
    }

    /** Trace text, or a synthetic header when the report carried only type/message. */
    public String traceOrHeader() {
        if (!stackTrace.isBlank()) {
            return stackTrace;
        }
        return message.isBlank() ? type : type + ": " + message;
    }
}
