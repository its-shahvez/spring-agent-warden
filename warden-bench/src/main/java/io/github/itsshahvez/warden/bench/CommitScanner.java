package io.github.itsshahvez.warden.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Scans one repo: for each of the last N non-merge commits (oldest first), checks out the commit in
 * {@code <bench-dir>/<name>} and runs {@code warden verify --ci --static-only --base <c>^}. Writes
 * {@code <name>.jsonl} (one line per finding), {@code <name>.commits.jsonl} (one line per commit) and
 * {@code <name>.meta.json} into the results dir. The clone is restored to its original HEAD at the end.
 */
final class CommitScanner {

    /** Author or subject matching this → "bot" (bots, generators, dependency bumps); otherwise "human". */
    static final Pattern BOT = Pattern.compile("jhipster|bot|bump|dependabot|renovate|upgrade", Pattern.CASE_INSENSITIVE);

    static final String DEFAULT_REF = "refs/remotes/origin/HEAD";

    private static final ObjectMapper JSON = new ObjectMapper();

    record CommitInfo(String sha, List<String> parents, String author, String subject) {
        String origin() {
            return origin(author, subject);
        }

        static String origin(String author, String subject) {
            return BOT.matcher(author).find() || BOT.matcher(subject).find() ? "bot" : "human";
        }
    }

    record Totals(int commits, int pass, int block, int error, int timeout, int skippedRoot) {
    }

    private final Git git;
    private final WardenRunner runner;
    private final Path benchDir;
    private final Path wardenRoot;
    private final Duration timeout;
    private final PrintStream log;

    CommitScanner(Git git, WardenRunner runner, Path benchDir, Path wardenRoot, Duration timeout, PrintStream log) {
        this.git = git;
        this.runner = runner;
        this.benchDir = benchDir;
        this.wardenRoot = wardenRoot;
        this.timeout = timeout;
        this.log = log;
    }

    Totals scan(RepoList.Repo repo, int n, Path resultsDir) throws IOException {
        Path clone = PathSafety.cloneDir(benchDir, repo.name(), wardenRoot);
        prepareClone(repo, clone);

        String tip = resolveTip(clone);
        String original = currentHead(clone);
        List<CommitInfo> commits = listCommits(clone, tip, n, repo.pathFilter());
        log.printf("[%s] %d commits from %s%s%n", repo.name(), commits.size(), tip.substring(0, 10),
                repo.pathFilter() == null ? "" : " (path " + repo.pathFilter() + ")");

        Files.createDirectories(resultsDir);
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("repo", repo.name());
        meta.put("url", repo.url());
        meta.put("pathFilter", repo.pathFilter());
        meta.put("tip", tip);
        meta.put("n", n);
        meta.put("commitsListed", commits.size());
        meta.put("timeoutSeconds", timeout.toSeconds());
        meta.put("warden", wardenVersion());
        meta.put("startedAt", Instant.now().toString());

        int pass = 0, block = 0, error = 0, timedOut = 0, root = 0;
        try (BufferedWriter findingsOut = Files.newBufferedWriter(resultsDir.resolve(repo.name() + ".jsonl"), StandardCharsets.UTF_8);
             BufferedWriter commitsOut = Files.newBufferedWriter(resultsDir.resolve(repo.name() + ".commits.jsonl"), StandardCharsets.UTF_8)) {
            int i = 0;
            for (CommitInfo c : commits) {
                i++;
                Map<String, Object> rec = scanOne(repo, clone, c, findingsOut);
                commitsOut.write(JSON.writeValueAsString(rec));
                commitsOut.newLine();
                commitsOut.flush();
                findingsOut.flush();
                String status = (String) rec.get("status");
                switch (status) {
                    case "pass" -> pass++;
                    case "block" -> block++;
                    case "timeout" -> timedOut++;
                    case "skipped-root" -> root++;
                    default -> error++;
                }
                log.printf("[%s] %d/%d %s %s%s %dms%n", repo.name(), i, commits.size(), c.sha().substring(0, 10), status,
                        "block".equals(status) ? " (" + rec.get("blocks") + " BLOCK)" : "", (Long) rec.get("elapsedMs"));
            }
        } finally {
            git.run(clone, "checkout", "-q", "-f", original);
        }
        Totals totals = new Totals(commits.size(), pass, block, error, timedOut, root);
        meta.put("finishedAt", Instant.now().toString());
        meta.put("totals", totals);
        Files.writeString(resultsDir.resolve(repo.name() + ".meta.json"),
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(meta) + "\n", StandardCharsets.UTF_8);
        return totals;
    }

