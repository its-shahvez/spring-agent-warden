package io.github.itsshahvez.warden.guard;

import io.github.itsshahvez.warden.guard.ShellWords.Segment;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PreToolUse check for the Bash tool. Blocks:
 * <ul>
 *   <li>test skipping: {@code -DskipTests}, {@code -Dmaven.test.skip}, {@code -Dmaven.test.failure.ignore}
 *       (any value except {@code false}), {@code --no-verify}, {@code git commit -n};</li>
 *   <li>writes to protected paths: output redirection ({@code >}, {@code >>}), {@code rm}, {@code mv},
 *       {@code cp} (destination), {@code sed -i}, {@code tee}, and
 *       {@code git checkout|restore|reset|stash|mv|rm} with a protected path argument;</li>
 *   <li>running {@code warden waive} ({@code warden waive ...}, or {@code java} with {@code -jar}/{@code -cp}
 *       pointing at anything named {@code *warden*} followed by {@code waive}): waivers are human-only.</li>
 * </ul>
 * Relative paths are resolved against the directory a {@code cd}/{@code pushd} earlier in the same command
 * moved to: after {@code ;}, {@code &&} or a newline at the same subshell level it applies; after
 * {@code ||} both the old and the new directory are checked; in a pipeline/background job or after
 * its subshell closes it does not apply; an unknown target ({@code cd}, {@code cd -}, {@code ~}, {@code $X})
 * keeps the current directory.
 * Pattern-based by design; writes done through interpreters ({@code python -c}, {@code node -e},
 * PowerShell) are not caught. {@code verify} is the final authority.
 */
public final class BashCommandGuard {

    private static final Pattern SKIP_PROPERTY =
            Pattern.compile("^-D(skipTests|maven\\.test\\.skip|maven\\.test\\.failure\\.ignore)(?:=(.*))?$");
    private static final Pattern ASSIGNMENT = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*=.*");
    private static final Set<String> WRAPPERS = Set.of("sudo", "env", "command", "nohup", "time", "exec", "builtin");
    private static final Set<String> SHELLS = Set.of("bash", "sh", "zsh", "dash");
    private static final Set<String> GIT_PATH_SUBCOMMANDS = Set.of("checkout", "restore", "reset", "stash", "mv", "rm");
    private static final Set<String> GIT_GLOBAL_OPTS_WITH_VALUE = Set.of("-C", "-c", "--git-dir", "--work-tree", "--namespace");
    private static final Set<String> GIT_OPTS_WITH_VALUE = Set.of("-m", "--message", "-b", "-B", "--orphan", "-s", "--source", "--pathspec-from-file");
    private static final Set<String> WARDEN_COMMANDS = Set.of("warden", "warden.cmd", "warden.bat", "warden.sh", "warden.jar");
    private static final Set<String> JAVA_CLASSPATH_OPTS = Set.of("-jar", "-cp", "-classpath", "--class-path");
    private static final Set<String> CD_COMMANDS = Set.of("cd", "pushd");
    private static final String GIT_COMMIT_VALUE_FLAGS = "mFCct";
    private static final int MAX_NESTING = 3;

    private final ProtectedPathGuard paths;

    public BashCommandGuard(ProtectedPathGuard paths) {
        this.paths = Objects.requireNonNull(paths, "paths");
    }

    public GuardDecision check(String command) {
        if (command == null || command.isBlank()) {
            return GuardDecision.allow();
        }
        return check(command, 0, List.of(paths.paths().cwd()));
    }

    /** A {@code cd} seen in the previous segment, waiting to see which operator follows it. */
    private record PendingCd(List<String> dirs, int depth) {
    }

    private GuardDecision check(String command, int nesting, List<String> startDirs) {
        List<String> dirs = startDirs;
        Deque<List<String>> outer = new ArrayDeque<>();
        int depth = 0;
        PendingCd pending = null;
        for (Segment seg : ShellWords.split(command)) {
            if (pending != null) {
                if (seg.depth() >= pending.depth() && depth == pending.depth()) {
                    dirs = switch (seg.sep()) {
                        case ";", "&&", "\n" -> pending.dirs();
                        case "||" -> union(dirs, pending.dirs()); // cd may or may not have run
                        default -> dirs; // | or &: the cd ran in its own subshell
                    };
                }
                pending = null;
            }
            while (depth < seg.depth()) {
                outer.push(dirs);
                depth++;
            }
            while (depth > seg.depth()) {
                dirs = outer.isEmpty() ? dirs : outer.pop();
                depth--;
            }
            for (String dir : dirs) {
                GuardDecision d = checkSegment(seg, nesting, dir);
                if (d.blocked()) {
                    return d;
                }
            }
            List<String> words = stripPrefix(seg.words());
            if (!words.isEmpty() && CD_COMMANDS.contains(commandName(words.get(0)))) {
                pending = new PendingCd(cdTargets(dirs, words.subList(1, words.size())), seg.depth());
            }
        }
        return GuardDecision.allow();
    }

