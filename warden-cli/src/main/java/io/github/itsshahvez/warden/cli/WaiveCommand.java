package io.github.itsshahvez.warden.cli;

import io.github.itsshahvez.warden.git.GitClient;
import io.github.itsshahvez.warden.policy.SymbolHasher;
import io.github.itsshahvez.warden.policy.Waiver;
import io.github.itsshahvez.warden.policy.WaiverStore;
import io.github.itsshahvez.warden.policy.WardenPolicy;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/**
 * {@code warden waive <rule> <symbol> --reason ... --by ... [--expires YYYY-MM-DD]}: records a waiver in
 * {@code <repo>/warden-waivers.yaml}, pinned to the symbol's current content hash (a later change to the
 * code makes the finding fire again). Same rule + symbol replaces the old entry.
 *
 * <p>Human-only: refuses to run without an interactive terminal ({@code System.console() == null}), and
 * there is no flag to override that. The guard also blocks the agent from invoking it. Errors → exit 1.
 */
@Command(name = "waive", description = "Human-only: waive one finding in warden-waivers.yaml (needs an interactive terminal).")
final class WaiveCommand implements Callable<Integer> {

    @ParentCommand
    WardenCli parent;

    @Parameters(index = "0", paramLabel = "<rule>", description = "Rule id, e.g. T001.")
    String rule;

    @Parameters(index = "1", paramLabel = "<symbol>", description = "Finding symbol, e.g. OrderTest.total.")
    String symbol;

    @Option(names = "--reason", required = true, paramLabel = "<text>", description = "Why this is acceptable.")
    String reason;

    @Option(names = "--by", required = true, paramLabel = "<name>", description = "Who approves it.")
    String by;

    @Option(names = "--expires", paramLabel = "<YYYY-MM-DD>", description = "Last day the waiver is valid (optional).")
    String expires;

    @Option(names = "--dir", paramLabel = "<dir>", description = "Repository directory (default: current directory).")
    Path dir;

    @Override
    public Integer call() {
        if (!parent.interactive.getAsBoolean()) {
            return error("warden waive must be run by a human in an interactive terminal");
        }
        if (!WardenPolicy.RULE_ID.matcher(rule).matches()) {
            return error("rule '" + rule + "' must look like T001");
        }
        if (symbol.isBlank() || reason.isBlank() || by.isBlank()) {
            return error("<symbol>, --reason and --by must not be blank");
        }
        LocalDate until = null;
        if (expires != null) {
            try {
                until = LocalDate.parse(expires.strip());
            } catch (DateTimeParseException e) {
                return error("--expires '" + expires + "' is not a YYYY-MM-DD date");
            }
            if (until.isBefore(LocalDate.now())) {
                return error("--expires " + until + " is in the past");
            }
        }
        try {
            Path root = GitClient.open(dir != null ? dir : Path.of(System.getProperty("user.dir"))).root();
            String hash = new SymbolHasher(root).hash(symbol.strip(), null);
            WaiverStore.upsert(root, new Waiver(rule, symbol.strip(), reason.strip(), by.strip(), until, hash));
            parent.out.println("Waiver recorded in " + WaiverStore.FILE + ": " + rule + " " + symbol.strip()
                    + " (contentHash " + hash + ")");
            if (SymbolHasher.DELETED.equals(hash)) {
                parent.out.println("Note: " + symbol.strip() + " was not found in the working tree; the waiver applies "
                        + "while it stays deleted.");
            }
            parent.out.println("Commit " + WaiverStore.FILE + " so reviewers see it.");
            parent.out.flush();
            return 0;
        } catch (Exception e) {
            return error(e.getMessage());
        }
    }

    private int error(String message) {
        parent.err.println("warden waive: " + message);
        parent.err.flush();
        return WardenCli.EXIT_ERROR;
    }
}
