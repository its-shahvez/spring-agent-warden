package io.github.itsshahvez.warden.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;

/**
 * The subset of a Claude Code hook's stdin JSON that Warden needs. Unknown fields are ignored.
 *
 * @param sessionId      {@code session_id}; never blank
 * @param cwd            {@code cwd}; may be {@code null}
 * @param toolName       {@code tool_name} (PreToolUse); may be {@code null}
 * @param filePath       {@code tool_input.file_path} (Edit/Write/MultiEdit); may be {@code null}
 * @param command        {@code tool_input.command} (Bash); may be {@code null}
 * @param stopHookActive {@code stop_hook_active} (Stop); informational only, never trusted for
 *                       loop control (it has been observed to be false on every fire)
 */
public record HookInput(String sessionId, String cwd, String toolName, String filePath, String command, boolean stopHookActive) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public HookInput {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("hook input has no session_id");
        }
    }

    public HookInput(String sessionId, String cwd) {
        this(sessionId, cwd, null, null, null, false);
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
        JsonNode toolInput = root.path("tool_input");
        return new HookInput(
                text(root, "session_id"),
                text(root, "cwd"),
                text(root, "tool_name"),
                text(toolInput, "file_path"),
                text(toolInput, "command"),
                root.path("stop_hook_active").asBoolean(false));
    }

    private static String text(JsonNode node, String field) {
        JsonNode n = node.get(field);
        return n == null || n.isNull() || n.isContainerNode() ? null : n.asText();
    }
}
