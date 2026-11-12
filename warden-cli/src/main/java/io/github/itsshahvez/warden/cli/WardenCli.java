package io.github.itsshahvez.warden.cli;

import io.github.itsshahvez.warden.runner.MavenTestRunner;
import io.github.itsshahvez.warden.runner.TestRunner;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/**
 * Entry point for {@code warden.jar}. Ships {@code baseline}, {@code guard}, {@code verify} and
 * {@code expand}; init | waive arrive in later phases.
 */
@Command(
        name = "warden",
        mixinStandardHelpOptions = true,
        version = "warden 0.1.0-SNAPSHOT",
        description = "Catches AI-agent test cheating and Spring Security downgrades.",
        subcommands = {BaselineCommand.class, GuardCommand.class, VerifyCommand.class, ExpandCommand.class})
public final class WardenCli implements Runnable {

    /**
     * Exit code for Warden's own failures (bad input, usage errors, crashes): non-blocking
     * (fail-open). Exit 2 is reserved exclusively for a BLOCK decision from {@code guard} or {@code verify}.
     */
    static final int EXIT_ERROR = 1;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    final InputStream in;
    final PrintStream out;
    final PrintStream err;
    final TestRunner testRunner;

    WardenCli(InputStream in, PrintStream out, PrintStream err, TestRunner testRunner) {
        this.in = in;
        this.out = out;
        this.err = err;
        this.testRunner = testRunner;
    }

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String... args) {
        return execute(System.in, System.out, System.err, args);
    }

    static int execute(InputStream in, PrintStream out, PrintStream err, String... args) {
        return execute(in, out, err, new MavenTestRunner(), args);
    }

    /** Test seam: a fake {@link TestRunner} instead of real Maven. */
    static int execute(InputStream in, PrintStream out, PrintStream err, TestRunner testRunner, String... args) {
        CommandLine cl = new CommandLine(new WardenCli(in, out, err, testRunner));
        cl.setOut(new PrintWriter(out, true));
        cl.setErr(new PrintWriter(err, true));
        CommandLine.IParameterExceptionHandler defaultHandler = cl.getParameterExceptionHandler();
        cl.setParameterExceptionHandler((ex, a) -> {
            // Exit 2 is reserved for a BLOCK decision from guard or verify. Usage/parse errors on any
            // command (top-level or subcommand) are Warden's own errors: print as usual, exit 1.
            defaultHandler.handleParseException(ex, a);
            return EXIT_ERROR;
        });
        cl.setExecutionExceptionHandler((ex, c, parseResult) -> {
            c.getErr().println("warden: " + ex);
            return EXIT_ERROR;
        });
        return cl.execute(args);
    }

    @Override
    public void run() {
        spec.commandLine().usage(out);
    }
}
