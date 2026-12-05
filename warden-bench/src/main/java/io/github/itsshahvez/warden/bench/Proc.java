package io.github.itsshahvez.warden.bench;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Runs one external process (git or java) with stdout/stderr captured to temp files, so neither pipe can fill up
 * and deadlock. A timeout kills the process and all of its descendants.
 */
final class Proc {

    record Outcome(int exit, String out, String err, boolean timedOut, long elapsedMs) {
        String firstErrLine() {
            String e = err.strip();
            int nl = e.indexOf('\n');
            return (nl < 0 ? e : e.substring(0, nl)).strip();
        }
    }

    private Proc() {
    }

    /** @param timeout null = wait forever */
    static Outcome run(List<String> cmd, Map<String, String> env, Duration timeout) {
        Path tmp;
        try {
            tmp = Files.createTempDirectory("warden-bench-proc");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        try {
            Path out = tmp.resolve("out");
            Path err = tmp.resolve("err");
            ProcessBuilder pb = new ProcessBuilder(cmd)
                    .redirectOutput(out.toFile())
                    .redirectError(err.toFile());
            pb.environment().putAll(env);
            long start = System.nanoTime();
            Process p = pb.start();
            p.getOutputStream().close(); // nothing on stdin, ever
            boolean done;
            if (timeout == null) {
                p.waitFor();
                done = true;
            } else {
                done = p.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
            }
            if (!done) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                p.waitFor(30, TimeUnit.SECONDS);
            }
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            return new Outcome(done ? p.exitValue() : -1, read(out), read(err), !done, elapsed);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot run " + cmd.get(0) + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while running " + cmd.get(0), e);
        } finally {
            deleteRecursively(tmp);
        }
    }

    private static String read(Path f) throws IOException {
        return Files.exists(f) ? new String(Files.readAllBytes(f), StandardCharsets.UTF_8) : "";
    }

    static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    p.toFile().setWritable(true);
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException ignored) {
            // best effort
        }
    }
}
