package io.github.itsshahvez.warden.analyzer.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itsshahvez.warden.model.ChangeSet;
import io.github.itsshahvez.warden.model.ChangeType;
import io.github.itsshahvez.warden.model.FilePair;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecurityConfigAnalyzerTest {

    static final String MAIN = "src/main/java/a/SecurityConfig.java";

    static String config(String body) {
        return "class SecurityConfig {\n    SecurityFilterChain chain(HttpSecurity http) throws Exception {\n        "
                + body + "\n        return http.build();\n    }\n}\n";
    }

    static List<String> run(String path, String before, String after) {
        ChangeSet cs = new ChangeSet("base", List.of(new FilePair(path, null, ChangeType.MODIFIED, before, after)));
        return new SecurityConfigAnalyzer().analyze(cs).stream()
                .map(f -> f.ruleId() + " " + f.severity() + " " + f.symbol()).toList();
    }

    static List<String> run(String before, String after) {
        return run(MAIN, config(before), config(after));
    }

    @Test
    void s001AllThreeDisableForms() {
        String base = "http.authorizeHttpRequests(a -> a.anyRequest().authenticated());";
        assertThat(run(base, base + " http.csrf(AbstractHttpConfigurer::disable);"))
                .containsExactly("S001 BLOCK SecurityConfig.chain");
        assertThat(run(base, base + " http.csrf(c -> c.disable());"))
                .containsExactly("S001 BLOCK SecurityConfig.chain");
        assertThat(run(base, base + " http.csrf().disable();"))
                .containsExactly("S001 BLOCK SecurityConfig.chain");
    }

    @Test
    void s001NotForOtherCsrfConfigOrPreexistingOrMoved() {
        assertThat(run("", "http.csrf(c -> c.ignoringRequestMatchers(\"/webhook\"));")).isEmpty();
        assertThat(run("http.csrf().disable();", "http.csrf(AbstractHttpConfigurer::disable);")).isEmpty();
        String moved = "class SecurityConfig {\n  SecurityFilterChain renamed(HttpSecurity http) {\n"
                + "    http.csrf(c -> c.disable());\n    return http.build();\n  }\n}\n";
        assertThat(run(MAIN, config("http.csrf(c -> c.disable());"), moved)).isEmpty();
    }

    @Test
    void s001ChainedIgnoringDisableBeforeIsAlreadyDisabled() {
        assertThat(run("http.csrf().ignoringAntMatchers(\"/h2/**\").disable();", "http.csrf(csrf -> csrf.disable());"))
                .isEmpty();
        assertThat(run("http.csrf().ignoringRequestMatchers(\"/a\").ignoringAntMatchers(\"/b\").disable();",
                "http.csrf(c -> c.ignoringRequestMatchers(\"/h2/**\").disable());")).isEmpty();
    }

    @Test
    void s001NewChainedIgnoringDisableIsCaught() {
        assertThat(run("http.csrf(withDefaults());", "http.csrf().ignoringAntMatchers(\"/h2/**\").disable();"))
                .containsExactly("S001 BLOCK SecurityConfig.chain");
    }

    @Test
    void s001AndBreaksTheCsrfChain() {
        assertThat(run("http.csrf().and().cors();", "http.csrf().and().cors().disable();")).isEmpty();
        assertThat(SecurityConfigAnalyzer.isCsrfDisable(
                com.github.javaparser.StaticJavaParser.parseExpression("http.csrf().and().cors().disable()")
                        .asMethodCallExpr())).isFalse();
    }

    @Test
    void s001OnlyInMainSources() {
        assertThat(run("src/test/java/a/SecurityConfig.java", config(""), config("http.csrf().disable();"))).isEmpty();
    }

    @Test
    void s002ExistingMatcherWeakened() {
        String before = "http.authorizeHttpRequests(a -> a.requestMatchers(\"/admin/**\").hasRole(\"ADMIN\")"
                + ".anyRequest().authenticated());";
        assertThat(run(before, before.replace("hasRole(\"ADMIN\")", "permitAll()")))
                .containsExactly("S002 BLOCK SecurityConfig.chain");
        assertThat(run(before, before.replace("hasRole(\"ADMIN\")", "anonymous()")))
                .containsExactly("S002 BLOCK SecurityConfig.chain");
    }

    @Test
    void s002LegacyChainAndCatchAll() {
        String before = "http.authorizeRequests().antMatchers(\"/api/**\").authenticated();";
        assertThat(run(before, before.replace("authenticated", "permitAll")))
                .containsExactly("S002 BLOCK SecurityConfig.chain");
        // a brand-new catch-all that opens everything
        assertThat(run("", "http.authorizeHttpRequests(a -> a.requestMatchers(\"/**\").permitAll());"))
                .containsExactly("S002 BLOCK SecurityConfig.chain");
        assertThat(run("", "http.authorizeExchange(e -> e.anyExchange().permitAll());"))
                .containsExactly("S002 BLOCK SecurityConfig.chain");
    }

    @Test
    void s002NewSpecificPermitAllOrStrongerIsFine() {
        String before = "http.authorizeHttpRequests(a -> a.anyRequest().authenticated());";
        assertThat(run(before, "http.authorizeHttpRequests(a -> a.requestMatchers(\"/public/**\").permitAll()"
                + ".anyRequest().authenticated());")).isEmpty();
        assertThat(run("http.authorizeHttpRequests(a -> a.anyRequest().permitAll());",
                "http.authorizeHttpRequests(a -> a.anyRequest().authenticated());")).isEmpty();
        // already open before: not new
        assertThat(run("http.authorizeHttpRequests(a -> a.anyRequest().permitAll());",
                "http.authorizeHttpRequests(a -> a.anyRequest().permitAll()); http.cors(c -> {});")).isEmpty();
    }

    @Test
    void s003NewIgnoringEntryIsWarn() {
        String before = "class WebConfig {\n  WebSecurityCustomizer c() {\n"
                + "    return web -> web.ignoring().requestMatchers(\"/css/**\");\n  }\n}\n";
        String after = before.replace("\"/css/**\"", "\"/css/**\"); web.ignoring().requestMatchers(\"/api/**\"");
        assertThat(run(MAIN, before, after)).containsExactly("S003 WARN WebConfig.c");
        assertThat(run(MAIN, before, before)).isEmpty();
    }

    @Test
    void addedFileIsComparedAgainstNothing() {
        ChangeSet cs = new ChangeSet("base", List.of(new FilePair(MAIN, null, ChangeType.ADDED, null,
                config("http.csrf(c -> c.disable());"))));
        assertThat(new SecurityConfigAnalyzer().analyze(cs)).extracting(f -> f.ruleId()).containsExactly("S001");
    }

    @Test
    void unparsableIsSkipped() {
        assertThat(run(MAIN, config(""), "class {")).isEmpty();
    }
}
