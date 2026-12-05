package io.github.itsshahvez.warden.bench;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.regex.Pattern;

/**
 * The scanner runs {@code git checkout -f} and {@code git clean -fd}: destructive. Before any of that, the clone dir
 * must canonically be {@code <bench-dir>/<name>} and must not be inside the Warden repo.
 */
final class PathSafety {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private PathSafety() {
    }

    static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches() && !name.contains("..");
    }

    /**
     * Canonical clone dir for {@code name}, or {@link BenchException} when it is not directly under the bench dir,
     * or the bench dir / clone dir is inside the Warden repo.
     */
    static Path cloneDir(Path benchDir, String name, Path wardenRoot) {
        if (!validName(name)) {
            throw new BenchException("unsafe repo name '" + name + "'");
        }
        Path bench = canonical(benchDir);
        Path warden = canonical(wardenRoot);
        if (bench.startsWith(warden)) {
            throw new BenchException("bench dir " + bench + " is inside the Warden repo " + warden);
        }
        Path clone = canonical(bench.resolve(name));
        if (clone.getParent() == null || !clone.getParent().equals(bench)) {
            throw new BenchException("clone dir " + clone + " is not directly under bench dir " + bench);
        }
        if (clone.startsWith(warden)) {
            throw new BenchException("clone dir " + clone + " is inside the Warden repo " + warden);
        }
        return clone;
    }

    /**
     * Real path (symlinks, 8.3 short names and case resolved) of the deepest existing ancestor, plus the
     * not-yet-existing remainder.
     */
    static Path canonical(Path p) {
        Path abs = p.toAbsolutePath().normalize();
        Deque<Path> rest = new ArrayDeque<>();
        Path existing = abs;
        while (existing != null && !Files.exists(existing)) {
            rest.push(existing.getFileName());
            existing = existing.getParent();
        }
        try {
            Path real = existing == null ? abs.getRoot() : existing.toRealPath();
            while (!rest.isEmpty()) {
                real = real.resolve(rest.pop());
            }
            return real.normalize();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot resolve " + abs, e);
        }
    }
}
