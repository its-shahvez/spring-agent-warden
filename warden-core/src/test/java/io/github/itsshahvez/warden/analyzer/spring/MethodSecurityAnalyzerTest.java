package io.github.itsshahvez.warden.analyzer.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.util.List;
import org.junit.jupiter.api.Test;

class MethodSecurityAnalyzerTest {

    static List<String> run(String before, String after) {
        ChangeSet cs = new ChangeSet("base", List.of(new FilePair("src/main/java/a/X.java", null,
                ChangeType.MODIFIED, before, after)));
        return new MethodSecurityAnalyzer().analyze(cs).stream()
                .map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol()).toList();
    }

    @Test
    void s004EveryAnnotationKind() {
        for (String a : List.of("@PreAuthorize(\"hasRole('A')\")", "@PostAuthorize(\"true\")",
                "@Secured(\"ROLE_A\")", "@jakarta.annotation.security.RolesAllowed(\"A\")")) {
            assertThat(run("class Svc {\n " + a + "\n void m() {}\n}", "class Svc {\n void m() {}\n}"))
                    .as(a).containsExactly("S004 BLOCK Svc.m");
        }
    }

    @Test
    void s004MovedToClassOrSwappedIsFine() {
        assertThat(run("class Svc {\n @PreAuthorize(\"x\") void m() {}\n}",
                "@PreAuthorize(\"x\")\nclass Svc {\n void m() {}\n}")).isEmpty();
        assertThat(run("class Svc {\n @PreAuthorize(\"x\") void m() {}\n}",
                "class Svc {\n @Secured(\"ROLE_A\") void m() {}\n}")).isEmpty();
    }

    @Test
    void s004ClassLevelRemoval() {
        assertThat(run("@Secured(\"ROLE_A\")\nclass Svc {\n void a() {}\n void b() {}\n}",
                "class Svc {\n void a() {}\n void b() {}\n}")).containsExactly("S004 BLOCK Svc");
        // moved down onto every method: still protected
        assertThat(run("@Secured(\"ROLE_A\")\nclass Svc {\n void a() {}\n}",
                "class Svc {\n @Secured(\"ROLE_A\") void a() {}\n}")).isEmpty();
    }

    @Test
    void s004OverloadsAndDeletedMethod() {
        String before = "class Svc {\n @PreAuthorize(\"x\") void m(int a) {}\n @PreAuthorize(\"x\") void m(String a) {}\n}";
        assertThat(run(before, "class Svc {\n void m(int a) {}\n void m(String a) {}\n}"))
                .containsExactly("S004 BLOCK Svc.m");
        assertThat(run(before, "class Svc {\n @PreAuthorize(\"x\") void m(int a) {}\n}")).isEmpty();
    }

    @Test
    void s005RemovedOrFeatureTurnedOff() {
        assertThat(run("@EnableMethodSecurity\nclass Cfg {}", "class Cfg {}")).containsExactly("S005 WARN Cfg");
        assertThat(run("@EnableMethodSecurity\nclass Cfg {}", "@EnableMethodSecurity(prePostEnabled = false)\nclass Cfg {}"))
                .containsExactly("S005 WARN Cfg");
        assertThat(run("@EnableGlobalMethodSecurity(securedEnabled = true)\nclass Cfg {}",
                "@EnableGlobalMethodSecurity\nclass Cfg {}")).containsExactly("S005 WARN Cfg");
    }

    @Test
    void s005MigrationIsFine() {
        assertThat(run("@EnableGlobalMethodSecurity(prePostEnabled = true)\nclass Cfg {}",
                "@EnableMethodSecurity\nclass Cfg {}")).isEmpty();
        assertThat(run("@EnableMethodSecurity\nclass Cfg {}", "@EnableMethodSecurity(securedEnabled = true)\nclass Cfg {}"))
                .isEmpty();
    }

    @Test
    void s006MethodParamAndClass() {
        assertThat(run("class C {\n @Transactional void save(@Valid Order o) {}\n}", "class C {\n void save(Order o) {}\n}"))
                .containsExactly("S006 WARN C.save");
        assertThat(run("class C {\n void save(@Validated Order o) {}\n}", "class C {\n void save(Order o) {}\n}"))
                .containsExactly("S006 WARN C.save");
        assertThat(run("@Transactional\nclass C {\n void save() {}\n}", "class C {\n void save() {}\n}"))
                .containsExactly("S006 WARN C");
    }

    @Test
    void s006MovedToClassOrMethodDeletedIsFine() {
        assertThat(run("class C {\n @Transactional void save() {}\n}", "@Transactional\nclass C {\n void save() {}\n}"))
                .isEmpty();
        assertThat(run("class C {\n @Transactional void save() {}\n}", "class C {\n}")).isEmpty();
    }

    @Test
    void testSourcesAreIgnored() {
        ChangeSet cs = new ChangeSet("base", List.of(new FilePair("src/test/java/a/X.java", null, ChangeType.MODIFIED,
                "class Svc {\n @PreAuthorize(\"x\") void m() {}\n}", "class Svc {\n void m() {}\n}")));
        assertThat(new MethodSecurityAnalyzer().analyze(cs)).isEmpty();
    }
}
