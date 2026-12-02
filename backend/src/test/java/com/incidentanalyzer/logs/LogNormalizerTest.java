package com.incidentanalyzer.logs;

import com.incidentanalyzer.common.AppProperties;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.StringReader;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LogNormalizerTest {

    private final LogNormalizer normalizer = new LogNormalizer(new AppProperties(null, null, null, null, null, null,
            new AppProperties.Ingestion(5000, 16000), null, null, null, null));

    @Test
    void normalizesHeterogeneousFieldNamesAndNestedObjects() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("@timestamp", "2026-10-01T12:00:00.123+02:00");
        raw.put("severity", "err");
        raw.put("service", Map.of("name", "Payment-Service"));
        raw.put("msg", "POST /payments failed status=503 after retries");
        raw.put("trace_id", "abc123");
        raw.put("duration_ms", "1250");
        raw.put("region", "eu-west-1");

        var r = normalizer.normalize(raw, null, null);

        assertThat(r.isRejected()).isFalse();
        NormalizedLog n = r.log();
        assertThat(n.service()).isEqualTo("payment-service");
        assertThat(n.level()).isEqualTo(LogEvent.Level.ERROR);
        assertThat(n.timestamp()).isEqualTo(Instant.parse("2026-10-01T10:00:00.123Z"));
        assertThat(n.httpStatus()).isEqualTo(503);
        assertThat(n.endpoint()).isEqualTo("/payments");
        assertThat(n.traceId()).isEqualTo("abc123");
        assertThat(n.latencyMs()).isEqualTo(1250);
        assertThat(n.environment()).isEqualTo("prod");
        assertThat(n.metadata()).containsEntry("region", "eu-west-1");
    }

    @Test
    void extractsStackTraceAndExceptionFromMultilineMessage() {
        var r = normalizer.normalize(Map.of(
                "timestamp", 1_790_000_000_000L,
                "service", "orders",
                "level", "ERROR",
                "message", "Request failed\njava.sql.SQLTransientConnectionException: pool timeout\n\tat com.zaxxer.hikari.Pool.get(Pool.java:1)"),
                null, null);

        assertThat(r.log().message()).isEqualTo("Request failed");
        assertThat(r.log().exceptionType()).isEqualTo("java.sql.SQLTransientConnectionException");
        assertThat(r.log().stackTrace()).contains("Pool.java");
        assertThat(r.log().timestamp()).isEqualTo(Instant.ofEpochMilli(1_790_000_000_000L));
    }

    @Test
    void rejectsInvalidEventsWithAReasonInsteadOfDroppingThem() {
        assertThat(normalizer.normalize(Map.of("service", "a", "timestamp", "2026-01-01T00:00:00Z"), null, null).rejectionReason())
                .contains("message");
        assertThat(normalizer.normalize(Map.of("message", "x", "timestamp", "2026-01-01T00:00:00Z"), null, null).rejectionReason())
                .contains("service");
        assertThat(normalizer.normalize(Map.of("message", "x", "service", "a"), null, null).rejectionReason())
                .contains("timestamp");
        assertThat(normalizer.normalize(Map.of("message", "x", "service", "a", "timestamp", "yesterday"), null, null).rejectionReason())
                .contains("Unparseable timestamp");
        assertThat(normalizer.normalize(Map.of("message", "x", "service", "a", "timestamp", "2026-01-01T00:00:00Z", "level", "LOUD"), null, null)
                .rejectionReason()).contains("Unknown severity");
    }

    @Test
    void redactsSecretsBeforePersistence() {
        var r = normalizer.normalize(Map.of("timestamp", "2026-01-01T00:00:00Z", "service", "auth", "level", "WARN",
                "message", "login failed password=hunter2 for alice@example.com", "apiKey", "abc"), null, null);
        assertThat(r.log().message()).doesNotContain("hunter2").doesNotContain("alice@example.com");
        assertThat(r.log().metadata()).containsEntry("apiKey", "[REDACTED]");
    }

    @Test
    void identicalEventsGetTheSameDeterministicIdForIdempotency() {
        Map<String, Object> raw = Map.of("timestamp", "2026-01-01T00:00:00Z", "service", "a", "message", "boom");
        assertThat(normalizer.normalize(raw, null, null).log().eventId())
                .isEqualTo(normalizer.normalize(new LinkedHashMap<>(raw), null, null).log().eventId());
    }

    @Test
    void parsesPlainTextLogFilesAndJoinsStackTraces() throws Exception {
        String file = """
                2026-10-01 12:00:00.123 ERROR [payment-service] Payment failed
                java.lang.IllegalStateException: boom
                \tat com.shop.Pay.run(Pay.java:10)
                2026-10-01 12:00:01 INFO [payment-service] recovered
                level=warn msg="slow query" service=payments-db ts=2026-10-01T12:00:02Z
                this line is garbage
                """;
        var parsed = TextLogParser.parse(new BufferedReader(new StringReader(file)));
        assertThat(parsed.events()).hasSize(4);
        assertThat(parsed.events().get(0).get("message").toString()).contains("IllegalStateException");
        assertThat(parsed.events().get(2)).containsEntry("msg", "slow query");
        assertThat(parsed.events().get(3)).containsKey("_unparsed");
    }

    @Test
    void fingerprintIgnoresVariablePartsOfMessages() {
        String a = Fingerprinter.fingerprint("svc", "X", "Timeout after 3000ms for order 8f2c0e7a-1b2c-4d5e-9f00-123456789abc from 10.0.0.12");
        String b = Fingerprinter.fingerprint("svc", "X", "Timeout after 5100ms for order 11111111-2222-3333-4444-555555555555 from 10.0.9.7");
        String c = Fingerprinter.fingerprint("svc", "X", "Connection refused");
        assertThat(a).isEqualTo(b).isNotEqualTo(c);
    }
}
