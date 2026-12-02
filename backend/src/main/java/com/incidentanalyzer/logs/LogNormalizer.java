package com.incidentanalyzer.logs;

import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.common.Redactor;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts heterogeneous log payloads (various field names, nested objects, epoch or ISO timestamps)
 * into the canonical {@link NormalizedLog}. Invalid input yields a {@link Result#rejected} with a reason
 * so the caller can quarantine it instead of silently dropping it.
 */
@Component
public class LogNormalizer {

    public record Result(NormalizedLog log, String rejectionReason) {
        static Result ok(NormalizedLog log) { return new Result(log, null); }
        static Result rejected(String reason) { return new Result(null, reason); }
        public boolean isRejected() { return rejectionReason != null; }
    }

    private static final String[] TS_KEYS = {"timestamp", "@timestamp", "time", "ts", "datetime", "date"};
    private static final String[] LEVEL_KEYS = {"level", "severity", "lvl", "loglevel", "log.level", "severity_text"};
    private static final String[] SERVICE_KEYS = {"service", "service.name", "serviceName", "service_name", "app", "application", "logger_service"};
    private static final String[] ENV_KEYS = {"environment", "env", "deployment.environment", "service.environment"};
    private static final String[] MESSAGE_KEYS = {"message", "msg", "log", "text", "body"};
    private static final String[] EXCEPTION_KEYS = {"exceptionType", "exception_type", "exception.type", "error.type", "error.kind", "exception.class"};
    private static final String[] STACK_KEYS = {"stackTrace", "stack_trace", "stacktrace", "exception.stacktrace", "error.stack", "error.stack_trace", "stack"};
    private static final String[] TRACE_KEYS = {"traceId", "trace_id", "trace.id", "traceID", "dd.trace_id"};
    private static final String[] REQUEST_KEYS = {"requestId", "request_id", "x-request-id", "correlationId", "correlation_id", "req_id"};
    private static final String[] HOST_KEYS = {"host", "hostname", "host.name", "node"};
    private static final String[] CONTAINER_KEYS = {"container", "container.name", "container_name", "pod", "kubernetes.pod.name", "k8s.pod.name"};
    private static final String[] STATUS_KEYS = {"httpStatus", "http_status", "status", "statusCode", "status_code", "http.status_code", "http.response.status_code", "response.status"};
    private static final String[] ENDPOINT_KEYS = {"endpoint", "path", "route", "url.path", "http.route", "http.target", "uri"};
    private static final String[] LATENCY_KEYS = {"latencyMs", "latency_ms", "durationMs", "duration_ms", "responseTimeMs", "response_time_ms", "elapsed_ms", "latency"};
    private static final String[] ID_KEYS = {"eventId", "event_id", "id", "uuid"};

    private static final Set<String> CONSUMED_PREFIXES = Set.of("metadata");

    private static final Pattern EXCEPTION_IN_TEXT = Pattern.compile(
            "\\b((?:[a-zA-Z_$][\\w$]*\\.)+[A-Z][\\w$]*(?:Exception|Error|Fault))\\b|^([A-Z][A-Za-z0-9_]*(?:Exception|Error)):", Pattern.MULTILINE);
    private static final Pattern STATUS_IN_TEXT = Pattern.compile("(?i)\\b(?:status(?:[ _-]?code)?|http)[=: /]+([1-5]\\d\\d)\\b");
    private static final Pattern ENDPOINT_IN_TEXT = Pattern.compile("\\b(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\s+(/[^\\s?\"']*)");
    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$");
    private static final DateTimeFormatter SPACE_SEPARATED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSSSSSSSS][.SSSSSS][.SSS][,SSS]");

    private final int maxMessageLength;

    public LogNormalizer(AppProperties props) {
        this.maxMessageLength = props.ingestion().maxMessageLength();
    }

    public Result normalize(Map<String, Object> raw, String defaultService, String defaultEnvironment) {
        if (raw == null || raw.isEmpty()) return Result.rejected("Empty event");
        Map<String, Object> flat = new LinkedHashMap<>();
        flatten("", raw, flat);

        String message = str(flat, MESSAGE_KEYS);
        if (message == null || message.isBlank()) return Result.rejected("Missing required field: message");

        String service = str(flat, SERVICE_KEYS);
        if (service == null) service = defaultService;
        if (service == null || service.isBlank()) return Result.rejected("Missing required field: service");
        service = service.trim().toLowerCase(Locale.ROOT);
        if (!service.matches("[a-z0-9][a-z0-9._-]{0,119}")) return Result.rejected("Invalid service name: " + truncate(service, 60));

        String env = str(flat, ENV_KEYS);
        if (env == null) env = defaultEnvironment != null ? defaultEnvironment : "prod";
        env = env.trim().toLowerCase(Locale.ROOT);
        if (!env.matches("[a-z0-9._-]{1,40}")) return Result.rejected("Invalid environment: " + truncate(env, 40));

        Object tsRaw = first(flat, TS_KEYS);
        if (tsRaw == null) return Result.rejected("Missing required field: timestamp");
        Instant timestamp = parseTimestamp(tsRaw);
        if (timestamp == null) return Result.rejected("Unparseable timestamp: " + truncate(String.valueOf(tsRaw), 60));
        if (timestamp.isAfter(Instant.now().plus(Duration.ofHours(1)))) return Result.rejected("Timestamp is in the future");

        // Split an embedded stack trace off the first line of the message.
        String stack = str(flat, STACK_KEYS);
        String firstLine = message;
        int nl = message.indexOf('\n');
        if (nl > 0) {
            firstLine = message.substring(0, nl).trim();
            if (stack == null) stack = message.substring(nl + 1);
        }

        Integer httpStatus = intVal(flat, STATUS_KEYS);
        if (httpStatus != null && (httpStatus < 100 || httpStatus > 599)) httpStatus = null;
        if (httpStatus == null) httpStatus = match(STATUS_IN_TEXT, firstLine).map(Integer::parseInt).orElse(null);

        String levelRaw = str(flat, LEVEL_KEYS);
        LogEvent.Level level;
        if (levelRaw != null) {
            level = parseLevel(levelRaw);
            if (level == null) return Result.rejected("Unknown severity level: " + truncate(levelRaw, 20));
        } else {
            level = inferLevel(httpStatus, stack, firstLine);
        }

        String exceptionType = str(flat, EXCEPTION_KEYS);
        if (exceptionType == null && flat.get("exception") instanceof String s && s.length() < 300) exceptionType = s;
        if (exceptionType == null) exceptionType = findException(firstLine + "\n" + (stack == null ? "" : stack));

        String endpoint = str(flat, ENDPOINT_KEYS);
        if (endpoint == null) endpoint = match(ENDPOINT_IN_TEXT, firstLine).orElse(null);
        if (endpoint != null) {
            int q = endpoint.indexOf('?');
            if (q >= 0) endpoint = endpoint.substring(0, q); // query strings can carry personal data
        }

        String traceId = str(flat, TRACE_KEYS);
        if (traceId == null && flat.get("traceparent") instanceof String tp) {
            Matcher m = TRACEPARENT.matcher(tp.trim());
            if (m.matches()) traceId = m.group(1);
        }

        Integer latency = intVal(flat, LATENCY_KEYS);

        String eventId = str(flat, ID_KEYS);
        if (eventId == null) {
            // Deterministic id so that re-sending the same batch is idempotent.
            String basis = service + '|' + env + '|' + timestamp + '|' + message + '|' + traceId + '|' + str(flat, REQUEST_KEYS);
            eventId = UUID.nameUUIDFromBytes(basis.getBytes(StandardCharsets.UTF_8)).toString();
        }
        if (eventId.length() > 100) return Result.rejected("eventId longer than 100 characters");

        Map<String, Object> metadata = collectMetadata(raw);

        return Result.ok(new NormalizedLog(
                eventId,
                timestamp,
                service,
                env,
                level,
                truncate(Redactor.redact(firstLine), maxMessageLength),
                exceptionType == null ? null : truncate(exceptionType, 300),
                stack == null ? null : truncate(Redactor.redact(stack), maxMessageLength * 4),
                limit(traceId, 100),
                limit(str(flat, REQUEST_KEYS), 100),
                limit(str(flat, HOST_KEYS), 200),
                limit(str(flat, CONTAINER_KEYS), 200),
                httpStatus,
                limit(endpoint, 500),
                latency,
                Redactor.redact(metadata)));
    }

    // ------------------------------------------------------------------ helpers

    static LogEvent.Level parseLevel(String raw) {
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "TRACE", "FINEST", "FINER" -> LogEvent.Level.TRACE;
            case "DEBUG", "FINE", "VERBOSE" -> LogEvent.Level.DEBUG;
            case "INFO", "INFORMATION", "NOTICE", "CONFIG", "LOG" -> LogEvent.Level.INFO;
            case "WARN", "WARNING" -> LogEvent.Level.WARN;
            case "ERROR", "ERR", "SEVERE" -> LogEvent.Level.ERROR;
            case "FATAL", "CRITICAL", "CRIT", "EMERGENCY", "EMERG", "ALERT", "PANIC" -> LogEvent.Level.FATAL;
            default -> {
                // Syslog numeric severities
                if (raw.trim().matches("[0-7]")) {
                    int n = Integer.parseInt(raw.trim());
                    yield n <= 2 ? LogEvent.Level.FATAL : n == 3 ? LogEvent.Level.ERROR : n == 4 ? LogEvent.Level.WARN
                            : n == 7 ? LogEvent.Level.DEBUG : LogEvent.Level.INFO;
                }
                yield null;
            }
        };
    }

    private static LogEvent.Level inferLevel(Integer httpStatus, String stack, String message) {
        if (httpStatus != null && httpStatus >= 500) return LogEvent.Level.ERROR;
        if (stack != null && !stack.isBlank()) return LogEvent.Level.ERROR;
        if (httpStatus != null && httpStatus >= 400) return LogEvent.Level.WARN;
        String m = message.toLowerCase(Locale.ROOT);
        if (m.contains("exception") || m.contains("failed") || m.contains("error")) return LogEvent.Level.ERROR;
        return LogEvent.Level.INFO;
    }

    static Instant parseTimestamp(Object value) {
        if (value instanceof Number n) return fromEpoch(n.doubleValue());
        String s = String.valueOf(value).trim();
        if (s.matches("\\d{9,16}(\\.\\d+)?")) return fromEpoch(Double.parseDouble(s));
        try { return Instant.parse(s); } catch (DateTimeParseException ignored) { }
        try { return OffsetDateTime.parse(s).toInstant(); } catch (DateTimeParseException ignored) { }
        try { return ZonedDateTime.parse(s).toInstant(); } catch (DateTimeParseException ignored) { }
        try { return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC); } catch (DateTimeParseException ignored) { }
        try { return LocalDateTime.parse(s, SPACE_SEPARATED).toInstant(ZoneOffset.UTC); } catch (DateTimeParseException ignored) { }
        try { return OffsetDateTime.parse(s.replace(' ', 'T')).toInstant(); } catch (DateTimeParseException ignored) { }
        return null;
    }

    private static Instant fromEpoch(double v) {
        // Heuristic: values above 1e11 are milliseconds (1e11 s would be year 5138).
        if (v > 1e14) return Instant.ofEpochMilli((long) (v / 1000)); // microseconds
        if (v > 1e11) return Instant.ofEpochMilli((long) v);
        return Instant.ofEpochMilli((long) (v * 1000));
    }

    private static String findException(String text) {
        Matcher m = EXCEPTION_IN_TEXT.matcher(text);
        if (m.find()) return m.group(1) != null ? m.group(1) : m.group(2);
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Map<String, Object> in, Map<String, Object> out) {
        in.forEach((k, v) -> {
            String key = prefix.isEmpty() ? k : prefix + '.' + k;
            if (v instanceof Map<?, ?> m && !CONSUMED_PREFIXES.contains(key)) {
                flatten(key, (Map<String, Object>) m, out);
                if (!out.containsKey(key)) out.put(key, v);
            } else {
                out.put(key, v);
            }
        });
    }

    private static final Set<String> CANONICAL_KEYS = Set.of(
            "timestamp", "@timestamp", "time", "ts", "datetime", "date", "level", "severity", "lvl", "loglevel",
            "severity_text", "service", "serviceName", "service_name", "app", "application", "environment", "env",
            "message", "msg", "log", "text", "body", "exceptionType", "exception_type", "exception", "stackTrace",
            "stack_trace", "stacktrace", "stack", "traceId", "trace_id", "traceID", "traceparent", "requestId",
            "request_id", "x-request-id", "correlationId", "correlation_id", "req_id", "host", "hostname", "node",
            "container", "container_name", "pod", "httpStatus", "http_status", "status", "statusCode", "status_code",
            "endpoint", "path", "route", "uri", "latencyMs", "latency_ms", "durationMs", "duration_ms",
            "responseTimeMs", "response_time_ms", "elapsed_ms", "latency", "eventId", "event_id", "id", "uuid", "metadata");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> collectMetadata(Map<String, Object> raw) {
        Map<String, Object> meta = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (!CANONICAL_KEYS.contains(k)) meta.put(k, v);
        });
        if (raw.get("metadata") instanceof Map<?, ?> m) meta.putAll((Map<String, Object>) m);
        if (meta.size() > 50) {
            Map<String, Object> capped = new LinkedHashMap<>();
            meta.entrySet().stream().limit(50).forEach(e -> capped.put(e.getKey(), e.getValue()));
            return capped;
        }
        return meta.isEmpty() ? null : meta;
    }

    private static Object first(Map<String, Object> flat, String... keys) {
        for (String k : keys) {
            Object v = flat.get(k);
            if (v != null && !(v instanceof Map) && !(v instanceof String s && s.isBlank())) return v;
        }
        return null;
    }

    private static String str(Map<String, Object> flat, String... keys) {
        Object v = first(flat, keys);
        return v == null ? null : String.valueOf(v).trim();
    }

    private static Integer intVal(Map<String, Object> flat, String... keys) {
        Object v = first(flat, keys);
        if (v instanceof Number n) return n.intValue();
        if (v instanceof String s && s.trim().matches("\\d{1,9}(\\.\\d+)?")) return (int) Double.parseDouble(s.trim());
        return null;
    }

    private static java.util.Optional<String> match(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? java.util.Optional.of(m.group(1)) : java.util.Optional.empty();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    private static String limit(String s, int max) {
        return s == null ? null : (s.length() <= max ? s : s.substring(0, max));
    }
}
