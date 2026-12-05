package io.github.itsshahvez.warden.bench;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class RepoListTest {

    @Test
    void parsesNamesUrlsAndOptionalPathFilter() {
        List<RepoList.Repo> repos = RepoList.parse(List.of(
                "# comment",
                "",
                "petclinic   https://github.com/spring-projects/spring-petclinic.git",
                "boot https://github.com/spring-projects/spring-boot.git module/spring-boot-actuator/  # trailing comment"));
        assertThat(repos).containsExactly(
                new RepoList.Repo("petclinic", "https://github.com/spring-projects/spring-petclinic.git", null),
                new RepoList.Repo("boot", "https://github.com/spring-projects/spring-boot.git", "module/spring-boot-actuator"));
    }

    @Test
    void inScopeMatchesDirectoryPrefixOnly() {
        RepoList.Repo r = new RepoList.Repo("b", "u", "module/actuator");
        assertThat(r.inScope("module/actuator/src/A.java")).isTrue();
        assertThat(r.inScope("module/actuator-autoconfigure/src/A.java")).isFalse();
        assertThat(r.inScope("pom.xml")).isFalse();
        assertThat(new RepoList.Repo("p", "u", null).inScope("anything")).isTrue();
    }

    @Test
    void rejectsBadLines() {
        assertThatThrownBy(() -> RepoList.parse(List.of("onlyname"))).isInstanceOf(BenchException.class);
        assertThatThrownBy(() -> RepoList.parse(List.of("../evil https://x"))).isInstanceOf(BenchException.class);
        assertThatThrownBy(() -> RepoList.parse(List.of("a https://x", "a https://y"))).hasMessageContaining("duplicate");
        assertThatThrownBy(() -> RepoList.parse(List.of("a https://x ../up"))).hasMessageContaining("path filter");
    }
}
