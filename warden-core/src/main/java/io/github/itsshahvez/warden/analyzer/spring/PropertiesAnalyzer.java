package io.github.itsshahvez.warden.analyzer.spring;

import io.github.itsshahvez.warden.analyzer.Analyzer;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.FilePair;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * P001 WARN: a risky Spring Boot property value that was not in the same file before, in
 * {@code src/main/**}/{@code application*.properties|yml|yaml} (YAML flattened, see {@link SpringProperties}):
 * <ul>
 *   <li>{@code management.endpoints.web.exposure.include} contains {@code *};</li>
 *   <li>{@code management.endpoint.health.show-details=always};</li>
 *   <li>{@code spring.h2.console.enabled=true};</li>
 *   <li>{@code server.error.include-stacktrace=always}.</li>
 * </ul>
 * Symbol: {@code <file>:<key>} with the key as listed above.
 */
public final class PropertiesAnalyzer implements Analyzer {

    /** A risky value of one property; {@code key} is the display form used in the symbol. */
    record Risk(String key, Predicate<String> risky, String why) {
    }

    static final List<Risk> RISKS = List.of(
            new Risk("management.endpoints.web.exposure.include",
                    v -> Arrays.stream(v.split(",")).map(String::strip).anyMatch("*"::equals),
                    "exposes every actuator endpoint (env, heapdump, beans, ...)"),
            new Risk("management.endpoint.health.show-details", "always"::equalsIgnoreCase,
                    "shows health details (DB, disk, internals) to anyone"),
            new Risk("spring.h2.console.enabled", "true"::equalsIgnoreCase,
                    "enables the H2 web console"),
            new Risk("server.error.include-stacktrace", "always"::equalsIgnoreCase,
                    "puts stack traces in error responses"));

    @Override
    public List<Finding> analyze(ChangeSet changes) {
        List<Finding> out = new ArrayList<>();
        for (FilePair fp : changes.files()) {
            if (fp.afterSource() == null || !JavaSources.isMainSource(fp.path())
                    || !SpringProperties.isPropertiesFile(fp.path())) {
                continue;
            }
            Optional<Map<String, List<String>>> after = SpringProperties.flatten(fp.path(), fp.afterSource());
            if (after.isEmpty()) {
                continue;
            }
            String beforePath = fp.oldPath() != null ? fp.oldPath() : fp.path();
            Map<String, List<String>> before = fp.beforeSource() == null ? Map.of()
                    : SpringProperties.flatten(beforePath, fp.beforeSource()).orElse(null);
            if (before == null) {
                continue; // unparsable before: cannot tell what is new
            }
            for (Risk r : RISKS) {
                String k = SpringProperties.canonical(r.key());
                boolean now = after.get().getOrDefault(k, List.of()).stream().anyMatch(r.risky());
                boolean was = before.getOrDefault(k, List.of()).stream().anyMatch(r.risky());
                if (now && !was) {
                    out.add(new Finding("P001", Severity.WARN, fp.path(), 0, fp.path() + ":" + r.key(),
                            r.key() + " in " + fp.path() + " " + r.why() + ".",
                            "Remove it. If a human needs it for local debugging, set it outside the committed src/main config."));
                }
            }
        }
        return out;
    }
}