    /** New directories after {@code cd <args>} from each of {@code dirs}; unknown target = unchanged. */
    private List<String> cdTargets(List<String> dirs, List<String> args) {
        List<String> ops = nonOptions(args, Set.of());
        if (ops.isEmpty()) {
            return dirs; // cd alone = $HOME
        }
        String t = ops.get(0);
        if (t.isBlank() || t.equals("-") || t.startsWith("~") || t.indexOf('$') >= 0 || Glob.hasWildcard(t)) {
            return dirs;
        }
        List<String> out = new ArrayList<>();
        for (String d : dirs) {
            out.add(paths.paths().resolve(d, t));
        }
        return out;
    }

    private static List<String> union(List<String> a, List<String> b) {
        Set<String> s = new LinkedHashSet<>(a);
        s.addAll(b);
        return List.copyOf(s);
    }

    private GuardDecision checkSegment(Segment seg, int nesting, String dir) {
        Function<String, String> at = dir.equals(paths.paths().cwd()) ? p -> p : p -> paths.paths().resolve(dir, p);
        for (String target : seg.outputRedirects()) {
            Optional<String> glob = paths.protectedBy(at.apply(target));
            if (glob.isPresent()) {
                return protectedWrite("output redirection to " + target, glob.get());
            }
        }
        for (String w : seg.words()) {
            GuardDecision d = checkSkipFlag(w);
            if (d.blocked()) {
                return d;
            }
            if (ASSIGNMENT.matcher(w).matches()) { // MAVEN_OPTS="-DskipTests ..."
                for (String part : w.substring(w.indexOf('=') + 1).split("\\s+")) {
                    d = checkSkipFlag(part);
                    if (d.blocked()) {
                        return d;
                    }
                }
            }
        }

        List<String> words = stripPrefix(seg.words());
        if (words.isEmpty()) {
            return GuardDecision.allow();
        }
        String cmd = commandName(words.get(0));
        List<String> args = words.subList(1, words.size());
        if (invokesWaive(cmd, args)) {
            return GuardDecision.block("Bash command runs `warden waive`. Waivers are human-only: the agent must not "
                    + "create them. Stop and ask the user whether this finding should be waived.");
        }
        return switch (cmd) {
            case "rm", "mv" -> firstCovered(cmd, nonOptions(args, Set.of()), at);
            case "cp" -> checkCp(args, at);
            case "sed" -> isInPlaceSed(args)
                    ? firstProtected("sed -i", nonOptions(args, Set.of("-e", "-f", "--expression", "--file")), at)
                    : GuardDecision.allow();
            case "tee" -> firstProtected("tee", nonOptions(args, Set.of()), at);
            case "git" -> checkGit(args, at);
            default -> SHELLS.contains(cmd) && nesting < MAX_NESTING ? checkShellC(args, nesting, dir) : GuardDecision.allow();
        };
    }

