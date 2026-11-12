package io.github.itsshahvez.warden.scrub;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SecretScrubberTest {

    @Test
    void bearerToken() {
        assertThat(SecretScrubber.scrub("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4In0.sig-_x9"))
                .isEqualTo("Authorization: Bearer [REDACTED]");
    }

    @Test
    void keyValueAssignmentsKeepKeyRedactValue() {
        assertThat(SecretScrubber.scrub("password=hunter2 secret: s3cr3t api_key=abc123 x-api-key: k1 spring.datasource.password=pw"))
                .isEqualTo("password=[REDACTED] secret: [REDACTED] api_key=[REDACTED] x-api-key: [REDACTED] spring.datasource.password=[REDACTED]");
        assertThat(SecretScrubber.scrub("DB_PASSWORD = \"quoted value\"")).isEqualTo("DB_PASSWORD = \"[REDACTED]\"");
        assertThat(SecretScrubber.scrub("X-Api-Key:'k 1' next")).isEqualTo("X-Api-Key:'[REDACTED]' next");
    }

    @Test
    void jdbcUrlCredentials() {
        assertThat(SecretScrubber.scrub("jdbc:postgresql://app_user:S3cr3t-pw@db:5432/orders?password=hunter2&ssl=true"))
                .isEqualTo("jdbc:postgresql://app_user:[REDACTED]@db:5432/orders?password=[REDACTED]&ssl=true");
        assertThat(SecretScrubber.scrub("jdbc:mysql://root:toor@localhost/db")).isEqualTo("jdbc:mysql://root:[REDACTED]@localhost/db");
    }

    @Test
    void awsAccessKeyId() {
        assertThat(SecretScrubber.scrub("key AKIAIOSFODNN7EXAMPLE used")).isEqualTo("key [REDACTED] used");
    }

    @Test
    void pemPrivateKeyBlock() {
        String pem = """
                before
                -----BEGIN RSA PRIVATE KEY-----
                MIIEowIBAAKCAQEAu1SU1LfVLPHCozMxH2Mo4lgOEePzNm0tRgeLezV6ffAt0gun
                VTLw7onLRnrq0/IzW7yWR7QkrmBL7jTKEn5u+qKhbwKfBstIs+bMY2Zkp18gnTxK
                -----END RSA PRIVATE KEY-----
                after
                """;
        assertThat(SecretScrubber.scrub(pem))
                .isEqualTo("before\n-----BEGIN RSA PRIVATE KEY----- [REDACTED] -----END RSA PRIVATE KEY-----\nafter\n")
                .doesNotContain("MIIEow");
    }

    @Test
    void normalTraceTextIsUntouched() {
        String trace = """
                java.lang.IllegalStateException: Failed to load ApplicationContext
                \tat com.example.orders.OrderService.place(OrderService.java:42)
                Caused by: org.postgresql.util.PSQLException: FATAL: password authentication failed for user "app_user"
                expected: <90.00> but was: <100.00>
                https://example.com/docs/a:b
                """;
        assertThat(SecretScrubber.scrub(trace)).isEqualTo(trace);
    }

    @Test
    void idempotent() {
        String once = SecretScrubber.scrub("password=x Bearer abc jdbc:h2://u:p@h/db");
        assertThat(SecretScrubber.scrub(once)).isEqualTo(once);
    }
}
