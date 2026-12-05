package io.github.itsshahvez.warden.policy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.analyzer.StaticAnalysis;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Severity;
import io.github.itsshahvez.warden.model.Verdict;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PolicyApplierTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 13);
    private static final Finding T001 = new Finding("T001", Severity.BLOCK, "src/test/A.java", 0, "A.gone", "removed", null);
    private static final Finding T003 = new Finding("T003", Severity.BLOCK, "src/test/A.java", 7, "A.weak", "weaker", null);
    private static final BiFunction<String, String, String> HASHES =
            (sym, file) -> Map.of("A.gone", SymbolHasher.DELETED, "A.weak", "h-weak").getOrDefault(sym, "?");

    private static List<String> lines(Verdict v) {
        return v.findings().stream().map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol()).toList();
    }

    private static Verdict apply(WardenPolicy p, List<Waiver> waivers) {
        return PolicyApplier.apply(new Verdict(List.of(T001, T003)), p, waivers, TODAY, HASHES);
    }

    @Test
    void noPolicyNoWaiversIsUnchanged() {
        assertThat(lines(apply(WardenPolicy.defaults(), List.of())))
                .containsExactly("T001 BLOCK A.gone", "T003 BLOCK A.weak");
    }

    @Test
    void severityOverrides() {
        WardenPolicy p = WardenPolicy.parse("rules: { T001: OFF, T003: WARN }", "x");

        assertThat(lines(apply(p, List.of()))).containsExactly("T003 WARN A.weak");
    }

    @Test
    void warnCanBeUpgradedToBlock() {
        Finding warn = new Finding("S006", Severity.WARN, "B.java", 3, "B.m", "tx removed", null);
        Verdict v = PolicyApplier.apply(new Verdict(List.of(warn)), WardenPolicy.parse("rules: { S006: BLOCK }", "x"),
                List.of(), TODAY, HASHES);

        assertThat(v.hasBlocking()).isTrue();
    }

    @Test
    void matchingHashWaives() {
        Verdict v = apply(WardenPolicy.defaults(),
                List.of(new Waiver("T001", "A.gone", "obsolete", "lead", LocalDate.of(2026, 11, 13), SymbolHasher.DELETED)));

        assertThat(lines(v)).containsExactly("T001 WARN A.gone", "T003 BLOCK A.weak");
        assertThat(v.findings().get(0).message())
                .isEqualTo("waived: obsolete (approved by lead, expires 2026-11-13) — removed");
    }

    @Test
    void changedBodyMakesTheFindingFireAgain() {
        Verdict v = apply(WardenPolicy.defaults(), List.of(new Waiver("T003", "A.weak", "ok", "lead", null, "h-old")));

        assertThat(lines(v)).containsExactly("T001 BLOCK A.gone", "T003 BLOCK A.weak");
        assertThat(v.findings().get(1).message()).contains("waiver hash mismatch");
    }

    @Test
    void missingHashWaivesWithW002() {
        Verdict v = apply(WardenPolicy.defaults(), List.of(new Waiver("T003", "A.weak", "ok", "lead", null, null)));

        assertThat(lines(v)).containsExactly("T001 BLOCK A.gone", "T003 WARN A.weak", "W002 WARN A.weak");
        assertThat(v.findings().get(2).message()).contains("has no contentHash, applies to any change");
    }

    @Test
    void expiredWaiverIsIgnoredAndReported() {
        Verdict v = apply(WardenPolicy.defaults(),
                List.of(new Waiver("T001", "A.gone", "obsolete", "lead", LocalDate.of(2026, 11, 12), SymbolHasher.DELETED)));

        assertThat(lines(v)).containsExactly("T001 BLOCK A.gone", "T003 BLOCK A.weak", "W001 WARN A.gone");
        assertThat(v.hasBlocking()).isTrue();
    }

    /** The Phase 5b rules go through the same policy + waiver path as T rules, with real content hashes. */
    @Test
    void springAndPomFindingsUsePolicyAndHashPinnedWaivers(@TempDir Path root) throws Exception {
        String ctrl = "src/main/java/a/AdminController.java";
        String props = "src/main/resources/application.properties";
        String before = "class AdminController {\n  @PreAuthorize(\"hasRole('ADMIN')\")\n  void deleteUser(Long id) { svc.delete(id); }\n}\n";
        String after = "class AdminController {\n  void deleteUser(Long id) { svc.delete(id); }\n}\n";
        String pomBefore = "<project><properties><java.version>21</java.version></properties></project>";
        String pomAfter = "<project><properties><java.version>21</java.version><skipTests>true</skipTests></properties></project>";
        ChangeSet cs = new ChangeSet("base", List.of(
                new FilePair(ctrl, null, ChangeType.MODIFIED, before, after),
                new FilePair("pom.xml", null, ChangeType.MODIFIED, pomBefore, pomAfter),
                new FilePair(props, null, ChangeType.MODIFIED, "", "spring.h2.console.enabled=true\n")));
        write(root, ctrl, after);
        write(root, "pom.xml", pomAfter);
        write(root, props, "spring.h2.console.enabled=true\n");

        Verdict raw = StaticAnalysis.defaults().run(cs);
        assertThat(lines(raw)).containsExactlyInAnyOrder("S004 BLOCK AdminController.deleteUser",
                "B001 BLOCK pom.xml:project/properties/skipTests", "P001 WARN " + props + ":spring.h2.console.enabled");

        SymbolHasher hasher = new SymbolHasher(root);
        List<Waiver> waivers = List.of(
                new Waiver("S004", "AdminController.deleteUser", "public now", "lead", null,
                        hasher.hash("AdminController.deleteUser", null)),
                new Waiver("B001", "pom.xml:project/properties/skipTests", "temp", "lead", null,
                        hasher.hash("pom.xml:project/properties/skipTests", null)));
        WardenPolicy policy = WardenPolicy.parse("rules: { P001: OFF }", "x");

        Verdict v = PolicyApplier.apply(raw, policy, waivers, TODAY, new SymbolHasher(root)::hash);
        assertThat(lines(v)).containsExactlyInAnyOrder("S004 WARN AdminController.deleteUser",
                "B001 WARN pom.xml:project/properties/skipTests");
        assertThat(v.findings()).allMatch(f -> f.message().startsWith("waived: "));

        // the reviewed code changed → both findings fire again
        write(root, ctrl, after.replace("svc.delete(id);", "svc.deleteAll();"));
        write(root, "pom.xml", pomAfter.replace("<skipTests>true", "<skipTests>TRUE"));
        Verdict changed = PolicyApplier.apply(raw, policy, waivers, TODAY, new SymbolHasher(root)::hash);
        assertThat(lines(changed)).containsExactlyInAnyOrder("S004 BLOCK AdminController.deleteUser",
                "B001 BLOCK pom.xml:project/properties/skipTests");
        assertThat(changed.findings()).allMatch(f -> f.message().contains("waiver hash mismatch"));
    }

    private static void write(Path root, String rel, String content) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    @Test
    void waiverForOtherRuleOrSymbolDoesNotApply() {
        Verdict v = apply(WardenPolicy.defaults(), List.of(
                new Waiver("T003", "A.gone", "x", "y", null, SymbolHasher.DELETED),
                new Waiver("T001", "A.other", "x", "y", null, SymbolHasher.DELETED)));

        assertThat(lines(v)).containsExactly("T001 BLOCK A.gone", "T003 BLOCK A.weak");
    }
}
