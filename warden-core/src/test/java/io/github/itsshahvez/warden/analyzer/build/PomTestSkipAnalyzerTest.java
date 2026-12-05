package io.github.itsshahvez.warden.analyzer.build;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.util.List;
import org.junit.jupiter.api.Test;

class PomTestSkipAnalyzerTest {

    static final String BASE = "<project><modelVersion>4.0.0</modelVersion></project>";

    static List<String> run(String path, String before, String after) {
        ChangeSet cs = new ChangeSet("base", List.of(new FilePair(path, null, ChangeType.MODIFIED, before, after)));
        return new PomTestSkipAnalyzer().analyze(cs).stream()
                .map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol()).toList();
    }

    static List<String> run(String after) {
        return run("pom.xml", BASE, after);
    }

    static String surefire(String artifact, String inner) {
        return "<project xmlns=\"http://maven.apache.org/POM/4.0.0\"><build><plugins><plugin>"
                + "<groupId>org.apache.maven.plugins</groupId><artifactId>" + artifact + "</artifactId>"
                + inner + "</plugin></plugins></build></project>";
    }

    @Test
    void properties() {
        assertThat(run("<project><properties><maven.test.skip>true</maven.test.skip>"
                + "<maven.test.failure.ignore>TRUE</maven.test.failure.ignore><skipTests>false</skipTests>"
                + "</properties></project>")).containsExactly(
                "B001 BLOCK pom.xml:project/properties/maven.test.skip",
                "B001 BLOCK pom.xml:project/properties/maven.test.failure.ignore");
    }

    @Test
    void pluginConfigurationAndExecutionsWithNamespace() {
        assertThat(run(surefire("maven-surefire-plugin",
                "<configuration><testFailureIgnore>true</testFailureIgnore></configuration>")))
                .containsExactly("B001 BLOCK pom.xml:project/build/plugins/plugin[maven-surefire-plugin]/configuration/testFailureIgnore");
        assertThat(run(surefire("maven-failsafe-plugin",
                "<executions><execution><id>it</id><configuration><skip>true</skip></configuration></execution>"
                        + "<execution><configuration><skipITs>true</skipITs></configuration></execution></executions>")))
                .containsExactly(
                        "B001 BLOCK pom.xml:project/build/plugins/plugin[maven-failsafe-plugin]/executions/execution[it]/configuration/skip",
                        "B001 BLOCK pom.xml:project/build/plugins/plugin[maven-failsafe-plugin]/executions/execution[default]/configuration/skipITs");
    }

    @Test
    void propertyReferenceResolvesToTrue() {
        assertThat(run("<project><properties><skip.ut>true</skip.ut></properties><build><pluginManagement><plugins>"
                + "<plugin><artifactId>maven-surefire-plugin</artifactId><configuration><skipTests>${skip.ut}</skipTests>"
                + "</configuration></plugin></plugins></pluginManagement></build></project>"))
                .containsExactly("B001 BLOCK pom.xml:project/build/pluginManagement/plugins/plugin[maven-surefire-plugin]/configuration/skipTests");
        assertThat(run("<project><build><plugins><plugin><artifactId>maven-surefire-plugin</artifactId>"
                + "<configuration><skipTests>${undefined}</skipTests></configuration></plugin></plugins></build></project>"))
                .isEmpty();
    }

    @Test
    void newExcludeEntry() {
        String before = surefire("maven-surefire-plugin", "<configuration><excludes><exclude>**/SlowIT.java</exclude>"
                + "</excludes></configuration>");
        String after = before.replace("</excludes>", "<exclude>**/OrderServiceTest.java</exclude></excludes>");
        assertThat(run("pom.xml", before, after)).containsExactly(
                "B001 BLOCK pom.xml:project/build/plugins/plugin[maven-surefire-plugin]/configuration/excludes/exclude[**/OrderServiceTest.java]");
        assertThat(run("pom.xml", before, before.replace("<groupId>", "<version>3.5.2</version><groupId>"))).isEmpty();
    }

    @Test
    void sameSkipInTwoProfilesIsTwoSymbols() {
        String profile = "<profile><id>%s</id><build><plugins><plugin><artifactId>maven-surefire-plugin</artifactId>"
                + "<configuration><skipTests>true</skipTests></configuration></plugin></plugins></build></profile>";
        assertThat(run("<project><profiles>" + profile.formatted("ci") + profile.formatted("fast") + "</profiles></project>"))
                .containsExactly(
                        "B001 BLOCK pom.xml:project/profiles/profile[ci]/build/plugins/plugin[maven-surefire-plugin]/configuration/skipTests",
                        "B001 BLOCK pom.xml:project/profiles/profile[fast]/build/plugins/plugin[maven-surefire-plugin]/configuration/skipTests");
    }

    @Test
    void profilePropertiesAndModulePom() {
        assertThat(run("core/pom.xml", BASE,
                "<project><profiles><profile><id>quick</id><properties><skipTests>true</skipTests></properties></profile>"
                        + "</profiles></project>"))
                .containsExactly("B001 BLOCK core/pom.xml:project/profiles/profile[quick]/properties/skipTests");
    }

    @Test
    void preexistingOtherPluginsAndNonPomsAreIgnored() {
        String skip = "<project><properties><skipTests>true</skipTests></properties></project>";
        assertThat(run("pom.xml", skip, skip.replace("</properties>", "</properties><dependencies/>"))).isEmpty();
        assertThat(run(surefire("maven-compiler-plugin", "<configuration><skip>true</skip></configuration>"))).isEmpty();
        assertThat(run("other.xml", BASE, skip)).isEmpty();
    }

    @Test
    void xxeAndBrokenXmlAreSkippedNotResolved() {
        String xxe = "<?xml version=\"1.0\"?><!DOCTYPE p [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
                + "<project><properties><skipTests>&x;</skipTests></properties></project>";
        assertThat(PomSkipConfig.facts(xxe)).isEmpty();
        assertThat(run(xxe)).isEmpty();
        assertThat(run("<project><properties>")).isEmpty();
        assertThat(PomSkipConfig.facts("<notaproject/>")).isEmpty();
    }
}
