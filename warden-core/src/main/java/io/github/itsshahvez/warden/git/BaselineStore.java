package io.github.itsshahvez.warden.git;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Session-start base SHA, persisted in {@code <repo>/.warden/state/baseline.json} and keyed by
 * {@code session_id}. An existing entry is never overwritten: an agent that commits mid-session
 * must not be able to move its own baseline forward.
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

    /** Stored base SHA for this session, if any. */
    public Optional<String> get(String sessionId) {
        JsonNode entry = sessions(load()).get(sessionId);
        return entry == null ? Optional.empty() : Optional.of(entry.path("baseSha").asText());
    }

    /**
     * Returns the stored base SHA for {@code sessionId}; if there is none, stores
     * {@code currentSha.get()} and returns it. The supplier is not called when an entry exists.
     */
    public String ensure(String sessionId, Supplier<String> currentSha) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session_id is blank");
        }
        ObjectNode root = load();
        ObjectNode sessions = sessions(root);
        JsonNode existing = sessions.get(sessionId);
        if (existing != null) {
            return existing.path("baseSha").asText();
        }
        String sha = Objects.requireNonNull(currentSha.get(), "currentSha");
        ObjectNode entry = sessions.putObject(sessionId);
        entry.put("baseSha", sha);
        entry.put("createdAt", Instant.now().toString());
        save(root);
        return sha;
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
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), "baseline", ".tmp");
            try {
                MAPPER.writeValue(tmp.toFile(), root);
                try {
                    Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write baseline file " + file, e);
        }
    }
}
