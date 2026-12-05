package io.github.itsshahvez.warden.analyzer.build;

import io.github.itsshahvez.warden.analyzer.Analyzer;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.FilePair;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * B001 BLOCK: a {@code pom.xml} gained test-skipping configuration it did not have before
 * ({@link PomSkipConfig}: skip flags in properties or surefire/failsafe configuration, in the project or
 * any profile, or a new surefire/failsafe {@code <exclude>}). Unrelated changes (dependencies, versions)
 * produce nothing. Symbol: {@code <pom path>:<element path>}, e.g. {@code pom.xml:project/properties/skipTests}.
 * A pom that cannot be parsed (either side) is skipped: Maven itself fails on it.
 */
public final class PomTestSkipAnalyzer implements Analyzer {

    @Override
    public List<Finding> analyze(ChangeSet changes) {
        List<Finding> out = new ArrayList<>();
        for (FilePair fp : changes.files()) {
            if (fp.afterSource() == null || !isPom(fp.path())) {
                continue;
            }
            Optional<Map<String, String>> after = PomSkipConfig.facts(fp.afterSource());
            Optional<Map<String, String>> before = fp.beforeSource() == null
                    ? Optional.of(Map.of()) : PomSkipConfig.facts(fp.beforeSource());
            if (after.isEmpty() || before.isEmpty()) {
                continue;
            }
            for (Map.Entry<String, String> e : after.get().entrySet()) {
                if (before.get().containsKey(e.getKey())) {
                    continue;
                }
                boolean exclude = e.getKey().contains("/excludes/exclude[");
                out.add(new Finding("B001", Severity.BLOCK, fp.path(), 0, fp.path() + ":" + e.getKey(),
                        "Test skipping was added to " + fp.path() + ": " + e.getKey()
                                + (exclude ? "" : " = " + e.getValue()) + ".",
                        "Remove it and make the tests pass. If a test must be excluded, ask a human for a waiver."));
            }
        }
        return out;
    }

    static boolean isPom(String path) {
        return path.equals("pom.xml") || path.endsWith("/pom.xml");
    }
}
