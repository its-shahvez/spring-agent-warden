package io.github.itsshahvez.warden.loop;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.itsshahvez.warden.io.AtomicFiles;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

/**
 * Test-skip cache for the Stop hook, in {@code <repo>/.warden/state/last-pass.json}:
 * <pre>{"sessions": {"&lt;session_id&gt;": {"tree": "&lt;write-tree hash&gt;", "at": "..."}}}</pre>
 * When the working tree's tree hash equals the session's last fully verified PASS, re-running the
 * tests cannot change the outcome, so they are skipped. A corrupt file is treated as empty (cache
 * only: the worst case is one extra test run).
 */
public final class LastPassStore {

    public static final String RELATIVE_PATH = ".warden/state/last-pass.json";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private final Path file;

    public LastPassStore(Path repoRoot) {
        this.file = repoRoot.resolve(RELATIVE_PATH);
    }

    public Path file() {
        return file;
    }

    public Optional<String> get(String sessionId) {
        String tree = load().path("sessions").path(sessionId).path("tree").asText("");
        return tree.isEmpty() ? Optional.empty() : Optional.of(tree);
    }

    public boolean matches(String sessionId, String treeHash) {
        return get(sessionId).filter(treeHash::equals).isPresent();
    }

    public void record(String sessionId, String treeHash) {
        ObjectNode root = load();
        ObjectNode session = ((ObjectNode) root.get("sessions")).putObject(sessionId);
        session.put("tree", treeHash);
        session.put("at", Instant.now().toString());
        save(root);
    }

    public void clear(String sessionId) {
        if (!Files.exists(file)) {
            return;
        }
        ObjectNode root = load();
        if (((ObjectNode) root.get("sessions")).remove(sessionId) != null) {
            save(root);
        }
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
}
