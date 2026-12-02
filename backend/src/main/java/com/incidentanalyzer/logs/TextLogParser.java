package com.incidentanalyzer.logs;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses uploaded log files: JSON arrays, JSON lines, logfmt, and common plain-text layouts
 * ({@code <timestamp> <LEVEL> [service] message}), joining multi-line stack traces onto their event.
 * Lines that cannot be parsed are returned as raw entries so they get quarantined with a reason.
 */
public final class TextLogParser {

    public record Parsed(List<Map<String, Object>> events, int lines) {}

    private static final Pattern PLAIN = Pattern.compile(
            "^(?<ts>\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?)\\s+"
                    + "\\[?(?<level>TRACE|DEBUG|INFO|NOTICE|WARN|WARNING|ERROR|SEVERE|FATAL|CRITICAL)\\]?\\s+"
                    + "(?:\\[(?<svc>[\\w.-]+)\\]\\s+)?(?:(?<thread>\\[[^\\]]*\\])\\s+)?(?:-\\s+)?(?<msg>.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LOGFMT_PAIR = Pattern.compile("([\\w.@-]+)=(\"(?:[^\"\\\\]|\\\\.)*\"|\\S+)");
    // Indented frames, "Caused by", Python tracebacks, and un-indented exception header lines (java.x.FooException: msg).
    private static final Pattern CONTINUATION = Pattern.compile(
            "^(\\s+|at |Caused by:|\\.\\.\\. \\d+ more|Traceback|  File |"
                    + "(?:[a-zA-Z_$][\\w$]*\\.)+[A-Z][\\w$]*(?:Exception|Error|Throwable)(?::|$))");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TextLogParser() {}

    public static Parsed parse(BufferedReader reader) throws IOException {
        StringBuilder all = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) all.append(line).append('\n');
        String content = all.toString();
        String trimmed = content.stripLeading();
        if (trimmed.startsWith("[")) {
            List<Map<String, Object>> events = MAPPER.readValue(trimmed, new TypeReference<>() {});
            return new Parsed(events, events.size());
        }

        List<Map<String, Object>> events = new ArrayList<>();
        String[] lines = content.split("\\r?\\n");
        Map<String, Object> current = null;
        int count = 0;
        for (String l : lines) {
            if (l.isBlank()) continue;
            count++;
            if (current != null && current.get("message") != null && CONTINUATION.matcher(l).find()) {
                current.put("message", current.get("message") + "\n" + l);
                continue;
            }
            current = parseLine(l);
            events.add(current);
        }
        return new Parsed(events, count);
    }

    static Map<String, Object> parseLine(String line) {
        String t = line.trim();
        if (t.startsWith("{")) {
            try {
                return MAPPER.readValue(t, new TypeReference<LinkedHashMap<String, Object>>() {});
            } catch (IOException e) {
                return rawLine(line, "Invalid JSON line");
            }
        }
        Matcher m = PLAIN.matcher(t);
        if (m.matches()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("timestamp", m.group("ts"));
            e.put("level", m.group("level"));
            if (m.group("svc") != null) e.put("service", m.group("svc"));
            e.put("message", m.group("msg"));
            return e;
        }
        if (t.contains("=") && (t.contains("msg=") || t.contains("message=")) ) {
            Map<String, Object> e = new LinkedHashMap<>();
            Matcher p = LOGFMT_PAIR.matcher(t);
            while (p.find()) {
                String v = p.group(2);
                if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) v = v.substring(1, v.length() - 1).replace("\\\"", "\"");
                e.put(p.group(1), v);
            }
            if (!e.isEmpty()) return e;
        }
        return rawLine(line, "Unrecognized log line format");
    }

    private static Map<String, Object> rawLine(String line, String reason) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("_unparsed", line.length() > 2000 ? line.substring(0, 2000) : line);
        e.put("_reason", reason);
        return e;
    }
}
