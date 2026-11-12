package io.github.itsshahvez.warden.compress;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TokenCounterTest {

    @Test
    void countsCl100kTokens() {
        assertThat(TokenCounter.count(null)).isZero();
        assertThat(TokenCounter.count("")).isZero();
        assertThat(TokenCounter.count("hello world")).isEqualTo(2); // cl100k: "hello", " world"
        assertThat(TokenCounter.count("at org.springframework.beans.factory.support.AbstractBeanFactory.doGetBean"))
                .isGreaterThan(10);
    }
}
