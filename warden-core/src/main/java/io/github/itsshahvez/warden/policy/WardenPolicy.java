package io.github.itsshahvez.warden.policy;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Repository policy from {@code warden.yaml} at the repo root. Every key is optional; a missing file
 * is {@link #defaults()}. Unknown keys, bad rule IDs/severities and out-of-range numbers are errors
 * ({@link PolicyException}), so a typo never silently disables a setting.
 *
 * <pre>
 * protectedPaths: ["CLAUDE.md"]        # added to the always-protected defaults
 * rules: { S006: BLOCK, P001: OFF }    # BLOCK | WARN | OFF
 * testTimeoutSeconds: 100              # verify --hook
 * ciTestTimeoutSeconds: 600            # verify --ci
 * maxAttempts: 3                       # same-failure BLOCKs before escalation (1..7)
 * maxTotalAttempts: 5                  # all BLOCKs in a session before escalation (maxAttempts..7)
 * </pre>
 *
 * @param testTimeoutSeconds   {@code null} = built-in default; likewise for the other numbers
 */
public record WardenPolicy(List<String> protectedPaths, Map<String, RuleSetting> rules,
                           Integer testTimeoutSeconds, Integer ciTestTimeoutSeconds,
                           Integer maxAttempts, Integer maxTotalAttempts) {

    public static final String FILE = "warden.yaml";
    /** Claude Code force-ends the turn after 8 consecutive Stop-hook blocks; stay below it. */
    public static final int MAX_ATTEMPTS_LIMIT = 7;
    /** Shape of a rule id: one capital letter and three digits ({@code T001}, {@code S004}). */
    public static final Pattern RULE_ID = Pattern.compile("^[A-Z][0-9]{3}$");

    private static final ObjectMapper YAML = YAMLMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    public WardenPolicy {
        protectedPaths = List.copyOf(protectedPaths);
        rules = Map.copyOf(rules);
    }

    public static WardenPolicy defaults() {
        return new WardenPolicy(List.of(), Map.of(), null, null, null, null);
    }

    /** {@code <root>/warden.yaml}, or {@link #defaults()} when the file does not exist. */
    public static WardenPolicy load(Path root) {
        Path file = root.resolve(FILE);
        if (!Files.exists(file)) {
            return defaults();
        }
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
        } catch (IOException e) {
            throw new PolicyException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    /** Parses YAML text; {@code source} is only used in error messages. Blank text = defaults. */
    public static WardenPolicy parse(String yaml, String source) {
        if (yaml == null || yaml.isBlank()) {
            return defaults();
        }
        Raw raw;
        try {
            com.fasterxml.jackson.databind.JsonNode node = YAML.readTree(yaml);
            if (node == null || node.isMissingNode() || node.isNull()) {
                return defaults(); // only comments
            }
            raw = YAML.treeToValue(node, Raw.class);
        } catch (JacksonException e) {
            throw new PolicyException(source + " is invalid: " + e.getOriginalMessage(), e);
        }
        if (raw == null) {
            return defaults();
        }
        List<String> paths = raw.protectedPaths == null ? List.of() : raw.protectedPaths;
        for (String p : paths) {
            if (p == null || p.isBlank()) {
                throw new PolicyException(source + ": protectedPaths entries must be non-empty");
            }
        }
        Map<String, RuleSetting> rules = new LinkedHashMap<>();
        if (raw.rules != null) {
            for (Map.Entry<String, String> e : raw.rules.entrySet()) {
                String id = e.getKey();
                if (id == null || !RULE_ID.matcher(id).matches()) {
                    throw new PolicyException(source + ": rule id '" + id + "' must look like T001");
                }
                rules.put(id, setting(e.getValue(), id, source));
            }
        }
        int maxSame = checkRange(raw.maxAttempts, "maxAttempts", 1, MAX_ATTEMPTS_LIMIT, source);
        if (raw.maxTotalAttempts != null) {
            int lo = raw.maxAttempts != null ? maxSame : 1;
            checkRange(raw.maxTotalAttempts, "maxTotalAttempts", lo, MAX_ATTEMPTS_LIMIT, source);
        }
        checkRange(raw.testTimeoutSeconds, "testTimeoutSeconds", 1, 86_400, source);
        checkRange(raw.ciTestTimeoutSeconds, "ciTestTimeoutSeconds", 1, 86_400, source);
        return new WardenPolicy(paths, rules, raw.testTimeoutSeconds, raw.ciTestTimeoutSeconds,
                raw.maxAttempts, raw.maxTotalAttempts);
    }

    private static RuleSetting setting(String value, String id, String source) {
        if (value != null) {
            if (value.equals("false")) {
                return RuleSetting.OFF; // YAML 1.1 reads a bare OFF/off/no as boolean false
            }
            try {
                return RuleSetting.valueOf(value.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                // fall through to the error
            }
        }
        throw new PolicyException(source + ": rules." + id + " must be BLOCK, WARN or OFF (got '" + value + "')");
    }

    private static int checkRange(Integer v, String key, int lo, int hi, String source) {
        if (v == null) {
            return lo;
        }
        if (v < lo || v > hi) {
            throw new PolicyException(source + ": " + key + " must be between " + lo + " and " + hi + " (got " + v + ")");
        }
        return v;
    }

    public Optional<RuleSetting> setting(String ruleId) {
        return Optional.ofNullable(rules.get(ruleId));
    }

    public int testTimeoutOr(int fallback) {
        return testTimeoutSeconds != null ? testTimeoutSeconds : fallback;
    }

    public int ciTestTimeoutOr(int fallback) {
        return ciTestTimeoutSeconds != null ? ciTestTimeoutSeconds : fallback;
    }

    public int maxAttemptsOr(int fallback) {
        return maxAttempts != null ? maxAttempts : fallback;
    }

    /** Explicit value, else {@code fallback} but never below the effective {@link #maxAttempts}. */
    public int maxTotalAttemptsOr(int fallback, int effectiveMaxAttempts) {
        return maxTotalAttempts != null ? maxTotalAttempts : Math.max(fallback, effectiveMaxAttempts);
    }

    /** Jackson target; strict (unknown keys fail). */
    static final class Raw {
        @JsonProperty
        public List<String> protectedPaths;
        @JsonProperty
        public Map<String, String> rules;
        @JsonProperty
        public Integer testTimeoutSeconds;
        @JsonProperty
        public Integer ciTestTimeoutSeconds;
        @JsonProperty
        public Integer maxAttempts;
        @JsonProperty
        public Integer maxTotalAttempts;
    }
}
