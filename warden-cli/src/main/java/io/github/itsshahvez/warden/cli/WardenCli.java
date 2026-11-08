package io.github.itsshahvez.warden.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

/**
 * Entry point for {@code warden.jar}. Phase 0 stub: subcommands
 * (init | baseline | guard | verify | waive | expand) arrive in Phase 3.
 */
@Command(
        name = "warden",
        mixinStandardHelpOptions = true,
        version = "warden 0.1.0-SNAPSHOT",
        description = "Catches AI-agent test cheating and Spring Security downgrades.")
public final class WardenCli implements Runnable {

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String... args) {
        return new CommandLine(new WardenCli()).execute(args);
    }

    @Override
    public void run() {
        spec.commandLine().usage(System.out);
    }
}
