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
 * Doom-loop breaker for the Stop hook, persisted in {@code <repo>/.warden/state/attempts.json}:
 * <pre>{"sessions": {"&lt;session_id&gt;": {"total": n, "fingerprints": {"&lt;fp&gt;": n}, "lastFingerprint": "...",
 *   "lastBlockTree": "&lt;write-tree hash&gt;", "updatedAt": "..."}}}</pre>
 * Up to {@code maxSame} blocks per fingerprint and {@code maxTotal} blocks per session are allowed;
 * the next one escalates to the user instead (exit 0), and keeps escalating until a PASS resets the
 * session. This file, not {@code stop_hook_active}, is the safety net.
 */
public final class AttemptTracker {

    public static final String RELATIVE_PATH = ".warden/state/attempts.json";
    public static final int DEFAULT_MAX_SAME = 3;
    public static final int DEFAULT_MAX_TOTAL = 5;

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /**
     * @param escalate   true = stop blocking, hand over to the user
     * @param sameCount  blocks recorded so far for this fingerprint (including this one when not escalating)
     * @param totalCount blocks recorded so far in this session (likewise)
     */
    public record Decision(boolean escalate, int sameCount, int totalCount, int maxSame, int maxTotal) {

        /** How many more blocks are possible before the next Stop escalates. */
        public int attemptsLeft() {
            return Math.max(0, Math.min(maxSame - sameCount, maxTotal - totalCount));
        }

        /** True when escalation was caused by the per-fingerprint limit (vs. the session total). */
        public boolean sameLimitHit() {
            return sameCount >= maxSame;
        }
    }

    private final Path file;
    private final int maxSame;
    private final int maxTotal;

    public AttemptTracker(Path repoRoot) {
        this(repoRoot, DEFAULT_MAX_SAME, DEFAULT_MAX_TOTAL);
    }

    public AttemptTracker(Path repoRoot, int maxSame, int maxTotal) {
        if (maxSame < 1 || maxTotal < 1) {
            throw new IllegalArgumentException("limits must be >= 1");
        }
        this.file = repoRoot.resolve(RELATIVE_PATH);
        this.maxSame = maxSame;
        this.maxTotal = maxTotal;
    }

    public Path file() {
        return file;
    }

    /** Records a BLOCK for {@code fingerprint}, or returns an escalation if a limit is already reached. */
    public Decision recordBlock(String sessionId, String fingerprint) {
        return recordBlock(sessionId, fingerprint, null);
    }

    /**
     * Same, and remembers {@code treeHash} (the blocked working tree, may be {@code null}) for
     * no-progress detection: see {@link #lastBlockTree(String)}.
     */
    public Decision recordBlock(String sessionId, String fingerprint, String treeHash) {
        requireSession(sessionId);
        ObjectNode root = load();
        ObjectNode sessions = (ObjectNode) root.get("sessions");
        ObjectNode session = sessions.get(sessionId) instanceof ObjectNode s ? s : sessions.putObject(sessionId);
        ObjectNode fps = session.get("fingerprints") instanceof ObjectNode f ? f : session.putObject("fingerprints");
        int same = fps.path(fingerprint).asInt(0);
        int total = session.path("total").asInt(0);
        if (same >= maxSame || total >= maxTotal) {
            return new Decision(true, same, total, maxSame, maxTotal);
        }
        same++;
        total++;
        fps.put(fingerprint, same);
        session.put("total", total);
        session.put("lastFingerprint", fingerprint);
        if (treeHash != null) {
            session.put("lastBlockTree", treeHash);
        } else {
            session.remove("lastBlockTree");
        }
        session.put("updatedAt", Instant.now().toString());
        save(root);
        return new Decision(false, same, total, maxSame, maxTotal);
    }

    /** Working tree of the session's last recorded BLOCK (cleared by {@link #reset}), if known. */
    public Optional<String> lastBlockTree(String sessionId) {
        requireSession(sessionId);
        String t = load().path("sessions").path(sessionId).path("lastBlockTree").asText("");
        return t.isEmpty() ? Optional.empty() : Optional.of(t);
    }

    /** Fingerprint of the session's last recorded BLOCK, if any. */
    public Optional<String> lastFingerprint(String sessionId) {
        requireSession(sessionId);
        String fp = load().path("sessions").path(sessionId).path("lastFingerprint").asText("");
        return fp.isEmpty() ? Optional.empty() : Optional.of(fp);
    }

    /** Blocks recorded so far in this session. */
    public int total(String sessionId) {
        requireSession(sessionId);
        return load().path("sessions").path(sessionId).path("total").asInt(0);
    }

    /** Clears the session's counters and last-block tree (called on PASS). No-op when there is nothing to clear. */
    public void reset(String sessionId) {
        requireSession(sessionId);
        if (!Files.exists(file)) {
            return;
        }
        ObjectNode root = load();
        ObjectNode sessions = (ObjectNode) root.get("sessions");
        if (sessions.remove(sessionId) != null) {
            save(root);
        }
    }

    private static void requireSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session_id is blank");
        }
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
            throw new IllegalStateException("attempts file is corrupt, refusing to overwrite: " + file, e);
        }
        throw new IllegalStateException("attempts file is corrupt, refusing to overwrite: " + file);
    }

    private void save(ObjectNode root) {
        try {
            AtomicFiles.write(file, MAPPER.writeValueAsBytes(root));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write attempts file " + file, e);
        }
    }
}
