package io.github.itsshahvez.warden.cli;

import io.github.itsshahvez.warden.runner.MavenTestRunner;
import io.github.itsshahvez.warden.runner.TestRunner;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.util.function.BooleanSupplier;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/**
 * Entry point for {@code warden.jar}. Ships {@code baseline}, {@code guard}, {@code verify},
 * {@code expand} and {@code waive}; init arrives in a later phase.
 */
@Command(
        name = "warden",
        mixinStandardHelpOptions = true,
        version = "warden 0.1.0-SNAPSHOT",
        description = "Catches AI-agent test cheating and Spring Security downgrades.",
        subcommands = {BaselineCommand.class, GuardCommand.class, VerifyCommand.class, ExpandCommand.class,
                WaiveCommand.class})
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
    /** True when a human is at an interactive terminal ({@code warden waive} requires it). */
    final BooleanSupplier interactive;

    WardenCli(InputStream in, PrintStream out, PrintStream err, TestRunner testRunner, BooleanSupplier interactive) {
        this.in = in;
        this.out = out;
        this.err = err;
        this.testRunner = testRunner;
        this.interactive = interactive;
    }

    /**
     * Real check for a human at a terminal. On Java 21 {@code System.console()} is null unless stdin/stdout
     * are a terminal. From Java 22 it returns a Console even when they are not, and only
     * {@code Console.isTerminal()} (22+) tells the truth, so that is called reflectively (we compile for 21).
     */
    static boolean hasConsole() {
        java.io.Console c = System.console();
        if (c == null) {
            return false;
        }
        try {
            return (Boolean) java.io.Console.class.getMethod("isTerminal").invoke(c);
        } catch (NoSuchMethodException e) {
            return true; // Java 21: non-null already means a terminal
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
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
        return execute(in, out, err, testRunner, WardenCli::hasConsole, args);
    }

    /** Test seam: also fakes the interactive-terminal check (there is deliberately no CLI flag for it). */
    static int execute(InputStream in, PrintStream out, PrintStream err, TestRunner testRunner,
                       BooleanSupplier interactive, String... args) {
        CommandLine cl = new CommandLine(new WardenCli(in, out, err, testRunner, interactive));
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
