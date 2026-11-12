package io.github.itsshahvez.warden.cli;

import io.github.itsshahvez.warden.git.BaselineStore;
import io.github.itsshahvez.warden.git.GitClient;
import io.github.itsshahvez.warden.model.HookInput;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.ParentCommand;

/**
 * SessionStart hook: reads the hook JSON from stdin and records the session's baseline: HEAD (or the
 * empty tree when the repo has no commits) plus a snapshot of the working tree, so the user's
 * uncommitted pre-session edits are never attributed to the agent. Never overwrites an existing entry.
 * Writes nothing to stdout, because SessionStart stdout is injected into the agent's context.
 * Any error goes to stderr with exit 1 (fail-open; never 2).
 */
@Command(name = "baseline", description = "Record the session's base SHA (SessionStart hook; reads hook JSON on stdin).")
final class BaselineCommand implements Callable<Integer> {

    @ParentCommand
    WardenCli parent;

    @Override
    public Integer call() {
        try {
            HookInput input = HookInput.parse(parent.in);
            Path dir = Path.of(input.cwd() != null && !input.cwd().isBlank()
                    ? input.cwd()
                    : System.getProperty("user.dir"));
            GitClient git = GitClient.open(dir);
            new BaselineStore(git.root()).ensureBaseline(input.sessionId(), () -> new BaselineStore.Baseline(
                    git.headSha().orElseGet(git::emptyTreeSha), git.workingTreeHash()));
            return 0;
        } catch (RuntimeException e) {
            parent.err.println("warden baseline: " + e.getMessage());
            parent.err.flush();
            return 1;
        }
    }
}
