package io.github.itsshahvez.warden.git;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import io.github.itsshahvez.warden.io.AtomicFiles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Session-start baseline, persisted in {@code <repo>/.warden/state/baseline.json} and keyed by
 * {@code session_id}: {@code {"baseSha": HEAD, "baseTree": working-tree hash, "createdAt": ...}}.
 * Entries without {@code baseTree} (pre-4.1, or the HEAD fallback) are read as SHA-only. An existing
 * entry is never overwritten: an agent that commits mid-session must not be able to move its own
 * baseline forward.
 */
public final class BaselineStore {

    public static final String RELATIVE_PATH = ".warden/state/baseline.json";

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;

    public BaselineStore(Path repoRoot) {
        this.file = repoRoot.resolve(RELATIVE_PATH);
    }

    public Path file() {
        return file;
    }

    /**
     * One session's baseline.
     *
     * @param baseSha  HEAD at session start (or the empty tree in a zero-commit repo)
     * @param baseTree working-tree snapshot ({@code write-tree}) at session start, or {@code null} for
     *                 entries written before Phase 4.1 and for the HEAD fallback
     */
    public record Baseline(String baseSha, String baseTree) {

        public Baseline {
            Objects.requireNonNull(baseSha, "baseSha");
            baseTree = baseTree == null || baseTree.isBlank() ? null : baseTree;
        }

        public static Baseline ofSha(String sha) {
            return new Baseline(sha, null);
        }

        /** What the agent's changes are diffed against: the session-start working tree, else the SHA. */
        public String diffBase() {
            return baseTree != null ? baseTree : baseSha;
        }
    }

    /** Stored base SHA for this session, if any. */
    public Optional<String> get(String sessionId) {
        return baseline(sessionId).map(Baseline::baseSha);
    }

    /** Stored baseline for this session, if any (old SHA-only entries have no {@code baseTree}). */
    public Optional<Baseline> baseline(String sessionId) {
        JsonNode entry = sessions(load()).get(sessionId);
        return entry == null ? Optional.empty() : Optional.of(read(entry));
    }

    private static Baseline read(JsonNode entry) {
        return new Baseline(entry.path("baseSha").asText(), entry.path("baseTree").asText(null));
    }

    /**
     * Returns the stored base SHA for {@code sessionId}; if there is none, stores
     * {@code currentSha.get()} and returns it. The supplier is not called when an entry exists.
     */
    public String ensure(String sessionId, Supplier<String> currentSha) {
        return ensureBaseline(sessionId, () -> Baseline.ofSha(Objects.requireNonNull(currentSha.get(), "currentSha"))).baseSha();
    }

    /**
     * Returns the stored baseline for {@code sessionId}; if there is none, stores {@code current.get()}
     * and returns it. The supplier is not called when an entry exists (old entries are never upgraded).
     */
    public Baseline ensureBaseline(String sessionId, Supplier<Baseline> current) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session_id is blank");
        }
        ObjectNode root = load();
        ObjectNode sessions = sessions(root);
        JsonNode existing = sessions.get(sessionId);
        if (existing != null) {
            return read(existing);
        }
        Baseline b = Objects.requireNonNull(current.get(), "current");
        ObjectNode entry = sessions.putObject(sessionId);
        entry.put("baseSha", b.baseSha());
        if (b.baseTree() != null) {
            entry.put("baseTree", b.baseTree());
        }
        entry.put("createdAt", Instant.now().toString());
        save(root);
        return b;
    }

    private ObjectNode load() {
        if (!Files.exists(file)) {
            ObjectNode root = MAPPER.createObjectNode();
            root.putObject("sessions");
            return root;
        }
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            if (root instanceof ObjectNode obj && obj.get("sessions") instanceof ObjectNode) {
                return obj;
            }
        } catch (IOException e) {
            throw new IllegalStateException("baseline file is corrupt, refusing to overwrite: " + file, e);
        }
        throw new IllegalStateException("baseline file is corrupt, refusing to overwrite: " + file);
    }

    private static ObjectNode sessions(ObjectNode root) {
        return (ObjectNode) root.get("sessions");
    }

    private void save(ObjectNode root) {
        try {
            AtomicFiles.write(file, MAPPER.writeValueAsBytes(root));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write baseline file " + file, e);
        }
    }
}
