package io.github.itsshahvez.warden.cli;

import io.github.itsshahvez.warden.guard.BashCommandGuard;
import io.github.itsshahvez.warden.guard.GuardDecision;
import io.github.itsshahvez.warden.guard.PathNormalizer;
import io.github.itsshahvez.warden.guard.ProtectedPathGuard;
import io.github.itsshahvez.warden.model.HookInput;
import io.github.itsshahvez.warden.policy.WardenPolicy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.ParentCommand;

/**
 * PreToolUse hook. Edit/Write/MultiEdit: blocks writes to protected paths. Bash: blocks test
 * skipping, writes to protected paths and {@code warden waive}. Protected = the defaults
 * ({@code .claude/**}, {@code .warden/**}, {@code warden.yaml}, {@code warden-waivers.yaml}) +
 * {@code protectedPaths} from {@code warden.yaml} in the hook cwd + {@code --protect}. Block = reason on
 * stderr + exit 2. Bad input, invalid {@code warden.yaml} or any internal error = exit 1 (fail-open).
 * Never writes stdout.
 */
@Command(name = "guard", description = "PreToolUse hook: block edits to protected paths and test-skipping commands (reads hook JSON on stdin).")
final class GuardCommand implements Callable<Integer> {

    static final int EXIT_BLOCK = 2;

    @ParentCommand
    WardenCli parent;

    @Option(names = "--protect", paramLabel = "<glob>",
            description = "Extra protected path glob, relative to the project dir (repeatable). "
                    + ".claude/**, .warden/**, warden.yaml and warden-waivers.yaml are always protected; "
                    + "warden.yaml protectedPaths are added too.")
    List<String> protect = new ArrayList<>();

    @Option(names = "--case-insensitive", hidden = true, arity = "1",
            description = "Override path case sensitivity (default: case-insensitive on Windows).")
    Boolean caseInsensitive;

    @Override
    public Integer call() {
        try {
            HookInput input = HookInput.parse(parent.in);
            String cwd = input.cwd() != null && !input.cwd().isBlank() ? input.cwd() : System.getProperty("user.dir");
            boolean ci = caseInsensitive != null ? caseInsensitive : PathNormalizer.defaultCaseInsensitive();
            List<String> globs = new ArrayList<>(WardenPolicy.load(Path.of(cwd)).protectedPaths());
            globs.addAll(protect);
            ProtectedPathGuard paths = new ProtectedPathGuard(new PathNormalizer(cwd, ci), globs);
            String tool = input.toolName() == null ? "" : input.toolName();
            GuardDecision decision = switch (tool) {
                case "Edit", "Write", "MultiEdit" -> checkEdit(paths, tool, input.filePath());
                case "Bash" -> new BashCommandGuard(paths).check(require(input.command(), "tool_input.command"));
                default -> GuardDecision.allow();
            };
            if (decision.blocked()) {
                parent.err.println("Warden guard BLOCKED: " + decision.reason());
                parent.err.flush();
                return EXIT_BLOCK;
            }
            return 0;
        } catch (RuntimeException e) {
            parent.err.println("warden guard: " + e.getMessage());
            parent.err.flush();
            return WardenCli.EXIT_ERROR;
        }
    }

    private static GuardDecision checkEdit(ProtectedPathGuard paths, String tool, String filePath) {
        String path = require(filePath, "tool_input.file_path");
        Optional<String> glob = paths.protectedBy(path);
        return glob.map(g -> GuardDecision.block(tool + " of " + path + " is not allowed: protected by '" + g
                        + "'. Protected files are human-owned: leave them alone, or stop and ask the user."))
                .orElse(GuardDecision.allow());
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("hook input has no " + field);
        }
        return value;
    }
}
