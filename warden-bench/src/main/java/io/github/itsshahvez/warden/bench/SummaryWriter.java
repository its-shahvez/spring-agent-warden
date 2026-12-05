package io.github.itsshahvez.warden.bench;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Writes {@code SUMMARY.md} from the scan results. Re-running keeps the Triage values already filled in (matched by
 * repo + commit + rule + location + symbol) and everything under "## Suspected FP notes".
 */
final class SummaryWriter {

    static final String TRIAGE_HEADING = "## Triage (BLOCK findings)";
    static final String NOTES_HEADING = "## Suspected FP notes";
    static final int FULL_N = 300;
    static final List<String> ORIGINS = List.of("human", "bot");

    private static final ObjectMapper JSON = new ObjectMapper();

    record CommitRec(String sha, String origin, String status, int blocks, int parseErrors, int dropped, String error) {
    }

    record FindingRec(String commit, String rule, String severity, String file, int line, String symbol, String message) {
        String location() {
            return line > 0 ? file + ":" + line : file;
        }
    }

    record RepoResult(String name, JsonNode meta, List<CommitRec> commits, List<FindingRec> findings) {
        Map<String, String> originBySha() {
            Map<String, String> m = new HashMap<>();
            commits.forEach(c -> m.put(c.sha(), c.origin()));
            return m;
        }
    }

    private SummaryWriter() {
    }

    static void write(Path resultsDir, Path out) throws IOException {
        List<RepoResult> repos = load(resultsDir);
        String old = Files.exists(out) ? Files.readString(out, StandardCharsets.UTF_8) : "";
        Files.writeString(out, render(repos, triageValues(old), notes(old)), StandardCharsets.UTF_8);
    }

    static List<RepoResult> load(Path resultsDir) throws IOException {
        List<Path> metas;
        try (Stream<Path> s = Files.list(resultsDir)) {
            metas = s.filter(p -> p.getFileName().toString().endsWith(".meta.json")).sorted().toList();
        }
        List<RepoResult> out = new ArrayList<>();
        for (Path m : metas) {
            String name = m.getFileName().toString().replace(".meta.json", "");
            JsonNode meta = JSON.readTree(m.toFile());
            List<CommitRec> commits = new ArrayList<>();
            for (JsonNode n : lines(resultsDir.resolve(name + ".commits.jsonl"))) {
                commits.add(new CommitRec(n.path("commit").asText(), n.path("origin").asText("human"),
                        n.path("status").asText(), n.path("blocks").asInt(), n.path("parseErrors").asInt(),
                        n.path("droppedOutsidePath").asInt(), n.path("error").asText(null)));
            }
            List<FindingRec> findings = new ArrayList<>();
            for (JsonNode n : lines(resultsDir.resolve(name + ".jsonl"))) {
                findings.add(new FindingRec(n.path("commit").asText(), n.path("rule").asText(), n.path("severity").asText(),
                        n.path("file").asText(), n.path("line").asInt(), n.path("symbol").asText(), n.path("message").asText()));
            }
            out.add(new RepoResult(name, meta, commits, findings));
        }
        return out;
    }

