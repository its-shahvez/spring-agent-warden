package io.github.itsshahvez.warden.guard;

import io.github.itsshahvez.warden.guard.ShellWords.Segment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PreToolUse check for the Bash tool. Blocks:
 * <ul>
 *   <li>test skipping: {@code -DskipTests}, {@code -Dmaven.test.skip}, {@code -Dmaven.test.failure.ignore}
 *       (any value except {@code false}), {@code --no-verify}, {@code git commit -n};</li>
 *   <li>writes to protected paths: output redirection ({@code >}, {@code >>}), {@code rm}, {@code mv},
 *       {@code cp} (destination), {@code sed -i}, {@code tee}, and
 *       {@code git checkout|restore|reset|stash|mv|rm} with a protected path argument.</li>
 * </ul>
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
        return check(command, 0);
    }

    private GuardDecision check(String command, int depth) {
        for (Segment seg : ShellWords.split(command)) {
            GuardDecision d = checkSegment(seg, depth);
            if (d.blocked()) {
                return d;
            }
        }
        return GuardDecision.allow();
    }

    private GuardDecision checkSegment(Segment seg, int depth) {
        for (String target : seg.outputRedirects()) {
            Optional<String> glob = paths.protectedBy(target);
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
        return switch (cmd) {
            case "rm", "mv" -> firstCovered(cmd, nonOptions(args, Set.of()));
            case "cp" -> checkCp(args);
            case "sed" -> isInPlaceSed(args) ? firstProtected("sed -i", nonOptions(args, Set.of("-e", "-f", "--expression", "--file"))) : GuardDecision.allow();
            case "tee" -> firstProtected("tee", nonOptions(args, Set.of()));
            case "git" -> checkGit(args);
            default -> SHELLS.contains(cmd) && depth < MAX_NESTING ? checkShellC(args, depth) : GuardDecision.allow();
        };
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

    private GuardDecision checkCp(List<String> args) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if ((a.equals("-t") || a.equals("--target-directory")) && i + 1 < args.size()) {
                return firstCovered("cp", List.of(args.get(i + 1)));
            }
            if (a.startsWith("--target-directory=")) {
                return firstCovered("cp", List.of(a.substring("--target-directory=".length())));
            }
        }
        List<String> operands = nonOptions(args, Set.of());
        if (operands.size() < 2) {
            return GuardDecision.allow();
        }
        return firstCovered("cp", List.of(operands.get(operands.size() - 1)));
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

    private GuardDecision checkGit(List<String> args) {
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
        return firstCovered("git " + sub, nonOptions(rest, GIT_OPTS_WITH_VALUE));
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

    private GuardDecision checkShellC(List<String> args, int depth) {
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.matches("^-[A-Za-z]*c[A-Za-z]*$") && i + 1 < args.size()) {
                return check(args.get(i + 1), depth + 1);
            }
        }
        return GuardDecision.allow();
    }

    private GuardDecision firstCovered(String what, List<String> operands) {
        for (String op : operands) {
            Optional<String> glob = paths.coveredBy(op);
            if (glob.isPresent()) {
                return protectedWrite(what + " " + op, glob.get());
            }
        }
        return GuardDecision.allow();
    }

    private GuardDecision firstProtected(String what, List<String> operands) {
        for (String op : operands) {
            Optional<String> glob = paths.protectedBy(op);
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
