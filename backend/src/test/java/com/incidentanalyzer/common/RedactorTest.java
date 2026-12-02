package com.incidentanalyzer.common;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RedactorTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Authorization: Bearer abcdef1234567890xyz | abcdef1234567890xyz",
            "login failed password=hunter2 user=bob | hunter2",
            "{\"apiKey\":\"sk-live-0123456789abcdef\"} | sk-live-0123456789abcdef",
            "jdbc:postgresql://app:s3cr3t@db:5432/payments | s3cr3t",
            "contact jane.doe@example.com for access | jane.doe@example.com",
            "card 4111 1111 1111 1111 declined | 4111 1111 1111 1111",
            "token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abcdefghijk | eyJhbGciOiJIUzI1NiJ9",
            "aws key AKIAABCDEFGHIJKLMNOP leaked | AKIAABCDEFGHIJKLMNOP",
    })
    void removesSecretsAndPersonalData(String input, String secret) {
        assertThat(Redactor.redact(input)).doesNotContain(secret).contains("REDACTED");
    }

    @Test
    void keepsOrdinaryOperationalText() {
        String text = "HikariPool-1 - Connection is not available, request timed out after 30000ms (order 1234567)";
        assertThat(Redactor.redact(text)).isEqualTo(text);
    }

    @Test
    void redactsSensitiveMetadataKeysRecursively() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("sessionToken", "abc");
        nested.put("region", "eu-west-1");
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("password", "x");
        meta.put("headers", nested);
        meta.put("note", "mail ops@example.com");

        Map<String, Object> out = Redactor.redact(meta);

        assertThat(out.get("password")).isEqualTo("[REDACTED]");
        assertThat(((Map<?, ?>) out.get("headers")).get("sessionToken")).isEqualTo("[REDACTED]");
        assertThat(((Map<?, ?>) out.get("headers")).get("region")).isEqualTo("eu-west-1");
        assertThat(out.get("note")).isEqualTo("mail [REDACTED_EMAIL]");
    }
}