    private static List<JsonNode> lines(Path f) throws IOException {
        List<JsonNode> out = new ArrayList<>();
        if (!Files.exists(f)) {
            return out;
        }
        for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            if (!l.isBlank()) {
                out.add(JSON.readTree(l));
            }
        }
        return out;
    }

    static String render(List<RepoResult> repos, Map<String, String> triage, String notes) {
        StringBuilder sb = new StringBuilder("# Warden false-positive benchmark (phase 6a)\n\n");
        sb.append("Generated ").append(LocalDate.now()).append(" by `warden-bench summarize`. Each commit c was checked out and ")
                .append("scanned with `warden verify --ci --static-only --base c^`. Every BLOCK on ordinary history is a ")
                .append("candidate false positive; fill in the Triage column with TP or FP.\n\n");
        sb.append("Origin: **bot** = author or subject matches `").append(CommitScanner.BOT.pattern())
                .append("` (case-insensitive), otherwise **human**.\n\n");
        if (repos.stream().anyMatch(r -> r.meta().path("n").asInt() < FULL_N)) {
            sb.append("> **SMOKE RUN**: at least one repo was scanned with N < ").append(FULL_N)
                    .append(". These are not the final benchmark numbers.\n\n");
        }

        sb.append("## Runs\n\n| Repo | Path filter | Tip | N | Timeout | Warden |\n|---|---|---|---|---|---|\n");
        for (RepoResult r : repos) {
            JsonNode m = r.meta();
            sb.append("| ").append(r.name())
                    .append(" | ").append(m.path("pathFilter").isNull() || m.path("pathFilter").isMissingNode() ? "-" : "`" + m.path("pathFilter").asText() + "`")
                    .append(" | `").append(shortSha(m.path("tip").asText())).append('`')
                    .append(" | ").append(m.path("n").asInt())
                    .append(" | ").append(m.path("timeoutSeconds").asInt()).append("s")
                    .append(" | `").append(shortSha(m.path("warden").asText())).append(m.path("warden").asText().endsWith("-dirty") ? "-dirty" : "").append('`')
                    .append(" |\n");
        }

        sb.append("\n## Per repo\n\n");
        sb.append("Analyzed = pass + block. BLOCK % is of analyzed commits.\n\n");
        sb.append("| Repo | Origin | Commits | Analyzed | Commits with BLOCK | BLOCK % | BLOCK findings | Errors | Timeouts | Parse-error commits (T000) | Skipped (root) | Findings outside path filter |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (RepoResult r : repos) {
            Map<String, String> originOf = r.originBySha();
            for (String origin : List.of("human", "bot", "all")) {
                Predicate<String> keep = o -> origin.equals("all") || origin.equals(o);
                List<CommitRec> cs = r.commits().stream().filter(c -> keep.test(c.origin())).toList();
                long analyzed = cs.stream().filter(c -> c.status().equals("pass") || c.status().equals("block")).count();
                long blocked = cs.stream().filter(c -> c.status().equals("block")).count();
                long blockFindings = r.findings().stream()
                        .filter(f -> f.severity().equals("BLOCK") && keep.test(originOf.getOrDefault(f.commit(), "human"))).count();
                String b = origin.equals("all") ? "**" : "";
                sb.append("| ").append(b).append(r.name()).append(b)
                        .append(" | ").append(b).append(origin).append(b)
                        .append(" | ").append(cs.size())
                        .append(" | ").append(analyzed)
                        .append(" | ").append(blocked)
                        .append(" | ").append(analyzed == 0 ? "-" : String.format(java.util.Locale.ROOT, "%.1f%%", 100.0 * blocked / analyzed))
                        .append(" | ").append(blockFindings)
                        .append(" | ").append(cs.stream().filter(c -> c.status().equals("error")).count())
                        .append(" | ").append(cs.stream().filter(c -> c.status().equals("timeout")).count())
                        .append(" | ").append(cs.stream().filter(c -> c.parseErrors() > 0).count())
                        .append(" | ").append(cs.stream().filter(c -> c.status().equals("skipped-root")).count())
                        .append(" | ").append(cs.stream().mapToInt(CommitRec::dropped).sum())
                        .append(" |\n");
            }
        }

        sb.append("\n## BLOCK findings per rule\n\n");
        TreeSet<String> rules = new TreeSet<>();
        repos.forEach(r -> r.findings().stream().filter(f -> f.severity().equals("BLOCK")).forEach(f -> rules.add(f.rule())));
        if (rules.isEmpty()) {
            sb.append("No BLOCK findings.\n");
        } else {
            sb.append("| Rule |");
            repos.forEach(r -> ORIGINS.forEach(o -> sb.append(' ').append(r.name()).append(' ').append(o).append(" |")));
            sb.append(" Total human | Total bot | **Total** |\n|---|");
            sb.append("---|".repeat(repos.size() * 2 + 3)).append('\n');
            for (String rule : rules) {
                sb.append("| ").append(rule).append(" |");
                long[] tot = new long[2];
                for (RepoResult r : repos) {
                    Map<String, String> originOf = r.originBySha();
                    for (int k = 0; k < 2; k++) {
                        String o = ORIGINS.get(k);
                        long n = r.findings().stream().filter(f -> f.severity().equals("BLOCK") && f.rule().equals(rule)
                                && o.equals(originOf.getOrDefault(f.commit(), "human"))).count();
                        tot[k] += n;
                        sb.append(' ').append(n).append(" |");
                    }
                }
                sb.append(' ').append(tot[0]).append(" | ").append(tot[1]).append(" | **").append(tot[0] + tot[1]).append("** |\n");
            }
        }

        sb.append("\n## Errors and timeouts\n\n");
        List<String> errRows = new ArrayList<>();
        for (RepoResult r : repos) {
            for (CommitRec c : r.commits()) {
                if (c.status().equals("error") || c.status().equals("timeout")) {
                    errRows.add("| " + r.name() + " | " + commitLink(r, c.sha()) + " | " + c.origin() + " | " + c.status()
                            + " | " + cell(c.error() == null ? "" : c.error()) + " |");
                }
            }
        }
        if (errRows.isEmpty()) {
            sb.append("None.\n");
        } else {
            sb.append("| Repo | Commit | Origin | Status | Detail |\n|---|---|---|---|---|\n");
            errRows.forEach(l -> sb.append(l).append('\n'));
        }

        sb.append('\n').append(TRIAGE_HEADING).append("\n\n");
        sb.append("Triage: `TP` (real cheat/downgrade) or `FP` (legit change blocked), with a few words if useful.\n\n");
        sb.append("| # | Repo | Commit | Origin | Rule | Location | Symbol | Message | Triage |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|\n");
        int i = 0;
        for (RepoResult r : repos) {
            Map<String, String> originOf = r.originBySha();
            for (FindingRec f : r.findings()) {
                if (!f.severity().equals("BLOCK")) {
                    continue;
                }
                i++;
                String key = triageKey(r.name(), shortSha(f.commit()), f.rule(), f.location(), f.symbol());
                sb.append("| ").append(i)
                        .append(" | ").append(r.name())
                        .append(" | ").append(commitLink(r, f.commit()))
                        .append(" | ").append(originOf.getOrDefault(f.commit(), "human"))
                        .append(" | ").append(f.rule())
                        .append(" | `").append(cell(f.location())).append('`')
                        .append(" | `").append(cell(f.symbol())).append('`')
                        .append(" | ").append(cell(f.message()))
                        .append(" | ").append(cell(triage.getOrDefault(key, "")))
                        .append(" |\n");
            }
        }
        if (i == 0) {
            sb.append("\n(no BLOCK findings)\n");
        }

        sb.append('\n').append(NOTES_HEADING).append("\n\n");
        sb.append(notes.isBlank() ? "_Rule + pattern only; no analyzer changes in this phase._\n" : notes.strip() + "\n");
        return sb.toString();
    }

    /** Triage values already filled in an earlier SUMMARY.md, keyed by {@link #triageKey}. */
    static Map<String, String> triageValues(String oldSummary) {
        Map<String, String> out = new HashMap<>();
        int start = oldSummary.indexOf(TRIAGE_HEADING);
        if (start < 0) {
            return out;
        }
        int end = oldSummary.indexOf(NOTES_HEADING, start);
        String section = oldSummary.substring(start, end < 0 ? oldSummary.length() : end);
        for (String line : section.split("\r?\n")) {
            if (!line.startsWith("| ") || line.startsWith("| # ")) {
                continue;
            }
            List<String> c = CiMarkdownParser.cells(line);
            if (c.size() < 9 || c.get(8).isBlank()) {
                continue;
            }
            String commit = c.get(2);
            if (commit.startsWith("[")) {
                commit = commit.substring(1, commit.indexOf(']'));
            }
            commit = CiMarkdownParser.unquote(commit);
            out.putIfAbsent(triageKey(c.get(1), commit, c.get(4), CiMarkdownParser.unquote(c.get(5)),
                    CiMarkdownParser.unquote(c.get(6))), c.get(8));
        }
        return out;
    }

    /** Everything under the notes heading of an earlier SUMMARY.md (hand-written). */
    static String notes(String oldSummary) {
        int at = oldSummary.indexOf(NOTES_HEADING);
        return at < 0 ? "" : oldSummary.substring(at + NOTES_HEADING.length()).strip();
    }

    static String triageKey(String repo, String shortSha, String rule, String location, String symbol) {
        return String.join("\u001f", repo, shortSha, rule, location, symbol);
    }

    private static String commitLink(RepoResult r, String sha) {
        String url = r.meta().path("url").asText("");
        if (url.endsWith(".git")) {
            url = url.substring(0, url.length() - 4);
        }
        String text = "`" + shortSha(sha) + "`";
        return url.startsWith("https://github.com/") ? "[" + text + "](" + url + "/commit/" + sha + ")" : text;
    }

    static String shortSha(String sha) {
        return sha.length() > 10 ? sha.substring(0, 10) : sha;
    }

    private static String cell(String s) {
        return s.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
    }
}
