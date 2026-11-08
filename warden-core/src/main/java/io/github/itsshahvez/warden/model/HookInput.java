package io.github.itsshahvez.warden.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;

/**
 * The subset of a Claude Code hook's stdin JSON that Warden needs. Unknown fields are ignored.
 *
 * @param sessionId {@code session_id}; never blank
 * @param cwd       {@code cwd}; may be {@code null}
 */
public record HookInput(String sessionId, String cwd) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public HookInput {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("hook input has no session_id");
        }
    }

    public static HookInput parse(InputStream in) {
        JsonNode root;
        try {
            root = MAPPER.readTree(in);
        } catch (IOException e) {
            throw new IllegalArgumentException("hook input is not valid JSON: " + e.getMessage(), e);
        }
        if (root == null || root.isMissingNode() || !root.isObject()) {
            throw new IllegalArgumentException("hook input must be a JSON object");
        }
        return new HookInput(text(root, "session_id"), text(root, "cwd"));
    }

    private static String text(JsonNode root, String field) {
        JsonNode n = root.get(field);
        return n == null || n.isNull() ? null : n.asText();
    }
}
