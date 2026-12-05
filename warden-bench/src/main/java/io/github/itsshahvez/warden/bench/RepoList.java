package io.github.itsshahvez.warden.bench;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code benchmark/repos.txt}: one repo per line, {@code <name> <git-url> [path-filter]}; blank lines and
 * {@code #} comments are ignored.
 */
final class RepoList {

    /** @param pathFilter repo-relative directory (no trailing slash) or null for the whole repo */
    record Repo(String name, String url, String pathFilter) {

        /** True when {@code file} (repo-relative, {@code /} separators) is inside the path filter. */
        boolean inScope(String file) {
            return pathFilter == null || file.equals(pathFilter) || file.startsWith(pathFilter + "/");
        }
    }

    private RepoList() {
    }

    static List<Repo> load(Path file) throws IOException {
        return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    static List<Repo> parse(List<String> lines) {
        List<Repo> repos = new ArrayList<>();
        Set<String> names = new HashSet<>();
        int n = 0;
        for (String raw : lines) {
            n++;
            int hash = raw.indexOf('#');
            String line = (hash >= 0 ? raw.substring(0, hash) : raw).strip();
            if (line.isEmpty()) {
                continue;
            }
            String[] f = line.split("\\s+");
            if (f.length < 2 || f.length > 3) {
                throw new BenchException("repos.txt line " + n + ": expected <name> <git-url> [path-filter]");
            }
            if (!PathSafety.validName(f[0])) {
                throw new BenchException("repos.txt line " + n + ": invalid name '" + f[0] + "'");
            }
            if (!names.add(f[0])) {
                throw new BenchException("repos.txt line " + n + ": duplicate name '" + f[0] + "'");
            }
            String filter = null;
            if (f.length == 3) {
                filter = f[2].replace('\\', '/');
                while (filter.endsWith("/")) {
                    filter = filter.substring(0, filter.length() - 1);
                }
                if (filter.isEmpty() || filter.startsWith("/") || filter.contains("..")) {
                    throw new BenchException("repos.txt line " + n + ": invalid path filter '" + f[2] + "'");
                }
            }
            repos.add(new Repo(f[0], f[1], filter));
        }
        return List.copyOf(repos);
    }
}