    private Map<String, Object> scanOne(RepoList.Repo repo, Path clone, CommitInfo c, BufferedWriter findingsOut) throws IOException {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("commit", c.sha());
        rec.put("origin", c.origin());
        rec.put("author", c.author());
        rec.put("subject", c.subject());
        if (c.parents().isEmpty()) {
            rec.put("status", "skipped-root");
            rec.put("elapsedMs", 0L);
            return rec;
        }
        try {
            git.run(clone, "checkout", "-q", "-f", "--detach", c.sha());
            git.run(clone, "clean", "-fdq");
        } catch (BenchException e) {
            rec.put("status", "error");
            rec.put("elapsedMs", 0L);
            rec.put("error", "checkout: " + e.getMessage());
            return rec;
        }
        Proc.Outcome o = runner.verify(clone, c.sha() + "^", timeout);
        rec.put("elapsedMs", o.elapsedMs());
        if (o.timedOut()) {
            rec.put("status", "timeout");
            return rec;
        }
        Optional<CiMarkdownParser.Report> report;
        try {
            report = CiMarkdownParser.parse(o.out());
        } catch (BenchException e) {
            rec.put("status", "error");
            rec.put("error", e.getMessage());
            return rec;
        }
        if (report.isEmpty() || !(report.get().status().equals("PASS") || report.get().status().equals("BLOCK"))) {
            rec.put("status", "error");
            rec.put("wardenExit", o.exit());
            String why = o.firstErrLine();
            rec.put("error", !why.isEmpty() ? why
                    : report.map(r -> "unexpected status " + r.status()).orElse("no report (exit " + o.exit() + ")"));
            return rec;
        }
        int findings = 0, blocks = 0, parseErrors = 0, dropped = 0;
        for (CiMarkdownParser.Row r : report.get().rows()) {
            if (!repo.inScope(r.file())) {
                dropped++;
                continue;
            }
            findings++;
            if ("BLOCK".equals(r.severity())) {
                blocks++;
            }
            if ("T000".equals(r.rule())) {
                parseErrors++;
            }
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("commit", c.sha());
            f.put("rule", r.rule());
            f.put("severity", r.severity());
            f.put("file", r.file());
            f.put("line", r.line());
            f.put("symbol", r.symbol());
            f.put("message", r.message());
            findingsOut.write(JSON.writeValueAsString(f));
            findingsOut.newLine();
        }
        rec.put("status", blocks > 0 ? "block" : "pass");
        rec.put("wardenStatus", report.get().status());
        rec.put("findings", findings);
        rec.put("blocks", blocks);
        rec.put("parseErrors", parseErrors);
        rec.put("droppedOutsidePath", dropped);
        return rec;
    }

    /** Clones if missing; an existing dir must be a git repo whose top level is exactly the clone dir. */
    private void prepareClone(RepoList.Repo repo, Path clone) {
        if (!Files.exists(clone)) {
            Path bench = clone.getParent();
            try {
                Files.createDirectories(bench);
            } catch (IOException e) {
                throw new BenchException("cannot create bench dir " + bench + ": " + e.getMessage());
            }
            Proc.Outcome inside = git.exec(bench, "rev-parse", "--is-inside-work-tree");
            if (inside.exit() == 0 && inside.out().strip().equals("true")) {
                throw new BenchException("bench dir " + bench + " is inside a git work tree; refusing to clone there");
            }
            log.printf("[%s] cloning %s into %s%n", repo.name(), repo.url(), clone);
            git.run(bench, "clone", "-q", "-c", "core.longpaths=true", repo.url(), repo.name());
        }
        Proc.Outcome top = git.exec(clone, "rev-parse", "--show-toplevel");
        if (top.exit() != 0) {
            throw new BenchException(clone + " exists but is not a git repository");
        }
        Path real = PathSafety.canonical(Path.of(top.out().strip()));
        if (!real.equals(clone)) {
            throw new BenchException(clone + " is not its own git repository (top level is " + real + ")");
        }
    }

    private String resolveTip(Path clone) {
        Proc.Outcome o = git.exec(clone, "rev-parse", "--verify", "-q", DEFAULT_REF + "^{commit}");
        if (o.exit() != 0) {
            throw new BenchException("cannot resolve " + DEFAULT_REF + " in " + clone
                    + " (run `git remote set-head origin -a` there)");
        }
        return o.out().strip();
    }

    private String currentHead(Path clone) {
        Proc.Outcome branch = git.exec(clone, "symbolic-ref", "-q", "--short", "HEAD");
        return branch.exit() == 0 ? branch.out().strip() : git.run(clone, "rev-parse", "HEAD").strip();
    }

    List<CommitInfo> listCommits(Path clone, String tip, int n, String pathFilter) {
        List<String> args = new ArrayList<>(List.of("log", "--no-merges", "-n", Integer.toString(n),
                "--format=%H%x1f%P%x1f%an <%ae>%x1f%s", tip));
        if (pathFilter != null) {
            args.add("--");
            args.add(pathFilter);
        }
        List<CommitInfo> out = new ArrayList<>();
        for (String line : git.run(clone, args.toArray(String[]::new)).split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            String[] f = line.split("\u001f", -1);
            if (f.length < 4) {
                throw new BenchException("unexpected git log line: " + line);
            }
            List<String> parents = f[1].isBlank() ? List.of() : List.of(f[1].strip().split(" "));
            out.add(new CommitInfo(f[0], parents, f[2], f[3].strip()));
        }
        Collections.reverse(out); // oldest first: each checkout is a small diff
        return out;
    }

    private String wardenVersion() {
        Proc.Outcome head = git.exec(wardenRoot, "rev-parse", "HEAD");
        if (head.exit() != 0) {
            return "unknown";
        }
        Proc.Outcome st = git.exec(wardenRoot, "status", "--porcelain", "--untracked-files=no");
        return head.out().strip() + (st.exit() == 0 && !st.out().isBlank() ? "-dirty" : "");
    }
}
