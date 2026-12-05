package io.github.itsshahvez.warden.analyzer.spring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * Flattens Spring Boot {@code application*.properties|yml|yaml} into canonical key → values. Shared by
 * {@link PropertiesAnalyzer} and the waiver hash ({@code SymbolHasher}).
 * <p>
 * Canonical key (an approximation of Spring's relaxed binding): lowercase, {@code -} removed, list indexes
 * ({@code [0]}) dropped, so {@code management.endpoints.web.exposure.include[0]} and
 * {@code management.endpoints.web.exposure.include} collect into one key with all values. Every YAML
 * document ({@code ---}) is included.
 */
public final class SpringProperties {

    private static final YAMLMapper YAML = new YAMLMapper();

    private SpringProperties() {
    }

    /** {@code application*.properties|yml|yaml} by file name. */
    public static boolean isPropertiesFile(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        return name.startsWith("application")
                && (name.endsWith(".properties") || name.endsWith(".yml") || name.endsWith(".yaml"));
    }

    public static String canonical(String key) {
        return key.replaceAll("\\[[^]]*]", "").replace("-", "").toLowerCase(Locale.ROOT);
    }

    /** Canonical key → values in file order; empty if the file cannot be parsed. */
    public static Optional<Map<String, List<String>>> flatten(String path, String source) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        try {
            if (path.endsWith(".properties")) {
                Properties p = new Properties();
                p.load(new StringReader(source));
                for (String k : p.stringPropertyNames()) {
                    out.computeIfAbsent(canonical(k), x -> new ArrayList<>()).add(p.getProperty(k).strip());
                }
            } else {
                try (MappingIterator<JsonNode> docs = YAML.readerFor(JsonNode.class).readValues(source)) {
                    while (docs.hasNext()) {
                        walk("", docs.next(), out);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
        return Optional.of(out);
    }

    private static void walk(String prefix, JsonNode node, Map<String, List<String>> out) {
        if (node == null || node.isMissingNode()) {
            return;
        }
        if (node.isObject()) {
            for (Iterator<Map.Entry<String, JsonNode>> it = node.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                walk(prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey(), e.getValue(), out);
            }
        } else if (node.isArray()) {
            for (JsonNode n : node) {
                walk(prefix, n, out);
            }
        } else if (!prefix.isEmpty()) {
            out.computeIfAbsent(canonical(prefix), x -> new ArrayList<>()).add(node.isNull() ? "" : node.asText().strip());
        }
    }
}