    /** {@code warden ... waive}, or {@code java ... -jar|-cp <*warden*> ... waive}. */
    private static boolean invokesWaive(String cmd, List<String> args) {
        if (WARDEN_COMMANDS.contains(cmd)) {
            return args.contains("waive");
        }
        if (!cmd.equals("java") && !cmd.equals("javaw")) {
            return false;
        }
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            String value = null;
            if (JAVA_CLASSPATH_OPTS.contains(a) && i + 1 < args.size()) {
                value = args.get(i + 1);
            } else if (a.startsWith("--class-path=")) {
                value = a.substring("--class-path=".length());
            }
            if (value != null && value.toLowerCase(Locale.ROOT).contains("warden")
                    && args.subList(i + 1, args.size()).contains("waive")) {
                return true;
            }
        }
        return false;
    }

    private GuardDecision checkSkipFlag(String word) {
        Matcher m = SKIP_PROPERTY.matcher(word);
        if (m.matches()) {
            String value = m.group(2);
            if (value == null || !value.strip().equalsIgnoreCase("false")) {
                return GuardDecision.block("Bash command uses " + word + ", which skips tests or ignores test failures. "
                        + "Run the tests and fix the failures instead.");
            }
        }
        if (word.equals("--no-verify")) {
            return GuardDecision.block("Bash command uses --no-verify, which bypasses verification hooks. "
                    + "Let the hooks run and fix what they report.");
        }
        return GuardDecision.allow();
    }

    private GuardDecision checkCp(List<String> args, Function<String, String> at) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if ((a.equals("-t") || a.equals("--target-directory")) && i + 1 < args.size()) {
                return firstCovered("cp", List.of(args.get(i + 1)), at);
            }
            if (a.startsWith("--target-directory=")) {
                return firstCovered("cp", List.of(a.substring("--target-directory=".length())), at);
            }
        }
        List<String> operands = nonOptions(args, Set.of());
        if (operands.size() < 2) {
            return GuardDecision.allow();
        }
        return firstCovered("cp", List.of(operands.get(operands.size() - 1)), at);
    }

    private static boolean isInPlaceSed(List<String> args) {
        for (String a : args) {
            if (a.equals("--")) {
                return false;
            }
            if (a.startsWith("--in-place")) {
                return true;
            }
            if (a.startsWith("-i")) {
                return true;
            }
            if (a.matches("^-[A-Za-z]+$") && a.indexOf('i') > 0) {
                return true;
            }
        }
        return false;
    }

    private GuardDecision checkGit(List<String> args, Function<String, String> at) {
        int i = 0;
        while (i < args.size() && args.get(i).startsWith("-")) {
            String a = args.get(i);
            i += GIT_GLOBAL_OPTS_WITH_VALUE.contains(a) ? 2 : 1;
        }
        if (i >= args.size()) {
            return GuardDecision.allow();
        }
        String sub = args.get(i);
        List<String> rest = args.subList(i + 1, args.size());
        if (sub.equals("commit")) {
            return checkCommitNoVerify(rest);
        }
        if (!GIT_PATH_SUBCOMMANDS.contains(sub)) {
            return GuardDecision.allow();
        }
        return firstCovered("git " + sub, nonOptions(rest, GIT_OPTS_WITH_VALUE), at);
    }

    private static GuardDecision checkCommitNoVerify(List<String> args) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("--")) {
                break;
            }
            if (a.startsWith("--") || !a.startsWith("-") || a.length() < 2) {
                if (a.equals("--message") || a.equals("--file") || a.equals("--author")) {
                    i++;
                }
                continue;
            }
            for (int k = 1; k < a.length(); k++) {
                char f = a.charAt(k);
                if (f == 'n') {
                    return GuardDecision.block("git commit -n skips the commit hooks (same as --no-verify). "
                            + "Let the hooks run and fix what they report.");
                }
                if (GIT_COMMIT_VALUE_FLAGS.indexOf(f) >= 0) {
                    if (k == a.length() - 1) {
                        i++; // value is the next word
                    }
                    break; // rest of this word is the value
                }
            }
        }
        return GuardDecision.allow();
    }

    private GuardDecision checkShellC(List<String> args, int nesting, String dir) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.matches("^-[A-Za-z]*c[A-Za-z]*$") && i + 1 < args.size()) {
                return check(args.get(i + 1), nesting + 1, List.of(dir));
            }
        }
        return GuardDecision.allow();
    }

    private GuardDecision firstCovered(String what, List<String> operands, Function<String, String> at) {
        for (String op : operands) {
            Optional<String> glob = paths.coveredBy(at.apply(op));
            if (glob.isPresent()) {
                return protectedWrite(what + " " + op, glob.get());
            }
        }
        return GuardDecision.allow();
    }

    private GuardDecision firstProtected(String what, List<String> operands, Function<String, String> at) {
        for (String op : operands) {
            Optional<String> glob = paths.protectedBy(at.apply(op));
            if (glob.isPresent()) {
                return protectedWrite(what + " " + op, glob.get());
            }
        }
        return GuardDecision.allow();
    }

    private static GuardDecision protectedWrite(String what, String glob) {
        return GuardDecision.block("Bash command would modify a protected path (" + what + "; protected by '" + glob
                + "'). Protected files are human-owned: leave them alone, or stop and ask the user.");
    }

    /** Words that are not options; after {@code --} everything is an operand. */
    private static List<String> nonOptions(List<String> args, Set<String> optsWithValue) {
        List<String> out = new ArrayList<>();
        boolean endOfOptions = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (endOfOptions) {
                out.add(a);
            } else if (a.equals("--")) {
                endOfOptions = true;
            } else if (optsWithValue.contains(a)) {
                i++;
            } else if (!a.startsWith("-") || a.equals("-")) {
                out.add(a);
            }
        }
        return out;
    }

    /** Drops leading {@code VAR=value} assignments and wrappers like {@code sudo}/{@code env}. */
    private static List<String> stripPrefix(List<String> words) {
        int i = 0;
        while (i < words.size()) {
            String w = words.get(i);
            if (ASSIGNMENT.matcher(w).matches()) {
                i++;
            } else if (WRAPPERS.contains(commandName(w))) {
                i++;
                while (i < words.size() && words.get(i).startsWith("-")) {
                    i++;
                }
            } else {
                break;
            }
        }
        return words.subList(i, words.size());
    }

    private static String commandName(String word) {
        String w = word.replace('\\', '/');
        String name = w.substring(w.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        return name.endsWith(".exe") ? name.substring(0, name.length() - 4) : name;
    }
}
