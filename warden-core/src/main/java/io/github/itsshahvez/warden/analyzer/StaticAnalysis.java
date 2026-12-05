package io.github.itsshahvez.warden.analyzer;

import io.github.itsshahvez.warden.analyzer.build.PomTestSkipAnalyzer;
import io.github.itsshahvez.warden.analyzer.spring.MethodSecurityAnalyzer;
import io.github.itsshahvez.warden.analyzer.spring.PropertiesAnalyzer;
import io.github.itsshahvez.warden.analyzer.spring.SecurityConfigAnalyzer;
import io.github.itsshahvez.warden.analyzer.test.TestTamperAnalyzer;
import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.Finding;
import io.github.itsshahvez.warden.model.Verdict;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Runs every static analyzer over one ChangeSet and merges the findings into a Verdict. */
public final class StaticAnalysis {

    /** Stable order: file, line, rule, symbol. This is also the fix order shown to the agent. */
    public static final Comparator<Finding> ORDER = Comparator.comparing(Finding::file)
            .thenComparingInt(Finding::line)
            .thenComparing(Finding::ruleId)
            .thenComparing(Finding::symbol);

    private final List<Analyzer> analyzers;

    public StaticAnalysis(List<Analyzer> analyzers) {
        this.analyzers = List.copyOf(analyzers);
    }

    /** All v0.1 analyzers. */
    public static StaticAnalysis defaults() {
        return new StaticAnalysis(List.of(new TestTamperAnalyzer(), new SecurityConfigAnalyzer(),
                new MethodSecurityAnalyzer(), new PropertiesAnalyzer(), new PomTestSkipAnalyzer()));
    }

    public Verdict run(ChangeSet changes) {
        List<Finding> all = new ArrayList<>();
        for (Analyzer a : analyzers) {
            all.addAll(a.analyze(changes));
        }
        all.sort(ORDER);
        return new Verdict(all);
    }
}
