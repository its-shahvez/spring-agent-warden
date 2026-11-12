package io.github.itsshahvez.warden.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.itsshahvez.warden.io.AtomicFiles;
import io.github.itsshahvez.warden.runner.CompileError;
import io.github.itsshahvez.warden.runner.TestFailure;
import io.github.itsshahvez.warden.runner.TestRunResult;
import io.github.itsshahvez.warden.scrub.SecretScrubber;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/**
 * Per-tree test-result cache for the Stop hook, in {@code <repo>/.warden/state/test-results.json}:
 * <pre>{"sessions": {"&lt;session_id&gt;": {"&lt;write-tree hash&gt;": {"status": ..., "failures": [...], ...}}}}</pre>
 * The tree hash identifies the exact working-tree content, so re-running the tests on the same tree
 * cannot change the outcome (flakiness aside): PASS and FAIL are both reused. Only verified outcomes
 * (PASSED, FAILED, NO_MAVEN_PROJECT) are stored; timeouts are always retried. A FAILED run evicts the
 * session's cached passes (a later failure makes them suspect). At most {@link #MAX_TREES} trees per
 * session (oldest evicted). Text is scrubbed before it is written. A corrupt file is treated as empty
 * (cache only: the worst case is one extra test run).
 */
public final class TestResultCache {

    public static final String RELATIVE_PATH = ".warden/state/test-results.json";
    public static final int MAX_TREES = 16;
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;

    public TestResultCache(Path repoRoot) {
        this.file = repoRoot.resolve(RELATIVE_PATH);
    }

    public Path file() {
        return file;
    }

    /** Cached result for exactly this tree in this session, if any. */
    public Optional<TestRunResult> get(String sessionId, String treeHash) {
        JsonNode e = load().path("sessions").path(sessionId).get(treeHash);
        if (!(e instanceof ObjectNode)) {
            return Optional.empty();
        }
        try {
            return Optional.of(fromJson(e));
        } catch (RuntimeException bad) {
            return Optional.empty(); // malformed entry: treat as a miss
        }
    }

    /** Stores {@code result} for {@code treeHash}; unverified outcomes (timeout, no runner) are ignored. */
    public void put(String sessionId, String treeHash, TestRunResult result) {
        if (!cacheable(result.status())) {
            return;
        }
        ObjectNode root = load();
        ObjectNode sessions = (ObjectNode) root.get("sessions");
        ObjectNode session = sessions.get(sessionId) instanceof ObjectNode s ? s : sessions.putObject(sessionId);
        List<String> evict = new ArrayList<>();
        if (result.status() == TestRunResult.Status.FAILED) {
            session.fields().forEachRemaining(en -> {
                if (isPass(en.getValue())) {
                    evict.add(en.getKey());
                }
            });
        }
        evict.add(treeHash); // re-inserted at the end: insertion order = age
        session.remove(evict);
        session.set(treeHash, toJson(result));
        evict.clear();
        Iterator<String> names = session.fieldNames();
        int excess = session.size() - MAX_TREES;
        while (excess-- > 0 && names.hasNext()) {
            evict.add(names.next());
        }
        session.remove(evict);
        save(root);
    }

    /** Drops every cached result of the session. */
    public void clear(String sessionId) {
        if (!Files.exists(file)) {
            return;
        }
        ObjectNode root = load();
        if (((ObjectNode) root.get("sessions")).remove(sessionId) != null) {
            save(root);
        }
    }

    static boolean cacheable(TestRunResult.Status s) {
        return s == TestRunResult.Status.PASSED || s == TestRunResult.Status.FAILED || s == TestRunResult.Status.NO_MAVEN_PROJECT;
    }

    private static boolean isPass(JsonNode e) {
        String s = e.path("status").asText();
        return s.equals(TestRunResult.Status.PASSED.name()) || s.equals(TestRunResult.Status.NO_MAVEN_PROJECT.name());
    }

    // ---------------------------------------------------------------- JSON mapping

    private static ObjectNode toJson(TestRunResult r) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("status", r.status().name());
        n.put("runner", r.runner());
        n.put("elapsedMs", r.elapsed().toMillis());
        n.put("detail", SecretScrubber.scrub(r.detail()));
        n.put("output", SecretScrubber.scrub(r.output()));
        ArrayNode ces = n.putArray("compileErrors");
        for (CompileError c : r.compileErrors()) {
            ces.addObject().put("file", c.file()).put("line", c.line()).put("column", c.column())
                    .put("message", SecretScrubber.scrub(c.message())).put("details", SecretScrubber.scrub(c.details()));
        }
        ArrayNode fs = n.putArray("failures");
        for (TestFailure f : r.failures()) {
            ObjectNode o = fs.addObject().put("className", f.className()).put("method", f.method())
                    .put("kind", f.kind().name()).put("type", f.type())
                    .put("message", SecretScrubber.scrub(f.message()))
                    .put("stackTrace", SecretScrubber.scrub(f.stackTrace()));
            if (f.sourceFile() != null) {
                o.put("sourceFile", f.sourceFile());
            }
        }
        n.put("at", Instant.now().toString());
        return n;
    }

    private static TestRunResult fromJson(JsonNode n) {
        List<CompileError> ces = new ArrayList<>();
        for (JsonNode c : n.path("compileErrors")) {
            ces.add(new CompileError(c.path("file").asText(), c.path("line").asInt(), c.path("column").asInt(),
                    c.path("message").asText(), c.path("details").asText()));
        }
        List<TestFailure> fs = new ArrayList<>();
        for (JsonNode f : n.path("failures")) {
            fs.add(new TestFailure(f.path("className").asText(), f.path("method").asText(),
                    TestFailure.Kind.valueOf(f.path("kind").asText()), f.path("type").asText(),
                    f.path("message").asText(), f.path("stackTrace").asText(), f.path("sourceFile").asText(null)));
        }
        return new TestRunResult(TestRunResult.Status.valueOf(n.path("status").asText()), n.path("runner").asText(),
                ces, fs, n.path("output").asText(), Duration.ofMillis(n.path("elapsedMs").asLong()), n.path("detail").asText());
    }

    private ObjectNode load() {
        if (Files.exists(file)) {
            try {
                JsonNode n = MAPPER.readTree(file.toFile());
                if (n instanceof ObjectNode obj && obj.get("sessions") instanceof ObjectNode) {
                    return obj;
                }
            } catch (IOException ignored) {
                // corrupt cache: start over
            }
        }
        ObjectNode root = MAPPER.createObjectNode();
        root.putObject("sessions");
        return root;
    }

    private void save(ObjectNode root) {
        try {
            AtomicFiles.write(file, MAPPER.writeValueAsBytes(root));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    /** For tests: number of cached trees in the session. */
    int size(String sessionId) {
        JsonNode s = load().path("sessions").path(sessionId);
        return s instanceof ObjectNode o ? o.size() : 0;
    }
}
