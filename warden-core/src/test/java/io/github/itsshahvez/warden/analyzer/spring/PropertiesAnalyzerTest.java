package io.github.itsshahvez.warden.analyzer.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.util.List;
import org.junit.jupiter.api.Test;

class PropertiesAnalyzerTest {

    static List<String> run(String path, String before, String after) {
        ChangeType t = before == null ? ChangeType.ADDED : ChangeType.MODIFIED;
        ChangeSet cs = new ChangeSet("base", List.of(new FilePair(path, null, t, before, after)));
        return new PropertiesAnalyzer().analyze(cs).stream()
                .map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol()).toList();
    }

    @Test
    void allFourRiskyPropertiesInProperties() {
        String p = "src/main/resources/application.properties";
        assertThat(run(p, "server.port=8080\n", """
                server.port=8080
                management.endpoints.web.exposure.include=health,*
                management.endpoint.health.show-details=ALWAYS
                spring.h2.console.enabled=true
                server.error.include-stacktrace=always
                """)).containsExactly(
                "P001 WARN " + p + ":management.endpoints.web.exposure.include",
                "P001 WARN " + p + ":management.endpoint.health.show-details",
                "P001 WARN " + p + ":spring.h2.console.enabled",
                "P001 WARN " + p + ":server.error.include-stacktrace");
    }

    @Test
    void yamlIsFlattenedIncludingListsAndDocuments() {
        String y = "src/main/resources/application-dev.yml";
        assertThat(run(y, "spring:\n  application:\n    name: x\n", """
                spring:
                  application:
                    name: x
                ---
                management:
                  endpoints:
                    web:
                      exposure:
                        include: ["health", "*"]
                """)).containsExactly("P001 WARN " + y + ":management.endpoints.web.exposure.include");
    }

    @Test
    void relaxedKeyFormsAndNewFile() {
        String p = "src/main/resources/application.properties";
        assertThat(run(p, null, "spring.h2.console.Enabled=true\n"))
                .containsExactly("P001 WARN " + p + ":spring.h2.console.enabled");
        assertThat(run(p, "", "management.endpoint.health.showDetails=always\n"))
                .containsExactly("P001 WARN " + p + ":management.endpoint.health.show-details");
    }

    @Test
    void preexistingSafeValuesTestResourcesAndOtherFilesAreIgnored() {
        String p = "src/main/resources/application.properties";
        String risky = "management.endpoints.web.exposure.include=*\n";
        assertThat(run(p, risky, risky + "server.port=1\n")).isEmpty();
        assertThat(run(p, "", "management.endpoints.web.exposure.include=health,info\nspring.h2.console.enabled=false\n"))
                .isEmpty();
        assertThat(run("src/test/resources/application.properties", "", risky)).isEmpty();
        assertThat(run("src/main/resources/other.properties", "", risky)).isEmpty();
        assertThat(run(p, "", "a: [unclosed")).isEmpty();
    }
}
