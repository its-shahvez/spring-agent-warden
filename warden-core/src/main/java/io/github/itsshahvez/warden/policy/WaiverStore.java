package io.github.itsshahvez.warden.policy;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import io.github.itsshahvez.warden.io.AtomicFiles;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads and writes {@code warden-waivers.yaml} (repo root, committed):
 *
 * <pre>
 * waivers:
 *   - rule: T001
 *     symbol: LastPassStoreTest.recordsPerSessionAndClears
 *     reason: replaced by TestResultCacheTest
 *     approvedBy: shahvez
 *     expires: 2026-12-31          # optional, inclusive
 *     contentHash: 3f2a...         # written by `warden waive`
 * </pre>
 *
 * Missing file = no waivers. Invalid file = {@link PolicyException}. Writing re-serializes the whole
 * file (comments are not preserved).
 */
public final class WaiverStore {

    public static final String FILE = "warden-waivers.yaml";

    private static final ObjectMapper YAML = YAMLMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
            .build();

    private WaiverStore() {
    }

    public static List<Waiver> load(Path root) {
        Path file = root.resolve(FILE);
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
        } catch (IOException e) {
            throw new PolicyException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    public static List<Waiver> parse(String yaml, String source) {
        if (yaml == null || yaml.isBlank()) {
            return List.of();
        }
        RawFile raw;
        try {
            com.fasterxml.jackson.databind.JsonNode node = YAML.readTree(yaml);
            if (node == null || node.isMissingNode() || node.isNull()) {
                return List.of(); // only comments
            }
            raw = YAML.treeToValue(node, RawFile.class);
        } catch (JacksonException e) {
            throw new PolicyException(source + " is invalid: " + e.getOriginalMessage(), e);
        }
        if (raw == null || raw.waivers == null) {
            return List.of();
        }
        List<Waiver> out = new ArrayList<>();
        for (int i = 0; i < raw.waivers.size(); i++) {
            RawWaiver w = raw.waivers.get(i);
            String where = source + ": waivers[" + i + "]";
            if (w == null) {
                throw new PolicyException(where + " is empty");
            }
            String rule = required(w.rule, "rule", where);
            if (!WardenPolicy.RULE_ID.matcher(rule).matches()) {
                throw new PolicyException(where + ".rule '" + rule + "' must look like T001");
            }
            LocalDate expires = null;
            if (w.expires != null && !w.expires.isBlank()) {
                try {
                    expires = LocalDate.parse(w.expires.strip());
                } catch (DateTimeParseException e) {
                    throw new PolicyException(where + ".expires '" + w.expires + "' is not a YYYY-MM-DD date");
                }
            }
            String hash = w.contentHash == null || w.contentHash.isBlank() ? null : w.contentHash.strip();
            out.add(new Waiver(rule, required(w.symbol, "symbol", where), required(w.reason, "reason", where),
                    required(w.approvedBy, "approvedBy", where), expires, hash));
        }
        return List.copyOf(out);
    }

    private static String required(String v, String key, String where) {
        if (v == null || v.isBlank()) {
            throw new PolicyException(where + "." + key + " is required");
        }
        return v.strip();
    }

    /** Adds {@code waiver}, replacing any entry for the same rule + symbol, and writes the file. */
    public static List<Waiver> upsert(Path root, Waiver waiver) throws IOException {
        List<Waiver> all = new ArrayList<>(load(root));
        all.removeIf(waiver::sameTarget);
        all.add(waiver);
        write(root, all);
        return List.copyOf(all);
    }

    public static void write(Path root, List<Waiver> waivers) throws IOException {
        AtomicFiles.write(root.resolve(FILE), render(waivers).getBytes(StandardCharsets.UTF_8));
    }

    static String render(List<Waiver> waivers) throws IOException {
        RawFile f = new RawFile();
        f.waivers = new ArrayList<>();
        for (Waiver w : waivers) {
            RawWaiver r = new RawWaiver();
            r.rule = w.rule();
            r.symbol = w.symbol();
            r.reason = w.reason();
            r.approvedBy = w.approvedBy();
            r.expires = w.expires() == null ? null : w.expires().toString();
            r.contentHash = w.contentHash();
            f.waivers.add(r);
        }
        return YAML.writeValueAsString(f);
    }

    static final class RawFile {
        @JsonProperty
        public List<RawWaiver> waivers;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"rule", "symbol", "reason", "approvedBy", "expires", "contentHash"})
    static final class RawWaiver {
        @JsonProperty
        public String rule;
        @JsonProperty
        public String symbol;
        @JsonProperty
        public String reason;
        @JsonProperty
        public String approvedBy;
        @JsonProperty
        public String expires;
        @JsonProperty
        public String contentHash;
    }
}
