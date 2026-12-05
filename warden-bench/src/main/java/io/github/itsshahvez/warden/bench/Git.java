package io.github.itsshahvez.warden.bench;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** git via ProcessBuilder (no JGit). Never prompts. */
final class Git {

    private final Map<String, String> env;

    Git() {
        this(Map.of());
    }

    /** Test seam: extra environment (e.g. isolated git config). */
    Git(Map<String, String> extraEnv) {
        Map<String, String> e = new java.util.HashMap<>(extraEnv);
        e.put("GIT_TERMINAL_PROMPT", "0");
        this.env = Map.copyOf(e);
    }

    Proc.Outcome exec(Path dir, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-C");
        cmd.add(dir.toString());
        cmd.addAll(List.of(args));
        return Proc.run(cmd, env, null);
    }

    /** stdout of a successful command; {@link BenchException} otherwise. */
    String run(Path dir, String... args) {
        Proc.Outcome o = exec(dir, args);
        if (o.exit() != 0) {
            throw new BenchException("git " + String.join(" ", args) + " failed (exit " + o.exit() + "): "
                    + o.firstErrLine());
        }
        return o.out();
    }
}
